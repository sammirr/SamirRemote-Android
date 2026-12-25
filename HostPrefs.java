package az.samir.remote;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/** "This phone" settings: accept rule, password, sound; file folders. */
final class HostPrefs {
    static final String MODE_ASK = "ask", MODE_PASSWORD = "password";

    private HostPrefs() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("samir_host", Context.MODE_PRIVATE);
    }

    static String mode(Context c) {
        String m = p(c).getString("mode", MODE_ASK);
        return MODE_PASSWORD.equals(m) && hasPassword(c) ? MODE_PASSWORD : MODE_ASK;
    }

    static void setMode(Context c, String mode) {
        p(c).edit().putString("mode", mode).apply();
    }

    static boolean hasPassword(Context c) {
        return !p(c).getString("key", "").isEmpty();
    }

    /** Slow (200 000 rounds) — call on a background thread. */
    static void setPassword(Context c, String pw) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        byte[] key = Proto.deriveKey(pw, salt);
        p(c).edit().putString("salt", Proto.hex(salt)).putString("key", Proto.hex(key)).apply();
    }

    static PhoneHost.Auth auth(Context c) {
        SharedPreferences s = p(c);
        return new PhoneHost.Auth(mode(c), Proto.unhex(s.getString("salt", "")), Proto.unhex(s.getString("key", "")));
    }

    static boolean audioEnabled(Context c) {
        return p(c).getBoolean("audio", true);
    }

    /** 6.7: does this phone show the top panel in screen sharing? 0 = unknown, 1 = shows, 2 = hides. */
    static int panelMode(Context c) {
        return p(c).getInt("panel_mode", 0);
    }

    static void setPanelMode(Context c, int mode) {
        p(c).edit().putInt("panel_mode", mode).apply();
    }

    static int panelVisibleCount(Context c) {
        return p(c).getInt("panel_vis", 0);
    }

    static void setPanelVisibleCount(Context c, int n) {
        p(c).edit().putInt("panel_vis", n).apply();
    }

    /** 6.4: mute the phone's own speaker while audio is forwarded to the computer (default: yes). */
    static boolean muteLocal(Context c) {
        return p(c).getBoolean("mute_local", true);
    }

    static void setMuteLocal(Context c, boolean on) {
        p(c).edit().putBoolean("mute_local", on).apply();
    }

    // ------------------------------------------------------------ video mode (5.3)
    // "auto" (default) — tries H.264 itself; if it fails on this phone, switches to JPEG and remembers that for 3 days.
    // "h264" — always try H.264.  "jpeg" — always JPEG.
    static final String VIDEO_AUTO = "auto", VIDEO_H264 = "h264", VIDEO_JPEG = "jpeg";
    private static final long BROKEN_TTL = 3L * 24 * 3600 * 1000;

    static String videoMode(Context c) {
        SharedPreferences s = p(c);
        String m = s.getString("video_mode", null);
        if (m == null) m = s.getBoolean("h264", false) ? VIDEO_H264 : VIDEO_AUTO;   // migration from the 5.2 setting
        return m;
    }

    static void setVideoMode(Context c, String mode) {
        p(c).edit().putString("video_mode", mode).remove("h264_broken_at2").apply();
    }

    // "…2": marks of the encoder up to 16.4 no longer count
    /** In auto mode: has H.264 failed on this phone in the last 3 days? */
    static boolean h264Broken(Context c) {
        long t = p(c).getLong("h264_broken_at2", 0);
        return t > 0 && System.currentTimeMillis() - t < BROKEN_TTL;
    }

    static void markH264Broken(Context c) {
        p(c).edit().putLong("h264_broken_at2", System.currentTimeMillis()).apply();
    }

    /** Use H.264 in this session? */
    static boolean h264Enabled(Context c) {
        String m = videoMode(c);
        if (VIDEO_JPEG.equals(m)) return false;
        if (VIDEO_H264.equals(m)) return true;
        return !h264Broken(c);                     // avto
    }

    static void setH264Enabled(Context c, boolean on) {
        setVideoMode(c, on ? VIDEO_H264 : VIDEO_JPEG);
    }

    static boolean tlsRequired(Context c) {
        return p(c).getBoolean("tls_required", false);   // opt-in; accept encrypted connections only
    }

    static void setTlsRequired(Context c, boolean on) {
        p(c).edit().putBoolean("tls_required", on).apply();
    }

    static String lang(Context c) {
        android.content.SharedPreferences pr = p(c);
        if (pr.contains("lang")) return pr.getString("lang", "en");   // user has chosen → keep it
        return deviceLang();                                          // first launch → follow the device language
    }

    /** Device UI language mapped to a supported one; anything else → English. */
    static String deviceLang() {
        String l = java.util.Locale.getDefault().getLanguage();       // "az", "tr", "ru", "en", …
        return ("az".equals(l) || "tr".equals(l) || "ru".equals(l)) ? l : "en";
    }

    static void setLang(Context c, String lang) {
        p(c).edit().putString("lang", lang).apply();
    }

    // ---- theme (0 dark / 1 dim / 2 light ; accent 0..5) ----
    static int themeMode(Context c) { return p(c).getInt("theme_mode", 0); }
    static void setThemeMode(Context c, int m) { p(c).edit().putInt("theme_mode", m).apply(); }
    static int themeAccent(Context c) { return p(c).getInt("theme_accent", 0); }
    static void setThemeAccent(Context c, int a) { p(c).edit().putInt("theme_accent", a).apply(); }

    static boolean autoStart(Context c) {
        return p(c).getBoolean("auto_start", false);     // start automatically when the phone boots (with a notification)
    }

    static void setAutoStart(Context c, boolean on) {
        p(c).edit().putBoolean("auto_start", on).apply();
    }

    static void setAudioEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("audio", on).apply();
    }

    // ------------------------------------------------------------ 10.2: trusted devices
    static boolean trustEnabled(Context c) {
        return p(c).getBoolean("trust_enabled", true);
    }

    static void setTrustEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("trust_enabled", on).apply();
    }

    static boolean trustSkipAsk(Context c) {
        return p(c).getBoolean("trust_skip_ask", true);
    }

    static void setTrustSkipAsk(Context c, boolean on) {
        p(c).edit().putBoolean("trust_skip_ask", on).apply();
    }

    /** 0 = never expires, otherwise days since the device was added. */
    static int trustDays(Context c) {
        return Math.max(0, p(c).getInt("trust_days", 0));
    }

    static void setTrustDays(Context c, int days) {
        p(c).edit().putInt("trust_days", Math.max(0, days)).apply();
    }

    private static Trust.Store trustStore;

    /** The devices THIS phone trusts (one shared list for the service and the screens). */
    static synchronized Trust.Store trustStore(Context c) {
        if (trustStore == null) {
            final Context app = c.getApplicationContext();
            trustStore = new Trust.Store(new Trust.Persist() {
                @Override public String load() {
                    return app.getSharedPreferences("samir_trust", Context.MODE_PRIVATE).getString("list", "");
                }

                @Override public void save(String json) {
                    // commit(): written before the connection goes on (a kill right after must not lose it)
                    app.getSharedPreferences("samir_trust", Context.MODE_PRIVATE).edit().putString("list", json).commit();
                }
            });
        }
        return trustStore;
    }

    // ------------------------------------------------------------ fayllar
    static boolean storageGranted(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Received files are in Download/port2port. Up to 17.0 it was Download/SamirRemote: that folder gets the new name once.
     *  Nothing is ever deleted; if the new name can't be given, or both exist, the old folder stays in the list. */
    static synchronized File inbox(File downloads, java.util.function.BiConsumer<File, File> moved) {
        File now = new File(downloads, "port2port"), old = oldInbox(downloads);
        if (!now.exists() && old.isDirectory() && old.renameTo(now) && moved != null) moved.accept(old, now);
        return now;
    }

    static File oldInbox(File downloads) { return new File(downloads, "SamirRemote"); }

    private static File downloads() { return new File(Environment.getExternalStorageDirectory(), "Download"); }

    /** Android 10 and older don't notice a renamed folder: the gallery gets the new places of the pictures. */
    private static void tellGallery(Context c, File old, File now) {
        if (Build.VERSION.SDK_INT >= 30) return;
        new Thread(() -> {
            try {
                List<String> all = new ArrayList<>();
                walk(now, all);
                android.net.Uri files = android.provider.MediaStore.Files.getContentUri("external");
                for (String p : all) {
                    android.content.ContentValues v = new android.content.ContentValues();
                    v.put("_data", p);
                    try {
                        c.getContentResolver().update(files, v, "_data=?", new String[]{old.getPath() + p.substring(now.getPath().length())});
                    } catch (Exception ignored) {
                    }
                }
                android.media.MediaScannerConnection.scanFile(c, all.toArray(new String[0]), null, null);
            } catch (Exception ignored) {
            }
        }, "inbox-moved").start();
    }

    private static void walk(File d, List<String> out) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) {
            if (out.size() >= 5000) return;
            if (f.isDirectory()) walk(f, out);
            else out.add(f.getPath());
        }
    }

    static PhoneHost.Storage storage(Context c) {
        final Context app = c.getApplicationContext();
        return new PhoneHost.Storage() {
            @Override
            public String deniedReason() {
                return storageGranted(app) ? null
                        : L.t("Telefonda fayllara icazə verilməyib. Telefonda port2port → Ayarlar → \"Fayllar (icazə)\" bas.",
                        "File access isn't allowed on the phone. On the phone open port2port → Settings → \"Files (access)\".");
            }

            @Override
            public List<String[]> roots() {
                File ext = Environment.getExternalStorageDirectory();
                List<String[]> r = new ArrayList<>();
                r.add(new String[]{L.t("📥 port2port (qəbul olunanlar)", "📥 port2port (received)"), inbox().getPath()});
                r.add(new String[]{L.t("📥 Əvvəl qəbul olunanlar", "📥 Received earlier"), oldInbox(downloads()).getPath()});      // shown only if it is there
                r.add(new String[]{L.t("📷 Kamera", "📷 Camera"), new File(ext, "DCIM/Camera").getPath()});
                r.add(new String[]{L.t("🖼 Ekran şəkilləri", "🖼 Screenshots"), new File(ext, "DCIM/Screenshots").getPath()});
                r.add(new String[]{L.t("🖼 Ekran şəkilləri", "🖼 Screenshots"), new File(ext, "Pictures/Screenshots").getPath()});
                r.add(new String[]{L.t("⬇ Yükləmələr", "⬇ Downloads"), new File(ext, "Download").getPath()});
                r.add(new String[]{L.t("🖼 Şəkillər", "🖼 Pictures"), new File(ext, "Pictures").getPath()});
                r.add(new String[]{L.t("🎬 Videolar", "🎬 Videos"), new File(ext, "Movies").getPath()});
                r.add(new String[]{L.t("🎵 Musiqi", "🎵 Music"), new File(ext, "Music").getPath()});
                r.add(new String[]{L.t("📄 Sənədlər", "📄 Documents"), new File(ext, "Documents").getPath()});
                r.add(new String[]{"💬 WhatsApp", new File(ext, "Android/media/com.whatsapp/WhatsApp/Media").getPath()});
                r.add(new String[]{"✈ Telegram", new File(ext, "Download/Telegram").getPath()});
                r.add(new String[]{L.t("📱 Daxili yaddaş (hamısı)", "📱 Internal storage (all)"), ext.getPath()});
                return r;
            }

            @Override
            public File inbox() {
                return HostPrefs.inbox(downloads(), (old, now) -> tellGallery(app, old, now));
            }
        };
    }
}
