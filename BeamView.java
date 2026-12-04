package az.samir.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** 5.6: telefon ⇄ kompüter arasında yaşıl "şüa" animasiyası.
 *  OPEN — açılış; CONNECTING — radar dalğaları; CONNECTED — şüa birləşir;
 *  LOST — şüa qırılır (narıncı, titrəyir); RETRY — qırıq-qırıq şüa yanıb-sönür. */
final class BeamView extends View {
    static final int IDLE = 0, OPEN = 1, CONNECTING = 2, CONNECTED = 3, LOST = 4, RETRY = 5;

    private static final int GREEN = Ui.ACCENT;
    private static final int GREEN_DIM = 0xFF1F6B45;
    private static final int ORANGE = Ui.ORANGE;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dev = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dash;
    private final RectF r = new RectF();
    private final float dp;

    private int mode = IDLE;
    private long start;
    private boolean anim = true;
    private Runnable onDone;
    private boolean doneFired;

    BeamView(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeWidth(3 * dp);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.6f * dp);
        dev.setStyle(Paint.Style.STROKE);
        dev.setStrokeWidth(1.8f * dp);
        dash = new DashPathEffect(new float[]{8 * dp, 7 * dp}, 0);
        anim = Fx.animOn(c);
    }

    /** Rejimi dəyiş. done — bir dəfəlik animasiya bitəndə (OPEN, CONNECTED, LOST) çağırılır. */
    void play(int m, Runnable done) {
        mode = m;
        onDone = done;
        doneFired = false;
        start = SystemClock.uptimeMillis();
        anim = Fx.animOn(getContext());
        if (!anim && done != null && (m == OPEN || m == CONNECTED || m == LOST)) {
            doneFired = true;
            post(done);                      // animasiya söndürülüb — dərhal davam et
        }
        invalidate();
    }

    int mode() { return mode; }

    private long duration(int m) {
        switch (m) {
            case OPEN: return 1500;
            case CONNECTED: return 900;
            case LOST: return 800;
            default: return -1;              // dövri rejimlər
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mode = IDLE;
        onDone = null;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (mode == IDLE) return;
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        long t = SystemClock.uptimeMillis() - start;
        long dur = duration(mode);
        if (!anim) t = dur > 0 ? dur : 600;
        float cy = h / 2f, cx = w / 2f;
        float size = Math.min(46 * dp, h * 0.45f);
        float pad = 18 * dp;
        float lx = pad + size, rx = w - pad - size;     // şüanın uc nöqtələri

        float shake = 0;
        if (mode == LOST && t < 380) shake = (float) (Math.sin(t / 22.0) * 6 * dp * (1 - t / 380f));
        c.save();
        c.translate(shake, 0);

        int leftCol = GREEN, rightCol = GREEN;
        float rightScale = 1f;
        line.setPathEffect(null);
        line.setAlpha(255);

        switch (mode) {
            case OPEN: {
                float p = ease(Math.min(1f, t / 900f));
                line.setColor(GREEN);
                line.setAlpha((int) (255 * (t < 1100 ? 1f : Math.max(0f, 1f - (t - 1100) / 400f))));
                c.drawLine(lx, cy, lx + (rx - lx) * p, cy, line);
                if (t > 450) ringAt(c, cx, cy, (t - 450) / 900f, 95 * dp, GREEN);
                break;
            }
            case CONNECTING: {
                leftCol = GREEN;
                rightCol = ORANGE;
                float ph = (t % 1400) / 1400f;
                float p = (float) Math.sin(Math.PI * ph) * 0.5f;
                line.setColor(GREEN);
                c.drawLine(lx, cy, lx + (rx - lx) * p, cy, line);
                for (int i = 0; i < 2; i++) {
                    float q = ((t + i * 700) % 1400) / 1100f;
                    if (q <= 1f) ringAt(c, cx, cy, q, 100 * dp, GREEN);
                }
                if (anim && t < 2900 && (t % 700) < 40) Fx.play(getContext(), Fx.TICK);
                break;
            }
            case CONNECTED: {
                float p = overshoot(Math.min(1f, t / 450f));
                line.setColor(GREEN);
                c.drawLine(lx, cy, lx + (rx - lx) * Math.min(1f, p), cy, line);
                if (t > 430) {
                    float q = (t - 430) / 350f;
                    rightScale = q < 1f ? 1f + 0.18f * (float) Math.sin(Math.PI * q) : 1f;
                    ringAt(c, cx, cy, (t - 430) / 450f, 130 * dp, GREEN);
                } else {
                    rightCol = GREEN_DIM;
                }
                break;
            }
            case LOST: {
                rightCol = ORANGE;
                float p = Math.min(1f, Math.max(0f, (t - 150) / 600f));
                line.setColor(ORANGE);
                line.setAlpha((int) (255 * (1f - p)));
                float half = (rx - lx) / 2f * (1f - p);
                c.drawLine(lx, cy, lx + half, cy, line);            // şüa ortadan qırılır
                c.drawLine(rx - half, cy, rx, cy, line);
                if (t > 150) ringAt(c, cx, cy, (t - 150) / 700f, 80 * dp, ORANGE);
                break;
            }
            case RETRY: {
                rightCol = ORANGE;
                float blink = 0.35f + 0.65f * (float) Math.abs(Math.sin(t / 420.0));
                line.setColor(ORANGE);
                line.setAlpha((int) (255 * blink));
                line.setPathEffect(dash);
                c.drawLine(lx, cy, rx, cy, line);
                line.setPathEffect(null);
                break;
            }
        }

        drawPhone(c, pad + size / 2f, cy, size, leftCol, 1f);
        drawPc(c, w - pad - size / 2f, cy, size, rightCol, rightScale);
        c.restore();

        if (dur > 0 && t >= dur) {
            if (!doneFired && onDone != null) {
                doneFired = true;
                Runnable d = onDone;
                post(d);
            }
            return;                                         // son kadrda qal
        }
        if (anim) postInvalidateOnAnimation();
    }

    private void ringAt(Canvas c, float cx, float cy, float q, float maxR, int col) {
        if (q < 0f || q > 1f) return;
        ring.setColor(col);
        ring.setAlpha((int) (255 * (1f - q)));
        c.drawCircle(cx, cy, 5 * dp + (maxR - 5 * dp) * ease(q), ring);
    }

    private void drawPhone(Canvas c, float x, float y, float s, int col, float k) {
        float bw = s * 0.5f * k, bh = s * 0.86f * k;
        dev.setColor(col);
        r.set(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2);
        c.drawRoundRect(r, 6 * dp, 6 * dp, dev);
        c.drawLine(x - bw * 0.18f, y + bh * 0.36f, x + bw * 0.18f, y + bh * 0.36f, dev);
    }

    private void drawPc(Canvas c, float x, float y, float s, int col, float k) {
        float bw = s * 0.92f * k, bh = s * 0.62f * k;
        dev.setColor(col);
        r.set(x - bw / 2, y - bh / 2 - s * 0.08f, x + bw / 2, y + bh / 2 - s * 0.08f);
        c.drawRoundRect(r, 5 * dp, 5 * dp, dev);
        float by = r.bottom;
        c.drawLine(x, by, x, by + s * 0.14f * k, dev);
        c.drawLine(x - bw * 0.22f, by + s * 0.16f * k, x + bw * 0.22f, by + s * 0.16f * k, dev);
    }

    private static float ease(float x) {
        return 1f - (1f - x) * (1f - x) * (1f - x);
    }

    private static float overshoot(float x) {
        float c1 = 1.4f, c3 = c1 + 1f;
        return 1f + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);
    }
}
