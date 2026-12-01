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

/** "Bu telefon" ayarları: qəbul qaydası, şifrə, səs; fayl qovluqları. */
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

    /** Yavaşdır (200 000 dövr) — arxa thread-də çağır. */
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

    static boolean h264Enabled(Context c) {
        return p(c).getBoolean("h264", false);   // opt-in; standart JPEG
    }

    static void setH264Enabled(Context c, boolean on) {
        p(c).edit().putBoolean("h264", on).apply();
    }

    static boolean tlsRequired(Context c) {
        return p(c).getBoolean("tls_required", false);   // opt-in; yalnız şifrəli qoşulma qəbul et
    }

    static void setTlsRequired(Context c, boolean on) {
        p(c).edit().putBoolean("tls_required", on).apply();
    }

    static String lang(Context c) {
        return p(c).getString("lang", "az");             // "az" və ya "en"
    }

    static void setLang(Context c, String lang) {
        p(c).edit().putString("lang", lang).apply();
    }

    static boolean autoStart(Context c) {
        return p(c).getBoolean("auto_start", false);     // telefon yananda avtomatik başlat (bildirişlə)
    }

    static void setAutoStart(Context c, boolean on) {
        p(c).edit().putBoolean("auto_start", on).apply();
    }

    static void setAudioEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("audio", on).apply();
    }

    // ------------------------------------------------------------ fayllar
    static boolean storageGranted(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    static PhoneHost.Storage storage(Context c) {
        final Context app = c.getApplicationContext();
        return new PhoneHost.Storage() {
            @Override
            public String deniedReason() {
                return storageGranted(app) ? null
                        : "Telefonda fayllara icazə verilməyib. Telefonda SamirBeam → \"Fayllara icazə ver\" bas.";
            }

            @Override
            public List<String[]> roots() {
                File ext = Environment.getExternalStorageDirectory();
                List<String[]> r = new ArrayList<>();
                r.add(new String[]{"📥 SamirBeam (qəbul olunanlar)", inbox().getPath()});
                r.add(new String[]{"📷 Kamera", new File(ext, "DCIM/Camera").getPath()});
                r.add(new String[]{"🖼 Ekran şəkilləri", new File(ext, "DCIM/Screenshots").getPath()});
                r.add(new String[]{"🖼 Ekran şəkilləri", new File(ext, "Pictures/Screenshots").getPath()});
                r.add(new String[]{"⬇ Yükləmələr", new File(ext, "Download").getPath()});
                r.add(new String[]{"🖼 Şəkillər", new File(ext, "Pictures").getPath()});
                r.add(new String[]{"🎬 Videolar", new File(ext, "Movies").getPath()});
                r.add(new String[]{"🎵 Musiqi", new File(ext, "Music").getPath()});
                r.add(new String[]{"📄 Sənədlər", new File(ext, "Documents").getPath()});
                r.add(new String[]{"💬 WhatsApp", new File(ext, "Android/media/com.whatsapp/WhatsApp/Media").getPath()});
                r.add(new String[]{"✈ Telegram", new File(ext, "Download/Telegram").getPath()});
                r.add(new String[]{"📱 Daxili yaddaş (hamısı)", ext.getPath()});
                return r;
            }

            @Override
            public File inbox() {
                return new File(Environment.getExternalStorageDirectory(), "Download/SamirRemote");
            }
        };
    }
}
