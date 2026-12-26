package nxy.io.port2port;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;

/** Keeps the Wi-Fi radio awake while connected: with power saving the router may hold answers and taps back until the phone looks again. */
final class WifiHold {
    private final Context ctx;
    private final boolean front;
    private WifiManager.WifiLock lock;

    /** front = the app is on the screen meanwhile (the low-latency lock works only then). */
    WifiHold(Context c, boolean front) {
        ctx = c;
        this.front = front;
    }

    @SuppressWarnings("deprecation")
    synchronized void acquire() {
        try {
            if (lock == null) {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                lock = wm.createWifiLock(front && Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "port2port:wifi");
                lock.setReferenceCounted(false);
            }
            if (!lock.isHeld()) lock.acquire();
        } catch (Exception ignored) {
        }
    }

    synchronized void release() {
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Exception ignored) {
        }
    }
}
