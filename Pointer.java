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
 * the Settings screen that is open, looks for the right row and draws a path to it: a label with the app's
 * icon and name, a line with moving dots, and a pulsing frame around the row. When the step is done
 * (switch turned on / permission granted) it shows "✓ Done" and takes you back to the wizard by itself.
 * It taps switches only after the user pressed the wizard's "set everything up" button.
 * Drawn as an accessibility overlay → no extra permission needed.
 *
 * Rows are recognised in any phone language: system button ids ("#…"), the phone's own labels (read from
 * its Settings app), our word lists, and on a one-switch page the switch itself (SOLE_SWITCH).
 */
final class Pointer {
    /** Optional "is this step finished?" check, polled while the pointer runs. */
    interface Done { boolean check(); }

    private static final long LIFE_MS = 150_000, TICK_MS = 350, SETTLE_MS = 650,
            AUTO_STEP_MS = 25_000;
    private static final int MAX_NODES = 2500;
    /** Key: "the only switch on SamirBeam's own page" — needs no words at all. */
    static final String SOLE_SWITCH = "*switch";
    /** Marker: SamirBeam's own App info is opened → its name there is a title, never a row to tap. */
    static final String OWN_PAGE = "!own";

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
    private final GuideSearch search = new GuideSearch();
    private long movedAt;                 // last scroll/drag we caused (wait for the list to settle)
    private final Rect lastSeen = new Rect();
    private int stableTicks;
    private String centeredFor = "";      // the target we already moved to the middle
    private Boolean firstChecked;         // the framed switch's state when first seen (null = no switch)
    private String firstFor = "";
    private boolean finishing, typedFirst;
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
        if (!k.remove(OWN_PAGE) && !k.contains("samirbeam")) k.add("samirbeam");
        if (k.isEmpty()) return false;
        cur = new Pointer(s, c, k, hint, done, doneKey);
        cur.typeFirst = typeFirst;
        cur.autoTap = autoNext;
        autoNext = false;
        if (cur.autoTap) cur.autoUntil = SystemClock.uptimeMillis() + AUTO_STEP_MS;   // auto: don't hang on one step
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
        String win = root.getPackageName() + "|" + root.getWindowId();
        long now = SystemClock.uptimeMillis();
        if (now < movedAt + SETTLE_MS) {         // the list is still moving → positions are not final
            showSearching();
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
        boolean appOnScreen = false, ownInfo = false;
        AccessibilityNodeInfo searchBox = null, soleSwitch = null;
        int switches = 0;
        int headBottom = (int) (sh * 0.16);
        StringBuilder head = new StringBuilder();
        List<String> rows = new ArrayList<>();
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            CharSequence txt = n.getText();
            if (txt != null && txt.length() > 0 && !n.isEditable()) {
                if (r.bottom <= headBottom) head.append(txt).append('|');
                else rows.add(txt.toString());
            }
            if (n.isCheckable() && r.top >= topLimit) {
                switches++;
                soleSwitch = n;
            }
            if (n.isScrollable() && !sideways(n) && r.width() * r.height() > scrollerArea) {
                scroller = n;
                scrollerRect = new Rect(r);
                scrollerArea = r.width() * r.height();
            }
            if (searchBox == null && n.isEditable() && r.top < sh * 0.45) searchBox = n;
            int rank = n.isEditable() ? Integer.MAX_VALUE : rank(n);   // never frame the search box itself
            if (textHas(n, "samirbeam")) appOnScreen = true;
            if (textHas(n, svc.getPackageName())) ownInfo = true;      // "az.samir.remote" = our App info page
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

        if (search.look(win, head.toString(), rows, now)) {     // another page: start afresh
            pageSince = now;
            centeredFor = "";
            stableTicks = 0;
            lastSeen.setEmpty();
        }

        // Settings search: type the word first, then frame the result
        if (typeFirst != null && !typedFirst) {
            if (searchBox != null) {
                typedFirst = true;
                typeInto(searchBox, typeFirst);
                search.tapped();                 // results replace the page → fresh search afterwards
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
            if (ownInfo && keys.get(rk).equals("samirbeam")) continue;
            bestRank = rk;
            best = (Rect) cnd[1];
            bestNode = (AccessibilityNodeInfo) cnd[2];
        }

        // no words matched, but this is SamirBeam's own page with exactly one switch, still off → that's it
        int sole = keys.indexOf(SOLE_SWITCH);
        if (sole >= 0 && appOnScreen && switches == 1 && !soleSwitch.isChecked()
                && (best == null || keys.get(bestRank).equals("samirbeam"))) {
            AccessibilityNodeInfo tap = tappable(soleSwitch);
            if (tap != null) {
                best = new Rect();
                tap.getBoundsInScreen(best);
                bestNode = tap;
                bestRank = sole;
            }
        }

        if (best == null) {
            stableTicks = 0;
            boolean up = can(scroller, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            boolean down = can(scroller, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            if (!up) down = down || scroller != null;   // some lists don't report it: notice the end by itself
            switch (search.next(rows, scroller != null, up, down, searchBox != null && !appOnScreen && typeFirst == null, now)) {
                case TYPE:
                    typeInto(searchBox, "SamirBeam");
                    progress();
                    break;
                case CLEAR:
                    typeInto(searchBox, "");
                    progress();
                    break;
                case DOWN:
                    scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    progress();
                    break;
                case UP:
                    scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                    progress();
                    break;
                case GIVE_UP:                    // say so once and leave the list alone
                    if (autoTap) {               // ⚡: not here → straight back, the wizard shows it as "do it yourself"
                        giveUp = true;
                        finish(L.t("Bu addımı avtomatik edə bilmədim — sihirbaza qayıdıram", "Couldn't do this step automatically — back to the wizard"));
                        return;
                    }
                    showMessage(L.t("Bu səhifədə lazım olan yeri tapa bilmədim. Kartdakı 📍 yolla get və ya siyahıda SamirBeam-ı özün tap.",
                            "I couldn't find the right place on this page. Follow the 📍 path on the card or find SamirBeam yourself."));
                    return;
                default:
                    break;
            }
            if (!search.gaveUp()) showSearching();
            return;
        }
        search.found();

        String id = bestRank + "|" + keys.get(Math.min(bestRank, keys.size() - 1));
        // 1) a row sitting at the very top/bottom of the list is hard to see → drag it to the middle once
        if (scrollerRect != null && !id.equals(centeredFor) && Build.VERSION.SDK_INT >= 26
                && scrollerRect.contains(best.centerX(), best.centerY())) {
            int band = (int) (scrollerRect.height() * 0.36);   // only rows near the edges; others stay put
            int mid = scrollerRect.centerY();
            if (Math.abs(best.centerY() - mid) > band && scroller.isScrollable()) {
                centeredFor = id;
                showSearching();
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
            if (t - lastTap > 2200 && taps < 6) {
                AccessibilityNodeInfo sw = switchIn(bestNode);
                if (sw == null || !sw.isChecked()) {
                    lastTap = t;
                    taps++;
                    search.tapped();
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

    /** Something moved: wait for the page to settle; ⚡ auto mode gets time for long lists. */
    private void progress() {
        movedAt = SystemClock.uptimeMillis();
        if (autoTap) autoUntil = Math.max(autoUntil, movedAt + AUTO_STEP_MS);
    }

    private static boolean can(AccessibilityNodeInfo n, int action) {
        if (n == null) return false;
        for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) if (a.getId() == action) return true;
        return false;
    }

    /** Tabs / side-scrolling strips: "scroll forward" there would switch tabs, not move the list. */
    private static boolean sideways(AccessibilityNodeInfo n) {
        String c = String.valueOf(n.getClassName());
        return c.contains("ViewPager") || c.contains("HorizontalScrollView") || c.contains("Spinner") || c.contains("SeekBar");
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
        if (ensureFrame()) frame.setDone(note != null ? note : L.t("✓ Hazırdır! Sihirbaza qayıdıram…", "✓ Done! Back to the wizard…"));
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
        String vid = n.getViewIdResourceName();              // system buttons: same id in every language
        if (vid != null) {
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                if (k.startsWith("#") && vid.toLowerCase(Locale.ROOT).endsWith(k.substring(1))) return i;
            }
        }
        String s = norm((t == null ? "" : t) + " " + (d == null ? "" : d));
        if (s.trim().isEmpty() || s.length() > 160) return Integer.MAX_VALUE;   // long paragraphs = help text, not a row
        for (String no : NEGATIVE) if (s.contains(no)) return Integer.MAX_VALUE; // never point at "Don't allow"
        for (String no : PhoneSkin.denyWords(app)) if (s.contains(no)) return Integer.MAX_VALUE;   // …in the phone's language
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

    /** Root of the top app window if it is a system page; null in SamirBeam and in every other app. */
    private AccessibilityNodeInfo settingsRoot() {
        List<AccessibilityWindowInfo> ws = svc.getWindows();
        if (ws != null) {
            for (AccessibilityWindowInfo w : ws) {        // ordered top to bottom
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                return systemPage(String.valueOf(root.getPackageName())) ? root : null;

            }
        }
        AccessibilityNodeInfo r = svc.getRootInActiveWindow();
        return r != null && systemPage(String.valueOf(r.getPackageName())) ? r : null;
    }

    /**
     * Settings, permission windows and the brands' security apps — nothing else is read, scrolled or
     * tapped (home screen, a call or a chat that comes up in the middle of the setup).
     */
    private static boolean systemPage(String pkg) {
        for (String s : new String[]{"settings", "permission", "packageinstaller", "security", "safecenter",
                "systemmanager", "powerkeeper", "powersaving", "com.iqoo.secure", "com.vivo.abe", "com.oppo.safe",
                "com.meizu.safe", "oplus.battery", "android.lool", "phonemaster", "mobilemanager", "heartyservice"})
            if (pkg.contains(s)) return true;
        return false;
    }

    // ------------------------------------------------------------ drawing
    private boolean ensureFrame() {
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
            return true;
        } catch (Throwable e) {
            frame = null;
            return false;
        }
    }

    private void show(Rect target) {
        if (ensureFrame()) frame.setTarget(target);
    }

    /** While the list moves: only the label, no frame flying over the wrong row. */
    private void showSearching() {
        if (ensureFrame()) frame.setLabelOnly(L.t("🔍 Axtarıram…", "🔍 Searching…"));
    }

    /** The label alone, with a longer note (e.g. "not in this list"). */
    private void showMessage(String s) {
        if (ensureFrame()) frame.setLabelOnly(s);
    }

    private void hide() {
        try {
            if (frame != null && wm != null) wm.removeView(frame);
        } catch (Throwable ignored) {
        }
        frame = null;
    }

    /**
     * Full-screen, touch-through view: a label (app icon, name, what to do), a curved line with dots
     * running to the row, and a pulsing frame around the row.
     */
    private static final class Frame extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), name = new Paint(Paint.ANTI_ALIAS_FLAG),
                body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF at = new RectF(), card = new RectF();
        private final Rect target = new Rect();
        private final Path path = new Path();
        private final android.graphics.PathMeasure pm = new android.graphics.PathMeasure();
        private final float[] pt = new float[2];
        private final int[] loc = new int[2];
        private final String tapText;
        private final float dp;
        private final boolean anim;
        private android.graphics.drawable.Drawable icon;
        private String text;
        private boolean hasTarget, doneMode;

        Frame(Context c, String hint) {
            super(c);
            dp = c.getResources().getDisplayMetrics().density;
            anim = Fx.animOn(c);
            name.setColor(Ui.TEXT);
            name.setTextSize(16 * dp);
            name.setFakeBoldText(true);
            body.setTextSize(14 * dp);
            body.setFakeBoldText(true);
            tapText = L.t("👉 Bura toxun", "👉 Tap here") + (hint == null || hint.isEmpty() ? "" : " — " + hint);
            text = tapText;
            try {
                icon = c.getPackageManager().getApplicationIcon(c.getPackageName());
            } catch (Throwable ignored) {
            }
        }

        void setTarget(Rect r) {
            if (doneMode) return;
            if (!hasTarget) at.set(r);                  // first time: appear there, later: glide
            hasTarget = true;
            target.set(r);
            text = tapText;
            invalidate();
        }

        void setLabelOnly(String s) {
            if (doneMode) return;
            hasTarget = false;
            text = s;
            invalidate();
        }

        void setDone(String s) {
            doneMode = true;
            text = s;
            invalidate();
        }

        private List<String> wrap(String s, float maxW) {
            List<String> out = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (String w : s.split(" ")) {
                String t = line.length() == 0 ? w : line + " " + w;
                if (body.measureText(t) > maxW && line.length() > 0) {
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
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            long now = SystemClock.uptimeMillis();
            boolean moving = false;
            RectF f = null;
            if (hasTarget) {
                float k = anim ? 0.3f : 1f;
                at.left += (target.left - at.left) * k;
                at.top += (target.top - at.top) * k;
                at.right += (target.right - at.right) * k;
                at.bottom += (target.bottom - at.bottom) * k;
                moving = Math.abs(target.top - at.top) > 1;
                float pulse = doneMode || !anim ? 1f : (float) (0.5 + 0.5 * Math.sin(now / 260.0));
                float pad = (2 + 3 * pulse) * dp;
                f = new RectF(at.left - loc[0] - pad, at.top - loc[1] - pad, at.right - loc[0] + pad, at.bottom - loc[1] + pad);
                f.left = Math.max(f.left, 4 * dp);
                f.right = Math.min(f.right, w - 4 * dp);
                p.setStyle(Paint.Style.FILL);
                p.setColor((doneMode ? 0x44000000 : 0x1c000000) | (Ui.ACCENT & 0xFFFFFF));
                c.drawRoundRect(f, 14 * dp, 14 * dp, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3 * dp);
                p.setColor(Ui.ACCENT);
                p.setAlpha((int) (150 + 105 * pulse));
                c.drawRoundRect(f, 14 * dp, 14 * dp, p);
            }

            // the label: on the side of the row with more room
            float in = 14 * dp, ic = 40 * dp, lh = 20 * dp;
            float cw = Math.min(w - 32 * dp, 380 * dp);
            List<String> lines = wrap(text, cw - 2 * in - ic - 12 * dp);
            float ch = Math.max(ic, 22 * dp + lines.size() * lh) + 2 * in;
            float cx = (w - cw) / 2f, cy;
            boolean below = true;
            if (f == null) {
                cy = h * 0.68f;
            } else {
                below = f.centerY() < h * 0.5f;
                float gap = 72 * dp;
                cy = below ? Math.min(f.bottom + gap, h - ch - 56 * dp) : Math.max(f.top - gap - ch, 48 * dp);
            }
            card.set(cx, cy, cx + cw, cy + ch);

            if (f != null) drawWay(c, f, below, now);

            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.PANEL);
            c.drawRoundRect(card, 16 * dp, 16 * dp, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f * dp);
            p.setColor(Ui.ACCENT);
            c.drawRoundRect(card, 16 * dp, 16 * dp, p);
            if (icon != null) {
                int ix = (int) (cx + in), iy = (int) (cy + (ch - ic) / 2);
                icon.setBounds(ix, iy, (int) (ix + ic), (int) (iy + ic));
                icon.draw(c);
            }
            float tx = cx + in + ic + 12 * dp, ty = cy + in + 15 * dp;
            c.drawText("SamirBeam", tx, ty, name);
            body.setColor(hasTarget || doneMode ? Ui.ACCENT : Ui.MUTED);
            for (int i = 0; i < lines.size(); i++) c.drawText(lines.get(i), tx, ty + (i + 1) * lh, body);

            if (anim && hasTarget && (!doneMode || moving)) postInvalidateDelayed(33);
        }

        /** The way from the label to the row: a soft curve, dots running along it, an arrow at the end. */
        private void drawWay(Canvas c, RectF f, boolean below, long now) {
            float x0 = card.centerX(), y0 = below ? card.top : card.bottom;
            float x1 = f.right - Math.min(44 * dp, f.width() / 2), y1 = below ? f.bottom + 5 * dp : f.top - 5 * dp;
            if (Math.abs(y1 - y0) < 18 * dp) return;
            float my = (y0 + y1) / 2;
            path.reset();
            path.moveTo(x0, y0);
            path.cubicTo(x0, my, x1, my, x1, y1);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * dp);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(Ui.ACCENT);
            p.setAlpha(90);
            c.drawPath(path, p);
            pm.setPath(path, false);
            float len = pm.getLength();
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3 && !doneMode; i++) {
                float q = ((anim ? now % 1500 / 1500f : 0.2f) + i / 3f) % 1f;
                if (!pm.getPosTan(len * q, pt, null)) continue;
                p.setAlpha((int) (255 * Math.sin(Math.PI * q)));
                c.drawCircle(pt[0], pt[1], 4.5f * dp, p);
            }
            p.setAlpha(255);
            float s = 9 * dp, d = below ? 1 : -1;       // arrow head pointing at the row
            path.reset();
            path.moveTo(x1, y1);
            path.lineTo(x1 - s, y1 + d * s * 1.3f);
            path.lineTo(x1 + s, y1 + d * s * 1.3f);
            path.close();
            c.drawPath(path, p);
        }
    }
}
