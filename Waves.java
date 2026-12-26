package nxy.io.port2port;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** A small animated equalizer ("waves") shown next to a device that is currently busy (being controlled). */
public class Waves extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean running;
    private final long t0 = System.currentTimeMillis();
    private static final int BARS = 4;

    public Waves(Context c) {
        super(c);
        paint.setColor(Ui.ORANGE);
        paint.setStyle(Paint.Style.FILL);
        setVisibility(GONE);
    }

    public void setRunning(boolean r) {
        if (r == running && getVisibility() == (r ? VISIBLE : GONE)) return;
        running = r;
        setVisibility(r ? VISIBLE : GONE);
        if (r) postInvalidateOnAnimation();             // with animations off it is drawn once and stands still
    }

    @Override
    protected void onDraw(Canvas cv) {
        if (!running) return;
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) { postInvalidateOnAnimation(); return; }
        float bw = w / (BARS * 2f);                 // bar width == gap width
        boolean anim = Fx.animOn(getContext());
        float t = anim ? (System.currentTimeMillis() - t0) / 1000f : 0;
        for (int i = 0; i < BARS; i++) {
            float ph = (float) (0.5 + 0.5 * Math.sin(t * 6.0 + i * 1.1));
            float bh = h * (0.25f + 0.65f * ph);
            float x = i * 2 * bw + bw * 0.5f;
            float top = (h - bh) / 2f;
            cv.drawRoundRect(x, top, x + bw, top + bh, bw * 0.4f, bw * 0.4f, paint);
        }
        if (anim) postInvalidateDelayed(50);            // 20 per second is enough (battery)
    }
}
