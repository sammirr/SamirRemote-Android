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
 * Encodes the phone screen with H.264 (SamirBeam 5.2).
 *
 * Bugs in 5.1 and their fixes:
 *  1) When the encoder failed once (Samsung handing the encoder to another app — camera, YouTube, Reels —,
 *     screen rotation, etc.) running became false and it NEVER restarted → "0 fps 0 KB/s" on the PC.
 *     Now alive() returns false and streamVideo() restarts the encoder automatically.
 *  2) Android 14+ doesn't allow a SECOND VirtualDisplay on the same MediaProjection (SecurityException).
 *     ScreenCapture had already created one, so H.264 never started. Now we "borrow" ScreenCapture's
 *     VirtualDisplay (resize + setSurface — that is allowed).
 *  3) When the screen didn't change the encoder produced nothing and the last frames got stuck inside it
 *     (the picture looked "frozen"). KEY_REPEAT_PREVIOUS_FRAME_AFTER repeats the last frame.
 *  4) On quality change the bitrate is changed without stopping the encoder (setBitrate).
 */
final class VideoEncoder implements PhoneHost.VideoSource {
    private static final long REPEAT_US = 250_000L;      // if the screen doesn't change, repeat the last frame every 250 ms

    private final Context ctx;
    private final MediaProjection mp;
    private final ScreenCapture cap;                     // may be null → old path (own VirtualDisplay)
    private final int dpi;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private MediaCodec codec;
    private Surface surface;
    private VirtualDisplay vd;                           // only when there's no ScreenCapture
    private HandlerThread thread;
    private Handler handler;
    private boolean borrowed;
    private byte[] config = new byte[0];
    private int w, h;
    private volatile boolean running;
    private volatile boolean failed;
    private final long[] crashes = new long[6];          // times of recent errors (for auto mode)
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

    /** Is the encoder running? false → it failed and must be restarted. */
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
                borrowed = true;                          // correct path for Android 14+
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
            HostPrefs.markH264Broken(ctx);                // auto mode: H.264 doesn't work on this phone → JPEG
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
                    config = new byte[info.size];         // SPS/PPS — prepended to key frames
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
            failed = true;                                // 5.1: running became false here and stayed that way forever
            running = false;
            long now = System.currentTimeMillis();
            crashes[crashIdx++ % crashes.length] = now;
            long oldest = crashes[crashIdx % crashes.length];
            if (crashIdx >= crashes.length && now - oldest < 60_000) {
                HostPrefs.markH264Broken(ctx);            // 6 crashes per minute — H.264 is unreliable on this phone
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

    /** Change the bitrate without stopping the encoder. */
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
        if (borrowed) {                                   // give the VirtualDisplay back to ScreenCapture (so JPEG mode works)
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
