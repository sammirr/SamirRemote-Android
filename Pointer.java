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
    /** Marker: the page was opened FOR SamirBeam (package in the intent) → "@" words count at once, its name is a header. */
    static final String MINE = "!mine";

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
    private final boolean[] later;        // "?word": an answer ("Always allow") — counts only after the real row was found; other rows show the same words
    private boolean led;                  // the real row was framed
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
    private boolean mine;                 // MINE marker
    private boolean appSeen;              // SamirBeam's name was on this page (it may have scrolled away since)
    private boolean swipe;                // no usable scroll action here → a finger moves the list
    private final java.util.Set<String> deadLists = new java.util.HashSet<>(), skip = new java.util.HashSet<>();
    private List<String> beforeScroll;
    private String tapFor = "";           // the row being tapped and how often
    private int tapTry;
    private long lockedSince;
    private String typeFirst;
    private long pageSince;

    private Pointer(AccessibilityService s, Context app, List<String> keys, String hint, Done done, String doneKey) {
        this.svc = s;
        this.app = app.getApplicationContext() != null ? app.getApplicationContext() : app;
        this.scoped = new boolean[keys.size()];
        this.later = new boolean[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).startsWith("?")) {
                later[i] = true;
                keys.set(i, keys.get(i).substring(1));
            }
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
            String bare = x.replace("@", "").replace("?", "");
            if (bare.length() >= (cjk(bare) ? 2 : 3) && !k.contains(x)) k.add(x);     // 允许, 허용 = whole words
        }
        boolean mine = k.remove(MINE);
        if (!k.remove(OWN_PAGE) && !k.contains("samirbeam")) k.add("samirbeam");
        if (k.isEmpty()) return false;
        cur = new Pointer(s, c, k, hint, done, doneKey);
        cur.typeFirst = typeFirst;
        cur.mine = mine;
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
                logPage("time is over");
                if (away) {                      // the person went to another app or the screen is locked → don't pull them back
                    stop();
                    return;
                }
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
        away = root == null;
        if (root == null) {                      // back in SamirBeam (or nothing readable)
            hide();
            return;
        }
        android.util.DisplayMetrics dm = svc.getResources().getDisplayMetrics();
        int sh = dm.heightPixels;
        int topLimit = Math.min((int) (sh * 0.10), (int) (64 * dm.density));   // status bar + half a toolbar
        String win = root.getPackageName() + "|" + root.getWindowId();
        long now = SystemClock.uptimeMillis();
        if (now < movedAt + SETTLE_MS) {         // the list is still moving → positions are not final
            showSearching();
            return;
        }
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0, scrollerArea = 0, controls = 0, switches = 0;
        AccessibilityNodeInfo scroller = null, searchBox = null, soleSwitch = null, box = null, okButton = null, okLocked = null;
        Rect scrollerRect = null, r = new Rect();
        List<AccessibilityNodeInfo> hits = new ArrayList<>();
        boolean nameNow = false, ownPage = mine, spinner = false;
        int headBottom = (int) (sh * 0.16);
        StringBuilder head = new StringBuilder();
        List<String> rows = new ArrayList<>();
        while (!q.isEmpty() && seen++ < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            boolean edit = n.isEditable();
            String t = str(n.getText()), d = str(n.getContentDescription()), cls = str(n.getClassName()), id = str(n.getViewIdResourceName());
            if (!edit && !(t + d).isEmpty()) {
                if (r.bottom <= headBottom) head.append(t).append('|');
                else rows.add(t.isEmpty() ? d : t);           // some lists have descriptions only
                String nt = norm(t + " " + d);
                if (nt.contains("samirbeam")) nameNow = true;
                if (nt.contains(svc.getPackageName()) || id.contains("entity_header")) ownPage = true;
                if (r.top >= topLimit) hits.add(n);
            } else if (!edit && !id.isEmpty() && r.top >= topLimit) hits.add(n);   // "#id" keys
            if (cls.contains("ProgressBar") && !n.isCheckable()) spinner = true;
            if (r.top >= topLimit && (n.isClickable() || n.isCheckable())) controls++;
            if (n.isCheckable() && r.top >= topLimit) {
                switches++;
                soleSwitch = n;
                if (cls.contains("CheckBox") && !n.isChecked()) box = n;
            }
            if (cls.endsWith("Button") && !n.isCheckable() && !t.isEmpty()) {
                if (!n.isEnabled()) okLocked = n;
                else if (norm(t).matches("(ok|ок|tamam|oldu|accept|принять|kabul et|qəbul et|确定|確定)( .*)?")) okButton = n;
            }
            if (n.isScrollable() && !sideways(n) && !deadLists.contains(place(n, r)) && r.width() * r.height() > scrollerArea) {
                scroller = n;
                scrollerRect = new Rect(r);
                scrollerArea = r.width() * r.height();
            }
            if (searchBox == null && edit && r.top < sh * 0.45) searchBox = n;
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
            appSeen = swipe = false;
            deadLists.clear();
            skip.clear();
            beforeScroll = null;
            tapFor = "";
            lockedSince = 0;
        }
        page = win;
        pageRows = rows;
        if (firstWin == null) firstWin = win;
        pageOwn = ownPage && (!mine || win.equals(firstWin));   // the person can walk on to a list of all apps → its names stay out of the report
        appSeen |= nameNow;                      // the header with the name scrolls away → remember it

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

        // A warning that a person must read (Xiaomi "Danger": tick the box, wait 10 s, OK) → show the way, never tap it
        if (box != null && (okLocked != null || okButton != null) && scroller == null || okLocked != null && hits.size() < 14 && countdown(okLocked)) {
            AccessibilityNodeInfo go = box != null ? box : okLocked;
            Rect f = new Rect();
            go.getBoundsInScreen(f);
            showBoth(f);
            warned = true;
            progress();
            movedAt = 0;
            return;
        }
        if (warned && okButton != null && scroller == null) {
            Rect f = new Rect();
            okButton.getBoundsInScreen(f);
            showBoth(f);
            return;
        }

        Row bestRow = null;
        int bestRank = Integer.MAX_VALUE, bestScore = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : hits) {
            int[] m = match(n, ownPage);
            if (m == null || later[m[0]] && !led || m[0] * 10 + m[1] >= bestScore || (scoped[m[0]] && !appSeen && !mine)) continue;
            boolean name = keys.get(m[0]).equals("samirbeam");
            n.getBoundsInScreen(r);
            boolean inList = scrollerRect == null || scrollerRect.contains(r.centerX(), r.centerY());   // not the page title
            Row w = rowOf(n, sh, dm.density, inList && ((name && m[1] == 0) || controls == 0));
            if (w == null || w.rect.top < topLimit || w.rect.height() <= 0 || w.rect.width() <= 0) continue;
            if (name && ownPage && w.sw == null) continue;                   // header / title, not a row
            if (done != null && w.sw != null && w.sw.isChecked()) continue;   // already on and still not done → another row is meant
            if (w.node.isSelected() && w.sw == null) continue;               // that choice is already made
            if (skip.contains(sign(w, m[0]))) continue;                      // tapped, nothing happened
            bestScore = m[0] * 10 + m[1];
            bestRank = m[0];
            bestRow = w;
        }

        // no words matched, but this is SamirBeam's own page with exactly one switch, still off → that's it
        int sole = keys.indexOf(SOLE_SWITCH);
        if (sole >= 0 && (appSeen || mine) && searchBox == null && switches == 1 && !soleSwitch.isChecked()
                && (bestRow == null || keys.get(bestRank).equals("samirbeam"))) {
            Row w = rowOf(soleSwitch, sh, dm.density, true);
            if (w != null && !skip.contains(sign(w, sole))) {
                bestRow = w;
                bestRank = sole;
            }
        }

        if (bestRow == null) {
            stableTicks = 0;
            if (rows.equals(beforeScroll) && scroller != null && !swipe) {   // it said it scrolls, nothing moved → the next list
                scroller.getBoundsInScreen(r);
                deadLists.add(place(scroller, r));
                beforeScroll = null;
                if (deadLists.size() < 3) return;
            }
            if (scroller == null && rows.size() >= 6 && now - pageSince > 1200) swipe = true;
            boolean up = can(scroller, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            boolean down = can(scroller, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            if (!up) down = down || scroller != null || swipe;   // some lists don't report it: notice the end by itself
            boolean typeHere = searchBox != null && typeFirst == null && (!appSeen || search.filtering());
            switch (search.next(rows, scroller != null || swipe, up, down, typeHere, spinner || rows.size() < 2, now)) {
                case TYPE:
                    typeInto(searchBox, "SamirBeam");
                    progress();
                    break;
                case CLEAR:
                    typeInto(searchBox, "");
                    progress();
                    break;
                case DOWN:
                    beforeScroll = rows;
                    if (scroller == null) swipeUp(root);
                    else scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    progress();
                    if (scroller == null) movedAt += 640;
                    break;
                case UP:
                    if (scroller != null) scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                    progress();
                    break;
                case GIVE_UP:                    // say so once and leave the list alone
                    notHere();
                    return;
                default:
                    break;
            }
            if (!search.gaveUp()) showSearching();
            return;
        }
        search.found();
        Rect best = bestRow.rect;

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
        if (bestRank < later.length && !later[bestRank] && !scoped[bestRank]) led = true;

        // greyed out (Android 15 locks some switches for apps installed from a file): tapping is useless
        if (!bestRow.node.isEnabled() || bestRow.sw != null && !bestRow.sw.isEnabled()) {
            show(best);
            if (lockedSince == 0) lockedSince = now;
            if (now - lockedSince > 3000) locked();
            return;
        }
        lockedSince = 0;
        show(best);

        // ⚡ auto mode: tap it (a switch only if it is OFF — never turns anything off; never a "No" button)
        if (autoTap && !finishing) {
            long t = SystemClock.uptimeMillis();
            if (t - lastTap > (sign(bestRow, bestRank).equals(tapFor) ? 4000 : 1200) && taps < 14 && (bestRow.sw == null || !bestRow.sw.isChecked())) {
                String g = sign(bestRow, bestRank);
                tapTry = g.equals(tapFor) ? tapTry + 1 : 0;
                tapFor = g;
                if (tapTry >= 3) {                       // click, finger on the switch, finger on the row: nothing helped
                    skip.add(g);
                    return;
                }
                lastTap = t;
                taps++;
                search.tapped();
                tap(bestRow, tapTry);
                movedAt = t;                             // the page reacts — look again after it settles
                stableTicks = 0;
                return;
            }
        }
        AccessibilityNodeInfo bestNode = bestRow.sw != null ? bestRow.sw : bestRow.node;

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

    private boolean warned, away;
    private String page = "", firstWin;
    private List<String> pageRows = new ArrayList<>();
    private boolean pageOwn;

    /** For the report: which page it was. Its texts only when it is SamirBeam's own page (a list would name other apps). */
    private void logPage(String what) {
        StringBuilder b = new StringBuilder("pointer: ").append(what).append(" on ").append(page).append(", rows ").append(pageRows.size());
        if (pageOwn) for (int i = 0; i < Math.min(25, pageRows.size()); i++)
            b.append(" | ").append(pageRows.get(i).length() > 60 ? pageRows.get(i).substring(0, 60) : pageRows.get(i));
        WizLog.add(app, b.toString());
    }


    /** Not on this page: ⚡ goes straight back (the wizard shows it as "do it yourself"), by hand it says so once. */
    private void notHere() {
        logPage("row not found");
        if (autoTap) {
            giveUp = true;
            finish(L.t("Bu addımı avtomatik edə bilmədim — sihirbaza qayıdıram", "Couldn't do this step automatically — back to the wizard"));
            return;
        }
        showMessage(L.t("Bu səhifədə lazım olan yeri tapa bilmədim. Kartdakı 📍 yolla get və ya siyahıda SamirBeam-ı özün tap.",
                "I couldn't find the right place on this page. Follow the 📍 path on the card or find SamirBeam yourself."));
    }

    /** The switch is there but Android keeps it greyed out. */
    private void locked() {
        logPage("switch is locked");
        giveUp = true;
        finish(L.t("Bu açar kilidlidir (Android “Məhdudlaşdırılmış ayar”). Sihirbaza qayıdıram", "This switch is locked (Android “Restricted setting”). Back to the wizard"));
    }

    /** Frame without waiting for two looks (warning windows don't move). */
    private void showBoth(Rect f) {
        if (f.equals(lastSeen)) show(f);
        else lastSeen.set(f);
    }

    private static boolean countdown(AccessibilityNodeInfo b) {
        return str(b.getText()).matches(".*\\d.*");
    }

    /** The pointer itself went back to the wizard (not the person with "Back"). */
    static volatile boolean returned;

    /**
     * Back to the wizard. Xiaomi and vivo silently ignore an app that opens its window from the background (until the
     * "Allow window" step is done) → then "Back" is pressed while a settings page is on the screen, a few times at most.
     */
    static void goHome(Context app) {
        SetupActivity.bringBack(app);
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            int n;

            @Override
            public void run() {
                RemoteInputService s = RemoteInputService.instance;
                if (s == null || SetupActivity.shown || n++ >= 6 || active()) return;
                AccessibilityNodeInfo r = s.getRootInActiveWindow();
                if (r == null || !systemPage(String.valueOf(r.getPackageName()))) return;
                s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                h.postDelayed(this, 700);
            }
        }, 1300);
    }

    private static String str(CharSequence c) {
        return c == null ? "" : c.toString();
    }

    private static boolean cjk(String s) {
        return !s.isEmpty() && s.charAt(0) >= 0x2E80;
    }

    private static String place(AccessibilityNodeInfo n, Rect r) {
        return n.getClassName() + "|" + r.left + "|" + r.width() + "|" + r.bottom;
    }

    /** What the person sees as one row: where to draw, what to tap, and its switch (or null). */
    private static final class Row {
        final Rect rect = new Rect();
        AccessibilityNodeInfo node, sw;
        String label = "";
    }

    private String sign(Row w, int rank) {
        return rank + "|" + w.label;
    }

    /**
     * {index of the first matching key, 0 equal / 1 starts with / 2 contains}, or null.
     * The app's own name must stand ALONE ("My SamirBeam Notes" is another app); only on SamirBeam's own page
     * a longer text with the name counts ("All SamirBeam notifications", in any language).
     */
    private int[] match(AccessibilityNodeInfo n, boolean ownPage) {
        String vid = n.getViewIdResourceName();              // system buttons: same id in every language
        if (vid != null) {
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                if (k.startsWith("#") && vid.toLowerCase(Locale.ROOT).endsWith(k.substring(1))) return new int[]{i, 0};
            }
        }
        String t = norm(str(n.getText())).trim(), d = norm(str(n.getContentDescription())).trim();
        String s = t.isEmpty() ? d : t;
        if (s.isEmpty() || s.length() > 160) return null;    // long paragraphs = help text, not a row
        boolean no = false;
        for (String x : NEGATIVE) no |= s.contains(x);       // never point at "Don't allow"
        for (String x : PhoneSkin.denyWords(app)) no |= s.contains(x);   // …in the phone's language
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            if (k.equals("samirbeam")) {
                boolean alone = s.equals(k) || s.startsWith(k) && ",\n،、;|".indexOf(s.charAt(k.length())) >= 0;
                if (alone && !ownPage) return new int[]{i, 0};
                if (!alone && ownPage && s.contains(k)) return new int[]{i, 2};
                continue;
            }
            if (no) continue;
            if (s.equals(k)) return new int[]{i, 0};
            if (cjk(k) && k.length() < 3) continue;          // 允许 is also inside 不允许 → only the whole text
            if (s.startsWith(k)) return new int[]{i, 1};
            if (s.contains(k)) return new int[]{i, 2};
        }
        return null;
    }

    /**
     * The row a text belongs to: the clickable parent, the parent that also holds the one switch (vivo: only the
     * switch reacts, the text opens details), or — loose — the bare text (Compose / HyperOS rows that react only
     * to a finger). Never a whole list or a group with several buttons.
     */
    private Row rowOf(AccessibilityNodeInfo n, int sh, float density, boolean loose) {
        int maxH = (int) Math.max(sh * 0.22, 120 * density);
        Row w = new Row();
        Rect r = new Rect(), clickRect = new Rect();
        AccessibilityNodeInfo click = null, x = n, plain = n;
        Rect side = new Rect(), sr = new Rect();              // the part of x that holds our text; the switch
        for (int i = 0; i < 12 && x != null; i++, x = x.getParent()) {
            x.getBoundsInScreen(r);
            if (r.height() > maxH || x.isScrollable()) break;
            if (click != null && r.height() > clickRect.height() * 1.6f) break;
            List<AccessibilityNodeInfo> c = new ArrayList<>(), k = new ArrayList<>();
            controls(x, c, k);
            if (k.size() > 1 || k.isEmpty() && c.size() > 1) break;      // several rows / buttons
            if (k.size() == 1 && !k.get(0).equals(x) && i > 0) {      // the switch must stand BESIDE the text, not under it
                k.get(0).getBoundsInScreen(sr);
                if (Math.min(side.bottom, sr.bottom) - Math.max(side.top, sr.top) < sr.height() / 4) break;
            }
            side.set(r);
            if (k.size() == 1) {                              // text and switch together: that is the row
                w.sw = k.get(0);
                w.node = x.isClickable() ? x : click != null || w.sw.isClickable() ? w.sw : c.size() == 1 ? c.get(0) : x;
                w.rect.set(r);
                w.label = label(x);
                return w;
            }
            if (click == null && (x.isClickable() || x.isLongClickable())) {
                click = x;
                clickRect.set(r);
            } else if (click == null && c.size() == 1) {      // a text beside its only button
                click = c.get(0);
                clickRect.set(r);
            }
            if (click == null) plain = x;
        }
        if (click != null) {
            w.node = click;
            w.rect.set(clickRect);
        } else if (loose) {
            w.node = plain;
            plain.getBoundsInScreen(w.rect);
        } else return null;
        w.label = label(n);
        return w;
    }

    private static String label(AccessibilityNodeInfo x) {
        StringBuilder b = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(x);
        for (int i = 0; !q.isEmpty() && i < 40 && b.length() < 60; i++) {
            AccessibilityNodeInfo n = q.poll();
            b.append(str(n.getText())).append(str(n.getContentDescription()));
            for (int j = 0; j < n.getChildCount(); j++) if (n.getChild(j) != null) q.add(n.getChild(j));
        }
        return b.toString();
    }

    /** All clickable (c) and checkable (k) nodes inside x, x itself included; a clickable row around its switch counts once. */
    private static void controls(AccessibilityNodeInfo x, List<AccessibilityNodeInfo> c, List<AccessibilityNodeInfo> k) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(x);
        for (int i = 0; !q.isEmpty() && i < 60; i++) {
            AccessibilityNodeInfo n = q.poll();
            if (!n.isVisibleToUser()) continue;
            if (n.isCheckable()) k.add(n);
            if (n.isClickable()) c.add(n);
            if (n.isClickable() && n.isCheckable()) {        // vivo: the row says "I am a switch" too, only the inner one works
                AccessibilityNodeInfo in = innerSwitch(n);
                if (in != null) k.set(k.size() - 1, in);
                continue;
            }
            for (int j = 0; j < n.getChildCount(); j++) {
                AccessibilityNodeInfo ch = n.getChild(j);
                if (ch != null) q.add(ch);
            }
        }
        if (c.size() == 2 && c.get(0).equals(x)) c.remove(1);     // row + its own switch
    }

    private static AccessibilityNodeInfo innerSwitch(AccessibilityNodeInfo row) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(row);
        AccessibilityNodeInfo last = null;
        for (int i = 0; !q.isEmpty() && i < 40; i++) {
            AccessibilityNodeInfo n = q.poll();
            if (n.isCheckable() && !n.equals(row)) last = n;
            for (int j = 0; j < n.getChildCount(); j++) if (n.getChild(j) != null) q.add(n.getChild(j));
        }
        return last;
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

    /**
     * 1st try: accessibility click on the row's own clickable node; 2nd: a real finger on the switch (OriginOS answers
     * "ok" to the click but ignores it); 3rd: a finger in the middle of the row. Never climbs out of the row.
     */
    private void tap(Row w, int attempt) {
        try {
            if (attempt == 0) {
                if (w.sw != null && w.sw.isClickable() && w.sw.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
                if (w.node.isClickable() && w.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
            }
            Rect r = new Rect(w.rect);
            if (w.sw != null && attempt < 2) w.sw.getBoundsInScreen(r);
            if (r.width() <= 2 || r.height() <= 2) r = w.rect;
            Path p = new Path();
            p.moveTo(r.centerX(), r.centerY());
            svc.dispatchGesture(new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null);
        } catch (Throwable ignored) {
        }
    }

    /** One slow finger swipe in the middle of the page, for lists that offer no scroll action. */
    private void swipeUp(AccessibilityNodeInfo root) {
        Rect r = new Rect();
        root.getBoundsInScreen(r);
        r.top += (int) (r.height() * 0.22);
        r.bottom -= (int) (r.height() * 0.10);
        drag(r, (int) (r.height() * 0.42));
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
            for (int i = 0; i < n.getChildCount(); i++) if (n.getChild(i) != null) q.add(n.getChild(i));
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
            returned = true;
            goHome(app);
            synchronized (Pointer.class) {
                if (cur == Pointer.this) stop();
                else hide();
            }
        }, 1300);
    }

    /** Buttons that say NO in several languages — the pointer must never frame these. */
    private static final String[] NEGATIVE = {"don't", "don’t", "do not", "deny", "not allow", "icazə vermə",
            "icazə verməyin", "не разреш", "запрет", "izin verme", "reddet", "cancel", "ləğv", "отмена", "iptal",
            // phone-wide power savers — turning these ON is the opposite of what SamirBeam needs
            "super battery", "super power", "ultra battery", "ultra power", "extreme battery", "power saving mode",
            "battery saver mode", "low power mode", "энергосбережени", "ультра", "süper pil", "aşırı pil"};

    /** Lower-case that also works for Azerbaijani/Turkish "İ" (Java's lower-case adds a combining dot). */
    static String norm(String s) {
        StringBuilder b = new StringBuilder(s.length());
        String x = s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            if (c == 'ı') b.append('i');
            else if (c == 'ё') b.append('е');
            else if (c == '\u00a0' || c == '\u202f') b.append(' ');       // Russian, German… texts use hard spaces
            else if (c == '\u0307' || c == '\u00ad' || c == '\ufeff' || c >= '\u200b' && c <= '\u200f'
                    || c >= '\u202a' && c <= '\u202e' || c >= '\u2066' && c <= '\u2069') continue;   // direction marks (Arabic)
            else b.append(c);
        }
        return b.toString();
    }

    /** Root of the top app window if it is a system page; null in SamirBeam and in every other app. */
    private AccessibilityNodeInfo settingsRoot() {
        List<AccessibilityWindowInfo> ws = svc.getWindows();
        if (ws != null) {
            android.util.DisplayMetrics dm = svc.getResources().getDisplayMetrics();
            AccessibilityNodeInfo first = null;
            Rect b = new Rect();
            for (AccessibilityWindowInfo w : ws) {        // ordered top to bottom
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                w.getBoundsInScreen(b);
                boolean small = (long) b.width() * b.height() * 4 < (long) dm.widthPixels * dm.heightPixels;
                if (!systemPage(String.valueOf(root.getPackageName()))) {
                    if (small) continue;                  // a floating video / chat bubble doesn't cover the page
                    return first;
                }
                if (w.isActive() || w.isFocused()) return root;   // tablets: menu and page are two windows
                if (first == null) first = root;
            }
            if (first != null) return first;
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
                "com.meizu.safe", "oplus.battery", "android.lool", "phonemaster", "mobilemanager", "heartyservice",
                "notificationmanager", "com.vivo.systemuiplugin", "oppoguardelf"})
            if (pkg.contains(s)) return true;
        // a brand we don't know: the page the wizard itself has just opened
        Intent o = PhoneSkin.opened;
        return o != null && o.getComponent() != null && pkg.equals(o.getComponent().getPackageName());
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
