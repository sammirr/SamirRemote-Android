package nxy.io.port2port;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;

/**
 * Accessibility service used to inject remote touches into the phone.
 * The user has to enable it in Settings → Accessibility.
 */
public class RemoteInputService extends AccessibilityService {
    static volatile RemoteInputService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        SetupActivity.returnIfWaiting(this, "acc");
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

    // ------------------------------------------------------------ 6.4: system panel (notifications / control center)
    // Some phones (vivo, Xiaomi…) hide the pull-down panel from screen sharing (MediaProjection):
    // visible on the phone, not on the computer. While the panel is open we show it via the accessibility screenshot
    // (Android 11+) (~3 fps — Android doesn't allow more often than every 333 ms).
    private volatile android.graphics.Bitmap shot;
    volatile long shotAt;                       // time of the last screenshot (uptimeMillis)
    private volatile long lastReq;
    private volatile boolean shotBusy;
    volatile int shotError;                     // 0 = none; >0 — Android error code (e.g. no permission)

    /** Is a system window covering most of the screen open (panel, control center, lock screen)? */
    private volatile long ovCheckedAt;
    private volatile boolean ovOpen;
    private final java.util.concurrent.atomic.AtomicBoolean ovChecking = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.ThreadPoolExecutor ovThread = new java.util.concurrent.ThreadPoolExecutor(1, 1, 5,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "overlay-check");
        t.setDaemon(true);
        return t;
    });

    {
        ovThread.allowCoreThreadTimeOut(true);
    }

    /** The last known answer, asked again every 250 ms on its own thread: looking at the windows asks the app in front and waits for it, up
     *  to 5 s when that app is starting or hangs — the live picture must not stand still meanwhile. One question at a time. */
    boolean systemOverlayOpen() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - ovCheckedAt >= 250 && ovChecking.compareAndSet(false, true)) {
            ovCheckedAt = now;
            try {
                ovThread.execute(() -> {
                    try {
                        boolean open = checkOverlay();
                        if (!open) shot = null;              // panel closed — drop the old screenshot
                        ovOpen = open;
                    } finally {
                        ovChecking.set(false);
                    }
                });
            } catch (RuntimeException e) {
                ovChecking.set(false);
            }
        }
        return ovOpen;
    }

    private boolean checkOverlay() {
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int sw = dm.widthPixels, sh = dm.heightPixels;
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return false;
            android.graphics.Rect r = new android.graphics.Rect();
            long screen = (long) Math.max(sw, sh) * Math.min(sw, sh);
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                int type = w.getType();
                boolean system = type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM;
                // vivo / OPPO / some Xiaomi draw the control center as their own app window — recognise it
                // by its package (System UI, vivo "upslide", control center apps)
                if (!system && type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                    android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                    String pkg = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString().toLowerCase(java.util.Locale.ROOT);
                    system = pkg.contains("systemui") || pkg.contains("upslide") || pkg.contains("controlcenter")
                            || pkg.contains("control_center") || pkg.equals("com.vivo.quickpanel");
                }
                if (!system) continue;
                w.getBoundsInScreen(r);
                long area = (long) r.width() * r.height();
                if (area > 0.35 * screen) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Latest screenshot (if not older than 1.5 s); requests a new one if needed. Below Android 11 — null. */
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
                                shot = sw;                 // don't recycle the old one — another thread may still be reading it
                                shotAt = android.os.SystemClock.uptimeMillis();
                                shotError = 0;
                            }
                        } catch (Exception | OutOfMemoryError e) {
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

    /** Enabled in Settings? */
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
