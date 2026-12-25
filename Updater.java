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
 * Checks GitHub for the latest release; if there is a newer version, downloads the APK and
 * hands it to the installer. No AndroidX, so the APK is served via our own ApkProvider.
 */
public final class Updater {
    static final String REPO = "sammirr/port2port-Android";
    private static final String OLD_REPO = "sammirr/SamirRemote-Android";      // until the repository is renamed on GitHub
    // GitHub's own number: the same whatever the repository is called
    private static final String API = "https://api.github.com/repositories/1479791676/releases/latest";
    private static final String LIST = "https://api.github.com/repositories/1479791676/releases?per_page=15";

    private Updater() {}

    /** GET; returns the body on 200, otherwise null. rc[0] = HTTP code (network error: -1). */
    private static byte[] get(String url, int[] rc) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "port2port");
            c.setRequestProperty("Cache-Control", "no-cache");
            c.setUseCaches(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            rc[0] = c.getResponseCode();
            if (rc[0] != 200) return null;
            return readAll(c.getInputStream());
        } catch (Exception e) {
            rc[0] = -1;
            return null;
        }
    }

    /** 9.3: without the GitHub API (no 60-per-hour limit): github.com/…/releases/latest redirects to
     *  …/releases/tag/&lt;version&gt;; the workflow names the file port2port-&lt;version&gt;.apk.
     *  {version, apkUrl, apkName} or null. */
    private static String[] webLatest() {
        String[] r = webLatest(REPO);
        return r != null ? r : webLatest(OLD_REPO);
    }

    private static String[] webLatest(String repo) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("https://github.com/" + repo + "/releases/latest").openConnection();
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "port2port");
            c.setUseCaches(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (code < 300 || code >= 400 || loc == null) return null;
            int i = loc.indexOf("/releases/tag/");
            if (i < 0) return null;
            String tag = Uri.decode(loc.substring(i + "/releases/tag/".length())).trim();
            int q = tag.indexOf('?');
            if (q >= 0) tag = tag.substring(0, q);
            String ver = tag.replaceFirst("^[vV]", "");
            if (ver.isEmpty() || !ver.matches("[0-9][0-9.]*")) return null;
            String name = "port2port-" + ver + ".apk";
            return new String[]{ver, "https://github.com/" + repo + "/releases/download/" + Uri.encode(tag) + "/" + name, name};
        } catch (Exception e) {
            return null;
        }
    }

    /** {version, apkUrl, apkName} from a release object; null if there is no APK. */
    private static String[] pick(Map<String, Object> o) {
        String ver = Json.text(o.get("tag_name"), "").replaceFirst("^[vV]", "").trim();
        Object assets = o.get("assets");
        if (ver.isEmpty() || !(assets instanceof List)) return null;
        for (Object a : (List<?>) assets) {
            if (!(a instanceof Map)) continue;
            Map<?, ?> am = (Map<?, ?>) a;
            String n = Json.text(am.get("name"), "");
            String u = Json.text(am.get("browser_download_url"), "");
            if (n.toLowerCase().endsWith(".apk") && !u.isEmpty()) return new String[]{ver, u, n};
        }
        return null;
    }

    /** silent=true: only notify if there is a new version (for the startup check). */
    static void check(Activity act, boolean silent) {
        new Thread(() -> {
            try {
                // 1) /releases/latest  2) if that fails, pick the highest version from the full list
                String remoteVer = "", apkUrl = null, apkName = null;
                int[] rcOut = new int[1];
                byte[] body = get(API, rcOut);
                int rc = rcOut[0];
                if (body != null) {
                    String[] r = pick(Json.parseObj(body));
                    if (r != null) { remoteVer = r[0]; apkUrl = r[1]; apkName = r[2]; }
                }
                if (apkUrl == null) {
                    byte[] list = get(LIST, rcOut);
                    if (list != null) {
                        rc = 200;
                        Object arr = Json.parse(new String(list, "UTF-8"));
                        if (arr instanceof List) {
                            for (Object it : (List<?>) arr) {
                                if (!(it instanceof Map)) continue;
                                Map<?, ?> m = (Map<?, ?>) it;
                                if (Boolean.TRUE.equals(m.get("draft"))) continue;
                                @SuppressWarnings("unchecked")
                                String[] r = pick((Map<String, Object>) m);
                                if (r != null && (apkUrl == null || isNewer(r[0], remoteVer))) {
                                    remoteVer = r[0]; apkUrl = r[1]; apkName = r[2];
                                }
                            }
                        }
                    } else if (rc == 200) {
                        rc = rcOut[0];
                    }
                }
                if (apkUrl == null && rc != 404) {
                    // the API is limited to 60 checks per hour per network — ask the normal web page instead
                    String[] w = webLatest();
                    if (w != null) { remoteVer = w[0]; apkUrl = w[1]; apkName = w[2]; }
                }
                if (apkUrl == null) {
                    if (!silent) {
                        String msg;
                        if (rc == 404 || rc == 200)
                            msg = L.t("GitHub-da APK olan Release tapılmadı ({0}). Actions-da workflow-un sonuna qədər (yaşıl) bitdiyini yoxla.",
                                      "No release with an APK found on GitHub ({0}). Check the Actions workflow finished (green).").replace("{0}", "port2port");
                        else if (rc == -1)
                            msg = L.t("İnternet yoxdur və ya GitHub açılmır.", "No internet or GitHub unreachable.");
                        else if (rc == 403 || rc == 429)
                            msg = L.t("GitHub limiti doldu, bir saat sonra yenə yoxla.", "GitHub rate limit hit, try again in an hour.");
                        else
                            msg = L.t("Yoxlamaq olmadı (kod ", "Check failed (code ") + rc + ").";
                        toast(act, msg);
                    }
                    return;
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

    /** remote > local? Compares dot-separated numbers (3.10 > 3.2). */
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
        if (gone(act)) return;                             // the screen was closed while GitHub was asked
        new AlertDialog.Builder(act, Ui.dialogTheme())
                .setTitle(L.t("Yeni versiya var: ", "New version available: ") + ver)
                .setMessage(L.t("Sənin versiyan: ", "Your version: ") + local + L.t("\nYeni versiya: ", "\nNew version: ") + ver
                        + L.t("\n\nİndi yükləyib quraq? (Köhnənin üstünə qurulur, məlumat itmir.)",
                              "\n\nDownload and install now? (Installs over the old one, no data lost.)"))
                .setPositiveButton(L.t("Yüklə və qur", "Download & install"), (d, w) -> download(act, url, name))
                .setNeutralButton(L.t("Brauzerdə aç", "Open in browser"), (d, w) -> {
                    try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignore) {}
                })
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
                c.setReadTimeout(60000);                 // more patient for slow mobile/VPN
                c.setRequestProperty("User-Agent", "port2port");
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
                    fo.getFD().sync();                   // make sure it is fully written to disk
                }
                // --- integrity check: don't install a partial or wrong file (prevents "Package invalid") ---
                String bad = verifyApk(out, total, got);
                if (bad != null) {
                    try { out.delete(); } catch (Exception ignore) {}
                    act.runOnUiThread(() -> { close(act, dlg); toast(act, bad); });
                    return;
                }
                act.runOnUiThread(() -> { close(act, dlg); install(act, out); });
            } catch (Exception e) {
                act.runOnUiThread(() -> { close(act, dlg); toast(act, L.t("Yükləmə alınmadı. İnterneti yoxla.", "Download failed. Check your internet.")); });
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
        AlertDialog d = new AlertDialog.Builder(act, Ui.dialogTheme())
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
            // Android 8+: the "unknown sources" permission may be needed — the system will ask itself
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                if (gone(act)) return;
                new AlertDialog.Builder(act, Ui.dialogTheme())       // stays open behind Settings: come back and press "Install"
                        .setMessage(L.t("Açılan səhifədə “naməlum tətbiqlərə icazə” aç, bura qayıt və “Qur” bas.",
                                "On the page that opens allow “install unknown apps”, come back here and tap “Install”."))
                        .setPositiveButton(L.t("Qur", "Install"), (d, w) -> {
                            try { act.startActivity(i); } catch (Exception e) { toast(act, L.t("Qurmaq olmadı: ", "Couldn't install: ") + e.getMessage()); }
                        })
                        .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                        .show();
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

    /** Is the downloaded file a complete, real APK? Returns an explanation if not, otherwise null. */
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

    private static boolean gone(Activity act) {
        return act.isFinishing() || act.isDestroyed();
    }

    /** Closing a window of a screen that no longer exists would crash the app. */
    private static void close(Activity act, AlertDialog dlg) {
        try {
            if (!act.isDestroyed()) dlg.dismiss();
        } catch (Exception ignored) {
        }
    }

    private static void toast(Activity act, String m) {
        act.runOnUiThread(() -> Toast.makeText(act, m, Toast.LENGTH_LONG).show());
    }
}
