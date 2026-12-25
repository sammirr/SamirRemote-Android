package az.samir.remote;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** 18.0: the opening is a short film (res/raw/splash.mp4, without sound — the sound is Fx.OPEN); its last picture is
 *  drawable/splash_still. The film fills the screen; on wide or short screens it is made smaller until the globe and the
 *  three lines of text fit, and its edges melt into the background.
 *  The film can't be played (broken decoder, very slow phone) or animations are off → the still picture. */
final class SplashView extends FrameLayout implements TextureView.SurfaceTextureListener {
    static final int BACK = 0xFF020908;                       // the first frame; the same as @color/splash_bg
    private static final int VW = 864, VH = 1920;
    private static final float L0 = 90, T0 = 470, R0 = 790, B0 = 1600;     // what must never be cut off, in the film's own pixels
    private static final int STILL_MS = 1200, FIRST_MS = 700, MORE_MS = 1000, NO_SURFACE_MS = 1500, FILM_MS = 4334;

    private final Runnable sound, end;
    private final Edges edges;
    private TextureView film;
    private ImageView still;
    private MediaPlayer player;
    private Surface surface;
    private boolean prepared, running, visible, over, sounded, waited;
    private final int[] bars = new int[4];
    private final float[] at = new float[3];                  // where the film is now: left, top, scale

    private final Runnable noFilm = this::late, finish = this::done;

    /** sound: called once, together with the pictures. end: the opening is over. */
    SplashView(Context c, boolean moving, Runnable sound, Runnable end) {
        super(c);
        this.sound = sound;
        this.end = end;
        setBackgroundColor(BACK);
        setContentDescription("port2port");
        edges = new Edges(c);
        if (moving) {
            film = new TextureView(c);
            film.setSurfaceTextureListener(this);
            addView(film);
            open();
        } else {
            edges.covered = false;
        }
        addView(edges, new LayoutParams(-1, -1));
        if (moving) postDelayed(noFilm, NO_SURFACE_MS);
        else showStill();
    }

    // ---------------------------------------------------------------- the film
    private void open() {
        try {
            player = new MediaPlayer();
            try (AssetFileDescriptor fd = getResources().openRawResourceFd(TestActivity.broken ? R.raw.broken : R.raw.splash)) {
                player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            }
            player.setVolume(0, 0);
            player.setOnPreparedListener(p -> {
                prepared = true;
                play();
            });
            player.setOnErrorListener((p, what, extra) -> {
                showStill();
                return true;                                  // no "completed" after an error
            });
            player.setOnCompletionListener(p -> done());
            player.prepareAsync();
        } catch (Exception e) {
            removeCallbacks(noFilm);
            post(noFilm);
        }
    }

    private void play() {
        android.util.Log.i("SBTEST", "play? prepared " + prepared + " surface " + (surface != null)); if (TestActivity.slow) return;
        if (over || running || !prepared || surface == null || player == null) return;
        try {
            player.start();
            running = true;
        } catch (IllegalStateException e) {
            showStill();
        }
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) {
        if (over || player == null) return;
        try {
            surface = new Surface(t);
            player.setSurface(surface);
        } catch (Exception e) {
            showStill();
            return;
        }
        removeCallbacks(noFilm);
        postDelayed(noFilm, FIRST_MS);
        play();
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture t) {   // a frame is on the screen
        if (visible || !running || over) return;
        visible = true; android.util.Log.i("SBTEST", "first frame");
        startSound();
        removeCallbacks(noFilm);
        edges.covered = false;
        edges.invalidate();
        postDelayed(finish, FILM_MS + 1000);                  // a decoder that never says "completed"
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
        close();
        return true;
    }

    /** No picture yet. Already playing (a slow phone starts its decoder) → a little more time: the screen looks like the first,
     *  nearly black pictures of the film anyway. */
    private void late() {
        if (running && !visible && !waited && !over) {
            waited = true;
            postDelayed(noFilm, MORE_MS);
        } else showStill();
    }

    private void startSound() {
        if (sounded) return;
        sounded = true;
        sound.run();
    }

    // ---------------------------------------------------------------- the still picture
    private void showStill() {
        if (over || still != null) return; android.util.Log.i("SBTEST", "STILL " + waited);
        removeCallbacks(noFilm);
        removeCallbacks(finish);
        close();
        still = new ImageView(getContext());
        try {
            Bitmap b = BitmapFactory.decodeResource(getResources(), R.drawable.splash_still);
            still.setImageBitmap(b);
            still.setScaleType(ImageView.ScaleType.FIT_XY);
        } catch (Throwable ignored) {                         // no memory: the plain background, then the program
        }
        addView(still, indexOfChild(edges));                  // over the film, under the soft edges
        edges.covered = false;
        edges.invalidate();
        startSound();
        postDelayed(finish, STILL_MS);
    }

    private void done() {
        if (over) return; android.util.Log.i("SBTEST", "done");
        stop();
        end.run();
    }

    /** Nothing more happens here; the last picture stays. */
    void stop() {
        over = true;
        removeCallbacks(noFilm);
        removeCallbacks(finish);
        close();
    }

    private void close() {
        final MediaPlayer p = player;
        final Surface s = surface;
        player = null;
        surface = null;
        prepared = running = false;
        if (p == null) return;
        p.setOnPreparedListener(null);
        p.setOnErrorListener(null);
        p.setOnCompletionListener(null);
        new Thread(() -> {                                    // takes up to 0.1 s on slow phones
            try { p.release(); } catch (Exception ignored) { }
            if (s != null) s.release();
        }, "splash-close").start();
    }

    // ---------------------------------------------------------------- place on the screen
    /** {left, top, scale} of the film on a w x h screen: it fills the screen as long as nothing important is cut off or
     *  under a system bar (l, t, r, b: their widths — tablets have a whole row of apps at the bottom). */
    static void place(float w, float h, float l, float t, float r, float b, float[] out) {
        float s = Math.min(Math.max(w / VW, h / VH), Math.min((w - l - r) / (R0 - L0), (h - t - b) / (B0 - T0)));
        float x = (w - VW * s) / 2, y = (h - VH * s) / 2;
        x = Math.max(l - L0 * s, Math.min(w - r - R0 * s, x));
        y = Math.max(t - T0 * s, Math.min(h - b - B0 * s, y));
        out[0] = x;
        out[1] = y;
        out[2] = s;
    }

    @Override
    @SuppressWarnings("deprecation")
    public WindowInsets onApplyWindowInsets(WindowInsets i) {
        bars[0] = i.getSystemWindowInsetLeft();
        bars[1] = i.getSystemWindowInsetTop();
        bars[2] = i.getSystemWindowInsetRight();
        bars[3] = i.getSystemWindowInsetBottom();
        requestLayout();
        return i;
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        place(r - l, b - t, bars[0], bars[1], bars[2], bars[3], at);
        int x = Math.round(at[0]), y = Math.round(at[1]), w = Math.round(VW * at[2]), h = Math.round(VH * at[2]);
        for (View v : new View[]{film, still}) {
            if (v == null) continue;
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            v.layout(x, y, x + w, y + h);
        }
        edges.set(x, y, w, h, at[2]);
    }

    /** Covers the film until its first frame is there; afterwards only its edges melt into the background where they are visible. */
    private static final class Edges extends View {
        boolean covered = true;
        private final Paint p = new Paint();
        private final Shader[] sh = new Shader[4];
        private int x, y, w, h;
        private float dx, dy;

        Edges(Context c) { super(c); }

        void set(int x, int y, int w, int h, float s) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            dx = L0 * s;
            dy = 300 * s;
            sh[0] = grad(x, 0, x + dx, 0);
            sh[1] = grad(x + w, 0, x + w - dx, 0);
            sh[2] = grad(0, y, 0, y + dy);
            sh[3] = grad(0, y + h, 0, y + h - dy);
            invalidate();
        }

        private static Shader grad(float x0, float y0, float x1, float y1) {
            int c = BACK & 0xFFFFFF;                          // eased: no visible line where it ends
            return new LinearGradient(x0, y0, x1, y1, new int[]{BACK, c | 0xC8000000, c | 0x50000000, c | 0x14000000, c},
                    new float[]{0, 0.25f, 0.55f, 0.8f, 1}, Shader.TileMode.CLAMP);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (covered) {
                c.drawColor(BACK);
                return;
            }
            if (x > 0) side(c, 0, x - 1, 0, x + dx, getHeight());
            if (x + w < getWidth()) side(c, 1, x + w - dx, 0, x + w + 1, getHeight());
            if (y > 0) side(c, 2, 0, y - 1, getWidth(), y + dy);
            if (y + h < getHeight()) side(c, 3, 0, y + h - dy, getWidth(), y + h + 1);
        }

        private void side(Canvas c, int i, float l, float t, float r, float b) {
            p.setShader(sh[i]);
            c.drawRect(l, t, r, b, p);
        }
    }
}
