package az.samir.remote;

import android.content.Context;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.ByteArrayOutputStream;

/**
 * Telefon ekranını H.264 ilə kodlayır (SamirBeam 5.2).
 *
 * 5.1-dəki xətalar və düzəlişlər:
 *  1) Kodlayıcı bir dəfə xəta verəndə (Samsung kodlayıcını başqa tətbiqə — kamera, YouTube, Reels — verəndə,
 *     ekran fırlananda və s.) running=false olurdu və BİR DAHA başlamırdı → PC-də "0 kadr/san 0 KB/s".
 *     İndi alive() false qaytarır, streamVideo() kodlayıcını avtomatik yenidən başladır.
 *  2) Android 14+ eyni MediaProjection-da İKİNCİ VirtualDisplay-ə icazə vermir (SecurityException).
 *     ScreenCapture artıq birini yaradıb, ona görə H.264 heç işə düşmürdü. İndi ScreenCapture-un
 *     VirtualDisplay-ini "borc" götürürük (resize + setSurface — buna icazə var).
 *  3) Ekran dəyişməyəndə kodlayıcı heç nə çıxarmırdı, son kadrlar kodlayıcının içində ilişib qalırdı
 *     (görüntü "donmuş" görünürdü). KEY_REPEAT_PREVIOUS_FRAME_AFTER ilə son kadr təkrarlanır.
 *  4) Keyfiyyət dəyişəndə bitreyt kodlayıcını söndürmədən dəyişir (setBitrate).
 */
final class VideoEncoder implements PhoneHost.VideoSource {
    private static final long REPEAT_US = 250_000L;      // ekran dəyişməsə 250 ms-dən bir son kadrı təkrarla

    private final Context ctx;
    private final MediaProjection mp;
    private final ScreenCapture cap;                     // null ola bilər → köhnə yol (öz VirtualDisplay-i)
    private final int dpi;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private MediaCodec codec;
    private Surface surface;
    private VirtualDisplay vd;                           // yalnız ScreenCapture olmayanda
    private HandlerThread thread;
    private Handler handler;
    private boolean borrowed;
    private byte[] config = new byte[0];
    private int w, h;
    private volatile boolean running;
    private volatile boolean failed;
    private final long[] crashes = new long[6];          // son xətaların vaxtı (avto rejim üçün)
    private int crashIdx;

    VideoEncoder(Context ctx, MediaProjection mp) {
        this(ctx, mp, null);
    }

    VideoEncoder(Context ctx, MediaProjection mp, ScreenCapture cap) {
        this.ctx = ctx;
        this.mp = mp;
        this.cap = cap;
        this.dpi = ctx.getResources().getDisplayMetrics().densityDpi;
    }

    /** Kodlayıcı işləyirmi? false → xəta verib, yenidən başlatmaq lazımdır. */
    boolean alive() {
        return running && !failed && codec != null;
    }

    @Override
    public synchronized boolean start(int width, int height, int fps, int bitrate) {
        stop();
        w = Math.max(2, width & ~1);
        h = Math.max(2, height & ~1);
        config = new byte[0];
        failed = false;
        try {
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(1, fps));
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            f.setInteger("bitrate-mode", MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            f.setInteger("max-bframes", 0);
            f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_US);
            codec = MediaCodec.createEncoderByType("video/avc");
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
            codec.start();
            if (cap != null && cap.borrow(surface, w, h)) {
                borrowed = true;                          // Android 14+ üçün düzgün yol
            } else {
                thread = new HandlerThread("venc-vd");
                thread.start();
                handler = new Handler(thread.getLooper());
                vd = mp.createVirtualDisplay("SamirH264", w, h, dpi, 16 /* AUTO_MIRROR */,
                        surface, null, handler);
            }
            running = true;
            return true;
        } catch (Exception e) {
            stop();
            HostPrefs.markH264Broken(ctx);                // avto rejim: bu telefonda H.264 alınmır → JPEG
            return false;
        }
    }

    @Override
    public byte[] poll(boolean[] key, long timeoutMs) {
        MediaCodec c = codec;
        if (!running || c == null) return null;
        try {
            int idx = c.dequeueOutputBuffer(info, timeoutMs * 1000);
            if (idx < 0) return null;                     // TRY_AGAIN / FORMAT_CHANGED
            byte[] out = null;
            java.nio.ByteBuffer buf = c.getOutputBuffer(idx);
            if (buf != null && info.size > 0) {
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    config = new byte[info.size];         // SPS/PPS — açar kadrların önünə qoyulur
                    buf.get(config);
                } else {
                    boolean kf = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    byte[] data = new byte[info.size];
                    buf.get(data);
                    if (kf && config.length > 0) {
                        ByteArrayOutputStream bo = new ByteArrayOutputStream(config.length + data.length);
                        bo.write(config, 0, config.length);
                        bo.write(data, 0, data.length);
                        out = bo.toByteArray();
                    } else {
                        out = data;
                    }
                    key[0] = kf;
                }
            }
            c.releaseOutputBuffer(idx, false);
            return out;
        } catch (Exception e) {
            failed = true;                                // 5.1: burada running=false olub əbədi qalırdı
            running = false;
            long now = System.currentTimeMillis();
            crashes[crashIdx++ % crashes.length] = now;
            long oldest = crashes[crashIdx % crashes.length];
            if (crashIdx >= crashes.length && now - oldest < 60_000) {
                HostPrefs.markH264Broken(ctx);            // dəqiqədə 6 çöküş — bu telefonda H.264 etibarsızdır
            }
            return null;
        }
    }

    @Override
    public void requestKeyframe() {
        MediaCodec c = codec;
        if (c == null) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            c.setParameters(b);
        } catch (Exception ignored) {
        }
    }

    /** Bitreyti kodlayıcını söndürmədən dəyiş. */
    void setBitrate(int bitrate) {
        MediaCodec c = codec;
        if (c == null) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate);
            c.setParameters(b);
        } catch (Exception ignored) {
        }
    }

    @Override
    public int[] size() {
        return new int[]{w, h};
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (borrowed) {                                   // VirtualDisplay-i ScreenCapture-a qaytar (JPEG rejimi işləsin)
            borrowed = false;
            try {
                cap.giveBack();
            } catch (Exception ignored) {
            }
        }
        if (vd != null) {
            try {
                vd.release();
            } catch (Exception ignored) {
            }
            vd = null;
        }
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
        if (surface != null) {
            try {
                surface.release();
            } catch (Exception ignored) {
            }
            surface = null;
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }
}
