package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;

/** 15.1: connection sounds — the "Nebula" set (assets/fx/nebula_*.mp3, the same sounds as on the computer).
 *  Every event has its own sound. When a new sound starts, the previous one fades out softly.
 *  Not played if the phone is in silent/vibrate mode. */
final class Fx {
    static final int OPEN = 0, TICK = 1, CONNECTED = 2, LOST = 3, INCOMING = 4, BYE = 5;   // TICK = connecting

    private static final String[] FILES = {"open", "connecting", "connected", "lost", "incoming", "bye"};
    private static final int FADE_STEPS = 10, FADE_STEP_MS = 35;
    private static final long MAX_MS = 8000;                 // safety limit, the longest sound is 4.4 s
    private static volatile int seq;                         // number of the newest sound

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
    static void play(Context ctx, int which) { play(ctx, which, -1); }

    /** percent >= 0: a test at this level, whatever is saved. */
    static void play(Context ctx, int which, int percent) {
        if (ctx == null || which < 0 || which >= FILES.length) return;
        final Context c = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final float vol;
        try {
            if (percent < 0 && !soundsOn(c)) return;
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;
            vol = (percent < 0 ? volume(c) : Math.min(100, percent)) / 100f;
        } catch (Exception e) {
            return;
        }
        if (vol <= 0f) return;
        final int me;
        synchronized (Fx.class) { me = ++seq; }
        new Thread(() -> playNow(c, FILES[which], vol, me), "fx").start();
    }

    private static void playNow(Context c, String name, float vol, int me) {
        MediaPlayer p = null;
        try {
            p = new MediaPlayer();
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            try (AssetFileDescriptor fd = c.getAssets().openFd("fx/nebula_" + name + ".mp3")) {
                p.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            }
            p.prepare();
            if (me != seq) return;                           // a newer sound has already started
            p.setVolume(vol, vol);
            long end = android.os.SystemClock.uptimeMillis() + Math.min(MAX_MS, p.getDuration() + 150L);
            p.start();
            while (android.os.SystemClock.uptimeMillis() < end) {
                Thread.sleep(FADE_STEP_MS);
                if (me != seq) {                             // a newer sound → fade this one out, no click
                    for (int i = FADE_STEPS - 1; i >= 0; i--) {
                        float v = vol * i / FADE_STEPS;
                        p.setVolume(v, v);
                        Thread.sleep(FADE_STEP_MS);
                    }
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (p != null) {
                try { p.release(); } catch (Exception ignored) { }
            }
        }
    }
}
