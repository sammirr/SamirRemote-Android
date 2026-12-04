package az.samir.remote;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;

/**
 * Uzaqdan gələn toxunuşları telefona ötürmək üçün Əlçatımlılıq (Accessibility) xidməti.
 * İstifadəçi onu Ayarlar → Əlçatımlılıq-da özü açmalıdır.
 */
public class RemoteInputService extends AccessibilityService {
    static volatile RemoteInputService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    // ------------------------------------------------------------ 6.4: sistem paneli (bildirişlər / idarə mərkəzi)
    // Bəzi telefonlar (vivo, Xiaomi…) yuxarıdan açılan paneli ekran paylaşımından (MediaProjection) gizlədir:
    // telefonda görünür, kompüterdə görünmür. Panel açıq olanda əlçatımlılığın ekran şəkli (Android 11+) ilə
    // göstəririk (~3 kadr/san — Android 333 ms-dən tez icazə vermir).
    private volatile android.graphics.Bitmap shot;
    volatile long shotAt;                       // son şəklin vaxtı (uptimeMillis)
    private volatile long lastReq;
    private volatile boolean shotBusy;
    volatile int shotError;                     // 0 = yoxdur; >0 — Android xəta kodu (məs. icazə yoxdur)

    /** Ekranın böyük hissəsini örtən sistem pəncərəsi (panel, idarə mərkəzi, kilid ekranı) açıqdırmı? */
    private volatile long ovCheckedAt;
    private volatile boolean ovOpen;

    boolean systemOverlayOpen() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - ovCheckedAt < 250) return ovOpen;          // tez-tez soruşulur — 250 ms keş
        ovCheckedAt = now;
        ovOpen = checkOverlay();
        if (!ovOpen) shot = null;                            // panel bağlandı — köhnə şəkil qalmasın
        return ovOpen;
    }

    private boolean checkOverlay() {
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int sw = dm.widthPixels, sh = dm.heightPixels;
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return false;
            android.graphics.Rect r = new android.graphics.Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) continue;
                w.getBoundsInScreen(r);
                long area = (long) r.width() * r.height();
                if (area > 0.35 * Math.max(sw, sh) * (long) Math.min(sw, sh)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Ən son ekran şəkli (1.5 san-dən köhnə deyilsə); lazım olsa yenisini istəyir. Android 11-dən aşağı — null. */
    android.graphics.Bitmap freshShot() {
        if (android.os.Build.VERSION.SDK_INT < 30) return null;
        long now = android.os.SystemClock.uptimeMillis();
        if (!shotBusy && now - lastReq >= 350) {
            shotBusy = true;
            lastReq = now;
            try {
                takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(ScreenshotResult res) {
                        try {
                            android.hardware.HardwareBuffer hb = res.getHardwareBuffer();
                            android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, res.getColorSpace());
                            android.graphics.Bitmap sw = hw != null ? hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false) : null;
                            hb.close();
                            if (sw != null) {
                                shot = sw;                 // köhnəni recycle etmirik — başqa thread hələ oxuya bilər
                                shotAt = android.os.SystemClock.uptimeMillis();
                                shotError = 0;
                            }
                        } catch (Exception e) {
                            shotError = 99;
                        } finally {
                            shotBusy = false;
                        }
                    }

                    @Override
                    public void onFailure(int code) {
                        shotError = code;
                        shotBusy = false;
                    }
                });
            } catch (Exception e) {
                shotError = 98;
                shotBusy = false;
            }
        }
        android.graphics.Bitmap b = shot;
        return b != null && now - shotAt < 1500 ? b : null;
    }

    @Override
    public void onInterrupt() {
    }

    /** Ayarlarda açılıbmı? */
    static boolean isEnabled(Context c) {
        try {
            String list = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (list == null) return false;
            ComponentName me = new ComponentName(c, RemoteInputService.class);
            for (String s : list.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(s);
                if (me.equals(cn)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
