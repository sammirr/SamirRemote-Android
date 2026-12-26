package nxy.io.port2port;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.util.ArrayList;
import java.util.List;

/** Draws the remote screen; turns touches into mouse input and the keyboard into key presses. */
public class RemoteView extends View {

    /** Implemented by ViewerActivity. */
    interface Host {
        void mouse(String type, String button, float nx, float ny);
        void scroll(int dy);
        void key(String special, String ch);
        void vibrate();
    }

    private Host host;
    private final Object lock = new Object();
    private Bitmap screen;
    private int fw, fh;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

    // view: S = base scale * zoom; tx, ty = pan offset
    private float zoom = 1f, tx, ty;

    // touch state
    private final int slop;
    private boolean pending, dragging, multi;
    private float downX, downY;
    private long lastMoveSent;
    private float prevCx, prevCy, prevDist, scrollAcc;
    private long lastTapTime;
    private float lastTapNx = -1, lastTapNy = -1, lastTapPx, lastTapPy;
    private final Runnable longPress = this::onLongPress;
    // 6.8: if the remote is a phone the finger is forwarded "for real": "down" is sent after a short delay and
    // held until release → long-pressing app icons, dragging and selecting text work.
    private boolean remotePhone;
    private boolean pressSent;                       // phone mode: "down" has already been sent
    private static final long PHONE_PRESS_DELAY_MS = 110;   // a 2nd finger (pinch) starting sooner than this must not count as a touch
    private static final long PHONE_LONG_MS = 760;
    private final Runnable phonePress = this::onPhonePress;

    // 7.2: touchpad mode (computer remotes only): the phone works like a laptop touchpad —
    // sliding a finger moves the cursor, a tap clicks where the cursor is, so small targets are easy to hit.
    private boolean touchpad;
    private float curX = 0.5f, curY = 0.5f;          // cursor, 0..1 of the remote screen
    private float tpLastX, tpLastY;
    private long tpLastT, tpLastTapUp;
    private boolean tpDragArmed, tpDragging;          // double-tap and hold → drag with the left button held
    private boolean twoMoved;                         // two-finger tap (no movement) = right click
    private long twoDownAt;
    private final Path arrow = new Path();
    private final Paint curFill = new Paint(Paint.ANTI_ALIAS_FLAG), curEdge = new Paint(Paint.ANTI_ALIAS_FLAG);

    public RemoteView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setFocusable(true);
        setFocusableInTouchMode(true);
        slop = ViewConfiguration.get(c).getScaledTouchSlop() * 2;
        curFill.setColor(Color.WHITE);
        curEdge.setColor(Color.BLACK);
        curEdge.setStyle(Paint.Style.STROKE);
        curEdge.setStrokeWidth(Math.max(2f, getResources().getDisplayMetrics().density * 1.2f));
        curEdge.setStrokeJoin(Paint.Join.ROUND);
    }

    /** 7.2: touchpad mode on/off (ignored while the remote is a phone — there a finger is a finger). */
    void setTouchpad(boolean on) {
        touchpad = on;
        invalidate();
    }

    boolean isTouchpad() {
        return touchpad;
    }

    private boolean tpActive() {
        return touchpad && !remotePhone;
    }

    // ------------------------------------------------------------ 15.9: H.264 picture in a view below this one
    /** Told (UI thread) where the picture belongs whenever something moved. */
    interface Placer { void place(float x, float y, float w, float h); }

    private volatile boolean video;                  // the picture is the one below; this view is transparent
    private Placer placer;

    void setPlacer(Placer p) {
        placer = p;
    }

    /** Network thread: a video picture of this size is on the screen now. */
    void showVideo(int w, int h) {
        boolean sizeChanged, turned;
        synchronized (lock) {
            if (video && fw == w && fh == h) return;
            sizeChanged = fw != w || fh != h;
            turned = !sameShape(fw, fh, w, h);
            fw = w;
            fh = h;
            video = true;
            if (screen != null) screen.recycle();
            screen = null;
        }
        final boolean reset = turned, moved = sizeChanged;
        post(() -> {
            if (video) setBackgroundColor(Color.TRANSPARENT);
            if (reset) resetView();
            else if (moved) clamp();
            invalidate();
        });
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (video && placer != null) placer.place(tx, ty, fw * sx(), fh * sy());
    }

    void setHost(Host h) {
        host = h;
    }

    void setRemotePhone(boolean phone) {
        remotePhone = phone;
    }

    private void onPhonePress() {
        if (!pending || multi || host == null || pressSent) return;
        pressSent = true;
        host.mouse("move", null, nx(downX), ny(downY));
        host.mouse("down", "left", nx(downX), ny(downY));
    }

    /** Another quality only: the sizes are rounded, so the proportions differ by a hair. The zoom must stay then. */
    private static boolean sameShape(int w1, int h1, int w2, int h2) {
        long a = (long) w1 * h2, b = (long) h1 * w2;
        return a > 0 && b > 0 && Math.abs(a - b) * 50 <= Math.max(a, b);      // 2 %
    }

    // ------------------------------------------------------------ frames (network thread)
    /** false = a part of the picture couldn't be read. */
    boolean applyFrame(int w, int h, List<Proto.Patch> patches) {
        boolean whole = true;
        List<Bitmap> decoded = new ArrayList<>(patches.size());
        for (Proto.Patch p : patches) {
            decoded.add(BitmapFactory.decodeByteArray(p.data, p.off, p.len));
        }
        boolean resized = false, moved = false;
        synchronized (lock) {
            if (screen == null || fw != w || fh != h || screen.getWidth() != w || screen.getHeight() != h) {
                Bitmap nb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                if (screen != null) {                 // stretch the old image so the screen doesn't go black
                    Canvas c = new Canvas(nb);
                    c.drawBitmap(screen, null, new android.graphics.Rect(0, 0, w, h), paint);
                    screen.recycle();
                }
                screen = nb;
                resized = !sameShape(fw, fh, w, h);       // aspect ratio changed — reset the view
                moved = !resized;
                fw = w;
                fh = h;
            }
            Canvas c = new Canvas(screen);
            for (int i = 0; i < decoded.size(); i++) {
                Bitmap b = decoded.get(i);
                if (b == null) {
                    whole = false;
                    continue;
                }
                c.drawBitmap(b, patches.get(i).x, patches.get(i).y, null);
                b.recycle();
            }
        }
        if (video) {                                 // back from H.264 to JPEG: its first picture is always a whole one
            video = false;
            post(() -> {
                if (!video) setBackgroundColor(Color.BLACK);
            });
        }
        if (resized) post(this::resetView);
        else if (moved) post(this::clamp);
        postInvalidate();
        return whole;
    }

    boolean hasImage() {
        synchronized (lock) {
            return screen != null || video;
        }
    }

    // ------------------------------------------------------------ view
    private float baseScale() {
        if (fw == 0 || fh == 0 || getWidth() == 0) return 1f;
        return Math.min(getWidth() / (float) fw, getHeight() / (float) fh);
    }

    private float scale() {
        return baseScale() * zoom;
    }

    /**
     * Phone on phone: screens are nearly the same shape, so the last few percent are filled by a tiny
     * stretch instead of black strips. Clearly different shapes (tablet, sideways) keep their proportions.
     */
    private static final float MAX_STRETCH = 1.08f;

    private float stretch(int room, int size) {
        if (!remotePhone || size == 0) return 1f;
        float k = room / (size * baseScale());
        return k > 1f && k <= MAX_STRETCH ? k : 1f;
    }

    private float sx() {
        return scale() * stretch(getWidth(), fw);
    }

    private float sy() {
        return scale() * stretch(getHeight(), fh);
    }

    void resetView() {
        zoom = 1f;
        clamp();
        invalidate();
    }

    private void clamp() {
        float iw = fw * sx(), ih = fh * sy();
        int w = getWidth(), h = getHeight();
        tx = iw <= w ? (w - iw) / 2f : Math.min(0, Math.max(w - iw, tx));
        ty = ih <= h ? (h - ih) / 2f : Math.min(0, Math.max(h - ih, ty));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        clamp();
        if (video) post(this::invalidate);               // 15.9: the picture below must move too
    }

    @Override
    protected void onDraw(Canvas canvas) {
        synchronized (lock) {
            if (screen == null && !video) return;
            if (screen != null) {
                canvas.save();
                canvas.translate(tx, ty);
                canvas.scale(sx(), sy());
                canvas.drawBitmap(screen, 0, 0, paint);
                canvas.restore();
            }
            if (tpActive()) drawCursor(canvas, tx + curX * fw * sx(), ty + curY * fh * sy());
        }
    }

    /** 7.2: the remote's screenshot has no mouse pointer — draw our own arrow where the cursor is. */
    private void drawCursor(Canvas c, float x, float y) {
        float d = getResources().getDisplayMetrics().density * 1.6f;
        arrow.reset();
        arrow.moveTo(x, y);
        arrow.lineTo(x, y + 16 * d);
        arrow.lineTo(x + 4.2f * d, y + 12.2f * d);
        arrow.lineTo(x + 7.2f * d, y + 18.5f * d);
        arrow.lineTo(x + 9.6f * d, y + 17.4f * d);
        arrow.lineTo(x + 6.7f * d, y + 11.2f * d);
        arrow.lineTo(x + 12 * d, y + 11.2f * d);
        arrow.close();
        c.drawPath(arrow, curFill);
        c.drawPath(arrow, curEdge);
    }

    private float nx(float px) {
        if (fw == 0) return 0;
        return Math.max(0f, Math.min(1f, (px - tx) / sx() / fw));
    }

    private float ny(float py) {
        if (fh == 0) return 0;
        return Math.max(0f, Math.min(1f, (py - ty) / sy() / fh));
    }

    // ------------------------------------------------------------ touch
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (host == null) return true;
        if (tpActive()) return touchpadEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                multi = false;
                dragging = false;
                pending = true;
                pressSent = false;
                downX = e.getX();
                downY = e.getY();
                if (remotePhone) postDelayed(phonePress, PHONE_PRESS_DELAY_MS);
                // phone: vibrate close to the moment the long press REALLY fires on the remote phone (delay + 150 + ~500 ms)
                postDelayed(longPress, remotePhone ? PHONE_LONG_MS : ViewConfiguration.getLongPressTimeout());
                break;

            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                removeCallbacks(phonePress);
                if (dragging || pressSent) host.mouse("up", "left", nx(e.getX(0)), ny(e.getY(0)));
                dragging = false;
                pressSent = false;
                pending = false;
                multi = true;
                scrollAcc = 0;
                twoFinger(e, true);
                break;

            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() == 3) {        // 3 fingers down to 2 — restart
                    twoFinger(e, true);
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (multi) {
                    if (e.getPointerCount() >= 2) twoFinger(e, false);
                    break;
                }
                float x = e.getX(), y = e.getY();
                if (pending && Math.hypot(x - downX, y - downY) > slop) {
                    pending = false;
                    dragging = true;
                    removeCallbacks(longPress);
                    removeCallbacks(phonePress);
                    if (!pressSent) {                  // in phone mode "down" may already have been sent
                        host.mouse("move", null, nx(downX), ny(downY));
                        host.mouse("down", "left", nx(downX), ny(downY));
                        pressSent = remotePhone;
                    }
                }
                if (dragging) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastMoveSent >= 15) {
                        lastMoveSent = now;
                        host.mouse("move", null, nx(x), ny(y));
                    }
                }
                break;

            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                removeCallbacks(phonePress);
                if (pressSent && !dragging) {
                    // 6.8 phone: finger held in place and released — the remote phone itself decides tap vs. long press
                    host.mouse("up", "left", nx(downX), ny(downY));
                } else if (pending) {
                    tap(e.getX(), e.getY());
                } else if (dragging) {
                    host.mouse("move", null, nx(e.getX()), ny(e.getY()));
                    host.mouse("up", "left", nx(e.getX()), ny(e.getY()));
                }
                pending = dragging = multi = pressSent = false;
                break;

            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                removeCallbacks(phonePress);
                if (dragging || pressSent) host.mouse("up", "left", nx(e.getX()), ny(e.getY()));
                pending = dragging = multi = pressSent = false;
                break;
        }
        return true;
    }

    // ------------------------------------------------------------ 7.2: touchpad mode
    private boolean touchpadEvent(MotionEvent e) {
        long now = SystemClock.uptimeMillis();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                multi = false;
                pending = true;
                tpDragging = false;
                tpDragArmed = now - tpLastTapUp < 280;     // second finger-down right after a tap
                downX = tpLastX = e.getX();
                downY = tpLastY = e.getY();
                tpLastT = now;
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                break;

            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                if (tpDragging) host.mouse("up", "left", curX, curY);
                tpDragging = tpDragArmed = false;
                pending = false;
                multi = true;
                twoMoved = false;
                twoDownAt = now;
                scrollAcc = 0;
                twoFinger(e, true);
                break;

            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() == 3) twoFinger(e, true);
                break;

            case MotionEvent.ACTION_MOVE:
                if (multi) {
                    if (e.getPointerCount() >= 2) {
                        float before = prevCy, dBefore = prevDist;
                        twoFinger(e, false);
                        if (Math.abs(prevCy - before) > 2 || Math.abs(prevDist - dBefore) > 4) twoMoved = true;
                    }
                    break;
                }
                float x = e.getX(), y = e.getY();
                if (pending && Math.hypot(x - downX, y - downY) > slop / 2f) {
                    pending = false;
                    removeCallbacks(longPress);
                    if (tpDragArmed) {                      // double-tap and hold → drag
                        tpDragging = true;
                        host.vibrate();
                        host.mouse("move", null, curX, curY);
                        host.mouse("down", "left", curX, curY);
                    }
                }
                if (!pending) moveCursor(x - tpLastX, y - tpLastY, Math.max(1, now - tpLastT));
                tpLastX = x;
                tpLastY = y;
                tpLastT = now;
                break;

            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (multi) {
                    // two-finger tap (no scroll / zoom) = right click
                    if (!twoMoved && now - twoDownAt < 350) clickAt("right");
                } else if (tpDragging) {
                    host.mouse("up", "left", curX, curY);
                } else if (pending) {
                    clickAt("left");                        // a quick second tap = double click on the PC
                    tpLastTapUp = now;
                }
                pending = multi = tpDragging = tpDragArmed = false;
                break;

            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                if (tpDragging) host.mouse("up", "left", curX, curY);
                pending = multi = tpDragging = tpDragArmed = false;
                break;
        }
        return true;
    }

    /** Moves the cursor by a finger delta (px) with pointer acceleration: slow = precise, fast = far. */
    private void moveCursor(float dx, float dy, long dtMs) {
        if (fw == 0 || fh == 0) return;
        float speed = (float) Math.hypot(dx, dy) / dtMs;              // px per ms
        float accel = Math.max(0.6f, Math.min(2.2f, 0.6f + speed * 0.8f));
        float s = scale();
        curX = Math.max(0f, Math.min(1f, curX + dx * accel / (fw * s)));
        curY = Math.max(0f, Math.min(1f, curY + dy * accel / (fh * s)));
        followCursor();
        long now = SystemClock.uptimeMillis();
        if (now - lastMoveSent >= 15) {
            lastMoveSent = now;
            host.mouse("move", null, curX, curY);
        }
        invalidate();
    }

    /** When zoomed in, pan so the cursor stays on screen. */
    private void followCursor() {
        if (zoom <= 1.02f) return;
        float s = scale(), m = getWidth() * 0.12f;
        float px = tx + curX * fw * s, py = ty + curY * fh * s;
        if (px < m) tx += m - px;
        else if (px > getWidth() - m) tx -= px - (getWidth() - m);
        if (py < m) ty += m - py;
        else if (py > getHeight() - m) ty -= py - (getHeight() - m);
        clamp();
    }

    private void clickAt(String button) {
        host.mouse("move", null, curX, curY);
        host.mouse("down", button, curX, curY);
        host.mouse("up", button, curX, curY);
    }

    private void tap(float px, float py) {
        float x = nx(px), y = ny(py);
        long now = SystemClock.uptimeMillis();
        // double click: if the second tap is near the first, press the same point (Windows needs the exact spot)
        if (now - lastTapTime < 400 && Math.hypot(px - lastTapPx, py - lastTapPy) < slop * 2) {
            x = lastTapNx;
            y = lastTapNy;
        }
        lastTapTime = now;
        lastTapNx = x;
        lastTapNy = y;
        lastTapPx = px;
        lastTapPy = py;
        host.mouse("move", null, x, y);
        host.mouse("down", "left", x, y);
        host.mouse("up", "left", x, y);
    }

    private void onLongPress() {
        if (!pending || host == null) return;
        if (tpActive()) {                                 // touchpad: long press = right click at the cursor
            pending = false;
            host.vibrate();
            clickAt("right");
            return;
        }
        if (remotePhone) {
            // 6.8: on a phone a long press = keep the finger down (not right click → "Back"). The finger is still down,
            // "up" is sent on release; if you move — it's a drag (moving the icon).
            onPhonePress();
            host.vibrate();
            return;                                      // stays pending: move → drag, release → up
        }
        pending = false;
        float x = nx(downX), y = ny(downY);
        host.vibrate();
        host.mouse("move", null, x, y);
        host.mouse("down", "right", x, y);
        host.mouse("up", "right", x, y);
    }

    private void twoFinger(MotionEvent e, boolean start) {
        float cx = (e.getX(0) + e.getX(1)) / 2f;
        float cy = (e.getY(0) + e.getY(1)) / 2f;
        float dist = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
        if (!start && prevDist > 0) {
            float ratio = dist / prevDist;
            float nz = Math.max(1f, Math.min(6f, zoom * ratio));
            float imgX = (prevCx - tx) / sx(), imgY = (prevCy - ty) / sy();
            boolean zoomed = nz > 1.02f || zoom > 1.02f;
            zoom = nz;
            if (zoomed) {                             // zoom in/out + pan
                tx = cx - imgX * sx();
                ty = cy - imgY * sy();
                clamp();
                invalidate();
            } else {                                  // not zoomed: two fingers = scroll
                if (zoom != 1f) {
                    zoom = 1f;
                    clamp();
                    invalidate();
                }
                scrollAcc += cy - prevCy;
                int step = Math.max(24, getHeight() / 25);
                while (Math.abs(scrollAcc) >= step) {
                    int dir = scrollAcc > 0 ? 1 : -1;     // finger down → content up
                    host.scroll(dir);
                    scrollAcc -= dir * step;
                }
            }
        }
        prevCx = cx;
        prevCy = cy;
        prevDist = dist;
    }

    // ------------------------------------------------------------ keyboard
    private String composing = "";

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_ACTION_NONE;
        composing = "";
        return new BaseInputConnection(this, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                replaceComposing(text.toString());
                composing = "";
                return true;
            }

            @Override
            public boolean setComposingText(CharSequence text, int newCursorPosition) {
                replaceComposing(text.toString());
                composing = text.toString();
                return true;
            }

            @Override
            public boolean finishComposingText() {
                composing = "";
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int before, int after) {
                int n = before <= 0 && after > 0 ? 0 : Math.max(1, before);
                for (int i = 0; i < n; i++) press("backspace", null);
                for (int i = 0; i < after; i++) press("delete", null);
                return true;
            }

            @Override
            public boolean sendKeyEvent(KeyEvent ev) {
                if (ev.getAction() == KeyEvent.ACTION_DOWN) handleKey(ev);
                return true;
            }

            @Override
            public boolean performEditorAction(int action) {
                press("enter", null);
                return true;
            }
        };
    }

    /** When the composing text changes, send only the difference (deleted letters → backspace). */
    private void replaceComposing(String now) {
        String old = composing;
        int common = 0;
        while (common < old.length() && common < now.length() && old.charAt(common) == now.charAt(common)) common++;
        for (int i = common; i < old.length(); i++) press("backspace", null);
        typeText(now.substring(common));
    }

    void typeText(String s) {
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\n') press("enter", null);
            else if (cp == '\t') press("tab", null);
            else if (cp == ' ') press("space", null);
            else press(null, new String(Character.toChars(cp)));
        }
    }

    private void press(String special, String ch) {
        if (host != null) host.key(special, ch);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent ev) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyDown(keyCode, ev);
        }
        return handleKey(ev) || super.onKeyDown(keyCode, ev);
    }

    private boolean handleKey(KeyEvent ev) {
        String sp = special(ev.getKeyCode());
        if (sp != null) {
            press(sp, null);
            return true;
        }
        int u = ev.getUnicodeChar();
        if (u > 0) {
            typeText(new String(Character.toChars(u)));
            return true;
        }
        return false;
    }

    static String special(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DEL: return "backspace";
            case KeyEvent.KEYCODE_FORWARD_DEL: return "delete";
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return "enter";
            case KeyEvent.KEYCODE_TAB: return "tab";
            case KeyEvent.KEYCODE_ESCAPE: return "esc";
            case KeyEvent.KEYCODE_SPACE: return "space";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_MOVE_HOME: return "home";
            case KeyEvent.KEYCODE_MOVE_END: return "end";
            case KeyEvent.KEYCODE_PAGE_UP: return "page_up";
            case KeyEvent.KEYCODE_PAGE_DOWN: return "page_down";
            case KeyEvent.KEYCODE_INSERT: return "insert";
            default:
                if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12)
                    return "f" + (code - KeyEvent.KEYCODE_F1 + 1);
                return null;
        }
    }
}
