package nxy.io.port2port;

import java.util.ArrayDeque;

/**
 * H.264 of this phone's screen: how much to send and how much may be on the way. The same rules as VideoRate.cs and FlowWindow (Frames.cs) on
 * the computer — change both together. No clock and no network in here: it is given both (and tested that way). Times in seconds; the caller locks.
 */
final class VideoRate {
    static final int MIN = 250_000;
    private static final int[] FPS = {20, 30, 60};
    private static final int[] LONG = {800, 1080, 1280, 0};              // long side of the picture, 0 = as the screen is
    private final int max, topFps, topLong;
    private double bps, lastDown = -10, lastUp, goodSince = -1, queueSince = -1, stepAt = -10, sizeAt = -10, graceUntil = -10, before;
    private final ArrayDeque<double[]> last = new ArrayDeque<>();         // {time, answer time} of the newest answers
    private final ArrayDeque<double[]> rtts = new ArrayDeque<>();         // …and of the last 20 seconds
    private int fpsStep = 2, sizeStep = 3;
    private int flat;                                                     // cuts in a row that left the delay where it was
    private double flatAt, flatRtt, flatBps, flatSent;
    private double wait = 1;                                              // seconds between two steps up into the unknown
    private double hold = 8, upAt = -100;                                 // seconds between a smaller picture and the next bigger one
    private double stallAt = -10;
    /** For the log: how often the line stood still for a moment, and how often less had to be sent because it was too slow. */
    int stalls, cuts;

    // what went out and what arrived: {time, bytes} of the last 2 seconds
    private final ArrayDeque<double[]> sent = new ArrayDeque<>(), acked = new ArrayDeque<>();

    /** topLong / topFps = the limits of the quality the user picked and of this phone (topLong 0 = none). */
    VideoRate(String preset, int topLong, int topFps, boolean relay, double now) {
        double k = "low".equals(preset) ? 0.12 : "medium".equals(preset) ? 0.35 : 1.0;
        this.topLong = topLong;
        this.topFps = topFps;
        max = (int) ((relay ? 8_000_000 : 20_000_000) * k);
        bps = Math.min(max, relay ? 3_000_000 : 6_000_000);
        lastUp = now;
        steps(now, true);
    }

    int bitrate() {
        return (int) bps;
    }

    int fps() {
        return Math.min(FPS[fpsStep], topFps);
    }

    int longSide() {
        int w = LONG[sizeStep];
        return topLong == 0 ? w : w == 0 ? topLong : Math.min(topLong, w);
    }

    /** 1…5 for the title of the viewer's window. */
    int level() {
        return bps >= 6e6 ? 5 : bps >= 3e6 ? 4 : bps >= 1.4e6 ? 3 : bps >= 6e5 ? 2 : 1;
    }

    /** The delay of an empty line: the smallest answer time of the last 20 seconds. */
    double baseRtt() {
        double b = Double.MAX_VALUE;
        for (double[] r : rtts) b = Math.min(b, r[1]);
        return b == Double.MAX_VALUE ? 0.05 : b;
    }

    // ------------------------------------------------------------ window
    void onSent(double now, int size) {
        sent.add(new double[]{now, size});
    }

    private static double sum(ArrayDeque<double[]> q, double now) {
        while (!q.isEmpty() && now - q.peek()[0] > 2) q.poll();
        double s = 0;
        for (double[] a : q) s += a[1];
        return s;
    }

    private double sentBps(double now) {
        return sum(sent, now) * 8 / 2;
    }

    /** May another picture go? inflight, bytes = on the way; oldest = when the first of them was sent. */
    boolean canSend(double now, int inflight, long bytes, double oldest) {
        if (inflight == 0) return true;
        double b = baseRtt();
        if (inflight >= Math.max(4, Math.min(30, (int) (fps() * (b + 0.03)) + 2))) return false;
        double got = sum(acked, now), band = acked.size() < 3 ? 0 : got / Math.max(0.5, now - acked.peek()[0]);
        boolean overdue = now - oldest > b + 0.15;                        // the line carries less than we think
        return bytes < Math.max(64 * 1024, Math.max(overdue ? 0 : bps / 8 * (b + 0.12), band * (b + 0.12) * 1.5));
    }

    // ------------------------------------------------------------ answers
    /** skip = a key picture or another big one: its own time says little. files = a file is moving on the same line. */
    void onAck(double now, double rtt, int size, boolean skip, boolean files) {
        acked.add(new double[]{now, size});
        if (skip) {
            graceUntil = now + 0.25;                                      // what was sent behind the big one arrives late as well
            return;
        }
        rtts.add(new double[]{now, rtt});
        while (rtts.size() > 1 && now - rtts.peek()[0] > 20) rtts.poll();
        if (now < graceUntil) return;
        // Wi-Fi delays single pictures again and again; only when every one of the last few was late is there really a queue
        last.add(new double[]{now, rtt});
        while (last.size() > 5) last.poll();
        double few = Double.MAX_VALUE;
        for (double[] r : last) few = Math.min(few, r[1]);
        double queue = few - baseRtt() - (files ? 0.1 : 0);
        // The line stood still for a moment and now lets everything go at once: the answers come much faster than the pictures were sent.
        // A line that is too slow does the opposite, so there is no reason to send less.
        double[] first = last.peek();
        double arrived = now - first[0], took = arrived - (rtt - first[1]);
        if (queue > 0.04 && arrived < 0.4 * took) {
            if (queue > 0.12 && now - stallAt > 0.5) stalls++;
            if (queue > 0.12) stallAt = now;
            queueSince = -1;
            return;
        }
        if (queue < 0.04) queueSince = -1;
        else if (queueSince < 0) queueSince = now;
        double out = sentBps(now);
        if (queue > 0.12) {
            goodSince = -1;
            if (rebase(now, few, out)) return;
            down(now, queue > 0.4 ? 0.5 : 0.75, out);
        } else if (queueSince >= 0 && now - queueSince > 0.8) {
            goodSince = -1;
            if (rebase(now, few, out)) return;
            down(now, 0.9, out);                                          // a small queue that never empties: just above what the line carries
        } else if (queue < 0.04) {
            if (goodSince < 0) goodSince = now;
            // Back to where it was before the last trouble in a few seconds; beyond that slowly. A quiet screen proves little about the line,
            // so without real use it only climbs to a normal level.
            boolean used = out > 0.35 * bps, back = bps < 0.85 * before;
            double gap = back ? 0.4 : used ? wait : Math.max(2.0, wait);
            if (now - goodSince > gap && now - lastUp > gap && now - lastDown > gap * 2 && (used || back || bps < 6e6)) {
                if (!back && wait > 1) wait = Math.max(1, wait / 2);      // the last step was carried
                bps = Math.min(max, back ? Math.min(bps * 1.35, before) : bps * (wait > 1 ? 1.12 : 1.25));
                lastUp = now;
            }
        } else goodSince = -1;
        steps(now, false);
    }

    /** Nothing may be sent for a while: too much is still on the way. */
    void onBlocked(double now, double seconds) {
        if (seconds > 0.6) down(now, 0.6, sentBps(now));
        steps(now, false);
    }

    /** The line itself can become longer (Wi-Fi → mobile data): then the delay stays although much less is sent, while a real queue would
     *  shrink. After a few cuts without any effect the new delay counts as the empty line, and what was cut comes back. */
    private boolean rebase(double now, double few, double out) {
        if (now - lastDown < 0.6) return false;                           // down() doesn't cut now either
        if (flat == 0 || now - flatAt > 1.5 || Math.abs(few - flatRtt) > Math.max(0.015, 0.15 * (flatRtt - baseRtt()))) {
            flat = 0;
            flatRtt = few;
            flatBps = bps;
            flatSent = out;
        }
        flatAt = now;
        if (++flat < 4 || bps > 0.7 * flatBps || out > 0.8 * flatSent) return false;
        flat = 0;
        rtts.clear();
        rtts.add(new double[]{now, few});
        last.clear();
        queueSince = -1;
        lastDown = now;
        bps = Math.max(bps, flatBps * 0.8);
        return true;
    }

    private void down(double now, double k, double out) {
        if (now - lastDown < 0.6) return;
        // a step up that the line didn't carry: the next one comes later and later, instead of the same trouble every few seconds
        if (lastUp > lastDown) wait = now - lastDown < 40 ? Math.min(24, Math.max(3, wait * 2)) : 3;
        if (now - lastDown > 6 || bps > before) before = bps;             // a new trouble; several cuts in a row belong together
        else before *= 0.93;                                              // trouble again on the way back: the line really carries less now
        lastDown = now;
        cuts++;
        goodSince = -1;
        last.clear();
        // start from what really went out if that is less: lowering an unused limit helps nothing
        double from = out > 0 ? Math.min(bps, Math.max(out * 1.3, bps * 0.7)) : bps;
        bps = Math.max(MIN, from * k);
    }

    /** Size and frame rate follow the bitrate, rarely and with a gap between "down" and "up" (a new size needs a new encoder). */
    private void steps(double now, boolean first) {
        if (!first && now - stepAt < 2.5) return;
        int f = bps >= 1.5e6 ? 2 : bps >= 7e5 ? 1 : 0;
        int s = bps >= 1.2e6 ? 3 : bps >= 7e5 ? 2 : bps >= 3.5e5 ? 1 : 0;
        if (f > fpsStep && !first) f = bps >= (fpsStep == 0 ? 9e5 : 1.9e6) ? 2 : fpsStep;
        if (f == 2 && bps < 1.5e6) f = 1;
        if (s > sizeStep && !first) s = bps >= (sizeStep == 0 ? 4.5e5 : sizeStep == 1 ? 9e5 : 1.6e6) ? Math.max(sizeStep + 1, bps >= 2e6 ? 3 : 0) : sizeStep;
        if (s > sizeStep && now - sizeAt < hold) s = sizeStep;            // back to the full size not too soon
        if (f == fpsStep && s == sizeStep) return;
        if (s != sizeStep) sizeAt = now;
        if (s > sizeStep) upAt = now;
        else if (s < sizeStep) hold = now - upAt < 30 ? Math.min(120, hold * 2) : 8;
        fpsStep = f;
        sizeStep = s;
        stepAt = now;
    }
}
