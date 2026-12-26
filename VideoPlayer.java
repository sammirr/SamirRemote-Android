package nxy.io.port2port;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;
import android.view.TextureView;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 15.9: shows a computer's H.264 screen. The phone's own decoder draws straight into a TextureView that lies UNDER
 * RemoteView: RemoteView goes on handling touches, zoom and the cursor, and tells us where the picture belongs.
 *
 * Everything can go wrong with decoders of cheap phones → every problem is an exception for the caller, who asks for a new
 * key frame and, the third time, for JPEG. If not one picture came out, that is remembered for a week.
 */
final class VideoPlayer implements TextureView.SurfaceTextureListener {
    private static final long BROKEN_FOR = 7L * 24 * 3600 * 1000;

    private final TextureView tex;
    private final Runnable needKey;                 // the surface appeared: the stream must start again with a key frame
    private final Object lock = new Object();
    private Surface surface;
    private MediaCodec codec;
    private int w, h, fed, shown;
    private long pts, openedAt;

    VideoPlayer(TextureView tex, Runnable needKey) {
        this.tex = tex;
        this.needKey = needKey;
        tex.setSurfaceTextureListener(this);
    }

    // ------------------------------------------------------------ does H.264 work on this phone?
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("video", Context.MODE_PRIVATE);
    }

    static boolean usable(Context c) {
        // "…2": up to 16.2 the mark was also set by a good decoder that failed three times in hours; those old marks no longer count
        long t = prefs(c).getLong("dec_broken_at2", 0);
        long ago = System.currentTimeMillis() - t;
        return t == 0 || ago < 0 || ago > BROKEN_FOR;
    }

    static void markBroken(Context c) {
        prefs(c).edit().putLong("dec_broken_at2", System.currentTimeMillis()).apply();
    }

    // ------------------------------------------------------------ pictures (network thread)

    /** One access unit. true = a picture reached the screen. false = nothing to show yet (no surface, no key frame, decoder warming up). */
    boolean feed(int fw, int fh, boolean key, byte[] d, int off, int len) throws IOException {
        synchronized (lock) {
            if (surface == null) return false;
            try {
                if (codec != null && (fw != w || fh != h)) closeCodec();
                if (codec == null) {
                    if (!key) return false;
                    open(fw, fh, d, off, len);
                }
                int out = drain(0);
                long until = System.nanoTime() + 700_000_000L;
                int in;
                while ((in = codec.dequeueInputBuffer(5_000)) < 0) {
                    out += drain(0);
                    if (System.nanoTime() > until) throw new IOException("decoder doesn't take pictures");
                }
                ByteBuffer b = codec.getInputBuffer(in);
                if (b == null || b.capacity() < len) throw new IOException("picture too big for the decoder: " + len);
                b.clear();
                b.put(d, off, len);
                pts += 16_666;
                codec.queueInputBuffer(in, 0, len, pts, key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                fed++;
                // give it a moment: usually the picture is ready within a few ms and is shown now, not with the next one
                out += drain(12_000);
                return out > 0;
            } catch (RuntimeException e) {                  // IllegalStateException / CodecException
                closeCodec();
                throw new IOException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
            } catch (IOException e) {
                closeCodec();
                throw e;
            }
        }
    }

    /**
     * Once a second, also when the remote screen stands still: puts up a last picture the decoder finished late.
     * true = that brought the first picture. Throws when nothing has come out for 3 seconds.
     */
    boolean check() throws IOException {
        synchronized (lock) {
            if (codec == null || surface == null) return false;
            boolean first = shown == 0;
            try {
                drain(0);
            } catch (RuntimeException e) {
                closeCodec();
                throw new IOException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
            }
            if (shown == 0 && fed > 0 && android.os.SystemClock.elapsedRealtime() - openedAt > 3000) {
                closeCodec();
                throw new IOException("the decoder gives no picture");
            }
            return first && shown > 0;
        }
    }

    int width() { return w; }

    int height() { return h; }

    private void open(int fw, int fh, byte[] d, int off, int len) throws IOException {
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", fw, fh);
        byte[] sps = nal(d, off, len, 7), pps = nal(d, off, len, 8);
        if (sps == null || pps == null) throw new IOException("key frame without a header");
        f.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
        f.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(1 << 20, fw * fh));
        f.setInteger(MediaFormat.KEY_PRIORITY, 0);              // real time
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        MediaCodec c = MediaCodec.createDecoderByType("video/avc");
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    if (c.getCodecInfo().getCapabilitiesForType("video/avc")
                            .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))
                        f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                } catch (RuntimeException ignored) {
                }
            }
            c.configure(f, surface, null, 0);
            c.start();
        } catch (RuntimeException e) {
            c.release();
            throw e;
        }
        codec = c;
        w = fw;
        h = fh;
        fed = shown = 0;
        openedAt = android.os.SystemClock.elapsedRealtime();
    }

    private int drain(long waitUs) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int n = 0;
        while (true) {
            int i = codec.dequeueOutputBuffer(info, waitUs);
            if (i >= 0) {
                codec.releaseOutputBuffer(i, true);
                n++;
                shown++;
                waitUs = 0;
            } else if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return n;
            // INFO_OUTPUT_FORMAT_CHANGED / BUFFERS_CHANGED: look again
        }
    }

    /** The NAL unit of that type with a 4-byte start code, or null. Only looks at the headers in front of the picture. */
    static byte[] nal(byte[] d, int off, int len, int type) {
        int end = off + len;
        int start = -1;
        for (int i = off; i + 3 < end; i++) {
            if (d[i] != 0 || d[i + 1] != 0 || d[i + 2] != 1) continue;
            if (start >= 0) return cut(d, start, i);
            int t = d[i + 3] & 31;
            if (t == type) start = i + 3;
            else if (t == 1 || t == 5) return null;             // the picture itself begins
            i += 2;
        }
        return start >= 0 ? cut(d, start, end) : null;
    }

    private static byte[] cut(byte[] d, int from, int to) {
        while (to > from && d[to - 1] == 0) to--;               // the zeros of the next start code
        byte[] r = new byte[4 + to - from];
        r[3] = 1;
        System.arraycopy(d, from, r, 4, to - from);
        return r;
    }

    private void closeCodec() {
        MediaCodec c = codec;
        codec = null;
        if (c == null) return;
        try { c.stop(); } catch (RuntimeException ignored) {}
        try { c.release(); } catch (RuntimeException ignored) {}
    }

    /** A new connection or the end of this one: the next picture must be a key frame. */
    void reset() {
        synchronized (lock) {
            closeCodec();
        }
    }

    // ------------------------------------------------------------ surface (UI thread)

    /** Where RemoteView wants the picture, in pixels of the view. */
    void place(float x, float y, float pw, float ph) {
        int vw = tex.getWidth(), vh = tex.getHeight();
        if (vw == 0 || vh == 0) return;
        Matrix m = new Matrix();
        m.setScale(pw / vw, ph / vh);
        m.postTranslate(x, y);
        tex.setTransform(m);
        tex.invalidate();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
        synchronized (lock) {
            surface = new Surface(st);
        }
        needKey.run();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        synchronized (lock) {
            closeCodec();
            if (surface != null) surface.release();
            surface = null;
        }
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {
    }
}
