package az.samir.remote;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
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
 * Live pointer for the setup wizard. Once the control permission (Accessibility) is on, SamirBeam can
 * read the Settings screen that is open: it looks for the right row (the step's words in the phone's
 * own language, then "SamirBeam"), scrolls the list until it is visible and draws a pulsing frame
 * with "👉 Tap here" around it. It never taps for you — the user stays in control.
 * Drawn as an accessibility overlay, so it needs no extra permission.
 */
final class Pointer {
    private static final long LIFE_MS = 120_000, TICK_MS = 450;
    private static final int MAX_NODES = 2500, MAX_SCROLLS = 14;

    private static Pointer cur;

    private final AccessibilityService svc;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> keys;      // lower-case, in priority order (step words first, "samirbeam" last)
    private final String hint;
    private final long until;
    private Frame frame;
    private WindowManager wm;
    private String lastScreen = "";
    private int scrolls;
    private long lastScroll;

    private Pointer(AccessibilityService s, List<String> keys, String hint) {
        this.svc = s;
        this.keys = keys;
        this.hint = hint;
        this.until = SystemClock.uptimeMillis() + LIFE_MS;
    }

    /** true if the live pointer could start (control permission is on). */
    static synchronized boolean start(Context c, List<String> words, String hint) {
        RemoteInputService s = RemoteInputService.instance;
        if (s == null || Build.VERSION.SDK_INT < 22) return false;
        stop();
        List<String> k = new ArrayList<>();
        for (String w : words) {
            if (w == null) continue;
            String x = w.trim().toLowerCase(Locale.ROOT);
            if (x.length() >= 3 && !k.contains(x)) k.add(x);
        }
        if (!k.contains("samirbeam")) k.add("samirbeam");
        cur = new Pointer(s, k, hint);
        cur.ui.post(cur.tick);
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
            if (SystemClock.uptimeMillis() > until || RemoteInputService.instance != svc) {
                stop();
                return;
            }
            try {
                step();
            } catch (Throwable ignored) {        // a Settings screen in the middle of changing — next tick
            }
            ui.postDelayed(this, TICK_MS);
        }
    };

    private void step() {
        AccessibilityNodeInfo root = settingsRoot();
        if (root == null) {
            hide();
            return;
        }
        String screen = String.valueOf(root.getPackageName()) + "|" + root.getChildCount() + "|" + firstText(root);
        if (!screen.equals(lastScreen)) {        // another page → its list may be scrolled again
            lastScreen = screen;
            scrolls = 0;
        }
        int topLimit = (int) (svc.getResources().getDisplayMetrics().heightPixels * 0.10);
        Rect best = null;
        int bestRank = Integer.MAX_VALUE;
        AccessibilityNodeInfo scroller = null;
        int scrollerArea = 0;

        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        Rect r = new Rect();
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (n.isScrollable() && r.width() * r.height() > scrollerArea) {
                scroller = n;
                scrollerArea = r.width() * r.height();
            }
            int rank = rank(n);
            if (rank < bestRank && r.top >= topLimit) {
                AccessibilityNodeInfo tap = tappable(n);
                if (tap != null) {
                    Rect tr = new Rect();
                    tap.getBoundsInScreen(tr);
                    if (tr.top >= topLimit && tr.height() > 0 && tr.width() > 0) {
                        best = tr;
                        bestRank = rank;
                    }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) q.add(ch);
            }
        }

        // The step's own word is the target; "SamirBeam" only when no step word is on this page.
        if (best != null) {
            show(best);
            return;
        }
        hide();
        long now = SystemClock.uptimeMillis();
        if (scroller != null && scrolls < MAX_SCROLLS && now - lastScroll > 600) {
            lastScroll = now;
            scrolls++;
            scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
    }

    /** Index of the first key contained in the node's text, or MAX if none. */
    private int rank(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String s = ((t == null ? "" : t) + " " + (d == null ? "" : d)).toLowerCase(Locale.ROOT);
        if (s.trim().isEmpty() || s.length() > 160) return Integer.MAX_VALUE;   // long paragraphs = help text, not a row
        for (int i = 0; i < keys.size(); i++) if (s.contains(keys.get(i))) return i;
        return Integer.MAX_VALUE;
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

    /** Root of the Settings-type window on top (not our own app, not the system bars). */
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
        private final String text;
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

        @Override
        protected void onDraw(Canvas c) {
            getLocationOnScreen(loc);                   // screen → this view's coordinates
            float pulse = (float) (0.5 + 0.5 * Math.sin(SystemClock.uptimeMillis() / 180.0));
            float pad = (3 + 3 * pulse) * dp;
            RectF f = new RectF(target.left - loc[0] - pad, target.top - loc[1] - pad,
                    target.right - loc[0] + pad, target.bottom - loc[1] + pad);
            c.drawRoundRect(f, 12 * dp, 12 * dp, fill);
            stroke.setAlpha((int) (150 + 105 * pulse));
            c.drawRoundRect(f, 12 * dp, 12 * dp, stroke);

            String t = text;
            float maxW = getWidth() - 24 * dp;
            while (label.measureText(t) > maxW && t.length() > 12) t = t.substring(0, t.length() - 2);
            if (!t.equals(text)) t = t + "…";
            float tw = label.measureText(t), th = 15 * dp;
            float lx = Math.max(12 * dp, Math.min(f.left, getWidth() - tw - 28 * dp));
            boolean above = f.top - th - 20 * dp > 0;
            float ly = above ? f.top - 10 * dp : f.bottom + th + 18 * dp;
            c.drawRoundRect(new RectF(lx - 8 * dp, ly - th - 6 * dp, lx + tw + 8 * dp, ly + 8 * dp), 8 * dp, 8 * dp, labelBg);
            c.drawText(t, lx, ly, label);
            postInvalidateDelayed(50);                  // pulse
        }
    }
}
