package nxy.io.port2port;

import java.util.ArrayDeque;

/**
 * JPEG pictures of a shared phone: how many may be on the way at once, and the automatic quality level.
 * The same rules as FlowWindow and AutoQuality on the computer (Frames.cs). No clock and no network in here — it is given both (and
 * tested that way). The caller locks.
 */
final class PhoneFlow {
    private static final int MIN_BYTES = 64 * 1024;
    private static final double SLOW = 0.40, VERY_SLOW = 0.70, FAST = 0.15;     // seconds, on a short line
    private static final int UP_AFTER = 20;
    private static final double MAX_BASE = 0.5;

    private final int levels;
    int level;

    // line
    private final ArrayDeque<long[]> acked = new ArrayDeque<>();     // {time ms, bytes} of the last 2 seconds
    private final ArrayDeque<double[]> bigs = new ArrayDeque<>();    // {time ms, answer time, bytes} of big pictures
    private double minRtt = Double.MAX_VALUE, lastRtt, bestSpeed;    // the smallest answer time so far
    private int minSize;
    // quality
    private double ema = -1;
    private int good, levelSeq = -1, wholeSize;
    private long upAt = -1_000_000, downAt = -1_000_000, hold;       // a rise that failed is tried again later and later

    PhoneFlow(int levels, int start) {
        this.levels = levels;
        level = start;
    }

    /** The delay of an empty line, seconds: without the time that picture itself needed on it (as far as the speed is known). */
    double base() {
        return Math.min(MAX_BASE, bestSpeed == 0 ? minRtt : Math.max(minRtt * 0.6, minRtt - minSize / bestSpeed));
    }

    private double speed(long now) {
        while (!acked.isEmpty() && now - acked.peek()[0] > 2000) acked.poll();
        if (acked.size() < 3) return 0;
        long sum = 0;
        for (long[] a : acked) sum += a[1];
        return sum * 1000.0 / Math.max(500, now - acked.peek()[0]);
    }

    /**
     * May another picture be sent? Two always, as before. More only as many as the line holds by itself plus a short queue: on a long
     * line (through the relay about 0.2 s) two pictures were only 5–9 a second, however fast the line was.
     * auto = the level is chosen here; at the lowest one nothing can get smaller any more, so there it stays with two while answers are late.
     */
    boolean canSend(long now, int inflight, long bytes, int fps, boolean auto) {
        if (inflight < 2) return true;
        double b = base();
        if (auto && level == 0 && lastRtt > b + 0.1) return false;
        if (inflight >= Math.max(2, Math.min(12, (int) (fps * (b + 0.06)) + 2))) return false;
        return bytes < Math.max(MIN_BYTES, speed(now) * Math.max(0.15, (b + 0.1) * 1.25));
    }

    /** A picture goes out. whole = not only the changed parts. */
    void onSent(int size, boolean whole) {
        if (whole) wholeSize = size;
    }

    /** The answer to picture seq. lastSeq = the newest one sent. */
    void onAck(long now, int seq, int size, long rttMs, int lastSeq, boolean auto) {
        double rtt = Math.max(0.001, rttMs / 1000.0);
        acked.add(new long[]{now, size});
        lastRtt = rtt;
        bestSpeed = Math.max(bestSpeed, speed(now));
        if (rtt < minRtt) {
            minRtt = rtt;
            minSize = size;
        }
        double b = base();
        if (size > 16 * 1024) bigs.add(new double[]{now, rtt, size});
        while (!bigs.isEmpty() && now - bigs.peek()[0] > (bigs.size() > 1 ? 60_000 : 300_000)) bigs.poll();
        if (!auto || seq <= levelSeq) return;                        // sent before the last change: says nothing about the new level
        ema = ema < 0 ? rtt : 0.7 * ema + 0.3 * rtt;
        if (level > 0 && (rtt > Math.max(VERY_SLOW, b + 0.55) || ema > Math.max(SLOW, b + 0.25))) {
            hold = now - upAt < 30_000 ? Math.min(120_000, Math.max(10_000, hold * 2)) : now - downAt < 10_000 ? hold : 0;
            downAt = now;
            change(level - 1, lastSeq);
        } else if (ema < Math.max(FAST, b + 0.08)) {
            if (++good >= UP_AFTER && level < levels - 1 && now - downAt >= hold && canRise(now)) {
                upAt = now;
                change(level + 1, lastSeq);
            }
        } else good = 0;
    }

    private void change(int to, int lastSeq) {
        level = to;
        levelSeq = lastSeq;
        ema = -1;
        good = 0;
    }

    /** What single big pictures have shown the line to carry, bytes per second; 0 = unknown. */
    private double proven() {
        double best = 0, b = base();
        for (double[] p : bigs) best = Math.max(best, p[2] / Math.max(0.005, p[1] - b));
        return best;
    }

    /** The next level's pictures are up to twice as big: the whole one it starts with must not block the line for long, and movement must
     *  not need more than the line has (then half the pictures a second would be the price for a little sharpness). */
    private boolean canRise(long now) {
        double best = proven();
        return best == 0 || wholeSize * 2.2 / best < 0.2 && speed(now) * 2.2 < best;
    }

    /** A whole picture just to be safe: only on a line that is empty and fast enough. */
    boolean canRefresh(int inflight) {
        return inflight == 0 && lastRtt < base() + 0.08 && (proven() == 0 || wholeSize / proven() < 0.3);
    }

    /** No memory for a picture of this size. */
    void smaller(int lastSeq) {
        if (level > 0) change(level - 1, lastSeq);
    }
}
