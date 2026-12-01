package az.samir.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;

/**
 * GitHub-dan ən son buraxılışı (release) yoxlayır, yeni versiya varsa APK-nı yükləyib
 * qurulmağa göndərir. AndroidX olmadığı üçün APK-nı öz ApkProvider-imizlə verir.
 */
public final class Updater {
    static final String REPO = "sammirr/SamirRemote-Android";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";

    private Updater() {}

    /** silent=true: yalnız yeni versiya varsa bildirir (başlanğıc yoxlaması üçün). */
    static void check(Activity act, boolean silent) {
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "SamirRemote");
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                int rc = c.getResponseCode();
                if (rc != 200) {
                    if (!silent) toast(act, rc == 404
                            ? L.t("GitHub-da hələ yayımlanmış versiya (Release) yoxdur. Yeni workflow işləyəndə yaranacaq.",
                                   "No published release on GitHub yet. It appears once the new workflow runs.")
                            : L.t("Yoxlamaq olmadı (", "Check failed (") + rc + ").");
                    return;
                }
                Map<String, Object> o = Json.parseObj(readAll(c.getInputStream()));
                String remoteVer = Json.text(o.get("tag_name"), "").replaceFirst("^[vV]", "").trim();
                String apkUrl = null, apkName = null;
                Object assets = o.get("assets");
                if (assets instanceof List) {
                    for (Object a : (List<?>) assets) {
                        if (!(a instanceof Map)) continue;
                        Map<?, ?> am = (Map<?, ?>) a;
                        String n = Json.text(am.get("name"), "");
                        if (n.toLowerCase().endsWith(".apk")) {
                            apkUrl = Json.text(am.get("browser_download_url"), "");
                            apkName = n;
                        }
                    }
                }
                String localVer = localVersion(act);
                if (apkUrl != null && !remoteVer.isEmpty() && isNewer(remoteVer, localVer)) {
                    final String url = apkUrl, ver = remoteVer, name = apkName;
                    act.runOnUiThread(() -> promptUpdate(act, ver, localVer, url, name));
                } else if (!silent) {
                    toast(act, L.t("Ən son versiyadasan (", "You're on the latest version (") + localVer + ").");
                }
            } catch (Exception e) {
                if (!silent) toast(act, L.t("İnternet yoxlaması alınmadı.", "Update check failed (no internet)."));
            }
        }, "updater-check").start();
    }

    static String localVersion(Activity act) {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    /** remote > local? Nöqtə ilə ayrılmış rəqəmləri müqayisə edir (3.10 > 3.2). */
    static boolean isNewer(String remote, String local) {
        String[] a = remote.split("\\."), b = local.split("\\.");
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? toInt(a[i]) : 0;
            int y = i < b.length ? toInt(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int toInt(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private static void promptUpdate(Activity act, String ver, String local, String url, String name) {
        new AlertDialog.Builder(act, MainActivity.DIALOG_THEME)
                .setTitle(L.t("Yeni versiya var: ", "New version available: ") + ver)
                .setMessage(L.t("Sənin versiyan: ", "Your version: ") + local + L.t("\nYeni versiya: ", "\nNew version: ") + ver
                        + L.t("\n\nİndi yükləyib quraq? (Köhnənin üstünə qurulur, məlumat itmir.)",
                              "\n\nDownload and install now? (Installs over the old one, no data lost.)"))
                .setPositiveButton(L.t("Yüklə və qur", "Download & install"), (d, w) -> download(act, url, name))
                .setNegativeButton(L.t("Sonra", "Later"), null)
                .show();
    }

    private static void download(Activity act, String url, String name) {
        final AlertDialog dlg = progressDialog(act);
        final ProgressBar bar = dlg.findViewById(android.R.id.progress);
        final TextView tv = dlg.findViewById(android.R.id.text1);
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setInstanceFollowRedirects(true);
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);                 // yavaş mobil/VPN üçün daha səbirli
                c.setRequestProperty("User-Agent", "SamirRemote");
                int total = c.getContentLength();
                File out = new File(act.getExternalFilesDir(null), "update.apk");
                long got = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int r;
                    long lastUi = 0;
                    while ((r = in.read(buf)) != -1) {
                        fo.write(buf, 0, r);
                        got += r;
                        long now = System.currentTimeMillis();
                        if (total > 0 && now - lastUi > 150) {
                            lastUi = now;
                            final int pct = (int) (got * 100L / total);
                            act.runOnUiThread(() -> { bar.setProgress(pct); tv.setText(L.t("Yüklənir… ", "Downloading… ") + pct + "%"); });
                        }
                    }
                    fo.getFD().sync();                   // diskə tam yazılsın
                }
                // --- tamlıq yoxlaması: yarımçıq və ya səhv fayl qurulmasın ("Paket geçersiz" qarşısı) ---
                String bad = verifyApk(out, total, got);
                if (bad != null) {
                    try { out.delete(); } catch (Exception ignore) {}
                    act.runOnUiThread(() -> { dlg.dismiss(); toast(act, bad); });
                    return;
                }
                act.runOnUiThread(() -> { dlg.dismiss(); install(act, out); });
            } catch (Exception e) {
                act.runOnUiThread(() -> { dlg.dismiss(); toast(act, L.t("Yükləmə alınmadı. İnterneti yoxla.", "Download failed. Check your internet.")); });
            }
        }, "updater-dl").start();
    }

    private static AlertDialog progressDialog(Activity act) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(act, 20);
        box.setPadding(p, p, p, p);
        TextView tv = new TextView(act);
        tv.setId(android.R.id.text1);
        tv.setText(L.t("Yüklənir… 0%", "Downloading… 0%"));
        tv.setTextColor(Ui.TEXT);
        box.addView(tv);
        ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setId(android.R.id.progress);
        bar.setMax(100);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(act, 14);
        box.addView(bar, lp);
        AlertDialog d = new AlertDialog.Builder(act, MainActivity.DIALOG_THEME)
                .setTitle(L.t("Yenilənmə", "Update"))
                .setView(box)
                .setCancelable(false)
                .create();
        d.show();
        return d;
    }

    private static void install(Activity act, File apk) {
        try {
            Uri uri = Uri.parse("content://" + act.getPackageName() + ".apk/update.apk");
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            // Android 8+ : “naməlum mənbə” icazəsi lazım ola bilər — sistem özü soruşacaq
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(act, L.t("Qurmaq üçün “naməlum tətbiqlərə icazə” aç, sonra yenə bas.", "To install, allow “install unknown apps”, then tap again."),
                        Toast.LENGTH_LONG).show();
                try {
                    act.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + act.getPackageName())));
                    return;
                } catch (Exception ignore) {}
            }
            act.startActivity(i);
        } catch (Exception e) {
            toast(act, L.t("Qurmaq olmadı: ", "Couldn't install: ") + e.getMessage());
        }
    }

    /** Endirilən fayl tam və həqiqi APK-dırmı? Problem varsa izah mətni, yoxsa null qaytarır. */
    private static String verifyApk(File f, int expected, long got) {
        if (expected > 0 && got != expected) {
            return L.t("Yükləmə yarımçıq qaldı (bağlantı zəif). Wi-Fi-da yenidən yoxla.",
                       "Download was incomplete (weak connection). Try again on Wi-Fi.");
        }
        if (f.length() < 20000) {
            return L.t("Endirilən fayl düzgün deyil. Wi-Fi-da yenidən yoxla.",
                       "Downloaded file is not valid. Try again on Wi-Fi.");
        }
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] sig = new byte[4];
            int n = 0;
            while (n < 4) {
                int r = in.read(sig, n, 4 - n);
                if (r == -1) break;
                n += r;
            }
            // APK = ZIP: "PK\003\004"
            if (!(n == 4 && sig[0] == 0x50 && sig[1] == 0x4B && sig[2] == 0x03 && sig[3] == 0x04)) {
                return L.t("Endirilən fayl həqiqi APK deyil (bağlantı pozdu). Wi-Fi-da yenidən yoxla.",
                           "Downloaded file isn't a real APK (connection corrupted it). Try again on Wi-Fi.");
            }
        } catch (Exception e) {
            return L.t("Faylı yoxlamaq olmadı. Yenidən yoxla.", "Couldn't verify the file. Try again.");
        }
        return null;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) bo.write(buf, 0, r);
        in.close();
        return bo.toByteArray();
    }

    private static void toast(Activity act, String m) {
        act.runOnUiThread(() -> Toast.makeText(act, m, Toast.LENGTH_LONG).show());
    }
}
