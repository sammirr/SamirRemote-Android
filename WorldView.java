package nxy.io.port2port;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 15.3: the "World" background of the main screen (the phone version of World.cs on the computer): the whole globe
 *  made of dots behind the cards, light beams between cities, and a light with silk strands behind the title.
 *  Every colour comes from the accent colour of the theme. Drawn with the normal (GPU) canvas in a few batches. */
final class WorldView extends View {
    // battery: 25 pictures per second while the person uses the screen, 15 when nothing was touched for a while
    private static final long FRAME_MS = 40, CALM_MS = 66, CALM_AFTER = 10000;
    private static final int LEVELS = 10;                    // dots are drawn in groups of equal brightness
    private static final int ARC = 30;

    private static final float[][] CITIES = {                // lon, lat — Baku is the first one (drawn brighter)
            {49.9f, 40.4f}, {29f, 41f}, {-0.1f, 51.5f}, {13.4f, 52.5f}, {55.3f, 25.2f}, {77.2f, 28.6f}, {37.6f, 55.7f}, {31.2f, 30f},
            {-3.7f, 40.4f}, {116.4f, 39.9f}, {139.7f, 35.7f}, {103.8f, 1.3f}, {-74f, 40.7f}, {36.8f, -1.3f}, {3.4f, 6.5f}, {76.9f, 43.2f},
            {10.7f, 59.9f}, {-46.6f, -23.5f}, {28f, -26.2f}, {72.9f, 19.1f},
    };
    private static final int[][] LINKS = {                   // Baku–London, Baku–Istanbul, Baku–Dubai, Istanbul–New York …
            {0, 2}, {0, 1}, {0, 4}, {1, 12}, {2, 12}, {4, 11}, {5, 9}, {9, 10}, {3, 6}, {8, 14}, {7, 13}, {15, 0}, {16, 0}, {0, 9},
            {4, 14}, {17, 14}, {13, 18}, {4, 19},
    };

    private static byte[] land;                              // 720 × 360, 1 bit per cell (Natural Earth, public domain)

    private final float dp;
    private final boolean light;
    private final int main, side, deep, hot;                 // colours without alpha
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), pts = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sky = new Paint(Paint.ANTI_ALIAS_FLAG), spot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG), glow2 = new Paint(Paint.ANTI_ALIAS_FLAG), silk = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix mx = new Matrix();
    private LinearGradient silkShader;
    private final RectF box = new RectF();

    private float[] dots = new float[0];                     // unit vectors xyz
    private final float[][] level = new float[LEVELS][];
    private final int[] levelN = new int[LEVELS];
    private final float[][] cities = new float[CITIES.length][];
    private final float[][] arcs = new float[LINKS.length][];
    private final float[][] faint = new float[3][LINKS.length * ARC * 4];
    private final float[] strand = new float[4 * 72];

    private float gx, gy, R, cr, sr, ct, st;                 // globe position and rotation of this frame
    private float px, py, pz;                                // result of proj()
    private float titleY = -1, titleW;
    private double time = 2;
    private long last;
    private float cost;                                      // average drawing time, ms
    private final List<Glass> glass = new ArrayList<>();
    private float lightX;
    private int builtW, builtH;                              // size the globe was prepared for

    private final Runnable step = this::step;
    private long touched = SystemClock.uptimeMillis(), saverAt;
    private boolean saver;
    private int frame;                                       // slow things are recalculated in every second picture
    private Shader rim;
    private boolean on = true;

    WorldView(Context c) {
        super(c);
        on = Fx.animOn(c);
        dp = getResources().getDisplayMetrics().density;
        light = (Color.red(Ui.BG) + Color.green(Ui.BG) + Color.blue(Ui.BG)) / 3 > 128;
        main = Ui.ACCENT;
        boolean warm = Color.red(main) > Color.green(main) && Color.green(main) > Color.blue(main) * 1.05f;   // orange: a small hue step, or it turns olive
        side = shift(main, warm ? -7 : -14, light ? 0f : 0.12f);
        deep = shift(main, warm ? 7 : 26, 0f);
        hot = light ? mix(main, 0xFF000000, 0.30f) : mix(main, 0xFFFFFFFF, 0.80f);
        pts.setStrokeCap(Paint.Cap.ROUND);
        line.setStyle(Paint.Style.STROKE);
        silk.setStyle(Paint.Style.STROKE);
        setBackgroundColor(Ui.BG);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < CITIES.length; i++) cities[i] = vec(CITIES[i][0], CITIES[i][1]);
        for (int i = 0; i < LINKS.length; i++) arcs[i] = arc(cities[LINKS[i][0]], cities[LINKS[i][1]]);
    }

    /** Where the title is on the screen (moves when the page scrolls): the light passes behind it. */
    void setTitle(float centerY, float rightX) {
        titleY = centerY;
        titleW = rightX;
    }

    /** Half-transparent card for this screen: the background shines through, the edge catches the light. */
    Glass glass(int color, float radiusDp, int stroke) {
        Glass g = new Glass(color, (light ? Math.max(18, radiusDp) : radiusDp) * dp, stroke);
        glass.add(g);
        return g;
    }

    void drop(Glass g) { glass.remove(g); }

    // ---------------------------------------------------------------- when to move
    /** 15.4: it stands still only when animations are switched off in Settings (or nobody can see the screen). It
     *  also moves in battery saver mode and while this phone is being controlled. */
    private boolean still() { return !on; }

    /** 15.5: the one switch (Settings → Appearance → Animations). Off = a plain background and solid cards. */
    void setOn(boolean value) {
        on = value;
        for (int i = 0; i < glass.size(); i++) glass.get(i).look();
        wake();
    }

    /** Fewer pictures (it still moves): nobody touched the screen for a while, battery saver is on, or the screen is being
     *  sent to someone (saves the connection). */
    private boolean calm(long now) {
        if (HostService.activeClient != null || now - touched > CALM_AFTER) return true;
        if (saverAt == 0 || now - saverAt > 5000) {               // a system call — not for every picture
            saverAt = now;
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            saver = pm != null && pm.isPowerSaveMode();
        }
        return saver;
    }

    /** The person touched the screen. */
    void touch() { touched = SystemClock.uptimeMillis(); }

    /** Next picture: move the clock and the light, then draw. */
    private void step() {
        removeCallbacks(step);
        if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE) {     // wake() starts it again
            last = 0;
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (still()) {                                            // setOn() starts it again
            last = 0;
            return;
        }
        if (last != 0) time += Math.min(200, now - last) / 1000.0;
        last = now;
        moveLight();
        invalidate();
        // slow phone → fewer pictures, so the screen itself stays smooth (but at least 14 per second)
        postDelayed(step, Math.max(calm(now) ? CALM_MS : FRAME_MS, Math.min(70, (long) (cost * 2.5f))));
    }

    private void moveLight() {
        double T = 7.5, u = time % (2 * T) / T;                   // the light goes to the end and back
        if (u > 1) u = 2 - u;
        u = u * u * (3 - 2 * u) * 0.35 + u * 0.65;
        lightX = (float) (getWidth() * (0.07 + 0.86 * u));
        if ((++frame & 1) == 0)
            for (int i = 0; i < glass.size(); i++) glass.get(i).lit(lightX);
    }

    @Override
    protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE) wake();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        wake();
    }

    /** Starts the movement (again). Called from every place where the screen can come back, and harmless when it already
     *  moves: some phones don't report a visibility change after another window or the lock screen. */
    void wake() {
        touch();
        removeCallbacks(step);
        post(step);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(step);
        super.onDetachedFromWindow();
    }

    // ---------------------------------------------------------------- colours
    private static int mix(int a, int b, float k) {
        return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * k), (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * k),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k));
    }

    private static int shift(int c, float deg, float white) {
        float[] h = new float[3];
        Color.colorToHSV(c, h);
        h[0] = ((h[0] + deg) % 360 + 360) % 360;
        return mix(Color.HSVToColor(h), 0xFFFFFFFF, white);
    }

    private static int alpha(int c, float a) {
        return (Math.max(0, Math.min(255, (int) (a * 255 + 0.5f))) << 24) | (c & 0xFFFFFF);
    }

    // ---------------------------------------------------------------- geometry
    private static float[] vec(double lon, double lat) {
        double a = Math.toRadians(lon), b = Math.toRadians(lat);
        return new float[]{(float) (Math.cos(b) * Math.sin(a)), (float) Math.sin(b), (float) (Math.cos(b) * Math.cos(a))};
    }

    private static float[] arc(float[] a, float[] b) {
        double om = Math.acos(Math.max(-1, Math.min(1, a[0] * b[0] + a[1] * b[1] + a[2] * b[2]))), so = Math.sin(om);
        float[] o = new float[(ARC + 1) * 3];
        for (int i = 0; i <= ARC; i++) {
            double u = i / (double) ARC, ka = Math.sin((1 - u) * om) / so, kb = Math.sin(u * om) / so;
            double up = 1 + 0.17 * Math.pow(om, 0.8) * Math.sin(u * Math.PI);
            for (int k = 0; k < 3; k++) o[i * 3 + k] = (float) ((ka * a[k] + kb * b[k]) * up);
        }
        return o;
    }

    private void loadLand() {
        if (land != null) return;
        byte[] b = new byte[32400];
        try (InputStream in = getContext().getAssets().open("world.bin")) {
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
        } catch (Exception ignored) { }                      // no file → a globe without land, never a crash
        land = b;
    }

    /** Evenly spread dots (golden-angle spiral), only over land. */
    private void makeDots(int n) {
        loadLand();
        float[] o = new float[n * 3];
        int k = 0;
        double ga = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < n; i++) {
            double s = 1 - 2 * (i + 0.5) / n, lon = Math.toDegrees(i * ga % (2 * Math.PI)), lat = Math.toDegrees(Math.asin(s));
            if (lon > 180) lon -= 360;
            int x = Math.max(0, Math.min(719, (int) ((lon + 180) * 2))), y = Math.max(0, Math.min(359, (int) ((90 - lat) * 2))), bit = y * 720 + x;
            if ((land[bit >> 3] >> (7 - (bit & 7)) & 1) == 0) continue;
            float[] v = vec(lon, lat);
            o[k++] = v[0];
            o[k++] = v[1];
            o[k++] = v[2];
        }
        dots = java.util.Arrays.copyOf(o, k);
        for (int i = 0; i < LEVELS; i++) level[i] = new float[k / 3 * 2];
    }

    private void proj(float x, float y, float z) {
        float x1 = x * cr - z * sr, z1 = x * sr + z * cr;
        px = gx + R * x1;
        py = gy - R * (y * ct - z1 * st);
        pz = y * st + z1 * ct;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w < 1 || h < 1) return;
        if (w == builtW && h <= builtH) return;                   // the keyboard opened: the globe stays where it was
        rim = null;                                               // everything below depends on the size
        builtW = w;
        builtH = h;
        R = Math.max(20 * dp, Math.min(w * 0.46f, h * 0.36f));
        gx = w * 0.5f;
        gy = h * 0.585f;
        double sp = 5.6 * dp;
        makeDots((int) Math.max(2000, Math.min(16000, 4 * Math.PI * R * R / (sp * sp))));

        // glow around the globe, thin inner light: one radial gradient from the middle to the end of the glow
        float g1 = 22 * dp, g3 = 38 * dp, end = R + g1 * 5;
        int n = 28;
        int[] c = new int[n + 1];
        float[] p = new float[n + 1];
        int inner = light ? main : mix(main, deep, 0.6f);
        for (int i = 0; i <= n; i++) {
            float from = R - g3 * 3.2f, r = i == 0 ? 0 : from + (end - from) * (i - 1) / (n - 1), d = r - R;
            p[i] = r / end;
            c[i] = i == 0 ? alpha(inner, light ? 0.10f : 0) : i == n ? alpha(main, 0) : d <= 0 ? alpha(inner, (light ? 0.10f : 0) + (light ? 0.14f : 0.27f) * (float) Math.exp(d / g3)) : alpha(main, (light ? 0.18f : 0.30f) * (float) Math.exp(-d / g1));
        }
        sky.setShader(new RadialGradient(gx, gy, end, c, p, Shader.TileMode.CLAMP));
        spot.setShader(soft(main, light ? 0.14f : 0.34f));
        glow.setShader(soft(main, light ? 0.42f : 0.50f));
        glow2.setShader(soft(deep, light ? 0.24f : 0.34f));
        silkShader = new LinearGradient(-1, 0, 1, 0,
                new int[]{alpha(main, 0.09f), alpha(main, 0.14f), alpha(side, 0.40f), alpha(hot, 0.72f), alpha(side, 0.40f), alpha(main, 0.14f), alpha(main, 0.09f)},
                new float[]{0, 0.18f, 0.36f, 0.5f, 0.64f, 0.82f, 1}, Shader.TileMode.CLAMP);
        silk.setShader(silkShader);
    }

    /** A soft round light with radius 1 (scaled when drawn). */
    private static RadialGradient soft(int color, float a) {
        int n = 12;
        int[] c = new int[n + 1];
        float[] p = new float[n + 1];
        for (int i = 0; i <= n; i++) {
            float q = i / (float) n;
            p[i] = q;
            c[i] = alpha(color, i == n ? 0 : a * ((float) Math.exp(-q * q * 4.2) - 0.015f));
        }
        return new RadialGradient(0, 0, 1, c, p, Shader.TileMode.CLAMP);
    }

    private static void ellipse(Canvas cv, Paint p, float x, float y, float rx, float ry) {
        int s = cv.save();
        cv.translate(x, y);
        cv.scale(rx, ry);
        cv.drawCircle(0, 0, 1, p);
        cv.restoreToCount(s);
    }

    // ---------------------------------------------------------------- drawing
    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        if (!on || getWidth() < 1 || getHeight() < 1 || silkShader == null) return;
        long t0 = System.nanoTime();
        if (lightX == 0) moveLight();
        try {
            if (!light) drawTitleLight(cv, getWidth());           // 16.7: the title of the light theme stands on a plain page
            drawGlobe(cv);
        } catch (RuntimeException e) {                            // a decoration must never close the app
            android.util.Log.e("port2port", "world", e);
        }
        cost += ((System.nanoTime() - t0) / 1e6f - cost) * 0.1f;
    }

    private void drawTitleLight(Canvas cv, int w) {
        if (titleY < -60 * dp || titleY == -1) return;
        float t = (float) time, calm = lightX < titleW ? 0.62f : 1f;
        glow.setAlpha((int) (255 * calm));
        glow2.setAlpha((int) (255 * calm));
        ellipse(cv, glow2, lightX - 40 * dp, titleY + 7 * dp, 135 * dp, 46 * dp);
        ellipse(cv, glow, lightX, titleY + 2 * dp, 140 * dp, 36 * dp);
        mx.setScale(150 * dp, 1);
        mx.postTranslate(lightX, 0);
        silkShader.setLocalMatrix(mx);
        int n = strand.length / 4;
        final int count = 12;
        for (int i = 0; i < count; i++) {
            float q = (i + 0.5f) / count, o = (q - 0.5f) * 2, x0 = 0, y0 = 0;
            for (int j = 0; j <= n; j++) {
                float x = w * j / (float) n, X = x / dp;
                float tw = 0.22f + (float) Math.sin(X / 110 + t * 0.45f) + 0.35f * (float) Math.sin(X / 43 - t * 0.55f);
                float y = titleY + dp * (4.5f * (float) Math.sin(X / 120 + t * 0.3f) + 2 * (float) Math.sin(X / 52 - t * 0.42f) + o * 8.5f * tw + 1.4f * (float) Math.sin(X / 76 + t * 0.6f + q * 3));
                if (j > 0) {
                    int k = (j - 1) * 4;
                    strand[k] = x0;
                    strand[k + 1] = y0;
                    strand[k + 2] = x;
                    strand[k + 3] = y;
                }
                x0 = x;
                y0 = y;
            }
            silk.setStrokeWidth(0.8f * dp);
            silk.setAlpha((int) (255 * calm * Math.pow(Math.sin(q * Math.PI), 0.6)));
            cv.drawLines(strand, silk);
        }
    }

    private void drawGlobe(Canvas cv) {
        float t = (float) time;
        double r = Math.toRadians(34 + 34 * Math.sin(time * 0.045)), tl = Math.toRadians(22);   // sways, so Baku stays in view
        cr = (float) Math.cos(r);
        sr = (float) Math.sin(r);
        ct = (float) Math.cos(tl);
        st = (float) Math.sin(tl);

        float g = R + 110 * dp;
        cv.drawCircle(gx, gy, g, sky);
        // the edge nearest to the light is brighter
        float dx = Math.max(-0.98f, Math.min(0.98f, (lightX - gx) / R)), ry = gy - R * (float) Math.sqrt(1 - dx * dx);
        ellipse(cv, spot, gx + dx * R, ry, 105 * dp, 75 * dp);
        boolean fresh = rim == null || (frame & 1) == 0;
        if (fresh) {
            double ang = Math.atan2(ry - gy, dx * R);
            int[] c = new int[25];
            for (int i = 0; i <= 24; i++) {
                double d = Math.abs(i / 24.0 * 2 * Math.PI - (ang + 2 * Math.PI) % (2 * Math.PI));
                d = Math.min(d, 2 * Math.PI - d);
                c[i] = alpha(side, 0.30f + 0.70f * (float) Math.exp(-d * d * 1.3));
            }
            rim = new SweepGradient(gx, gy, c, null);
        }
        line.setShader(rim);
        for (int i = light ? 2 : 0; i < 3; i++) {                 // light theme: a thin clean edge without the neon glow
            line.setStrokeWidth((i == 0 ? 6.5f : i == 1 ? 3.4f : 1.4f) * dp);
            line.setAlpha(i == 0 ? 45 : i == 1 ? 80 : light ? 120 : 215);
            cv.drawCircle(gx, gy, R, line);
        }
        line.setShader(null);
        line.setAlpha(255);

        // land dots in groups of equal brightness
        if (fresh) java.util.Arrays.fill(levelN, 0);
        float lw = 85 * dp;
        for (int i = 0; fresh && i < dots.length; i += 3) {
            proj(dots[i], dots[i + 1], dots[i + 2]);
            if (pz < 0.03f) continue;
            float q = (px - lightX) / lw, l = Math.abs(q) > 2.6f ? 0 : (float) Math.exp(-q * q), a = Math.min(1, (0.20f + 0.34f * pz + 0.55f * l) * Math.min(1, pz * 5));
            int b = Math.min(LEVELS - 1, (int) (a * LEVELS)), k = levelN[b];
            level[b][k] = px;
            level[b][k + 1] = py;
            levelN[b] = k + 2;
        }
        for (int b = 0; b < LEVELS; b++) {
            if (levelN[b] == 0) continue;
            float a = (b + 0.5f) / LEVELS;
            pts.setColor(alpha(mix(main, hot, Math.max(0, a - 0.5f) * 1.2f), a * (light ? 0.55f : 0.92f)));     // light theme: calm behind the texts
            pts.setStrokeWidth((1.15f + 0.75f * a) * dp);
            cv.drawPoints(level[b], 0, levelN[b], pts);
        }

        // beams: first the faint lines (three batches), then the bright moving parts
        int[] fn = new int[3];
        for (int i = 0; i < arcs.length; i++) {
            float[] v = arcs[i], f = faint[i % 3];
            proj(v[0], v[1], v[2]);
            float x0 = px, y0 = py, z0 = pz;
            for (int j = 1; j <= ARC; j++) {
                proj(v[j * 3], v[j * 3 + 1], v[j * 3 + 2]);
                if (z0 > -0.05f) {
                    int k = fn[i % 3];
                    f[k] = x0;
                    f[k + 1] = y0;
                    f[k + 2] = px;
                    f[k + 3] = py;
                    fn[i % 3] = k + 4;
                }
                x0 = px;
                y0 = py;
                z0 = pz;
            }
        }
        line.setStrokeWidth(0.6f * dp);
        for (int i = 0; i < 3; i++) {
            line.setColor(alpha(i == 0 ? main : i == 1 ? side : deep, 0.26f));
            if (fn[i] > 0) cv.drawLines(faint[i], 0, fn[i], line);
        }
        for (int i = 0; i < arcs.length; i++) {
            float ph = (float) ((time + i * 1.37) % 4.2 / 4.2 * 1.5);
            float[] v = arcs[i];
            int col = i % 3 == 0 ? main : i % 3 == 1 ? side : deep;
            float headAt = Math.min(1, ph) * ARC;
            int from = Math.max(0, (int) ((ph - 0.48f) * ARC)), to = Math.min(ARC, (int) Math.ceil(headAt));
            if (from < to) {
                proj(v[from * 3], v[from * 3 + 1], v[from * 3 + 2]);
                float x0 = px, y0 = py, z0 = pz;
                for (int j = from + 1; j <= to; j++) {
                    proj(v[j * 3], v[j * 3 + 1], v[j * 3 + 2]);
                    float k = Math.min(1, headAt - (j - 1)), x1 = x0 + (px - x0) * k, y1 = y0 + (py - y0) * k;
                    if (z0 > -0.05f) {
                        float tr = (float) Math.exp(-Math.max(0, ph - j / (float) ARC) * 6);
                        line.setColor(alpha(mix(col, hot, 0.6f * tr), 0.9f * tr));
                        line.setStrokeWidth((0.6f + 0.9f * tr) * dp);
                        cv.drawLine(x0, y0, x1, y1, line);
                        if (j == to && ph < 1) {
                            dot(cv, x1, y1, 4 * dp, hot, 0.20f);
                            dot(cv, x1, y1, 2.3f * dp, hot, 0.40f);
                            dot(cv, x1, y1, 1.25f * dp, hot, 1);
                        }
                    }
                    x0 = px;
                    y0 = py;
                    z0 = pz;
                }
            }
            if (ph > 1 && ph < 1.45f) {                            // arrived: a ring spreads on the surface
                float[] p = cities[LINKS[i][1]];
                proj(p[0], p[1], p[2]);
                if (pz > 0) {
                    float k = (ph - 1) / 0.45f, rr = (1.5f + 10 * k) * dp, ry2 = rr * (0.35f + 0.65f * pz);
                    line.setColor(alpha(hot, 1 - k));
                    line.setStrokeWidth(0.9f * dp);
                    box.set(px - rr, py - ry2, px + rr, py + ry2);
                    cv.drawOval(box, line);
                }
            }
        }
        for (int i = 0; i < cities.length; i++) {
            proj(cities[i][0], cities[i][1], cities[i][2]);
            if (pz <= 0) continue;
            float k = (i == 0 ? 1.35f : 1) * dp, e = Math.min(1, pz * 6);
            dot(cv, px, py, 3.6f * k, i == 0 ? hot : side, 0.20f * e);
            dot(cv, px, py, 1.6f * k, i == 0 ? hot : side, e);
        }
    }

    private void dot(Canvas cv, float x, float y, float r, int c, float a) {
        fill.setColor(alpha(c, a));
        cv.drawCircle(x, y, r, fill);
    }

    // ---------------------------------------------------------------- cards
    /** Rounded card, slightly transparent, with an edge that brightens where the light is. */
    final class Glass extends Drawable {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final LinearGradient beam;
        private final Matrix m = new Matrix();
        private final RectF r = new RectF();
        private final float radius;
        private final int[] at = new int[2];
        private final int color;
        private float x;

        /** See-through over the globe, solid when there is nothing behind the card. */
        void look() {
            body.setColor(alpha(color, !on || light ? 1 : 0.80f));
            invalidateSelf();
        }

        Glass(int color, float radius, int stroke) {
            this.radius = radius;
            this.color = color;
            look();
            edge.setStyle(Paint.Style.STROKE);
            shine.setStyle(Paint.Style.STROKE);
            int c = light ? main : mix(main, 0xFFFFFFFF, 0.35f);
            beam = new LinearGradient(-1, 0, 1, 0, new int[]{alpha(c, 0), alpha(c, 0.18f), alpha(c, 0.85f), alpha(c, 0.18f), alpha(c, 0)},
                    new float[]{0, 0.25f, 0.5f, 0.75f, 1}, Shader.TileMode.CLAMP);
            shine.setShader(beam);
            setStroke(Math.max(1, Math.round(dp)), stroke);
        }

        void setStroke(int width, int color) {
            edge.setStrokeWidth(width);
            edge.setColor(color);
            shine.setStrokeWidth(width);
            invalidateSelf();
        }

        void lit(float screenX) {
            if (light) return;                                    // no lines at the edge there, a shadow instead
            Callback cb = getCallback();
            if (!(cb instanceof View) || !((View) cb).isShown()) return;
            ((View) cb).getLocationInWindow(at);
            int vx = at[0];
            WorldView.this.getLocationInWindow(at);
            x = screenX - (vx - at[0]);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas cv) {
            float h = edge.getStrokeWidth() / 2;
            r.set(getBounds());
            if (light) {
                cv.drawRoundRect(r, radius, radius, body);
                return;
            }
            r.inset(h, h);
            cv.drawRoundRect(r, radius, radius, body);
            cv.drawRoundRect(r, radius, radius, edge);
            if (!on) return;
            m.setScale(150 * dp, 1);
            m.postTranslate(x, 0);
            beam.setLocalMatrix(m);
            cv.drawRoundRect(r, radius, radius, shine);
        }

        @Override public void getOutline(android.graphics.Outline o) { o.setRoundRect(getBounds(), radius); o.setAlpha(light ? 1 : 0); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
