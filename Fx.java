package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** 5.6: açılış / qoşulma səsləri. Səslər kodun içində sintez olunur (fayl yoxdur).
 *  Telefon səssiz və ya titrəmə rejimindədirsə səs çalınmır. Titrəmə yoxdur. */
final class Fx {
    static final int OPEN = 0, TICK = 1, CONNECTED = 2, LOST = 3, INCOMING = 4, BYE = 5;

    private static final int RATE = 22050;
    private static final short[][] cache = new short[6][];
    private static long lastTick;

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

    /** Səsi arxa thread-də çalır; heç vaxt xəta atmır. */
    static void play(Context ctx, int which) {
        if (ctx == null) return;
        final Context c = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            if (!soundsOn(c)) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;
            if (which == TICK) {                      // radar tıqqıltısı tez-tez təkrarlanmasın
                long now = System.currentTimeMillis();
                if (now - lastTick < 500) return;
                lastTick = now;
            }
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

    private static synchronized short[] pcm(int which) {
        if (cache[which] != null) return cache[which];
        float[] buf;
        switch (which) {
            case OPEN:          // yüksələn yumşaq 3 not: Do – Sol – Do
                buf = new float[(int) (RATE * 1.4)];
                add(buf, 523.25, 0.00, 0.50, false, 0.30, 0);
                add(buf, 783.99, 0.18, 0.70, false, 0.30, 0);
                add(buf, 1046.5, 0.40, 0.90, true, 0.16, 0);
                break;
            case TICK:          // radar tıqqıltısı
                buf = new float[(int) (RATE * 0.12)];
                add(buf, 880, 0, 0.08, false, 0.14, 0);
                break;
            case CONNECTED:     // qoşuldu: Do – Mi – Sol arpejio
            case INCOMING:
                buf = new float[(int) (RATE * 0.95)];
                add(buf, 523.25, 0.00, 0.25, true, 0.26, 0);
                add(buf, 659.25, 0.12, 0.25, true, 0.26, 0);
                add(buf, 783.99, 0.24, 0.60, true, 0.30, 0);
                break;
            case LOST:          // qopdu: enən iki not
            case BYE:
            default:
                buf = new float[(int) (RATE * 0.85)];
                add(buf, 659.25, 0.00, 0.25, false, 0.30, 600);
                add(buf, 440.00, 0.18, 0.55, false, 0.30, 330);
                break;
        }
        float peak = 0f;
        for (float v : buf) peak = Math.max(peak, Math.abs(v));
        float target = which == TICK ? 0.35f : 0.85f;      // hamısı eyni ucalıqda, tıq daha yumşaq
        float k = peak > 0f ? target / peak : 1f;
        short[] out = new short[buf.length];
        for (int i = 0; i < buf.length; i++) out[i] = (short) (buf[i] * k * 32767);
        cache[which] = out;
        return out;
    }

    /** Bir not: 15 ms yumşaq başlanğıc, eksponensial sönmə; f2>0 olarsa tezlik sürüşür. */
    private static void add(float[] buf, double f, double t0, double dur, boolean tri, double amp, double f2) {
        int s0 = (int) (t0 * RATE), n = (int) (dur * RATE);
        double phase = 0;
        for (int i = 0; i < n && s0 + i < buf.length; i++) {
            double x = (double) i / n;
            double freq = f2 > 0 ? f * Math.pow(f2 / f, x) : f;
            phase += 2 * Math.PI * freq / RATE;
            double w = tri ? (2 / Math.PI) * Math.asin(Math.sin(phase)) : Math.sin(phase);
            double att = Math.min(1.0, i / (0.015 * RATE));
            double env = att * Math.exp(-5.0 * x);
            buf[s0 + i] += (float) (w * env * amp);
        }
    }
}
