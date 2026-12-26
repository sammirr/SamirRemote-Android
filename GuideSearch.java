package nxy.io.port2port;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides how the setup pointer looks for a row in a Settings list: use the page's own search box first,
 * otherwise go down once — and up only if the page was opened somewhere in the middle. Then stop.
 *
 * The page is NOT recognised by its title alone: on Android 12+, One UI, HyperOS… the big title folds into
 * the bar while scrolling, so the title "changes" on the same page. Taking that for a new page restarted
 * the search every time and the list went down and up forever.
 *
 * No Android classes in here, so it can be tested on a computer.
 */
final class GuideSearch {
    enum Move { WAIT, DOWN, UP, TYPE, CLEAR, GIVE_UP }

    static final int MAX_PAGES = 80;
    static final long LOAD_MS = 3000, SPIN_MS = 12000, FILTER_MS = 2500;

    private String window, header = "";
    private final Set<String> seen = new HashSet<>();
    private boolean movedByUs, tapped;
    private boolean up, startedLow, looked, typed, cleared, gaveUp;
    private List<String> before;
    private int stuck, pages;
    private long since, typedAt;

    /** Call on every look at the screen. Returns true when another page has opened (the search restarts). */
    boolean look(String win, String head, Collection<String> rows, long now) {
        boolean sameWin = win.equals(window);
        boolean sameHead = !head.isEmpty() && head.equals(header);
        boolean same = sameWin && (rows.isEmpty() || overlap(rows) || (!tapped && (movedByUs || sameHead)));
        header = head;
        movedByUs = false;
        if (!same) {
            window = win;
            seen.clear();
            up = startedLow = looked = typed = cleared = gaveUp = tapped = false;
            before = null;
            stuck = pages = 0;
            since = now;
        }
        seen.addAll(rows);
        return !same;
    }

    /** At least half of the visible rows were already seen on this page. */
    private boolean overlap(Collection<String> rows) {
        int hit = 0;
        for (String r : rows) if (seen.contains(r)) hit++;
        return hit * 2 >= rows.size();
    }

    /** The pointer itself tapped a row: a different page may open in the same window. */
    void tapped() {
        tapped = true;
    }

    /** The row wasn't on the screen: what to do next. */
    Move next(Collection<String> rows, boolean hasList, boolean canUp, boolean canDown, boolean hasBox, boolean loading, long now) {
        if (gaveUp) return Move.WAIT;
        long load = loading ? SPIN_MS : LOAD_MS;        // app lists take seconds on slow phones
        if (hasBox && !typed) {
            typed = true;
            typedAt = now;
            return Move.TYPE;
        }
        if (typed && !cleared) {                     // filtered by the search box: give it time, then undo
            if (now - typedAt < FILTER_MS) return Move.WAIT;
            cleared = true;
            seen.clear();
            seen.addAll(rows);
            movedByUs = true;
            since = now;
            return hasBox ? Move.CLEAR : Move.WAIT;
        }
        if (!hasList) return now - since < load ? Move.WAIT : giveUp();
        if (!looked) {
            looked = true;
            startedLow = canUp;
        }
        List<String> cur = new ArrayList<>(rows);
        if (before != null) stuck = cur.equals(before) ? stuck + 1 : 0;
        if (pages >= MAX_PAGES) return giveUp();
        if (!up && (!canDown || stuck >= 2)) {       // the end: go up only if we didn't start at the top
            if (!startedLow) return now - since < load ? Move.WAIT : giveUp();
            up = true;
            stuck = 0;
        } else if (up && (!canUp || stuck >= 2)) {
            return giveUp();
        }
        before = cur;
        pages++;
        tapped = false;                              // a change after this comes from our own scroll
        movedByUs = true;
        return up ? Move.UP : Move.DOWN;
    }

    private Move giveUp() {
        gaveUp = true;
        return Move.GIVE_UP;
    }

    /** Our word is in the page's search box now. */
    boolean filtering() {
        return typed && !cleared;
    }

    boolean gaveUp() {
        return gaveUp;
    }

    /** The row was found after all (the person scrolled or typed). */
    void found() {
        gaveUp = false;
    }
}
