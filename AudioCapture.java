package az.samir.remote;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;

import java.util.function.Consumer;

/**
 * Captures sound playing on the phone (video, music, games) — Android 10+.
 * Android doesn't allow call audio. Sound is compressed 4x with ADPCM and sent (~16 KB/s).
 */
final class AudioCapture {
    static final int RATE = 32000;
    private static final int FRAME = RATE / 50;          // 20 ms

    private final MediaProjection mp;
    private final Consumer<byte[]> sink;
    private volatile boolean running;
    private volatile Thread thread;
    volatile String error;

    AudioCapture(MediaProjection mp, Consumer<byte[]> sink) {
        this.mp = mp;
        this.sink = sink;
    }

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    synchronized void start() {
        if (running || !supported()) return;
        running = true;
        thread = new Thread(this::loop, "audio-capture");
        thread.start();
    }

    synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
    }

    @SuppressLint({"MissingPermission", "NewApi"})
    private void loop() {
        AudioRecord rec = null;
        try {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(min, FRAME * 2 * 8))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            rec.startRecording();
            Adpcm enc = new Adpcm();
            short[] buf = new short[FRAME];
            while (running && thread == Thread.currentThread()) {      // stop + start quickly: only the newest thread goes on
                int n = rec.read(buf, 0, FRAME);
                if (n <= 0) {
                    if (n < 0) break;
                    continue;
                }
                sink.accept(enc.encode(buf, n, RATE));
            }
        } catch (Exception e) {
            error = e.getMessage();
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Exception ignored) {}
                rec.release();
            }
            synchronized (this) {
                if (thread == Thread.currentThread()) {               // the old thread must not switch off the new one
                    running = false;
                    thread = null;
                }
            }
        }
    }
}
