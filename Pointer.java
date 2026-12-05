package az.samir.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Live pointer for the setup wizard. Once the control permission (Accessibility) is on, SamirBeam reads
 * the Settings screen that is open, looks for the right row (the step's words in the phone's language,
 * then "SamirBeam"), scrolls the list smoothly until the row sits in the middle of the screen and draws
 * a pulsing frame with "👉 Tap here" around it. When the step is done (switch turned on / permission
 * granted) it shows "✓ Done" and takes you back to the wizard by itself.
 * It never taps a switch for you. Drawn as an accessibility overlay → no extra permission needed.
 */
final class Pointer {
    /** Optional "is this step finished?" check, polled while the pointer runs. */
    interface Done { boolean check(); }

    private static final long LIFE_MS = 150_000, TICK_MS = 350, SETTLE_MS = 650;
    private static final int MAX_NODES = 2500, MAX_SCROLLS = 18;

    private static Pointer cur;

    private final AccessibilityService svc;
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> keys;      // lower-case, priority order (step words first, "samirbeam" last)
    private final boolean[] scoped;       // "@word": valid only on SamirBeam's own page (its name is on screen)
    private final String hint;
    private final Done done;
    private final String doneKey;         // wizard "✓ Done" pref to set automatically, or null
    private final long until;

    private Frame frame;
    private WindowManager wm;
    private String lastScreen = "";
    private int scrolls;
    private boolean backward;             // reached the end going down → search upwards
    private long movedAt;                 // last scroll/drag we caused (wait for the list to settle)
    private final Rect lastSeen = new Rect();
    private int stableTicks;
    private String centeredFor = "";      // the target we already moved to the middle
    private Boolean firstChecked;         // the framed switch's state when first seen (null = no switch)
    private String firstFor = "";
    private boolean finishing;

    private Pointer(AccessibilityService s, Context app, List<String> keys, String hint, Done done, String doneKey) {
        this.svc = s;
        this.app = app.getApplicationContext() != null ? app.getApplicationContext() : app;
        this.scoped = new boolean[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).startsWith("@")) {
                scoped[i] = true;
                keys.set(i, keys.get(i).substring(1));
            }
        }
        this.keys = keys;
        this.hint = hint;
        this.done = done;
        this.doneKey = doneKey;
        this.until = SystemClock.uptimeMillis() + LIFE_MS;
    }

    static boolean start(Context c, List<String> words, String hint) {
        return start(c, words, hint, null, null);
    }

    /**
     * Starts the live pointer; false if the control permission isn't on yet (Android allows no app to
     * read another app's screen before that).
     * @param done     finished-check (permission granted…), or null → "the framed switch got turned on"
     * @param doneKey  wizard pref of a brand step to mark ✓ automatically when finished, or null
     */
    static synchronized boolean start(Context c, List<String> words, String hint, Done done, String doneKey) {
        RemoteInputService s = RemoteInputService.instance;
        if (s == null || Build.VERSION.SDK_INT < 24) return false;
        stop();
        List<String> k = new ArrayList<>();
        for (String w : words) {
            if (w == null) continue;
            String x = norm(w.trim());
            if (x.replace("@", "").length() >= 3 && !k.contains(x)) k.add(x);
        }
        if (!k.contains("samirbeam")) k.add("samirbeam");
        cur = new Pointer(s, c, k, hint, done, doneKey);
        cur.ui.postDelayed(cur.tick, 500);           // let the Settings screen open first
        return true;
    }

    static synchronized void stop() {
        if (cur != null) {
            cur.ui.removeCallbacksAndMessages(null);
            cur.hide();
            cur = null;
        }
    }

    static synchronized boolean active() {
        return cur != null;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (finishing) return;
            if (SystemClock.uptimeMillis() > until || RemoteInputService.instance != svc) {
                stop();
                return;
            }
            try {
                step();
            } catch (Throwable ignored) {        // a screen in the middle of changing — next tick
            }
            if (!finishing) ui.postDelayed(this, TICK_MS);
        }
    };

    // ------------------------------------------------------------ one look at the screen
    private void step() {
        if (done != null && safeCheck()) {
            finish(null);
            return;
        }
        AccessibilityNodeInfo root = settingsRoot();
        if (root == null) {                      // back in SamirBeam (or nothing readable)
            hide();
            return;
        }
        String screen = root.getPackageName() + "|" + firstText(root);
        if (!screen.equals(lastScreen)) {        // another page: start the search afresh
            lastScreen = screen;
            scrolls = 0;
            backward = false;
            centeredFor = "";
            stableTicks = 0;
            hide();
        }
        long now = SystemClock.uptimeMillis();
        if (now - movedAt < SETTLE_MS) {         // the list is still moving → positions are not final
            hide();
            return;
        }

        int sh = svc.getResources().getDisplayMetrics().heightPixels;
        int topLimit = (int) (sh * 0.10);
        AccessibilityNodeInfo bestNode = null;
        Rect best = null;
        int bestRank = Integer.MAX_VALUE;
        AccessibilityNodeInfo scroller = null;
        Rect scrollerRect = null;
        int scrollerArea = 0;

        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        Rect r = new Rect();
        List<Object[]> cands = new ArrayList<>();
        boolean appOnScreen = false;
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (n.isScrollable() && r.width() * r.height() > scrollerArea) {
                scroller = n;
                scrollerRect = new Rect(r);
                scrollerArea = r.width() * r.height();
            }
            int rank = rank(n);
            if (rank == keys.size() - 1 || textHas(n, "samirbeam")) appOnScreen = true;
            if (rank < Integer.MAX_VALUE && r.top >= topLimit) {
                AccessibilityNodeInfo tap = tappable(n);
                if (tap != null) {
                    Rect tr = new Rect();
                    tap.getBoundsInScreen(tr);
                    if (tr.top >= topLimit && tr.height() > 0 && tr.width() > 0) {
                        cands.add(new Object[]{rank, tr, tap});
                    }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) q.add(ch);
            }
        }

        // "@" words (generic, like "battery saver") count only on SamirBeam's own page — on a phone-wide
        // page they could be a different switch (e.g. vivo's "Super Battery Saver")
        for (Object[] cnd : cands) {
            int rk = (Integer) cnd[0];
            if (rk >= bestRank || (scoped[rk] && !appOnScreen)) continue;
            bestRank = rk;
            best = (Rect) cnd[1];
            bestNode = (AccessibilityNodeInfo) cnd[2];
        }

        if (best == null) {
            hide();
            stableTicks = 0;
            searchScroll(scroller);
            return;
        }

        String id = bestRank + "|" + keys.get(Math.min(bestRank, keys.size() - 1));
        // 1) a row sitting at the very top/bottom of the list is hard to see → drag it to the middle once
        if (scrollerRect != null && !id.equals(centeredFor) && Build.VERSION.SDK_INT >= 26
                && scrollerRect.contains(best.centerX(), best.centerY())) {
            int band = scrollerRect.height() / 4;
            int mid = scrollerRect.centerY();
            if (Math.abs(best.centerY() - mid) > band && scroller.isScrollable()) {
                centeredFor = id;
                hide();
                drag(scrollerRect, best.centerY() - mid);
                return;
            }
        }
        centeredFor = id;

        // 2) draw only when the row stood still for two looks (no frame flying over the wrong row)
        if (best.equals(lastSeen)) stableTicks++;
        else {
            lastSeen.set(best);
            stableTicks = 0;
        }
        if (stableTicks < 1) return;
        show(best);

        // 3) finished? (the framed switch went on)
        if (done == null) {
            Boolean ch = checkedState(bestNode);
            if (ch != null) {
                if (!id.equals(firstFor)) {
                    firstFor = id;
                    firstChecked = ch;
                }
                if (ch && firstChecked != null && !firstChecked) finish(null);
                else if (ch && firstChecked != null && firstChecked)
                    finish(L.t("✓ Artıq açıqdır! Sihirbaza qayıdıram…", "✓ Already on! Back to the wizard…"));
            }
        }
    }

    private boolean safeCheck() {
        try {
            return done.check();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Page through the list looking for the row: down first, then back up. */
    private void searchScroll(AccessibilityNodeInfo scroller) {
        if (scroller == null || scrolls >= MAX_SCROLLS) return;
        boolean ok = scroller.performAction(backward ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        if (!ok && !backward) {                  // end of the list → try upwards
            backward = true;
            ok = scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        if (ok) {
            scrolls++;
            movedAt = SystemClock.uptimeMillis();
        } else {
            scrolls = MAX_SCROLLS;               // can't move at all
        }
    }

    /**
     * A slow finger drag inside the list that moves the row by dy pixels; it ends with a short hold so
     * there is no fling, and a drag never toggles a switch.
     */
    private void drag(Rect list, int dy) {
        try {
            int max = (int) (list.height() * 0.42);
            dy = Math.max(-max, Math.min(max, dy));
            float x = list.left + list.width() * 0.35f;
            float y0 = dy > 0 ? list.centerY() + Math.abs(dy) / 2f : list.centerY() - Math.abs(dy) / 2f;
            float y1 = y0 - dy;
            Path p = new Path();
            p.moveTo(x, y0);
            p.lineTo(x, y1);
            GestureDescription.StrokeDescription s1 = new GestureDescription.StrokeDescription(p, 0, 420, true);
            Path hold = new Path();
            hold.moveTo(x, y1);
            hold.lineTo(x, y1 + 1);
            GestureDescription.StrokeDescription s2 = s1.continueStroke(hold, 0, 220, false);
            svc.dispatchGesture(new GestureDescription.Builder().addStroke(s1).build(), new AccessibilityService.GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription g) {
                    try {
                        svc.dispatchGesture(new GestureDescription.Builder().addStroke(s2).build(), null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }, null);
            movedAt = SystemClock.uptimeMillis() + 640;
        } catch (Throwable ignored) {
        }
    }

    /** State of the switch / checkbox / radio inside the framed row; null if the row has none. */
    private static Boolean checkedState(AccessibilityNodeInfo row) {
        if (row == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(row);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 40) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isCheckable()) return n.isChecked();
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return null;
    }

    /** "✓ Done" over the frame, mark the brand step, then back to the wizard. */
    private void finish(String note) {
        finishing = true;
        ui.removeCallbacksAndMessages(null);
        if (doneKey != null) {
            try {
                app.getSharedPreferences("samir_remote", Context.MODE_PRIVATE).edit()
                        .putBoolean("wizard_done_" + doneKey, true).apply();
            } catch (Throwable ignored) {
            }
        }
        if (frame != null) frame.setDone(note != null ? note : L.t("✓ Hazırdır! Sihirbaza qayıdıram…", "✓ Done! Back to the wizard…"));
        ui.postDelayed(() -> {
            try {
                Intent i = new Intent(app, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                app.startActivity(i);
            } catch (Throwable ignored) {
            }
            synchronized (Pointer.class) {
                if (cur == Pointer.this) stop();
                else hide();
            }
        }, 1300);
    }

    private static boolean textHas(AccessibilityNodeInfo n, String w) {
        CharSequence t = n.getText();
        return t != null && norm(t.toString()).contains(w);
    }

    /** Index of the first key contained in the node's text, or MAX if none. */
    private int rank(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String s = norm((t == null ? "" : t) + " " + (d == null ? "" : d));
        if (s.trim().isEmpty() || s.length() > 160) return Integer.MAX_VALUE;   // long paragraphs = help text, not a row
        for (String no : NEGATIVE) if (s.contains(no)) return Integer.MAX_VALUE; // never point at "Don't allow"
        for (int i = 0; i < keys.size(); i++) if (s.contains(keys.get(i))) return i;
        return Integer.MAX_VALUE;
    }

    /** Buttons that say NO in several languages — the pointer must never frame these. */
    private static final String[] NEGATIVE = {"don't", "don’t", "do not", "deny", "not allow", "icazə vermə",
            "icazə verməyin", "не разреш", "запрет", "izin verme", "reddet", "cancel", "ləğv", "отмена", "iptal",
            // phone-wide power savers — turning these ON is the opposite of what SamirBeam needs
            "super battery", "super power", "ultra battery", "ultra power", "extreme battery", "power saving mode",
            "battery saver mode", "low power mode", "энергосбережени", "ультра", "süper pil", "aşırı pil"};

    /** Lower-case that also works for Azerbaijani/Turkish "İ" (Java's lower-case adds a combining dot). */
    static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replace("\u0307", "").replace('ı', 'i');
    }

    /** The row the user would tap: the node itself or its nearest clickable / checkable parent. */
    private static AccessibilityNodeInfo tappable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo x = n;
        for (int i = 0; i < 5 && x != null; i++) {
            if (x.isClickable() || x.isCheckable() || x.isLongClickable()) return x;
            x = x.getParent();
        }
        return null;
    }

    /** Root of the top app window that isn't SamirBeam (Settings, a permission dialog, Play Store…). */
    private AccessibilityNodeInfo settingsRoot() {
        String me = svc.getPackageName();
        List<AccessibilityWindowInfo> ws = svc.getWindows();
        if (ws != null) {
            for (AccessibilityWindowInfo w : ws) {        // ordered top to bottom
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                if (me.contentEquals(String.valueOf(root.getPackageName()))) return null;   // back in SamirBeam
                return root;
            }
        }
        AccessibilityNodeInfo r = svc.getRootInActiveWindow();
        return r != null && !me.contentEquals(String.valueOf(r.getPackageName())) ? r : null;
    }

    private static String firstText(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 60) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.getText() != null && n.getText().length() > 0) return n.getText().toString();
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return "";
    }

    // ------------------------------------------------------------ drawing
    private void show(Rect target) {
        try {
            if (frame == null) {
                wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
                frame = new Frame(svc, hint);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                wm.addView(frame, lp);
            }
            frame.setTarget(target);
        } catch (Throwable e) {
            frame = null;
        }
    }

    private void hide() {
        try {
            if (frame != null && wm != null) wm.removeView(frame);
        } catch (Throwable ignored) {
        }
        frame = null;
    }

    /** Full-screen, touch-through view: a pulsing rounded frame around the target and a label. */
    private static final class Frame extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                label = new Paint(Paint.ANTI_ALIAS_FLAG), labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect target = new Rect();
        private String text;
        private boolean doneMode;
        private final int[] loc = new int[2];
        private final float dp;

        Frame(Context c, String hint) {
            super(c);
            dp = c.getResources().getDisplayMetrics().density;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3.5f * dp);
            stroke.setColor(Ui.ACCENT);
            fill.setColor(0x222BD67A);
            label.setColor(Ui.ACCENT_DARK);
            label.setTextSize(15 * dp);
            label.setFakeBoldText(true);
            labelBg.setColor(Ui.ACCENT);
            text = L.t("👉 Bura toxun", "👉 Tap here") + (hint == null || hint.isEmpty() ? "" : " — " + hint);
        }

        void setTarget(Rect r) {
            if (!r.equals(target)) target.set(r);
            invalidate();
        }

        void setNote(String s) {
            if (!doneMode) text = s;
            invalidate();
        }

        void setDone(String s) {
            doneMode = true;
            text = s;
            fill.setColor(0x552BD67A);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            getLocationOnScreen(loc);                   // screen → this view's coordinates
            float pulse = doneMode ? 1f : (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 180.0));
            float pad = (3 + 3 * pulse) * dp;
            RectF f = new RectF(target.left - loc[0] - pad, target.top - loc[1] - pad,
                    target.right - loc[0] + pad, target.bottom - loc[1] + pad);
            c.drawRoundRect(f, 12 * dp, 12 * dp, fill);
            stroke.setAlpha((int) (150 + 105 * pulse));
            c.drawRoundRect(f, 12 * dp, 12 * dp, stroke);

            String t = text;
            float maxW = getWidth() - 40 * dp;
            while (label.measureText(t) > maxW && t.length() > 12) t = t.substring(0, t.length() - 2);
            if (!t.equals(text)) t = t + "…";
            float tw = label.measureText(t), th = 15 * dp;
            float lx = Math.max(12 * dp, Math.min(f.left + 8 * dp, getWidth() - tw - 20 * dp));
            // the label goes on the side with more room: under rows in the upper half, above rows lower down
            boolean below = (f.top + f.bottom) / 2 < getHeight() * 0.45f;
            float ly = below ? f.bottom + th + 16 * dp : f.top - 12 * dp;
            c.drawRoundRect(new RectF(lx - 8 * dp, ly - th - 6 * dp, lx + tw + 8 * dp, ly + 8 * dp), 8 * dp, 8 * dp, labelBg);
            c.drawText(t, lx, ly, label);
            if (!doneMode) postInvalidateDelayed(50);   // pulse
        }
    }
}
