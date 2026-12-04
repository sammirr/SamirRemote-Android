package az.samir.remote;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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

/** Uzaq ekranı çəkir; toxunuşları siçana, klaviaturanı düymələrə çevirir. */
public class RemoteView extends View {

    /** ViewerActivity bunu həyata keçirir. */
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

    // görünüş: S = əsas miqyas * zoom; tx, ty = sürüşmə
    private float zoom = 1f, tx, ty;

    // toxunuş vəziyyəti
    private final int slop;
    private boolean pending, dragging, multi;
    private float downX, downY;
    private long lastMoveSent;
    private float prevCx, prevCy, prevDist, scrollAcc;
    private long lastTapTime;
    private float lastTapNx = -1, lastTapNy = -1, lastTapPx, lastTapPy;
    private final Runnable longPress = this::onLongPress;
    // 6.8: qarşı tərəf telefondursa barmaq "həqiqi" ötürülür: qısa gecikmədən sonra "down" göndərilir və
    // buraxılana qədər saxlanılır → tətbiq ikonunu basıb saxlamaq, sürükləmək, mətni seçmək işləyir.
    private boolean remotePhone;
    private boolean pressSent;                       // telefon rejimi: "down" artıq göndərilib
    private static final long PHONE_PRESS_DELAY_MS = 110;   // bundan tez başlayan 2-ci barmaq (pinch) toxunuş sayılmasın
    private static final long PHONE_LONG_MS = 760;
    private final Runnable phonePress = this::onPhonePress;

    public RemoteView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setFocusable(true);
        setFocusableInTouchMode(true);
        slop = ViewConfiguration.get(c).getScaledTouchSlop() * 2;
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

    // ------------------------------------------------------------ kadrlar (şəbəkə thread-i)
    void applyFrame(int w, int h, List<Proto.Patch> patches) {
        List<Bitmap> decoded = new ArrayList<>(patches.size());
        for (Proto.Patch p : patches) {
            decoded.add(BitmapFactory.decodeByteArray(p.data, p.off, p.len));
        }
        boolean resized = false;
        synchronized (lock) {
            if (screen == null || fw != w || fh != h) {
                Bitmap nb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                if (screen != null) {                 // köhnə şəkli uzat ki, ekran qaralmasın
                    Canvas c = new Canvas(nb);
                    c.drawBitmap(screen, null, new android.graphics.Rect(0, 0, w, h), paint);
                    screen.recycle();
                }
                screen = nb;
                resized = fw == 0 || (fw * h != fh * w);  // nisbət dəyişibsə görünüşü sıfırla
                fw = w;
                fh = h;
            }
            Canvas c = new Canvas(screen);
            for (int i = 0; i < decoded.size(); i++) {
                Bitmap b = decoded.get(i);
                if (b == null) continue;
                c.drawBitmap(b, patches.get(i).x, patches.get(i).y, null);
                b.recycle();
            }
        }
        if (resized) post(this::resetView);
        postInvalidate();
    }

    boolean hasImage() {
        synchronized (lock) {
            return screen != null;
        }
    }

    // ------------------------------------------------------------ görünüş
    private float baseScale() {
        if (fw == 0 || fh == 0 || getWidth() == 0) return 1f;
        return Math.min(getWidth() / (float) fw, getHeight() / (float) fh);
    }

    private float scale() {
        return baseScale() * zoom;
    }

    void resetView() {
        zoom = 1f;
        clamp();
        invalidate();
    }

    private void clamp() {
        float s = scale();
        float iw = fw * s, ih = fh * s;
        int w = getWidth(), h = getHeight();
        tx = iw <= w ? (w - iw) / 2f : Math.min(0, Math.max(w - iw, tx));
        ty = ih <= h ? (h - ih) / 2f : Math.min(0, Math.max(h - ih, ty));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        clamp();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        synchronized (lock) {
            if (screen == null) return;
            canvas.save();
            canvas.translate(tx, ty);
            float s = scale();
            canvas.scale(s, s);
            canvas.drawBitmap(screen, 0, 0, paint);
            canvas.restore();
        }
    }

    private float nx(float px) {
        if (fw == 0) return 0;
        return Math.max(0f, Math.min(1f, (px - tx) / scale() / fw));
    }

    private float ny(float py) {
        if (fh == 0) return 0;
        return Math.max(0f, Math.min(1f, (py - ty) / scale() / fh));
    }

    // ------------------------------------------------------------ toxunuş
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (host == null) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                multi = false;
                dragging = false;
                pending = true;
                pressSent = false;
                downX = e.getX();
                downY = e.getY();
                if (remotePhone) postDelayed(phonePress, PHONE_PRESS_DELAY_MS);
                // telefon: titrəmə qarşı telefonda uzun basmanın HƏQİQƏTƏN işlədiyi ana yaxın olsun (gecikmə + 150 + ~500 ms)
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
                if (e.getPointerCount() == 3) {        // 3 barmaqdan 2 qalır — yenidən başla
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
                    if (!pressSent) {                  // telefon rejimində "down" artıq gedib ola bilər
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
                    // 6.8 telefon: barmaq yerində saxlanılıb buraxıldı — qarşı telefon özü toxunuş/uzun basma qərar verir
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

    private void tap(float px, float py) {
        float x = nx(px), y = ny(py);
        long now = SystemClock.uptimeMillis();
        // cüt klik: ikinci toxunuş birincinin yanındadırsa, eyni nöqtəyə bas (Windows dəqiq yer istəyir)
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
        if (remotePhone) {
            // 6.8: telefonda uzun basma = barmağı saxlamaq (sağ klik → "Geri" deyil). Barmaq hələ basılıdır,
            // buraxanda "up" gedəcək; hərəkət etsən — sürükləmə (ikonu yerindən oynatmaq).
            onPhonePress();
            host.vibrate();
            return;                                      // pending qalır: hərəkət → sürükləmə, buraxma → up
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
            float s0 = scale();
            float nz = Math.max(1f, Math.min(6f, zoom * ratio));
            float imgX = (prevCx - tx) / s0, imgY = (prevCy - ty) / s0;
            boolean zoomed = nz > 1.02f || zoom > 1.02f;
            zoom = nz;
            if (zoomed) {                             // böyüt/kiçilt + gəzdir
                float s1 = scale();
                tx = cx - imgX * s1;
                ty = cy - imgY * s1;
                clamp();
                invalidate();
            } else {                                  // böyüdülməyib: iki barmaq = scroll
                if (zoom != 1f) {
                    zoom = 1f;
                    clamp();
                    invalidate();
                }
                scrollAcc += cy - prevCy;
                int step = Math.max(24, getHeight() / 25);
                while (Math.abs(scrollAcc) >= step) {
                    int dir = scrollAcc > 0 ? 1 : -1;     // barmaq aşağı → məzmun yuxarı
                    host.scroll(dir);
                    scrollAcc -= dir * step;
                }
            }
        }
        prevCx = cx;
        prevCy = cy;
        prevDist = dist;
    }

    // ------------------------------------------------------------ klaviatura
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
                int n = Math.max(1, before);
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

    /** Tərkib mətni dəyişəndə yalnız fərqi göndərir (silinən hərflər → backspace). */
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
            else if (cp <= 0xffff) press(null, new String(Character.toChars(cp)));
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
