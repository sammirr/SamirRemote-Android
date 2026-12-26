package nxy.io.port2port;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * This phone's screen as H.264 (16.5): the screen is drawn into a texture, and from there into the phone's own video chip.
 *
 * Why not straight into the encoder, as up to 16.4: then the display decides when a picture is encoded, 60–120 times a second, and an encoded
 * picture can't be left out any more. On a slow line they piled up, and the last one before the screen stands still could get lost. Now a
 * picture is encoded only when it can be sent, always the newest one, in any size.
 *
 * Everything except wake() runs on the stream thread: the drawing context belongs to it. Every failure is a RuntimeException for the caller
 * (PhoneHost.streamVideo), who starts the encoder again and in the end goes on with JPEG.
 */
final class VideoEncoder implements PhoneHost.VideoSource, ScreenCapture.Target {
    static final String MIME = "video/avc";
    /** Only for tests on an emulator, which has no video chip. */
    static boolean allowSoftware;

    private final Context ctx;
    private final ScreenCapture cap;
    private final MediaCodecInfo info;
    private final H264 wire = new H264();
    private volatile Runnable wake;

    // drawing
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ectx = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface idle = EGL14.EGL_NO_SURFACE, target = EGL14.EGL_NO_SURFACE;
    private int program, texture, aPos, uTex;
    private final FloatBuffer quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] matrix = new float[16];
    private volatile SurfaceTexture screenTex;
    private Surface screenSurface;
    private final AtomicInteger waiting = new AtomicInteger();       // pictures of the screen that arrived and weren't taken yet
    private boolean picture;                                         // the texture holds one
    private int texW, texH;                                          // size of the screen's pictures
    private volatile int before;                                     // pictures still waiting from before the screen turned
    private volatile long turnedAt;                                  // 0 = the picture has the size of the screen
    private volatile boolean newer;                                  // one has come since the screen turned

    // encoder
    private MediaCodec codec;
    private Surface input;
    private int w, h, bitrate;
    private long lastPts;
    private final ArrayDeque<Long> inside = new ArrayDeque<>();      // pictures the encoder has taken but not given back yet
    private final MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();

    /** null = this phone has no usable H.264 encoder. */
    static VideoEncoder create(Context c, ScreenCapture cap) {
        MediaCodecInfo i = cap == null ? null : find();
        return i == null ? null : new VideoEncoder(c, cap, i);
    }

    private VideoEncoder(Context ctx, ScreenCapture cap, MediaCodecInfo info) {
        this.ctx = ctx;
        this.cap = cap;
        this.info = info;
        quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
    }

    /** The first encoder in the phone's own order that is a chip: a program doing it would only make the phone hot. */
    private static MediaCodecInfo find() {
        for (MediaCodecInfo i : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            try {
                if (!i.isEncoder() || !allowSoftware && software(i)) continue;
                for (String t : i.getSupportedTypes()) {
                    if (!MIME.equalsIgnoreCase(t)) continue;
                    for (int f : i.getCapabilitiesForType(MIME).colorFormats)
                        if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) return i;
                }
            } catch (RuntimeException ignored) {                     // a broken entry in the phone's list
            }
        }
        return null;
    }

    private static boolean software(MediaCodecInfo i) {
        if (Build.VERSION.SDK_INT >= 29) return !i.isHardwareAccelerated();
        String n = i.getName().toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.") || n.contains("ffmpeg");
    }

    private MediaCodecInfo.VideoCapabilities caps() {
        return info.getCapabilitiesForType(MIME).getVideoCapabilities();
    }

    // ------------------------------------------------------------ what it can do

    /** The nearest size the encoder takes: multiples of 8 (many chips give a torn picture otherwise). A hair of stretching isn't visible. */
    @Override
    public int[] fit(int fw, int fh) {
        if (fitted == null || fitFor[0] != fw || fitFor[1] != fh) {
            fitted = find(fw, fh);
            fitFor = new int[]{fw, fh};
        }
        return fitted.clone();
    }

    private int[] fitted, fitFor;

    private int[] find(int fw, int fh) {
        int a = 8;
        try {
            MediaCodecInfo.VideoCapabilities c = caps();
            a = Math.max(a, Math.max(c.getWidthAlignment(), c.getHeightAlignment()));
            for (double k = 1; k > 0.3; k *= 0.85) {
                for (int al = a; al <= Math.max(a, 16); al *= 2) {
                    int x = round(fw * k, al), y = round(fh * k, al);
                    if (c.isSizeSupported(x, y)) return new int[]{x, y};
                }
            }
        } catch (RuntimeException ignored) {
        }
        return new int[]{round(fw, a), round(fh, a)};
    }

    private static int round(double v, int a) {
        return Math.max(a * 2, (int) Math.round(v / a) * a);
    }

    @Override
    public int maxFps(int sw, int sh) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.isLowRamDevice()) return 30;
            int[] s = fit(sw, sh);
            return caps().areSizeAndRateSupported(s[0], s[1], 60) ? 60 : 30;
        } catch (RuntimeException e) {
            return 30;
        }
    }

    // ------------------------------------------------------------ pictures of the screen

    @Override
    public void wake(Runnable r) {
        wake = r;
    }

    @Override
    public boolean fresh() {
        return waiting.get() > 0;
    }

    /** ScreenCapture: the screen turned. */
    @Override
    public void resized(int cw, int ch) {
        SurfaceTexture t = screenTex;
        if (t != null) t.setDefaultBufferSize(cw, ch);
        boolean turned = texW != 0 && texW > texH != cw > ch;
        texW = cw;
        texH = ch;
        if (turned) {
            before = waiting.get();
            newer = false;
            turnedAt = System.nanoTime();                            // last: from here on draw() looks at the others
        }
    }

    /** No picture has come although one should have: ask the display again. */
    @Override
    public void again() {
        if (screenSurface != null) cap.borrow(screenSurface, this);
    }

    private static void gl(String what) {
        int e = GLES20.glGetError();
        if (e != GLES20.GL_NO_ERROR) throw new IllegalStateException(what + ": GL " + Integer.toHexString(e));
    }

    private static IllegalStateException egl(String what) {
        return new IllegalStateException(what + ": EGL " + Integer.toHexString(EGL14.eglGetError()));
    }

    private void openScreen() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, v, 0, v, 1)) throw egl("display");
        EGLConfig[] cs = new EGLConfig[1];
        int[] n = new int[1];
        int[] want = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        if (!EGL14.eglChooseConfig(dpy, want, 0, cs, 0, 1, n, 0) || n[0] < 1) throw egl("config");
        config = cs[0];
        ectx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (ectx == null || ectx == EGL14.EGL_NO_CONTEXT) throw egl("context");
        idle = EGL14.eglCreatePbufferSurface(dpy, config, new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        if (idle == null || idle == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, idle, idle, ectx)) throw egl("surface");

        int vs = shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 p; uniform mat4 m; varying vec2 t;"
                + "void main(){ gl_Position=vec4(p,0.,1.); t=(m*vec4(p*.5+.5,0.,1.)).xy; }");
        int fs = shader(GLES20.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float; varying highp vec2 t; uniform samplerExternalOES s;"
                + "void main(){ gl_FragColor=vec4(texture2D(s,t).rgb,1.); }");
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("program: " + GLES20.glGetProgramInfoLog(program));
        aPos = GLES20.glGetAttribLocation(program, "p");
        uTex = GLES20.glGetUniformLocation(program, "m");
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        texture = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        for (int p : new int[]{GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER})
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_LINEAR);
        for (int p : new int[]{GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T})
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, GLES20.GL_CLAMP_TO_EDGE);
        gl("texture");
        waiting.set(0);
        picture = false;
        texW = texH = 0;
        turnedAt = 0;
        SurfaceTexture st = new SurfaceTexture(texture);
        screenTex = st;
        int[] s = cap.size();
        if (s != null) st.setDefaultBufferSize(s[0], s[1]);
        st.setOnFrameAvailableListener(x -> {
            waiting.incrementAndGet();
            Runnable r = wake;
            if (r != null) r.run();
        }, cap.handler());
        screenSurface = new Surface(st);
        if (!cap.borrow(screenSurface, this)) throw new IllegalStateException("no display to borrow");
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    // ------------------------------------------------------------ encoder

    /** (Again) with this size. The first picture is a key picture. */
    @Override
    public void open(int width, int height, int fps, int bits) {
        closeCodec();
        if (screenSurface == null) openScreen();
        w = width;
        h = height;
        bitrate = bits;
        RuntimeException first = null;
        for (int attempt = 0; attempt < 2; attempt++) {              // the second time without the extras a strange encoder may refuse
            try {
                codec = MediaCodec.createByCodecName(info.getName());
                codec.configure(format(fps, attempt == 0), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                input = codec.createInputSurface();
                codec.start();
                target = EGL14.eglCreateWindowSurface(dpy, config, input, new int[]{EGL14.EGL_NONE}, 0);
                if (target == null || target == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, target, target, ectx)) throw egl("encoder surface");
                return;
            } catch (java.io.IOException | RuntimeException e) {
                closeCodec();
                if (first == null) first = e instanceof RuntimeException ? (RuntimeException) e : new IllegalStateException(e);
            }
        }
        throw first;
    }

    private MediaFormat format(int fps, boolean extras) {
        MediaFormat f = MediaFormat.createVideoFormat(MIME, w, h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 300);         // nothing gets lost on the way: key pictures come when they are asked for
        if (!extras) return f;
        MediaCodecInfo.EncoderCapabilities ec = info.getCapabilitiesForType(MIME).getEncoderCapabilities();
        if (ec.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
            f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        f.setInteger(MediaFormat.KEY_PRIORITY, 0);                   // real time
        f.setInteger("max-bframes", 0);
        if (Build.VERSION.SDK_INT >= 26) f.setInteger(MediaFormat.KEY_LATENCY, 1);
        return f;
    }

    /** Puts the newest picture of the screen into the encoder (or the same one again). false = there is none yet. */
    @Override
    public boolean draw(boolean key) {
        int come = waiting.getAndSet(0);
        for (int n = come; n > 0; n--) {                             // the older ones are left out
            screenTex.updateTexImage();
            picture = true;
        }
        if (!picture) return false;
        if (turnedAt != 0) {                                         // the tall picture squeezed into the wide one: better none for a moment
            newer |= come > before;
            before -= come;
            long since = (System.nanoTime() - turnedAt) / 1_000_000;                          // the first ones may still have the old shape
            if (since > 300 || newer && since > 100) turnedAt = 0;
            else if (w > h == texW > texH) return false;             // (until the encoder has the new size too, it goes on as before)
        }
        if (key) {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(b);
        }
        screenTex.getTransformMatrix(matrix);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(program);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        GLES20.glUniformMatrix4fv(uTex, 1, false, matrix, 0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        gl("draw");
        long pts = Math.max(lastPts + 1000, System.nanoTime() / 1000);
        lastPts = pts;
        EGLExt.eglPresentationTimeANDROID(dpy, target, pts * 1000);
        if (!EGL14.eglSwapBuffers(dpy, target)) throw egl("swap");
        inside.add(pts);
        return true;
    }

    @Override
    public int pending() {
        return inside.size();
    }

    private double lag;

    @Override
    public double lag() {
        return lag;
    }

    @Override
    public byte[] poll(boolean[] key, long timeoutMs) {
        long until = System.nanoTime() + timeoutMs * 1_000_000;
        while (true) {
            int i = codec.dequeueOutputBuffer(bi, Math.max(0, (until - System.nanoTime()) / 1000));
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return null;
            if (i < 0) continue;                                     // the format changed: look again
            byte[] d = null;
            try {
                ByteBuffer b = codec.getOutputBuffer(i);
                if (b != null && bi.size > 0) {
                    d = new byte[bi.size];
                    b.position(bi.offset);
                    b.get(d);
                }
            } finally {
                codec.releaseOutputBuffer(i, false);
            }
            boolean header = (bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (!header) while (!inside.isEmpty() && inside.peek() <= bi.presentationTimeUs) inside.poll();
            if (!header) lag = Math.max(0, System.nanoTime() / 1000 - bi.presentationTimeUs) / 1e6;
            byte[] out = d == null ? null : wire.prepare(d, key);    // the header alone gives null
            if (out != null) return out;
        }
    }

    @Override
    public void setBitrate(int bits) {
        if (codec == null || Math.abs(bits - bitrate) < bitrate / 20) return;
        bitrate = bits;
        Bundle b = new Bundle();
        b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bits);
        codec.setParameters(b);
    }

    @Override
    public void broken() {
        HostPrefs.markH264Broken(ctx);
    }

    private void closeCodec() {
        inside.clear();
        if (target != EGL14.EGL_NO_SURFACE && target != null) {
            EGL14.eglMakeCurrent(dpy, idle, idle, ectx);
            EGL14.eglDestroySurface(dpy, target);
        }
        target = EGL14.EGL_NO_SURFACE;
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try { c.stop(); } catch (RuntimeException ignored) {}
            try { c.release(); } catch (RuntimeException ignored) {}
        }
        if (input != null) input.release();
        input = null;
    }

    /** Gives the display back to ScreenCapture (JPEG). */
    @Override
    public void stop() {
        wake = null;
        try { closeCodec(); } catch (RuntimeException ignored) {}
        if (screenSurface != null) {
            cap.giveBack(this);
            screenSurface.release();
            screenSurface = null;
        }
        SurfaceTexture t = screenTex;
        screenTex = null;
        if (t != null) t.release();
        if (dpy != EGL14.EGL_NO_DISPLAY && dpy != null) {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (idle != EGL14.EGL_NO_SURFACE && idle != null) EGL14.eglDestroySurface(dpy, idle);
            if (ectx != EGL14.EGL_NO_CONTEXT && ectx != null) EGL14.eglDestroyContext(dpy, ectx);
            EGL14.eglReleaseThread();
            // no eglTerminate: the display is shared with the app's own windows
        }
        dpy = EGL14.EGL_NO_DISPLAY;
        idle = EGL14.EGL_NO_SURFACE;
        ectx = EGL14.EGL_NO_CONTEXT;
    }
}
