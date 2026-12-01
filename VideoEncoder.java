package az.samir.remote;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Telefon ekranını H.264-ə çevirir (MediaCodec donanım kodlayıcısı).
 * MediaProjection → VirtualDisplay → kodlayıcı Surface → Annex-B access unit-lər.
 * PhoneHost.VideoSource interfeysini həyata keçirir.
 */
final class VideoEncoder implements PhoneHost.VideoSource {
    private final Context ctx;
    private final MediaProjection mp;
    private final int dpi;

    private MediaCodec codec;
    private Surface surface;
    private VirtualDisplay vd;
    private HandlerThread thread;
    private Handler handler;
    private int w, h;
    private byte[] config = new byte[0];   // SPS+PPS
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private volatile boolean running;

    VideoEncoder(Context ctx, MediaProjection mp) {
        this.ctx = ctx;
        this.mp = mp;
        this.dpi = ctx.getResources().getDisplayMetrics().densityDpi;
    }

    @Override
    public boolean start(int maxW, int maxH, int fps, int bitrate) {
        try {
            w = Math.max(2, maxW & ~1);
            h = Math.max(2, maxH & ~1);
            MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", w, h);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(1, fps));
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            if (Build.VERSION.SDK_INT >= 21) {
                fmt.setInteger(MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            }
            if (Build.VERSION.SDK_INT >= 23) {
                fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);   // aşağı gecikmə üçün B-kadr yox
            }
            codec = MediaCodec.createEncoderByType("video/avc");
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
            codec.start();

            thread = new HandlerThread("venc-vd");
            thread.start();
            handler = new Handler(thread.getLooper());
            vd = mp.createVirtualDisplay("SamirH264", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler);
            running = true;
            return true;
        } catch (Throwable t) {
            stop();
            return false;
        }
    }

    @Override
    public int[] size() {
        return new int[]{w, h};
    }

    @Override
    public byte[] poll(boolean[] keyframeOut, long timeoutMs) {
        if (!running || codec == null) return null;
        try {
            int idx = codec.dequeueOutputBuffer(info, timeoutMs * 1000);
            if (idx < 0) return null;                       // TRY_AGAIN / format changed
            ByteBuffer buf = Build.VERSION.SDK_INT >= 21 ? codec.getOutputBuffer(idx)
                    : codec.getOutputBuffers()[idx];
            byte[] out = null;
            if (buf != null && info.size > 0) {
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    config = new byte[info.size];           // SPS+PPS — hər keyframe-ə əlavə edəcəyik
                    buf.get(config);
                } else {
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    byte[] data = new byte[info.size];
                    buf.get(data);
                    if (key && config.length > 0) {
                        ByteArrayOutputStream b = new ByteArrayOutputStream(config.length + data.length);
                        b.write(config, 0, config.length);
                        b.write(data, 0, data.length);
                        out = b.toByteArray();
                    } else {
                        out = data;
                    }
                    keyframeOut[0] = key;
                }
            }
            codec.releaseOutputBuffer(idx, false);
            return out;
        } catch (Throwable t) {
            running = false;
            return null;
        }
    }

    @Override
    public void requestKeyframe() {
        try {
            if (codec != null && Build.VERSION.SDK_INT >= 19) {
                Bundle p = new Bundle();
                p.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                codec.setParameters(p);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void stop() {
        running = false;
        try { if (vd != null) vd.release(); } catch (Throwable ignored) {}
        vd = null;
        try { if (codec != null) codec.stop(); } catch (Throwable ignored) {}
        try { if (codec != null) codec.release(); } catch (Throwable ignored) {}
        codec = null;
        try { if (surface != null) surface.release(); } catch (Throwable ignored) {}
        surface = null;
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }
}
