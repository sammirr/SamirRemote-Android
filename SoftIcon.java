package nxy.io.port2port;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** 16.7: plain line icons, drawn on a 24 x 24 grid: the light theme, and since 16.9 the controls of the remote screen in every theme. */
final class SoftIcon extends Drawable {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final String name;
    private final int size;
    private Canvas cv;

    SoftIcon(Context c, String name, float dp, int color) {
        this.name = name;
        size = Ui.dp(c, dp);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.9f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        setBounds(0, 0, size, size);
    }

    /** The icon that stands for an emoji of the settings list. */
    static String of(String emoji) {
        switch (emoji) {
            case "🌐": return "globe";
            case "🔊": return "sound";
            case "🎞": return "video";
            case "🔔": return "bell";
            case "🤝": return "check";
            case "🔒": return "lock";
            case "🛡": return "shield";
            case "🔁": return "repeat";
            case "📁": return "folder";
            case "⬇": return "down";
            default: return "spark";
        }
    }

    private void l(float... v) { for (int i = 0; i + 3 < v.length; i += 2) cv.drawLine(v[i], v[i + 1], v[i + 2], v[i + 3], p); }

    private void box(float x, float y, float w, float h, float q) {
        r.set(x, y, x + w, y + h);
        cv.drawRoundRect(r, q, q, p);
    }

    private void arc(float cx, float cy, float q, float from, float sweep) {
        r.set(cx - q, cy - q, cx + q, cy + q);
        cv.drawArc(r, from, sweep, false, p);
    }

    /** A closed shape. */
    private void poly(float... v) {
        path.rewind();
        path.moveTo(v[0], v[1]);
        for (int i = 2; i < v.length; i += 2) path.lineTo(v[i], v[i + 1]);
        path.close();
        cv.drawPath(path, p);
    }

    private void rays(float from, float to) {
        for (int a = 0; a < 360; a += 45) {
            float x = (float) Math.cos(Math.toRadians(a)), y = (float) Math.sin(Math.toRadians(a));
            l(12 + x * from, 12 + y * from, 12 + x * to, 12 + y * to);
        }
    }

    @Override
    public void draw(Canvas c) {
        cv = c;
        Rect b = getBounds();
        int save = c.save();
        c.translate(b.left, b.top);
        c.scale(b.width() / 24f, b.height() / 24f);
        switch (name) {
            case "gear": arc(12, 12, 3.2f, 0, 360); arc(12, 12, 6.4f, 0, 360); rays(6.4f, 9); break;
            case "help": arc(12, 9, 3.4f, 180, 235); l(12, 12.4f, 12, 14.4f); l(12, 18, 12, 18.05f); break;
            case "back": l(15, 5.5f, 8.5f, 12, 15, 18.5f); break;
            case "next": l(9.5f, 6.5f, 15, 12, 9.5f, 17.5f); break;
            case "copy": box(9, 9, 11, 11, 2.2f); l(5.6f, 15, 4.6f, 14.4f); path.rewind(); path.moveTo(4.6f, 14.4f); path.lineTo(4.6f, 6.2f); path.quadTo(4.6f, 4.2f, 6.6f, 4.2f); path.lineTo(14.4f, 4.2f); path.lineTo(15, 5.4f); c.drawPath(path, p); break;
            case "qr": box(4, 4, 6, 6, 1); box(14, 4, 6, 6, 1); box(4, 14, 6, 6, 1); l(14, 14, 16, 14, 16, 16); l(20, 14, 20, 20, 16, 20); break;
            case "phone": box(7, 3, 10, 18, 2.4f); l(11, 18, 13, 18); break;
            case "pc": box(3, 4, 18, 12, 2); l(12, 16, 12, 20); l(9, 20, 15, 20); break;
            case "unknown": box(4, 4, 16, 16, 4); arc(12, 10, 2.6f, 180, 235); l(12, 12.8f, 12, 13.6f); l(12, 16.4f, 12, 16.45f); break;
            case "globe": arc(12, 12, 8.5f, 0, 360); l(3.5f, 12, 20.5f, 12); r.set(8, 3.5f, 16, 20.5f); c.drawOval(r, p); break;
            case "sound": poly(4, 10, 4, 14, 7.5f, 14, 12, 18, 12, 6, 7.5f, 10); arc(12.5f, 12, 4.2f, -48, 96); arc(12.5f, 12, 7.6f, -48, 96); break;
            case "video": box(3, 6, 12, 12, 2.5f); poly(15, 11, 21, 7.5f, 21, 16.5f, 15, 13); break;
            case "bell": path.rewind(); path.moveTo(6, 16); path.lineTo(6, 11); path.cubicTo(6, 3, 18, 3, 18, 11); path.lineTo(18, 16); path.lineTo(19.5f, 18); path.lineTo(4.5f, 18); path.close(); c.drawPath(path, p); l(10.3f, 20.8f, 13.7f, 20.8f); break;
            case "check": l(5, 12.2f, 9.6f, 16.8f, 19, 7.2f); break;
            case "lock": box(5, 11, 14, 9, 2); l(8, 11, 8, 8); arc(12, 8, 4, 180, 180); l(16, 8, 16, 11); break;
            case "shield": path.rewind(); path.moveTo(12, 3); path.lineTo(19, 6); path.lineTo(19, 11); path.cubicTo(19, 16, 16, 19, 12, 21); path.cubicTo(8, 19, 5, 16, 5, 11); path.lineTo(5, 6); path.close(); c.drawPath(path, p); break;
            case "repeat": arc(12, 12, 7.5f, 200, 130); arc(12, 12, 7.5f, 20, 130); l(18.9f, 4.6f, 18.7f, 8.6f, 14.8f, 8.2f); l(5.1f, 19.4f, 5.3f, 15.4f, 9.2f, 15.8f); break;
            case "folder": poly(3.5f, 18.5f, 3.5f, 5.5f, 9.5f, 5.5f, 11.5f, 8, 20.5f, 8, 20.5f, 18.5f); break;
            case "down": l(12, 4, 12, 15); l(7.5f, 11, 12, 15.5f, 16.5f, 11); l(5, 20, 19, 20); break;
            // 16.9: the controls of the remote screen (every theme)
            case "navback": poly(15.5f, 5.5f, 8, 12, 15.5f, 18.5f); break;
            case "navhome": arc(12, 12, 6.8f, 0, 360); break;
            case "navrecents": box(5.8f, 5.8f, 12.4f, 12.4f, 2.6f); break;
            case "keyboard": box(2.5f, 6, 19, 12.5f, 2.5f); for (int i = 0; i < 4; i++) l(6.6f + i * 3.6f, 10, 6.65f + i * 3.6f, 10); l(8, 14.6f, 16, 14.6f); break;
            case "more": box(4.5f, 4.5f, 6, 6, 1.8f); box(13.5f, 4.5f, 6, 6, 1.8f); box(4.5f, 13.5f, 6, 6, 1.8f); box(13.5f, 13.5f, 6, 6, 1.8f); break;
            case "mouse": box(6.5f, 3, 11, 18, 5.5f); l(12, 6.8f, 12, 10.2f); break;
            case "keys": box(3.5f, 3.5f, 17, 17, 4); l(9, 15.5f, 12, 8.5f, 15, 15.5f); l(10, 13.2f, 14, 13.2f); break;
            case "send": box(6, 5, 12, 16, 2.5f); arc(12, 5, 2.4f, 180, 180); l(12, 17, 12, 11); l(9.5f, 13.2f, 12, 10.7f, 14.5f, 13.2f); break;
            case "close": l(6, 6, 18, 18); l(18, 6, 6, 18); break;
            case "expand": l(6, 9.5f, 12, 15.5f, 18, 9.5f); break;
            case "sun": arc(12, 12, 4, 0, 360); rays(7.2f, 9.4f); break;
            case "shot": l(4, 8, 4, 5, 7, 4); l(17, 4, 20, 5, 20, 8); l(20, 16, 20, 19, 17, 20); l(7, 20, 4, 19, 4, 16); arc(12, 12, 3.2f, 0, 360); break;
            case "paneldown": box(4, 3.5f, 16, 17, 3.5f); l(4, 15.5f, 20, 15.5f); l(9, 8, 12, 11, 15, 8); break;
            case "panelup": box(4, 3.5f, 16, 17, 3.5f); l(4, 15.5f, 20, 15.5f); l(9, 11, 12, 8, 15, 11); break;
            case "power": arc(12, 12.5f, 7.5f, -52, 284); l(12, 3.5f, 12, 11.5f); break;
            case "fit": l(4, 9, 4, 4, 9, 4); l(15, 4, 20, 4, 20, 9); l(20, 15, 20, 20, 15, 20); l(9, 20, 4, 20, 4, 15); break;
            case "tasks": l(4, 5, 4, 19, 20, 19); l(8.5f, 15.5f, 8.5f, 12.5f); l(12.5f, 15.5f, 12.5f, 8); l(16.5f, 15.5f, 16.5f, 10.5f); break;
            case "gauge": arc(12, 15.5f, 8, 180, 180); l(12, 15.5f, 15.5f, 11); break;
            case "minus": l(6, 12, 18, 12); break;
            case "plus": l(6, 12, 18, 12); l(12, 6, 12, 18); break;
            default: poly(12, 3.5f, 14, 10, 20.5f, 12, 14, 14, 12, 20.5f, 10, 14, 3.5f, 12, 10, 10);
        }
        c.restoreToCount(save);
        cv = null;
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int a) { }
    @Override public void setColorFilter(ColorFilter f) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
