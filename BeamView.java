package nxy.io.port2port;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** 5.6: green "beam" animation between phone ⇄ computer.
 *  OPEN — opening; CONNECTING — radar waves; CONNECTED — the beam joins;
 *  LOST — the beam breaks (red, shaking); RETRY — a broken red beam blinks. */
final class BeamView extends View {
    static final int IDLE = 0, OPEN = 1, CONNECTING = 2, CONNECTED = 3, LOST = 4, RETRY = 5, LINK = 6;
    static final long LINK_MS = 1500;               // 5.8: first connection transition (green backdrop + directional beam)

    private final int GREEN = Ui.ACCENT;           // the accent chosen now, not the one at the first start
    private static final int GREEN_DIM = 0xFF1F6B45;
    private static final int ORANGE = Ui.ORANGE;
    private static final int RED = 0xFFFF4D4D;      // 5.8: disconnected — red

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dev = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean leftPhone = true, rightPhone = false, rightUnknown = false;   // 9.2: unknown remote → neutral icon   // THIS device on the left, the remote on the right
    private final DashPathEffect dash;
    private final RectF r = new RectF();
    private final float dp;

    private int mode = IDLE;
    private long start;
    private boolean anim = true;
    /** 16.8: animations are off, but this one tells what is going on now (connecting, lost, trying again): one still picture
     *  of it looked as if the app had frozen. It goes on moving, 20 times per second (this small view only). */
    private boolean calm;
    private final Runnable again = this::invalidate;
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

    /** Change mode. done — called when a one-shot animation ends (OPEN, CONNECTED, LOST). */
    void play(int m, Runnable done) {
        mode = m;
        onDone = done;
        doneFired = false;
        start = SystemClock.uptimeMillis();
        anim = Fx.animOn(getContext());
        calm = !anim && (m == LOST || m == CONNECTING || m == RETRY);
        removeCallbacks(again);
        if (!anim && done != null && (m == OPEN || m == CONNECTED || m == LOST || m == LINK)) {
            doneFired = true;
            post(done);                      // animations disabled — continue right away
        }
        invalidate();
    }

    int mode() { return mode; }

    /** This device on the left, the remote on the right (phone/computer icon). The beam always goes left to right. */
    void setDevices(boolean leftIsPhone, boolean rightIsPhone) {
        setDevices(leftIsPhone, rightIsPhone, false);
    }

    /** 9.2: rightUnknown — the remote's type isn't known yet: draw a neutral device, never a PC. */
    void setDevices(boolean leftIsPhone, boolean rightIsPhone, boolean unknown) {
        leftPhone = leftIsPhone;
        rightPhone = rightIsPhone;
        rightUnknown = unknown;
        invalidate();
    }

    private long duration(int m) {
        switch (m) {
            case OPEN: return 1500;
            case CONNECTED: return 900;
            case LOST: return 800;
            case LINK: return LINK_MS;
            default: return -1;              // looping modes
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mode = IDLE;
        onDone = null;
        removeCallbacks(again);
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
        if (!anim && !calm) t = dur > 0 ? dur : 600;
        float cy = h / 2f, cx = w / 2f;
        float size = Math.min(46 * dp, h * 0.45f);
        float pad = 18 * dp;
        float lx = pad + size, rx = w - pad - size;     // beam end points

        float shake = 0;
        if (mode == LOST && t < 380 && !calm) shake = (float) (Math.sin(t / 22.0) * 6 * dp * (1 - t / 380f));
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
                // my side (left) stays green — no problem here; the problem side (usually the remote) is amber.
                boolean remoteProblem = (fault != FAULT_LEFT);
                leftCol  = remoteProblem ? GREEN  : ORANGE;
                rightCol = remoteProblem ? ORANGE : GREEN;
                float grow = ease(Math.min(1f, t / 300f));
                float xr = 10.5f * dp * grow * (1f + 0.06f * (float) Math.sin(t / 300.0));   // gentle breathing ✕
                flowDots(c, lx, cx - 16 * dp, cy, leftCol, t);     // dots stream toward the ✕ from both sides (alive, not frozen)
                flowDots(c, rx, cx + 16 * dp, cy, rightCol, t);
                cross(c, cx, cy, xr, 1f);
                break;
            }
            case LINK: {
                // 5.8: the beam flows from this device to the remote with a bright "packet" at its tip; the target pulses on arrival
                float fo = t < LINK_MS - 300 ? 0f : Math.min(1f, (t - (LINK_MS - 300)) / 300f);
                float p = ease(Math.min(1f, t / 750f));
                float head = lx + (rx - lx) * p;
                int a = (int) (255 * (1f - fo));
                glowLine(c, lx, head, cy, a);
                if (p < 1f) {
                    fill.setColor(GREEN);
                    for (int k = 0; k < 3; k++) {
                        fill.setAlpha((int) (a * (0.18f + 0.3f * k)));
                        c.drawCircle(head, cy, (9 - 3 * k) * dp, fill);
                    }
                    fill.setColor(0xFFFFFFFF);
                    fill.setAlpha(a);
                    c.drawCircle(head, cy, 2.2f * dp, fill);
                }
                float tx = rx + size / 2f;
                if (t > 750) {
                    float q = (t - 750) / 350f;
                    rightScale = q < 1f ? 1f + 0.22f * (float) Math.sin(Math.PI * q) : 1f;
                    ringFrom(c, tx, cy, (t - 750) / 600f, size * 0.6f, 120 * dp, GREEN, 1f - fo);
                    ringFrom(c, tx, cy, (t - 920) / 550f, size * 0.6f, 90 * dp, GREEN, 1f - fo);
                } else {
                    rightCol = GREEN_DIM;
                }
                leftCol = withAlpha(GREEN, 1f - fo);
                rightCol = withAlpha(rightCol, 1f - fo);
                break;
            }
            case RETRY: {
                leftCol = faultLeft(); rightCol = faultRight();
                float blink = 0.35f + 0.65f * (float) Math.abs(Math.sin(t / 420.0));
                line.setColor(RED);
                line.setAlpha((int) (255 * blink));
                line.setPathEffect(dash);
                c.drawLine(lx, cy, rx, cy, line);
                line.setPathEffect(null);
                cross(c, cx, cy, 9 * dp, 1f - 0.5f * blink);
                break;
            }
        }

        drawDevice(c, leftPhone, pad + size / 2f, cy, size, leftCol, 1f);
        if (rightUnknown) drawUnknown(c, w - pad - size / 2f, cy, size, rightCol, rightScale);
        else drawDevice(c, rightPhone, w - pad - size / 2f, cy, size, rightCol, rightScale);
        c.restore();

        if (dur > 0 && t >= dur) {
            if (!doneFired && onDone != null) {
                doneFired = true;
                Runnable d = onDone;
                post(d);
            }
            if (mode != LOST) return;                       // LOST keeps flowing (dots); other one-shots hold the last frame
        }
        if (anim) postInvalidateOnAnimation();
        else if (calm) {
            removeCallbacks(again);                         // one picture is waiting at most, however often something else redraws this view
            postDelayed(again, 50);
        }
    }

    // ------------------------------------------------------------ 5.9: whose side is the problem on?
    static final int FAULT_UNKNOWN = 0, FAULT_LEFT = 1, FAULT_RIGHT = 2;
    private int fault = FAULT_UNKNOWN;

    /** Faulty side red, healthy side green; if this device has no internet the remote is gray (unknown). */
    void setFault(int f) {
        fault = f;
        invalidate();
    }

    private int faultLeft() {
        return fault == FAULT_LEFT ? RED : fault == FAULT_RIGHT ? GREEN : 0xFFFF9494;
    }

    private int faultRight() {
        return fault == FAULT_LEFT ? 0xFF8A8A8A : RED;
    }

    /** Broken-link mark: a red badge with a white ✕ and a thin dark rim (flush border, no floating halo). */
    private void cross(Canvas c, float x, float y, float r, float a) {
        if (r <= 0.5f) return;
        int al = (int) (255 * Math.max(0f, Math.min(1f, a)));
        float R = r * 1.9f;
        fill.setColor(RED);
        fill.setAlpha(al);
        c.drawCircle(x, y, R, fill);
        ring.setColor(0xFF2A0E10);                      // thin dark rim right on the badge edge
        ring.setAlpha(al);
        c.drawCircle(x, y, R, ring);
        line.setColor(0xFFFFFFFF);
        line.setAlpha(al);
        line.setPathEffect(null);
        float d = r * 0.6f;
        c.drawLine(x - d, y - d, x + d, y + d, line);
        c.drawLine(x - d, y + d, x + d, y - d, line);
    }

    /** Small dots streaming from x0 toward x1 — gives the lost screen continuous life (not a frozen frame). */
    private void flowDots(Canvas c, float x0, float x1, float y, int col, long t) {
        float span = x1 - x0, dist = Math.abs(span);
        if (dist < 1f) return;
        float speed = 130f * dp;                        // px per second
        for (int k = 0; k < 3; k++) {
            float p = (((t / 1000f) * speed / dist) + k / 3f) % 1f;
            float fade = (float) Math.sin(p * Math.PI);
            fill.setColor(col);
            fill.setAlpha((int) (235 * Math.max(0f, fade)));
            c.drawCircle(x0 + span * p, y, 4.3f * dp, fill);
        }
    }

    private void drawDevice(Canvas c, boolean phone, float x, float y, float s, int col, float k) {
        if (phone) drawPhone(c, x, y, s, col, k);
        else drawPc(c, x, y, s, col, k);
    }

    private static int withAlpha(int col, float a) {
        int al = (int) (((col >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, a)));
        return (al << 24) | (col & 0x00FFFFFF);
    }

    /** Glowing line: wide faint layers below, a whitish core on top. */
    private void glowLine(Canvas c, float x1, float x2, float y, int alpha) {
        float[] wd = {11, 7, 4};
        float[] k = {0.18f, 0.38f, 0.7f};
        line.setColor(GREEN);
        for (int i = 0; i < 3; i++) {
            line.setStrokeWidth(wd[i] * dp);
            line.setAlpha((int) (alpha * k[i]));
            c.drawLine(x1, y, x2, y, line);
        }
        line.setColor(0xFFB8F5D4);
        line.setAlpha(alpha);
        line.setStrokeWidth(2 * dp);
        c.drawLine(x1, y, x2, y, line);
        line.setStrokeWidth(3 * dp);
        line.setAlpha(255);
    }

    private void ringFrom(Canvas c, float cx, float cy, float q, float rMin, float maxR, int col, float a) {
        if (q < 0f || q > 1f) return;
        ring.setColor(col);
        ring.setAlpha((int) (255 * (1f - q) * Math.max(0f, a)));
        c.drawCircle(cx, cy, rMin + (maxR - rMin) * ease(q), ring);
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

    /** 9.2: a device whose type isn't known yet — a square screen with a "?" (phone or computer). */
    private void drawUnknown(Canvas c, float x, float y, float s, int col, float k) {
        float bw = s * 0.66f * k, bh = s * 0.66f * k;
        dev.setColor(col);
        r.set(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2);
        c.drawRoundRect(r, 7 * dp, 7 * dp, dev);
        float q = bw * 0.18f;
        android.graphics.Path p = new android.graphics.Path();
        p.addArc(new android.graphics.RectF(x - q, y - q * 1.9f, x + q, y + q * 0.1f), 180, 270);
        p.lineTo(x, y + q * 0.55f);
        c.drawPath(p, dev);
        c.drawCircle(x, y + q * 1.3f, 1.1f * dp, dev);
    }

    private static float ease(float x) {
        return 1f - (1f - x) * (1f - x) * (1f - x);
    }

    private static float overshoot(float x) {
        float c1 = 1.4f, c3 = c1 + 1f;
        return 1f + c3 * (float) Math.pow(x - 1, 3) + c1 * (float) Math.pow(x - 1, 2);
    }
}
