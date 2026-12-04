package az.samir.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Point;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Uzaqdan gələn siçan/klaviaturanı telefona çevirir:
 *   sol düymə = barmaq (sıxıb saxla = uzun basma, dart = canlı sürüşdürmə),
 *   sağ klik = Geri, orta klik = Ana ekran, təkər = yuxarı/aşağı sürüşdürmə,
 *   klaviatura = seçilmiş yazı sahəsinə mətn, Ctrl+C/X = seçilən mətn kompüterə gedir.
 */
final class PhoneInput implements PhoneHost.Input {
    private final Context ctx;
    private final Handler h;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Consumer<String> clipboardSink;    // telefon → kompüter
    private volatile String lastClipFromRemote;

    // sol düymə (canlı barmaq — Android 8+)
    private boolean leftDown, moved, liveStarted;
    // ekranın yuxarı/aşağı kənarından sürüşdürmə (bildiriş paneli, ana ekran) — sistem jestləri
    private int edge;                       // 0 = yox, 1 = yuxarı kənar, 2 = aşağı kənar
    private long shadeOpenedAt;             // bildiriş paneli bu vaxt açılıb (ikinci sürüşdürmə = sürətli ayarlar)
    private long downTime;
    private float startX, startY, lastX, lastY;
    private float hoverX = -1, hoverY = -1;
    private Object stroke;                               // GestureDescription.StrokeDescription
    private long lastSeg;
    private Path oldPath;                                // Android 7 üçün (buraxanda oynadılır)

    // Qısa toxunuşu tək, tam jestlə göndərmək üçün — canlı barmaq yalnız həqiqi
    // sürüşmə/uzun basma olanda başlayır (yoxsa down+up yarışıb toxunuş itir).
    private static final long LIVE_DELAY_MS = 150;   // bundan qısa toxunuş = tək təmiz jest (yarışsız)
    private final Runnable beginLive = () -> {
        if (!leftDown || liveStarted) return;
        liveStarted = true;
        stroke = null;
        Path p = new Path();
        p.moveTo(lastX, lastY);
        segment(p, true, true);
    };

    // təkər
    private int scrollAcc;
    private final Runnable flushScroll = this::doScroll;

    private final Set<String> mods = new HashSet<>();

    PhoneInput(Context ctx) {
        this.ctx = ctx;
        HandlerThread t = new HandlerThread("phone-input");
        t.start();
        h = new Handler(t.getLooper());
    }

    void setClipboardSink(Consumer<String> sink) {
        clipboardSink = sink;
    }

    String lastRemoteClip() {
        return lastClipFromRemote;
    }

    private static RemoteInputService svc() {
        return RemoteInputService.instance;
    }

    private Point screen() {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        wm.getDefaultDisplay().getRealSize(p);
        return p;
    }

    private static boolean live() {
        return Build.VERSION.SDK_INT >= 26;
    }

    // ------------------------------------------------------------ ekranı yandır (uzaqdan idarə üçün)
    private PowerManager.WakeLock keepOn;      // idarə boyu ekranı açıq saxlayan kilid

    private PowerManager pwr() {
        return (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
    }

    private boolean screenOn() {
        PowerManager pm = pwr();
        return pm == null || pm.isInteractive();
    }

    /** Ekran sönülüdürsə yandırır (bir anlıq wake lock ilə). */
    @SuppressWarnings("deprecation")
    private void wakeOneShot() {
        try {
            PowerManager pm = pwr();
            if (pm == null || pm.isInteractive()) return;
            PowerManager.WakeLock w = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE, "SamirBeam:wake");
            w.acquire(4000);                 // ekranı yandırır, 4 san sonra özü buraxılır
        } catch (Exception ignored) {
        }
    }

    /** İdarə boyu ekranı açıq saxla (sönməsin). */
    @SuppressWarnings("deprecation")
    private void acquireKeepOn() {
        try {
            PowerManager pm = pwr();
            if (pm == null) return;
            if (keepOn == null) {
                keepOn = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                        "SamirBeam:keep");
                keepOn.setReferenceCounted(false);
            }
            if (!keepOn.isHeld()) keepOn.acquire(60 * 60 * 1000L);   // ən çox 1 saat
        } catch (Exception ignored) {
        }
    }

    private void releaseKeepOn() {
        try {
            if (keepOn != null && keepOn.isHeld()) keepOn.release();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ 5.4: qoşulanda ekran sönməsin
    // PC qoşulan kimi ekran açıq saxlanılır, bağlantı kəsilən kimi telefon öz normal sönmə vaxtına qayıdır.
    // Ayarlara heç nə yazılmır: kilid 10 dəqiqəlikdir və hər 4 dəqiqədə yenilənir — proqram ilişsə/ölsə
    // ekran ən çox 10 dəqiqə sonra özü normala qayıdır (Android ölən prosesin kilidini dərhal buraxır).
    private static final long KEEP_MS = 10 * 60 * 1000L, RENEW_MS = 4 * 60 * 1000L;
    private volatile boolean sessionKeep;        // PC qoşuludur
    private volatile boolean keepPaused;         // PC-dən "Kilidlə" basılıb — ekrana toxunana qədər saxlama
    private android.view.View keepView;          // vivo/OEM ehtiyatı: görünməz 1px pəncərə (FLAG_KEEP_SCREEN_ON)

    private final Runnable keepRenew = new Runnable() {
        @Override
        public void run() {
            if (!sessionKeep || keepPaused) return;
            holdScreen(false);
            main.postDelayed(this, RENEW_MS);
        }
    };

    /** HostService çağırır: on=true — qoşulma başladı, on=false — bitdi. */
    void sessionAwake(boolean on) {
        main.post(() -> {
            sessionKeep = on;
            keepPaused = false;
            main.removeCallbacks(keepRenew);
            if (on) {
                holdScreen(true);
                addKeepView();
                main.postDelayed(keepRenew, RENEW_MS);
            } else {
                removeKeepView();
                releaseKeepOn();                         // ON_AFTER_RELEASE: normal sönmə vaxtı buradan sayılır
            }
        });
    }

    /** "Kilidlə" əmri: saxlamağı dayandır (yoxsa ekran sönməz). */
    private void pauseKeep() {
        main.post(() -> {
            if (!sessionKeep) return;
            keepPaused = true;
            main.removeCallbacks(keepRenew);
            removeKeepView();
            releaseKeepOn();
        });
    }

    /** Ekrana toxunuş və ya "Ekranı yandır": saxlamağı yenidən başlat. */
    private void resumeKeep() {
        main.post(() -> {
            if (!sessionKeep || !keepPaused) return;
            keepPaused = false;
            holdScreen(true);
            addKeepView();
            main.removeCallbacks(keepRenew);
            main.postDelayed(keepRenew, RENEW_MS);
        });
    }

    @SuppressWarnings("deprecation")
    private void holdScreen(boolean wakeUp) {
        try {
            PowerManager pm = pwr();
            if (pm == null) return;
            if (keepOn == null) {
                keepOn = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                        "SamirBeam:keep");
                keepOn.setReferenceCounted(false);
            }
            if (wakeUp && !pm.isInteractive()) wakeOneShot();
            keepOn.acquire(KEEP_MS);                     // təkrar çağırış müddəti yeniləyir
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void addKeepView() {
        if (keepView != null) return;
        try {
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(ctx)) return;
            android.view.WindowManager wm = (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            android.view.View v = new android.view.View(ctx);
            int type = Build.VERSION.SDK_INT >= 26
                    ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : android.view.WindowManager.LayoutParams.TYPE_PHONE;
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    1, 1, type,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    android.graphics.PixelFormat.TRANSPARENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            wm.addView(v, lp);
            keepView = v;
        } catch (Exception ignored) {
            keepView = null;
        }
    }

    private void removeKeepView() {
        android.view.View v = keepView;
        keepView = null;
        if (v == null) return;
        try {
            ((android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).removeView(v);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ siçan
    @Override
    public void pointer(String type, String button, double nx, double ny) {
        h.post(() -> {
            Point s = screen();
            float x = clamp((float) (nx * (s.x - 1)), 0, s.x - 1);
            float y = clamp((float) (ny * (s.y - 1)), 0, s.y - 1);
            hoverX = x;
            hoverY = y;
            boolean left = button == null || "left".equals(button);
            switch (type) {
                case "down":
                    if (!left) break;
                    if (!screenOn()) wakeOneShot();             // sönülü ekrana toxunanda yansın
                    if (keepPaused) resumeKeep();               // 5.4: toxunuş — ekranı yenə açıq saxla
                    leftDown = true;
                    moved = false;
                    liveStarted = false;
                    stroke = null;
                    downTime = SystemClock.uptimeMillis();
                    startX = lastX = x;
                    startY = lastY = y;
                    // 6.4: yuxarı zona genişləndi (4% → 8%): status panelini "canlı barmaqla" çəkəndə bəzi telefonlarda
                    // (vivo/Xiaomi) barmaq buraxılan an panel geri bağlanırdı — indi sistem əmri ilə açılır və açıq qalır
                    edge = y <= Math.max(s.y * 0.08f, 64) ? 1 : (y >= s.y - Math.max(s.y * 0.03f, 40) ? 2 : 0);
                    if (edge != 0) {
                        // Sistem kənar jestləri əlçatımlılıq toxunuşu ilə etibarlı açılmır (xüsusən Samsung) —
                        // barmağı buraxanda istiqamətə görə sistem əmri veririk.
                        h.removeCallbacks(beginLive);
                    } else if (live()) {
                        h.removeCallbacks(beginLive);
                        h.postDelayed(beginLive, LIVE_DELAY_MS);   // qısa toxunuşsa heç başlamayacaq
                    } else {
                        oldPath = new Path();
                        oldPath.moveTo(x, y);
                    }
                    break;
                case "move":
                    if (!leftDown) break;
                    if (Math.hypot(x - startX, y - startY) > 12) moved = true;
                    if (edge != 0) { lastX = x; lastY = y; break; }
                    if (live()) {
                        if (!liveStarted) {
                            if (!moved) { lastX = x; lastY = y; break; }   // hələ həqiqi hərəkət yoxdur
                            // həqiqi sürüşmə başladı — canlı barmağı dərhal başlat
                            h.removeCallbacks(beginLive);
                            liveStarted = true;
                            stroke = null;
                            Path sp = new Path();
                            sp.moveTo(startX, startY);
                            if (Math.hypot(x - startX, y - startY) >= 1) sp.lineTo(x, y);
                            segment(sp, true, true);
                            lastX = x; lastY = y;
                            break;
                        }
                        if (Math.hypot(x - lastX, y - lastY) < 2) break;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastSeg < 12) break;           // çox tez-tez göndərmə
                        Path p = new Path();
                        p.moveTo(lastX, lastY);
                        p.lineTo(x, y);
                        segment(p, false, true);
                    } else {
                        if (Math.hypot(x - lastX, y - lastY) < 2) break;
                        oldPath.lineTo(x, y);
                    }
                    lastX = x;
                    lastY = y;
                    break;
                case "up":
                    if ("right".equals(button)) {
                        global(AccessibilityService.GLOBAL_ACTION_BACK);
                        break;
                    }
                    if ("middle".equals(button)) {
                        global(AccessibilityService.GLOBAL_ACTION_HOME);
                        break;
                    }
                    if (!leftDown) break;
                    leftDown = false;
                    if (edge != 0) {
                        int e = edge;
                        edge = 0;
                        if (edgeSwipe(e, x, y, s)) break;
                        tapAt(startX, startY, Math.max(80, Math.min(SystemClock.uptimeMillis() - downTime, 3000)));
                        break;
                    }
                    if (live()) {
                        h.removeCallbacks(beginLive);
                        long held = SystemClock.uptimeMillis() - downTime;
                        if (liveStarted) {
                            // uzun basma və ya sürüşmə — canlı jesti tamamla
                            Path p = new Path();
                            p.moveTo(lastX, lastY);
                            if (Math.hypot(x - lastX, y - lastY) >= 1) p.lineTo(x, y);
                            else p.lineTo(lastX, Math.min(s.y - 1, lastY + 1));   // 6.4: boş yol olmasın — barmaq mütləq qalxsın
                            segment(p, false, false);
                            stroke = null;
                        } else {
                            // sürətli toxunuş — tam, etibarlı TƏK jest (yarış yoxdur)
                            long dur = held >= 400 ? Math.min(held, 3000) : Math.max(80, held);
                            tapAt(startX, startY, dur);
                        }
                    } else {
                        long dur = SystemClock.uptimeMillis() - downTime;
                        Path p = oldPath;
                        if (!moved) {
                            dur = dur >= 450 ? Math.min(dur, 3000) : 80;
                            tapAt(startX, startY, dur);
                        } else {
                            p.lineTo(x, y);
                            dur = Math.max(120, Math.min(dur, 3000));
                            gesture(p, dur);
                        }
                        oldPath = null;
                    }
                    break;
                default:
                    break;
            }
        });
    }

    /** Android 8+: barmağı ekranda saxlayıb hissə-hissə hərəkət etdirir. */
    private void segment(Path p, boolean first, boolean willContinue) {
        RemoteInputService s = svc();
        if (s == null) return;
        try {
            GestureDescription.StrokeDescription sd;
            long dur = first ? 1 : Math.max(1, Math.min(60, SystemClock.uptimeMillis() - lastSeg));
            if (first || stroke == null) {
                sd = new GestureDescription.StrokeDescription(p, 0, dur, willContinue);
            } else {
                sd = ((GestureDescription.StrokeDescription) stroke).continueStroke(p, 0, dur, willContinue);
            }
            stroke = willContinue ? sd : null;
            lastSeg = SystemClock.uptimeMillis();
            s.dispatchGesture(new GestureDescription.Builder().addStroke(sd).build(), null, null);
        } catch (Exception e) {
            stroke = null;
        }
    }

    @Override
    public void scroll(int dy) {
        h.post(() -> {
            scrollAcc += dy;
            h.removeCallbacks(flushScroll);
            h.postDelayed(flushScroll, 90);
        });
    }

    private void doScroll() {
        int n = scrollAcc;
        scrollAcc = 0;
        if (n == 0 || leftDown) return;
        Point s = screen();
        float cx = hoverX >= 0 ? hoverX : s.x / 2f;
        float cy = hoverY >= 0 ? hoverY : s.y / 2f;
        float dist = Math.min(s.y * 0.6f, Math.abs(n) * s.y / 7f);
        // təkər yuxarı (dy > 0) → məzmun aşağı gəlməlidir → barmaq aşağı hərəkət edir
        float y0 = clamp(n > 0 ? cy - dist / 2 : cy + dist / 2, 5, s.y - 5);
        float y1 = clamp(n > 0 ? cy + dist / 2 : cy - dist / 2, 5, s.y - 5);
        Path p = new Path();
        p.moveTo(clamp(cx, 5, s.x - 5), y0);
        p.lineTo(clamp(cx, 5, s.x - 5), y1);
        gesture(p, 220);
    }

    private static float clamp(float v, float a, float b) {
        return Math.max(a, Math.min(b, v));
    }

    /** Kənardan sürüşdürmə: yuxarıdan aşağı = bildirişlər (uzun/ikinci dəfə = sürətli ayarlar),
     *  aşağıdan yuxarı = ana ekran (yuxarıda saxlasan = son tətbiqlər). true = jest kimi icra olundu. */
    private boolean edgeSwipe(int e, float x, float y, Point s) {
        float need = s.y * 0.06f;
        long now = SystemClock.uptimeMillis();
        if (e == 1 && y - startY > need) {
            // 6.4: sağ yarıdan çəkmək = idarə mərkəzi / sürətli ayarlar (Wi-Fi burada), sol yarı = bildirişlər
            boolean quick = startX > s.x * 0.5f || (y - startY) > s.y * 0.45f || now - shadeOpenedAt < 20_000;
            global(quick ? AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                         : AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
            shadeOpenedAt = quick ? 0 : now;
            return true;
        }
        if (e == 2 && startY - y > need) {
            boolean held = now - downTime > 900;
            global(held ? AccessibilityService.GLOBAL_ACTION_RECENTS : AccessibilityService.GLOBAL_ACTION_HOME);
            shadeOpenedAt = 0;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------ qorunan sistem pəncərələri
    /** Bu paketlərdə düymələr "həssas"dır (quraşdırma, icazə, Play Protect) — toxunuş əvəzinə birbaşa basılır. */
    private static final String[] SECURE_PKGS = {
            "packageinstaller", "permissioncontroller", "com.android.settings", "com.samsung.android.settings",
            "com.android.vending", "com.google.android.gms", "com.samsung.android.sm",
            "com.samsung.android.lool", "com.android.intentresolver"};

    private static boolean securePkg(CharSequence pkg) {
        if (pkg == null) return false;
        String p = pkg.toString();
        for (String s : SECURE_PKGS) if (p.contains(s)) return true;
        return false;
    }

    /** Qısa toxunuş: qorunan pəncərədə düyməni birbaşa bas (ACTION_CLICK), alınmasa adi toxunuş. */
    private void tapAt(float x, float y, long dur) {
        if (dur < 400 && nodeClick(x, y)) return;
        Path p = new Path();
        p.moveTo(x, y);
        gesture(p, dur);
    }

    private boolean nodeClick(float x, float y) {
        RemoteInputService s = svc();
        if (s == null) return false;
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = s.getWindows();
            android.view.accessibility.AccessibilityWindowInfo top = null;
            android.graphics.Rect r = new android.graphics.Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {   // yuxarıdan aşağı sıralanıb
                w.getBoundsInScreen(r);
                if (!r.contains((int) x, (int) y)) continue;
                if (top == null || w.getLayer() > top.getLayer()) top = w;
            }
            if (top == null) return false;
            AccessibilityNodeInfo root = top.getRoot();
            if (root == null || !securePkg(root.getPackageName())) return false;
            AccessibilityNodeInfo hit = deepest(root, (int) x, (int) y, r);
            AccessibilityNodeInfo n = hit;
            while (n != null && !n.isClickable()) n = n.getParent();     // ən yaxın basıla bilən valideyn
            if (n == null || !n.isEnabled()) return false;
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Exception e) {
            return false;
        }
    }

    /** Nöqtəni ehtiva edən ən dərin görünən node. */
    private static AccessibilityNodeInfo deepest(AccessibilityNodeInfo n, int x, int y, android.graphics.Rect r) {
        AccessibilityNodeInfo best = n;
        for (int depth = 0; depth < 64; depth++) {
            AccessibilityNodeInfo next = null;
            for (int i = best.getChildCount() - 1; i >= 0; i--) {         // üstdəki uşaq sonda olur
                AccessibilityNodeInfo c = best.getChild(i);
                if (c == null || !c.isVisibleToUser()) continue;
                c.getBoundsInScreen(r);
                if (r.contains(x, y)) { next = c; break; }
            }
            if (next == null) break;
            best = next;
        }
        return best;
    }

    private void gesture(Path p, long dur) {
        RemoteInputService s = svc();
        if (s == null) return;
        try {
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, dur)))
                    .build();
            s.dispatchGesture(g, null, null);
        } catch (Exception ignored) {
        }
    }

    private void global(int action) {
        RemoteInputService s = svc();
        if (s != null) s.performGlobalAction(action);
    }

    // ------------------------------------------------------------ telefon düymələri
    @Override
    public void phoneAction(String a) {
        h.post(() -> {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            switch (a) {
                case "back": global(AccessibilityService.GLOBAL_ACTION_BACK); break;
                case "home": global(AccessibilityService.GLOBAL_ACTION_HOME); break;
                case "recents": global(AccessibilityService.GLOBAL_ACTION_RECENTS); break;
                case "notifications": global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS); break;
                case "quick_settings": global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS); break;
                case "power": global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG); break;
                case "wake":                                    // ekranı yandır və açıq saxla
                    wakeOneShot();
                    if (sessionKeep) resumeKeep();
                    else acquireKeepOn();
                    break;
                case "lock":
                    pauseKeep();                                // 5.4: qoşulma vaxtı saxlamanı da dayandır
                    releaseKeepOn();                            // açıq saxlamağı burax, sonra kilidlə
                    if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
                    break;
                case "screenshot":
                    if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                    break;
                case "vol_up":
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    break;
                case "vol_down":
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    break;
                case "mute":
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                    break;
                default:
                    break;
            }
        });
    }

    // ------------------------------------------------------------ klaviatura
    @Override
    public void key(boolean down, String special, String ch) {
        h.post(() -> {
            if (special != null && isMod(special)) {
                if (down) mods.add(special);
                else mods.remove(special);
                return;
            }
            if (!down) return;
            boolean ctrl = mods.contains("ctrl_l") || mods.contains("ctrl_r");
            if (ch != null) {
                if (ctrl) {
                    switch (ch.toLowerCase()) {
                        case "c": copySelection(false); return;
                        case "x": copySelection(true); return;
                        case "v":
                            // PC Ctrl+V-dən əvvəl öz buferini göndərir ('C'), o isə əsas thread-də yazılır.
                            // Yapışdırmanı ondan SONRA et — yoxsa köhnə bufer yapışar.
                            main.post(() -> h.post(() -> {
                                if (ime() && Ime.menu(android.R.id.paste)) return;
                                nodeAction(AccessibilityNodeInfo.ACTION_PASTE);
                            }));
                            return;
                        case "a":
                            if (ime() && Ime.menu(android.R.id.selectAll)) return;
                            selectAll(); return;
                        case "z":
                            if (ime()) Ime.key(android.view.KeyEvent.KEYCODE_Z, android.view.KeyEvent.META_CTRL_ON);
                            return;
                        default: return;
                    }
                }
                insert(ch);
                return;
            }
            if (special == null) return;
            switch (special) {
                case "space": insert(" "); break;
                case "backspace": backspace(); break;
                case "enter": enter(); break;
                case "esc": global(AccessibilityService.GLOBAL_ACTION_BACK); break;
                case "tab":
                    if (!navKey(android.view.KeyEvent.KEYCODE_TAB)) insert("\t");
                    break;
                case "delete": navKey(android.view.KeyEvent.KEYCODE_FORWARD_DEL); break;
                case "left": navKey(android.view.KeyEvent.KEYCODE_DPAD_LEFT); break;
                case "right": navKey(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); break;
                case "up": navKey(android.view.KeyEvent.KEYCODE_DPAD_UP); break;
                case "down": navKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN); break;
                case "home": navKey(android.view.KeyEvent.KEYCODE_MOVE_HOME); break;
                case "end": navKey(android.view.KeyEvent.KEYCODE_MOVE_END); break;
                case "page_up": navKey(android.view.KeyEvent.KEYCODE_PAGE_UP); break;
                case "page_down": navKey(android.view.KeyEvent.KEYCODE_PAGE_DOWN); break;
                case "cmd":
                case "cmd_r": global(AccessibilityService.GLOBAL_ACTION_HOME); break;
                case "menu": global(AccessibilityService.GLOBAL_ACTION_RECENTS); break;
                case "print_screen":
                    if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                    break;
                default: break;
            }
        });
    }

    private static boolean isMod(String s) {
        return s.startsWith("ctrl") || s.startsWith("alt") || s.startsWith("shift");
    }

    private AccessibilityNodeInfo focused() {
        RemoteInputService s = svc();
        if (s == null) return null;
        try {
            AccessibilityNodeInfo n = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n != null && n.isEditable()) return n;
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Android 13+: klaviatura kimi yazmaq mümkündürmü (yazı sahəsi aktivdir)? */
    private static boolean ime() {
        return Build.VERSION.SDK_INT >= 33 && Ime.available();
    }

    /** Ox, Delete, Home/End və s. — Shift basılıbsa seçimlə. Yalnız Android 13+ (klaviatura rejimi). */
    private boolean navKey(int code) {
        if (!ime()) return false;
        int meta = 0;
        if (mods.contains("shift") || mods.contains("shift_r")) meta |= android.view.KeyEvent.META_SHIFT_ON;
        if (mods.contains("ctrl_l") || mods.contains("ctrl_r")) meta |= android.view.KeyEvent.META_CTRL_ON;
        return Ime.key(code, meta);
    }

    /** Sahədəki HƏQİQİ mətn — boş sahədə görünən ipucunu ("Mesaj göndərin") mətn saymır. */
    private static String currentText(AccessibilityNodeInfo n) {
        try { n.refresh(); } catch (Exception ignored) {}               // köhnə nüsxə olmasın
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) return "";
        String s = t.toString();
        if (Build.VERSION.SDK_INT >= 26) {
            if (n.isShowingHintText()) return "";
            CharSequence hint = n.getHintText();
            if (hint != null && hint.length() > 0 && s.contentEquals(hint)) return "";
        }
        CharSequence desc = n.getContentDescription();               // bəzi tətbiqlər ipucunu burada saxlayır
        if (desc != null && s.contentEquals(desc) && n.getTextSelectionStart() <= 0) return "";
        return s;
    }

    private void setText(AccessibilityNodeInfo n, String text, int cursor) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    private int[] selection(AccessibilityNodeInfo n, int len) {
        int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd();
        if (a < 0 || b < 0 || a > len || b > len) return new int[]{len, len};
        return new int[]{Math.min(a, b), Math.max(a, b)};
    }

    private void insert(String s) {
        if (ime() && Ime.commit(s)) return;                         // Android 13+: klaviatura kimi
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        setText(n, t.substring(0, sel[0]) + s + t.substring(sel[1]), sel[0] + s.length());
    }

    private void backspace() {
        if (navKey(android.view.KeyEvent.KEYCODE_DEL)) return;      // Ctrl+Backspace = söz sil
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        if (sel[0] != sel[1]) {
            setText(n, t.substring(0, sel[0]) + t.substring(sel[1]), sel[0]);
        } else if (sel[0] > 0) {
            int st = t.offsetByCodePoints(sel[0], -1);
            setText(n, t.substring(0, st) + t.substring(sel[0]), st);
        }
    }

    private void enter() {
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            boolean ok = n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            if (ok) return;
        }
        if (n.isMultiLine()) insert("\n");
    }

    private void selectAll() {
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentText(n).length());
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    /** Ctrl+C / Ctrl+X: seçilən mətni həm telefonda kopyalayır, həm kompüterə göndərir. */
    private void copySelection(boolean cut) {
        AccessibilityNodeInfo n = focused();
        if (n == null) {
            // yazı sahəsi deyil — seçilmiş adi mətn ola bilər
            RemoteInputService s = svc();
            if (s == null) return;
            try {
                AccessibilityNodeInfo f = s.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
                if (f != null) f.performAction(AccessibilityNodeInfo.ACTION_COPY);
            } catch (Exception ignored) {
            }
            return;
        }
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        String picked = sel[0] != sel[1] ? t.substring(sel[0], sel[1]) : "";
        n.performAction(cut ? AccessibilityNodeInfo.ACTION_CUT : AccessibilityNodeInfo.ACTION_COPY);
        if (!picked.isEmpty()) {
            Consumer<String> sink = clipboardSink;
            if (sink != null) sink.accept(picked);
        }
    }

    private void nodeAction(int action) {
        AccessibilityNodeInfo n = focused();
        if (n != null) n.performAction(action);
    }

    // ------------------------------------------------------------ digər
    @Override
    public void clipboard(String text) {
        lastClipFromRemote = text;
        main.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("SamirBeam", text));
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void release() {
        h.post(() -> {
            h.removeCallbacks(beginLive);
            if (leftDown && live() && liveStarted && stroke != null) {   // barmaq ekranda qalmasın
                Path p = new Path();
                p.moveTo(lastX, lastY);
                segment(p, false, false);
            }
            leftDown = false;
            liveStarted = false;
            stroke = null;
            oldPath = null;
            mods.clear();
            releaseKeepOn();                 // sessiya bitdi — ekranı açıq saxlamağı burax
        });
    }

    void quit() {
        h.getLooper().quitSafely();
    }
}
