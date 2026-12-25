package az.samir.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** 5.8: opening animation — same math as fx.Splash on the computer.
 *  Letters drop one by one from above while rotating (overshoot a bit and settle), a light band sweeps over the word,
 *  below it a glowing beam opens from the middle to the edges, sparks scatter from its ends,
 *  a soft green glow "breathes" behind, and the subtitle is typed letter by letter. No sound. */
final class SplashView extends View {
    static final long TOTAL_MS = 3300;
    private static final String WORD = "SamirBeam";

    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final float[] widths = new float[WORD.length()];
    private final String subtitle;
    private final String cap1 = L.t("Telefondan kompüteri idarə et", "Control a PC from your phone");
    private final String cap2 = L.t("Kompüterdən telefonu idarə et", "Control your phone from a PC");
    private final Paint capP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dev = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path path = new android.graphics.Path();
    private final android.graphics.DashPathEffect dash;
    private final boolean anim;
    private float total;
    private long start;

    SplashView(Context c, String subtitle) {
        super(c);
        this.subtitle = subtitle;
        dp = getResources().getDisplayMetrics().density;
        float sp = getResources().getDisplayMetrics().scaledDensity;
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(34 * sp);
        text.setTextAlign(Paint.Align.CENTER);
        sub.setTextSize(14 * sp);
        sub.setColor(Ui.MUTED);
        sub.setTextAlign(Paint.Align.CENTER);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        dot.setStyle(Paint.Style.FILL);
        capP.setTypeface(Typeface.DEFAULT_BOLD);
        capP.setTextSize(13 * sp);
        capP.setTextAlign(Paint.Align.CENTER);
        dev.setStyle(Paint.Style.STROKE);
        dev.setStrokeWidth(2 * dp);
        dev.setStrokeCap(Paint.Cap.ROUND);
        dash = new android.graphics.DashPathEffect(new float[]{4 * dp, 6 * dp}, 0);
        anim = Fx.animOn(c);
        total = 0;
        for (int i = 0; i < WORD.length(); i++) {
            widths[i] = text.measureText(WORD, i, i + 1);
            total += widths[i];
        }
        start = SystemClock.uptimeMillis();
    }

    private static float clamp(float x) { return Math.max(0f, Math.min(1f, x)); }

    private static float ease(float x) {
        x = clamp(x);
        return 1f - (1f - x) * (1f - x) * (1f - x);
    }

    private static float back(float x) {
        x = clamp(x);
        float c1 = 1.70158f, c3 = c1 + 1f;
        return 1f + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);
    }

    private static int mix(int a, int b, float k) {
        k = clamp(k);
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | ((int) (ar + (br - ar) * k) << 16) | ((int) (ag + (bg - ag) * k) << 8)
                | (int) (ab + (bb - ab) * k);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float t = anim ? (SystemClock.uptimeMillis() - start) / 1000f : TOTAL_MS / 1000f;
        // shrink the word if it doesn't fit
        float k = Math.min(1f, (w * 0.86f) / Math.max(1f, total));
        float cx = w / 2f, cy = 72 * dp;
        float tot = total * k;

        // soft green glow behind (breathing)
        float glow = t > 0 ? ease(t) * (0.85f + 0.15f * (float) Math.sin(Math.max(0f, t - 1f) * 4)) : 0f;
        if (glow > 0) {
            float r = tot * 0.78f;
            int a = (int) (90 * glow);
            glowP.setShader(new RadialGradient(cx, cy, r, new int[]{(a << 24) | (Ui.ACCENT & 0xFFFFFF), 0},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            c.save();
            c.scale(1f, 0.38f, cx, cy);
            c.drawCircle(cx, cy, r, glowP);
            c.restore();
        }

        // position of the light band
        boolean sweepOn = t >= 0.95f && t <= 1.55f;
        float sweep = -0.15f * tot + (t - 0.95f) / 0.6f * 1.3f * tot;

        // letters
        float x = cx - tot / 2f;
        Paint.FontMetrics fm = text.getFontMetrics();
        float baseOff = -(fm.ascent + fm.descent) / 2f;
        for (int i = 0; i < WORD.length(); i++) {
            float wd = widths[i] * k;
            float st = 0.07f * i;
            float p = (t - st) / 0.55f;
            float e = back(p);
            float lin = clamp(p);
            float dy = (1f - e) * -70f * dp;
            float scale = p < 1f ? 0.35f + 0.65f * e : 1f;
            float angle = (1f - lin) * (i % 2 == 0 ? 28f : -28f);
            float alpha = clamp(p * 2.2f);
            float lcx = x + wd / 2f;
            float shine = sweepOn ? Math.max(0f, 1f - Math.abs((lcx - (cx - tot / 2f)) - sweep) / (0.12f * tot + 1f)) : 0f;
            if (alpha > 0f) {
                int base = i < 5 ? Ui.TEXT : Ui.ACCENT_TEXT;
                int col = shine > 0 ? mix(base, 0xFFFFFFFF, shine * 0.85f) : base;
                text.setColor(col);
                text.setAlpha((int) (255 * alpha));
                c.save();
                c.translate(lcx, cy + dy);
                c.rotate(-angle);                           // as in Tk: positive angle = counter-clockwise
                c.scale(Math.max(0.05f, scale) * k, Math.max(0.05f, scale) * k);
                c.drawText(WORD, i, i + 1, 0, baseOff, text);
                c.restore();
            }
            x += wd;
        }

        // glowing beam below — opens from the middle outwards
        float uy = cy + 30 * dp;
        float under = t > 0.85f ? ease((t - 0.85f) / 0.5f) : 0f;
        if (under > 0) {
            float half = (tot / 2f + 24 * dp) * under;
            float[] wdt = {9, 5, 3};
            int[] al = {40, 100, 190};
            line.setColor(Ui.ACCENT);
            for (int i = 0; i < 3; i++) {
                line.setStrokeWidth(wdt[i] * dp);
                line.setAlpha(al[i]);
                c.drawLine(cx - half, uy, cx + half, uy, line);
            }
            line.setColor(mix(Ui.ACCENT, 0xFFFFFFFF, 0.3f));
            line.setStrokeWidth(2 * dp);
            c.drawLine(cx - half, uy, cx + half, uy, line);
            if (t >= 1.3f && t <= 1.9f) {                  // sparks from the ends
                float sp = (t - 1.3f) / 0.6f;
                float[][] sparks = {{-0.5f, 1f}, {0f, 1.25f}, {0.5f, 0.9f}, {-0.25f, 0.7f}, {0.3f, 1.1f}};
                dot.setColor(mix(Ui.ACCENT, 0xFFFFFFFF, 0.4f));
                dot.setAlpha((int) (255 * (1f - sp)));
                for (int side = -1; side <= 1; side += 2) {
                    for (float[] s : sparks) {
                        float d = (8 + 46 * ease(sp) * s[1]) * dp;
                        float px = cx + side * (half + (float) Math.cos(s[0]) * d);
                        float py = uy + (float) Math.sin(s[0]) * d * 0.8f;
                        c.drawCircle(px, py, (2.6f * (1 - sp) + 0.6f) * dp, dot);
                    }
                }
            }
        }

        // subtitle — typed letter by letter
        int n = (int) (Math.max(0f, t - 1.15f) / 0.03f);
        if (n > 0) {
            String s = subtitle.substring(0, Math.min(n, subtitle.length()));
            c.drawText(s, cx, uy + 30 * dp, sub);
        }

        drawScene(c, t, cx, cy + 150 * dp, uy);

        if (anim && t * 1000 < TOTAL_MS) postInvalidateOnAnimation();
    }

    private static int withA(int col, float a) {
        return ((int) (255 * clamp(a)) << 24) | (col & 0xFFFFFF);
    }

    /** 5.8: phone ⇄ computer control scene (same timings as fx.scene_state on the computer). */
    private void drawScene(Canvas c, float t, float cx, float sy, float uy) {
        float vis = ease((t - 1.0f) / 0.35f);
        if (vis <= 0) return;
        int phase = 0;
        float u = 0, tap = -1, packet = -1, act = -1, cap = 0;
        float[] starts = {1.35f, 2.25f};
        for (int i = 0; i < 2; i++) {
            float st = starts[i];
            if ((t >= st && t < st + 0.9f) || (i == 1 && t >= st + 0.9f)) {
                phase = i + 1;
                u = Math.min(1f, (t - st) / 0.9f);
                tap = u < 0.18f ? u / 0.18f : -1;
                packet = u >= 0.12f ? ease((u - 0.12f) / 0.43f) : -1;
                act = u >= 0.5f ? (u - 0.5f) / 0.5f : -1;
                cap = Math.min(1f, Math.min(u / 0.12f, (1f - u) / 0.1f + (i == 1 ? 1f : 0f)));
            }
        }
        float s = 52 * dp;
        float px = cx - 120 * dp, pcx = cx + 120 * dp;
        boolean srcPhone = phase == 1;
        boolean hiPhone = phase == 2 && act >= 0, hiPc = phase == 1 && act >= 0;
        int acc = Ui.ACCENT_TEXT;
        // phone
        float pw = s * 0.52f, ph = s * 0.92f;
        dev.setPathEffect(null);
        dev.setColor(withA(acc, (hiPhone || (srcPhone && u < 0.5f)) ? vis : 0.45f * vis));
        c.drawRoundRect(px - pw / 2, sy - ph / 2, px + pw / 2, sy + ph / 2, 4 * dp, 4 * dp, dev);
        c.drawLine(px - pw * 0.18f, sy + ph * 0.38f, px + pw * 0.18f, sy + ph * 0.38f, dev);
        // computer
        float mw = s * 1.1f, mh = s * 0.7f, mt = sy - mh / 2 - s * 0.1f;
        dev.setColor(withA(acc, (hiPc || (!srcPhone && phase > 0 && u < 0.5f)) ? vis : 0.45f * vis));
        c.drawRoundRect(pcx - mw / 2, mt, pcx + mw / 2, mt + mh, 4 * dp, 4 * dp, dev);
        c.drawLine(pcx, mt + mh, pcx, mt + mh + s * 0.16f, dev);
        c.drawLine(pcx - mw * 0.22f, mt + mh + s * 0.18f, pcx + mw * 0.22f, mt + mh + s * 0.18f, dev);
        // faint path between them
        float a = px + pw / 2 + 10 * dp, b = pcx - mw / 2 - 10 * dp;
        dev.setColor(withA(acc, 0.18f * vis));
        dev.setPathEffect(dash);
        c.drawLine(a, sy, b, sy, dev);
        dev.setPathEffect(null);
        if (phase == 0) return;
        // 1) touch / click ripple at the source
        float sx = srcPhone ? px : pcx, syy = srcPhone ? sy : mt + mh / 2;
        if (tap >= 0) {
            dev.setColor(withA(mix(acc, 0xFFFFFFFF, 0.4f), 1f - tap));
            c.drawCircle(sx, syy, (4 + 16 * ease(tap)) * dp, dev);
            dot.setColor(withA(0xFFFFFFFF, 1f - tap));
            c.drawCircle(sx, syy, 3 * dp, dot);
        }
        // 2) signal line — from source to target, with an arrowhead
        if (packet >= 0) {
            float x1 = srcPhone ? a : b, x2 = srcPhone ? b : a;
            float head = x1 + (x2 - x1) * packet;
            float fade = u < 0.75f ? 0f : (u - 0.75f) / 0.25f;
            line.setColor(acc);
            line.setStrokeWidth(7 * dp);
            line.setAlpha((int) (60 * (1 - fade)));
            c.drawLine(x1, sy, head, sy, line);
            line.setStrokeWidth(4 * dp);
            line.setAlpha((int) (130 * (1 - fade)));
            c.drawLine(x1, sy, head, sy, line);
            line.setColor(withA(mix(acc, 0xFFFFFFFF, 0.3f), 1 - fade));
            line.setStrokeWidth(2 * dp);
            c.drawLine(x1, sy, head, sy, line);
            if (packet < 1) {
                dot.setColor(withA(mix(acc, 0xFFFFFFFF, 0.5f), 0.4f));
                c.drawCircle(head, sy, 7 * dp, dot);
                dot.setColor(withA(mix(acc, 0xFFFFFFFF, 0.5f), 1f));
                c.drawCircle(head, sy, 3 * dp, dot);
            }
            float d = srcPhone ? 1 : -1;
            float ax = x2 - d * 2 * dp;
            dev.setColor(withA(acc, 1f - fade * 0.8f));
            c.drawLine(ax - d * 9 * dp, sy - 6 * dp, ax, sy, dev);
            c.drawLine(ax - d * 9 * dp, sy + 6 * dp, ax, sy, dev);
        }
        // 3) action at the target
        if (act >= 0) {
            if (srcPhone) {                              // on the computer the cursor moves and clicks
                float k = ease(Math.min(1f, act / 0.6f));
                float x = pcx - mw * 0.25f + mw * 0.4f * k, y = mt + mh * 0.3f + mh * 0.35f * k;
                float al = 1f - Math.max(0f, (act - 0.85f) / 0.15f);
                float q = dp;
                path.reset();
                path.moveTo(x, y);
                path.lineTo(x, y + 13 * q);
                path.lineTo(x + 3.5f * q, y + 9.5f * q);
                path.lineTo(x + 6.5f * q, y + 15 * q);
                path.lineTo(x + 8.5f * q, y + 14 * q);
                path.lineTo(x + 5.5f * q, y + 8.5f * q);
                path.lineTo(x + 10 * q, y + 8.5f * q);
                path.close();
                dot.setColor(withA(0xFFFFFFFF, al));
                c.drawPath(path, dot);
                if (act > 0.6f) {
                    float cq = (act - 0.6f) / 0.4f;
                    dev.setColor(withA(acc, 1f - cq));
                    c.drawCircle(x, y, (3 + 12 * ease(cq)) * dp, dev);
                }
            } else {                                     // on the phone a finger swipes the screen
                float k = ease(Math.min(1f, act / 0.7f));
                float y0 = sy + ph * 0.25f, y = y0 - ph * 0.45f * k;
                float fadeTrail = Math.max(0f, (act - 0.6f) / 0.4f);
                line.setColor(withA(acc, 0.45f * (1f - fadeTrail)));
                line.setStrokeWidth(3 * dp);
                c.drawLine(px, y0, px, y, line);
                dot.setColor(withA(mix(acc, 0xFFFFFFFF, 0.5f), 1f - Math.max(0f, (act - 0.8f) / 0.2f)));
                c.drawCircle(px, y, 5 * dp, dot);
            }
        }
        // 4) caption
        float ca = clamp(cap) * vis;
        if (ca > 0) {
            capP.setColor(withA(acc, ca));
            c.drawText(phase == 1 ? cap1 : cap2, cx, sy + 56 * dp, capP);
        }
    }
}
