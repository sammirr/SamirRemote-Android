package az.samir.remote;

import android.content.Context;
import android.os.Build;

/**
 * What the setup wizard did on this phone (pages opened, rows not found). Kept only on the phone; the person can read it
 * and send it with "Send a report" when a step doesn't work. Never holds the ID, addresses, names or lists of apps.
 */
final class WizLog {
    private static final int LINES = 60;

    private WizLog() {}

    static synchronized void add(Context c, String line) {
        try {
            android.content.SharedPreferences p = c.getSharedPreferences("samir_wizard", Context.MODE_PRIVATE);
            String[] old = p.getString("log", "").split("\n");
            StringBuilder b = new StringBuilder();
            for (int i = Math.max(0, old.length - LINES + 1); i < old.length; i++) if (!old[i].isEmpty()) b.append(old[i]).append('\n');
            b.append(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date())).append(' ').append(line.replace('\n', ' '));
            p.edit().putString("log", b.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    static String report(Context c, String steps) {
        StringBuilder b = new StringBuilder("port2port setup report\n");
        b.append("app ").append(version(c, c.getPackageName())).append('\n');
        b.append("phone ").append(Build.MANUFACTURER).append(" / ").append(Build.BRAND).append(" / ").append(Build.MODEL).append(" / ").append(Build.DEVICE).append('\n');
        b.append("android ").append(Build.VERSION.RELEASE).append(" sdk ").append(Build.VERSION.SDK_INT).append(" build ").append(Build.DISPLAY).append('\n');
        PhoneSkin s = PhoneSkin.get(c);
        b.append("skin ").append(s.family).append(" ").append(s.skin).append(" lang ").append(java.util.Locale.getDefault()).append('\n');
        for (String p : new String[]{"com.android.settings", "com.miui.securitycenter", "com.lbe.security.miui", "com.vivo.permissionmanager",
                "com.oplus.safecenter", "com.huawei.systemmanager", "com.hihonor.systemmanager", "com.transsion.phonemaster", "com.samsung.android.lool"}) {
            String v = version(c, p);
            if (!v.isEmpty()) b.append(p).append(' ').append(v).append('\n');
        }
        b.append("installed from ").append(PhoneSkin.packageSource(c)).append('\n').append(steps).append('\n');
        return b.append(c.getSharedPreferences("samir_wizard", Context.MODE_PRIVATE).getString("log", "")).toString();
    }

    private static String version(Context c, String pkg) {
        try {
            return String.valueOf(c.getPackageManager().getPackageInfo(pkg, 0).versionName);
        } catch (Throwable t) {
            return "";
        }
    }
}
