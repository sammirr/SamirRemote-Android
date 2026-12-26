package nxy.io.port2port;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Runs when the phone boots (BOOT_COMPLETED). If autostart is on, shows a "Start
 * sharing" notification. Android doesn't keep the screen permission (MediaProjection) across
 * reboots, so fully automatic start isn't possible — it starts with one tap.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String CH_BOOT = "host_boot";
    static final int NOTIF_BOOT = 7;

    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (a == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(a)
                && !"android.intent.action.LOCKED_BOOT_COMPLETED".equals(a)) return;
        HostService.unmuteLeftover(c);
        if (!HostPrefs.autoStart(c)) return;

        L.load(c);
        notifyStart(c, L.t("Paylaşımı başlatmaq üçün toxun", "Tap to start sharing"));
    }

    /** "Tap to start sharing" (after a restart, or when the system ended sharing by itself). */
    static void notifyStart(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_BOOT,
                    L.t("Avtomatik başlat", "Auto-start"), NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(c, MainActivity.class)
                .setAction("autostart")
                .putExtra("autostart", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(c, CH_BOOT) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("port2port")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            nm.notify(NOTIF_BOOT, b.build());
        } catch (Exception ignore) {
        }
    }
}
