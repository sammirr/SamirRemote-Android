package nxy.io.port2port;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Plays sound (Adpcm) coming from the remote phone on this phone. */
final class AudioOut {
    private final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<>(25);
    private volatile boolean alive = true;
    private int low = Integer.MAX_VALUE, fed;

    AudioOut() {
        Thread t = new Thread(this::loop, "audio-out");
        t.setDaemon(true);
        t.start();
    }

    void feed(byte[] pkt) {
        // After a pause in the network the late packets come all at once and the sound stayed half a second behind for ever.
        // If the queue never got short during a whole second, the oldest packets are thrown away once.
        low = Math.min(low, q.size());
        if (++fed >= 50) {
            if (low > 3) while (q.size() > 2) q.poll();
            low = Integer.MAX_VALUE;
            fed = 0;
        }
        if (!q.offer(pkt)) {          // drop old audio if latency builds up
            q.poll();
            q.offer(pkt);
        }
    }

    void close() {
        alive = false;
    }

    private void loop() {
        AudioTrack track = null;
        int rate = 0;
        int[] r = new int[1];
        try {
            while (alive) {
                byte[] pkt = q.poll(200, TimeUnit.MILLISECONDS);
                if (pkt == null) continue;
                short[] pcm = Adpcm.decode(pkt, r);
                if (track == null || r[0] != rate) {
                    if (track != null) track.release();
                    rate = r[0];
                    int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                            .setAudioFormat(new AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(rate)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                            .setBufferSizeInBytes(Math.max(min, rate / 5 * 2))
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                    track.play();
                }
                track.write(pcm, 0, pcm.length);
            }
        } catch (Exception ignored) {
        } finally {
            if (track != null) {
                try { track.stop(); } catch (Exception ignored) {}
                track.release();
            }
        }
    }
}
