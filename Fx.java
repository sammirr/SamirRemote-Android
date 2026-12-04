package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** 5.6: connection sounds — "Cosmic gate". Synthesized in code (no files), same algorithm and
 *  same noise sequence as fx.py on the computer → the sound is identical on the phone and the PC.
 *  No sound on opening and while "connecting". Not played if the phone is in silent/vibrate mode. */
final class Fx {
    static final int OPEN = 0, TICK = 1, CONNECTED = 2, LOST = 3, INCOMING = 4, BYE = 5;

    static final int RATE = 44100;
    private static final short[][] cache = new short[3][];

    private Fx() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("samir_fx", Context.MODE_PRIVATE);
    }

    static boolean soundsOn(Context c) { return prefs(c).getBoolean("sounds", true); }
    static boolean animOn(Context c) { return prefs(c).getBoolean("anim", true); }
    static int volume(Context c) { return prefs(c).getInt("vol", 70); }

    static void save(Context c, boolean sounds, boolean anim, int vol) {
        prefs(c).edit().putBoolean("sounds", sounds).putBoolean("anim", anim)
                .putInt("vol", Math.max(0, Math.min(100, vol))).apply();
    }

    /** Plays the sound on a background thread; never throws. */
    static void play(Context ctx, int which) {
        if (ctx == null) return;
        final Context c = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            if (!soundsOn(c)) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;
            if (which == TICK) return;                    // "connecting" is silent (6.3: there is an opening sound)
        } catch (Exception e) {
            return;
        }
        final float vol = volume(c) / 100f;
        if (vol <= 0f) return;
        new Thread(() -> playNow(which, vol), "fx").start();
    }

    private static void playNow(int which, float vol) {
        AudioTrack t = null;
        try {
            short[] pcm = pcm(which);
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            AudioFormat af = new AudioFormat.Builder().setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
            t = new AudioTrack(aa, af, pcm.length * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE);
            t.write(pcm, 0, pcm.length);
            t.setVolume(vol);
            t.play();
            Thread.sleep(pcm.length * 1000L / RATE + 80);
        } catch (Exception ignored) {
        } finally {
            if (t != null) {
                try { t.stop(); } catch (Exception ignored) { }
                try { t.release(); } catch (Exception ignored) { }
            }
        }
    }

    // ---------------------------------------------------------------- "Cosmic gate" synthesis
    // {kind, ...}: 0=osc(type 0 sine/1 square, t0, f1, f2, a, d, v)  1=noise(t0, dur, v, 0 lp/1 hp, f1, f2)
    //             2=fm(t0, f, d, v, ratio, idx)
    private static final double[][] DOOR_OPEN = {
            {0, 1, 0.00, 1200, 0, 0.001, 0.03, 0.15},
            {1, 0.03, 0.55, 0.30, 1, 6000, 1500},
            {0, 0, 0.03, 180, 320, 0.03, 0.50, 0.15},
            {0, 1, 0.60, 900, 0, 0.001, 0.04, 0.12},
            {2, 0.62, 1318.5, 0.60, 0.06, 3.0, 1.0},
    };
    private static final double[][] DOOR_CLOSE = {
            {1, 0.00, 0.35, 0.25, 1, 1500, 5000},
            {0, 0, 0.00, 260, 140, 0.03, 0.32, 0.15},
            {0, 0, 0.36, 90, 35, 0.003, 0.60, 0.60},
            {1, 0.36, 0.20, 0.35, 0, 400, 100},
            {0, 1, 0.37, 500, 0, 0.001, 0.04, 0.10},
    };
    // 6.3: opening sound — "Cosmic gate family" (same as fx.py INTRO)
    private static final double[][] INTRO = {
            {1, 0.00, 0.90, 0.16, 1, 800, 4500},
            {0, 1, 0.85, 1100, 0, 0.001, 0.03, 0.08},
            {2, 0.90, 1318.5, 0.90, 0.05, 3.0, 1.0},
            {2, 1.55, 1568.0, 0.35, 0.035, 3.0, 1.0},
            {2, 2.45, 1175.0, 0.35, 0.035, 3.0, 1.0},
            {0, 1, 3.15, 900, 0, 0.001, 0.03, 0.06},
    };
    private static final double SEND_OPEN = 0.45, SEND_CLOSE = 0.50, SEND_INTRO = 0.50, TAIL = 1.3;

    static synchronized short[] pcm(int which) {
        int idx = which == OPEN ? 2 : (which == LOST || which == BYE) ? 1 : 0;
        if (cache[idx] != null) return cache[idx];
        double[] mix = idx == 2 ? render(INTRO, SEND_INTRO)
                : idx == 1 ? render(DOOR_CLOSE, SEND_CLOSE) : render(DOOR_OPEN, SEND_OPEN);
        double target = idx == 2 ? 0.6 : 0.85;            // the opening is quieter
        double peak = 0;
        for (double v : mix) peak = Math.max(peak, Math.abs(v));
        if (peak <= 0) peak = 1;
        short[] out = new short[mix.length];
        for (int i = 0; i < mix.length; i++) {
            double v = Math.max(-1.0, Math.min(1.0, mix[i] * target / peak));
            out[i] = (short) (int) (v * 32767);
        }
        cache[idx] = out;
        return out;
    }

    private static double env(int i, double a, double d, double v) {
        double t = (double) i / RATE;
        if (t < a) return 0.0001 * Math.pow(v / 0.0001, t / a);
        t -= a;
        if (t < d) return v * Math.pow(0.0001 / v, t / d);
        return 0.0;
    }

    private static double ramp(double f1, double f2, double t, double dur) {
        return f2 != 0 ? f1 * Math.pow(f2 / f1, Math.min(1.0, t / dur)) : f1;
    }

    private static long rx;

    private static double rnd() {                       // xorshift32 — same sequence as fx.py
        long x = rx;
        x ^= (x << 13) & 0xFFFFFFFFL;
        x ^= x >>> 17;
        x ^= (x << 5) & 0xFFFFFFFFL;
        rx = x;
        return x / 2147483648.0 - 1.0;
    }

    private static double[] biquad(boolean lp, double fc) {
        double q = 0.7071;
        double w = 2 * Math.PI * Math.min(fc, RATE * 0.45) / RATE;
        double cs = Math.cos(w), al = Math.sin(w) / (2 * q);
        double b0, b1, b2;
        if (lp) {
            b0 = b2 = (1 - cs) / 2;
            b1 = 1 - cs;
        } else {
            b0 = b2 = (1 + cs) / 2;
            b1 = -(1 + cs);
        }
        double a0 = 1 + al;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, (-2 * cs) / a0, (1 - al) / a0};
    }

    static double[] render(double[][] ev, double send) {
        double last = 0;
        for (double[] e : ev) last = Math.max(last, e[0] == 0 ? e[2] : e[1]);
        int n = (int) (RATE * (last + 1.0 + TAIL));
        double[] dry = new double[n];
        rx = 2463534242L;
        for (double[] e : ev) {
            if (e[0] == 0) {
                boolean sq = e[1] == 1;
                double t0 = e[2], f1 = e[3], f2 = e[4], a = e[5], d = e[6], v = e[7];
                int s0 = (int) (t0 * RATE), m = (int) ((a + d) * RATE);
                double ph = 0;
                for (int i = 0; i < m && s0 + i < n; i++) {
                    ph += 2 * Math.PI * ramp(f1, f2, (double) i / RATE, a + d) / RATE;
                    double w = Math.sin(ph);
                    if (sq) w = w >= 0 ? 1.0 : -1.0;
                    dry[s0 + i] += w * env(i, a, d, v);
                }
            } else if (e[0] == 1) {
                double t0 = e[1], dur = e[2], v = e[3], f1 = e[5], f2 = e[6];
                boolean lp = e[4] == 0;
                int s0 = (int) (t0 * RATE), m = (int) (dur * RATE);
                double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
                double[] co = null;
                for (int i = 0; i < m && s0 + i < n; i++) {
                    if (i % 32 == 0) co = biquad(lp, ramp(f1, f2, (double) i / RATE, dur));
                    double x = rnd();
                    double y = co[0] * x + co[1] * x1 + co[2] * x2 - co[3] * y1 - co[4] * y2;
                    x2 = x1; x1 = x; y2 = y1; y1 = y;
                    dry[s0 + i] += y * env(i, dur * 0.4, dur * 0.6, v);
                }
            } else {
                double t0 = e[1], f = e[2], d = e[3], v = e[4], ratio = e[5], idx = e[6];
                int s0 = (int) (t0 * RATE), m = (int) ((0.004 + d) * RATE);
                double pc = 0, pm = 0;
                for (int i = 0; i < m && s0 + i < n; i++) {
                    double t = (double) i / RATE;
                    double depth = f * idx * Math.pow(1.0 / (f * idx), Math.min(1.0, t / d));
                    pm += 2 * Math.PI * f * ratio / RATE;
                    pc += 2 * Math.PI * (f + depth * Math.sin(pm)) / RATE;
                    dry[s0 + i] += Math.sin(pc) * env(i, 0.004, d, v);
                }
            }
        }
        // Schroeder reverb: 4 combs + 2 allpasses (same as fx.py)
        double[] wet = new double[n];
        int[] cd = {1557, 1617, 1491, 1422};
        double[] cf = {0.80, 0.79, 0.78, 0.77};
        for (int c = 0; c < 4; c++) {
            double[] buf = new double[cd[c]];
            int k = 0;
            double lpv = 0;
            for (int i = 0; i < n; i++) {
                double out = buf[k];
                lpv = out * 0.75 + lpv * 0.25;
                buf[k] = dry[i] + lpv * cf[c];
                k = k + 1 < cd[c] ? k + 1 : 0;
                wet[i] += out * 0.25;
            }
        }
        for (int dl : new int[]{225, 556}) {
            double[] buf = new double[dl];
            int k = 0;
            for (int i = 0; i < n; i++) {
                double bo = buf[k], x = wet[i];
                double y = -0.5 * x + bo;
                buf[k] = x + 0.5 * y;
                k = k + 1 < dl ? k + 1 : 0;
                wet[i] = y;
            }
        }
        int len = n;
        double[] mix = new double[n];
        for (int i = 0; i < n; i++) mix[i] = dry[i] + wet[i] * send * 0.9;
        while (len > 1 && Math.abs(mix[len - 1]) < 1e-4) len--;   // trim trailing silence
        double[] cut = new double[len];
        System.arraycopy(mix, 0, cut, 0, len);
        return cut;
    }
}
