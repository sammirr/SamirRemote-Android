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
    /** Set by the wizard's "⚡ Do everything": the next pointer also TAPS the framed switch / button. */
    static volatile boolean autoNext;
    private boolean autoTap;
    private long lastTap;
    private int taps;

    private final AccessibilityService svc;
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> keys;      // lower-case, priority order (step words first, "samirbeam" last)
    private final boolean[] scoped;       // "@word": valid only on SamirBeam's own page (its name is on screen)
    private final String hint;
    private final Done done;
    private final String doneKey;         // wizard "✓ Done" pref to set automatically, or null
    private final long until;
    private long autoUntil;
    private boolean giveUp;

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
    private boolean finishing, typed, gaveUp, typedFirst;
    private String typeFirst;
    private long pageSince;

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
        return start(c, words, hint, done, doneKey, null);
    }

    /** @param typeFirst word to type into the page's search box first (Settings search), or null */
    static synchronized boolean start(Context c, List<String> words, String hint, Done done, String doneKey,
                                      String typeFirst) {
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
        cur.typeFirst = typeFirst;
        cur.autoTap = autoNext;
        autoNext = false;
        if (cur.autoTap) cur.autoUntil = SystemClock.uptimeMillis() + 25_000;   // auto: don't hang on one step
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
            if (autoTap && autoUntil > 0 && SystemClock.uptimeMillis() > autoUntil) {
                giveUp = true;                   // back to the wizard WITHOUT marking the step done
                finish(L.t("Bu addımı avtomatik edə bilmədim — sihirbaza qayıdıram", "Couldn't do this step automatically — back to the wizard"));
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
        int sh = svc.getResources().getDisplayMetrics().heightPixels;
        int topLimit = (int) (sh * 0.10);
        // Page identity = window + the texts in the title bar. NOT the first text of the tree: on some
        // phones (vivo) that is a list row, it changed on every scroll and the search restarted forever
        // ("goes up and down and never finds the app").
        String screen = root.getPackageName() + "|" + root.getWindowId() + "|" + headerText(root, (int) (sh * 0.16));
        if (!screen.equals(lastScreen)) {        // another page: start the search afresh
            lastScreen = screen;
            scrolls = 0;
            backward = false;
            typed = false;
            gaveUp = false;
            pageSince = SystemClock.uptimeMillis();
            centeredFor = "";
            stableTicks = 0;
            hide();
        }
        long now = SystemClock.uptimeMillis();
        if (now - movedAt < SETTLE_MS) {         // the list is still moving → positions are not final
            hide();
            return;
        }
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
        AccessibilityNodeInfo searchBox = null;
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (n.isScrollable() && r.width() * r.height() > scrollerArea) {
                scroller = n;
                scrollerRect = new Rect(r);
                scrollerArea = r.width() * r.height();
            }
            if (searchBox == null && n.isEditable() && r.top < sh * 0.45) searchBox = n;
            int rank = n.isEditable() ? Integer.MAX_VALUE : rank(n);   // never frame the search box itself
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

        // Settings search: type the word first, then frame the result
        if (typeFirst != null && !typedFirst) {
            if (searchBox != null) {
                typedFirst = true;
                typeInto(searchBox, typeFirst);
                lastScreen = "";                 // results replace the page → fresh search afterwards
                return;
            }
            if (SystemClock.uptimeMillis() - pageSince < 2500) return;   // search box not there yet
            typedFirst = true;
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
            stableTicks = 0;
            if (gaveUp) return;
            if (scrolls >= MAX_SCROLLS || scroller == null) {
                if (scroller == null && SystemClock.uptimeMillis() - pageSince < 3000) return;   // page still loading
                if (!typed && searchBox != null && typeApp(searchBox)) return;
                gaveUp = true;                   // say so once instead of moving the list forever
                showMessage(L.t("Bu səhifədə lazım olan yeri tapa bilmədim. Kartdakı 📍 yolla get və ya siyahıda SamirBeam-ı özün tap.",
                        "I couldn't find the right place on this page. Follow the 📍 path on the card or find SamirBeam yourself."));
                return;
            }
            hide();
            searchScroll(scroller);
            return;
        }
        if (gaveUp) {                            // found after all (user scrolled / typed)
            gaveUp = false;
            hide();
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

        // ⚡ auto mode: tap it (a switch only if it is OFF — never turns anything off; never a "No" button)
        if (autoTap && !finishing) {
            long t = SystemClock.uptimeMillis();
            if (t - lastTap > 1600 && taps < 5) {
                AccessibilityNodeInfo sw = switchIn(bestNode);
                if (sw == null || !sw.isChecked()) {
                    lastTap = t;
                    taps++;
                    tap(sw != null ? sw : bestNode, best);
                    movedAt = t;                 // the page reacts — look again after it settles
                    stableTicks = 0;
                    return;
                }
            }
        }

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
        String sig = listSignature(scroller);
        boolean ok = scroller.performAction(backward ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        if (ok && sig.equals(lastSig)) ok = false;   // some lists say "ok" at the end without moving
        lastSig = sig;
        if (!ok && !backward) {                  // end of the list → search upwards once
            backward = true;
            lastSig = "";
            ok = scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        if (ok) {
            scrolls++;
            movedAt = SystemClock.uptimeMillis();
        } else {
            scrolls = MAX_SCROLLS;               // both ends seen → stop moving the list
        }
    }

    private String lastSig = "";

    /** Texts of the visible rows — equal before/after a scroll means the list didn't move. */
    private static String listSignature(AccessibilityNodeInfo list) {
        StringBuilder b = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(list);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 120) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.getText() != null) b.append(n.getText()).append('|');
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return b.toString();
    }

    /** Types "SamirBeam" into the list's own search box (only a filter — nothing is switched). */
    private boolean typeApp(AccessibilityNodeInfo box) {
        typed = true;
        try {
            if (typeInto(box, "SamirBeam")) {
                scrolls = 0;
                backward = false;
                lastSig = "";
                movedAt = SystemClock.uptimeMillis();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean typeInto(AccessibilityNodeInfo box, String text) {
        try {
            android.os.Bundle a = new android.os.Bundle();
            a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            box.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            boolean ok = box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a);
            if (ok) movedAt = SystemClock.uptimeMillis();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Texts in the title-bar area (page name), used to tell pages apart. */
    private static String headerText(AccessibilityNodeInfo root, int maxBottom) {
        StringBuilder b = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        Rect r = new Rect();
        while (!q.isEmpty() && seen++ < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            n.getBoundsInScreen(r);
            if (r.top > maxBottom) continue;     // nothing of this subtree is in the title bar
            if (n.getText() != null && r.bottom <= maxBottom && !n.isEditable()) b.append(n.getText()).append('|');
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return b.toString();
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

    private static AccessibilityNodeInfo switchIn(AccessibilityNodeInfo row) {
        if (row == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(row);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 40) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isCheckable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return null;
    }

    /** Click via accessibility; if the screen ignores that, a real finger tap in the middle of it. */
    private void tap(AccessibilityNodeInfo n, Rect fallback) {
        boolean ok = false;
        try {
            AccessibilityNodeInfo x = n;
            for (int i = 0; i < 4 && x != null && !ok; i++) {
                if (x.isClickable()) ok = x.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                x = x.getParent();
            }
        } catch (Throwable ignored) {
        }
        if (ok || Build.VERSION.SDK_INT < 24) return;
        try {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0) r = fallback;
            Path p = new Path();
            p.moveTo(r.centerX(), r.centerY());
            svc.dispatchGesture(new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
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
        if (doneKey != null && !giveUp) {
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
    private AccessibilityNodeInfo tappable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo x = n;
        for (int i = 0; i < 5 && x != null; i++) {
            if (x.isClickable() || x.isCheckable() || x.isLongClickable()) return x;
            x = x.getParent();
        }
        // Some lists (vivo Autostart…) make only the SWITCH clickable, not the row: take the smallest
        // parent that holds both the text and a switch/button, as long as it is row-sized.
        int maxH = (int) (svc.getResources().getDisplayMetrics().heightPixels * 0.22);
        Rect r = new Rect();
        x = n.getParent();
        for (int i = 0; i < 4 && x != null; i++) {
            x.getBoundsInScreen(r);
            if (r.height() > maxH) break;
            if (hasControl(x)) return x;
            x = x.getParent();
        }
        return null;
    }

    private static boolean hasControl(AccessibilityNodeInfo row) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(row);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 40) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isCheckable() || n.isClickable()) return true;
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return false;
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

    /** A note at the top of the screen without a frame (e.g. "not in this list"). */
    private void showMessage(String s) {
        int w = svc.getResources().getDisplayMetrics().widthPixels;
        int h = svc.getResources().getDisplayMetrics().heightPixels;
        show(new Rect(0, (int) (h * 0.12), w, (int) (h * 0.12)));
        if (frame != null) frame.setMessage(s);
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

        private boolean messageMode;

        void setMessage(String s) {
            messageMode = true;
            text = s;
            invalidate();
        }

        void setDone(String s) {
            doneMode = true;
            text = s;
            fill.setColor(0x552BD67A);
            invalidate();
        }

        private List<String> wrap(String s, float maxW) {
            List<String> out = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (String w : s.split(" ")) {
                String t = line.length() == 0 ? w : line + " " + w;
                if (label.measureText(t) > maxW && line.length() > 0) {
                    out.add(line.toString());
                    line = new StringBuilder(w);
                } else {
                    line = new StringBuilder(t);
                }
            }
            if (line.length() > 0) out.add(line.toString());
            return out;
        }

        @Override
        protected void onDraw(Canvas c) {
            getLocationOnScreen(loc);                   // screen → this view's coordinates
            if (messageMode) {                          // wrapped note box near the top
                float pad = 12 * dp, w = getWidth() - 32 * dp, y = target.top - loc[1];
                List<String> lines = wrap(text, w - 2 * pad);
                float lh = 20 * dp;
                c.drawRoundRect(new RectF(16 * dp, y, 16 * dp + w, y + lines.size() * lh + 2 * pad), 10 * dp, 10 * dp, labelBg);
                for (int i = 0; i < lines.size(); i++) c.drawText(lines.get(i), 16 * dp + pad, y + pad + (i + 1) * lh - 5 * dp, label);
                return;
            }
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
