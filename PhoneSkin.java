package az.samir.remote;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Recognises the phone (brand, system skin and version) and knows, for each brand, where the
 * settings SamirBeam needs are hidden: Accessibility, "Allow restricted settings", Autostart,
 * background pop-ups and battery. Used by the setup wizard to show only the steps that apply
 * to THIS phone, with the exact menu path in AZ/EN.
 */
final class PhoneSkin {
    enum Family { XIAOMI, SAMSUNG, VIVO, OPPO, HUAWEI, HONOR, TRANSSION, ASUS, MEIZU, ZTE, LENOVO, GOOGLE, MOTOROLA, OTHER }

    /** State of Android 13+'s "restricted settings" lock for this app. */
    enum Restrict {
        NONE,          // Android < 13 or the app is not restricted → the toggle simply works
        NEED_TRIGGER,  // locked; the ⋮ item appears only after the "Restricted setting" dialog was seen once
        MENU_READY,    // dialog was seen → "Allow restricted settings" is available in App info now
        UNKNOWN        // couldn't read it (some skins) → show every step
    }

    final Family family;
    final String brand;      // "Xiaomi", "Samsung", …
    final String skin;       // "HyperOS 2.0", "One UI 6.1", "" if unknown
    final String model;      // marketing name if the phone reports one

    private static PhoneSkin cached;

    private PhoneSkin(Family f, String brand, String skin, String model) {
        this.family = f;
        this.brand = brand;
        this.skin = skin;
        this.model = model;
    }

    static synchronized PhoneSkin get(Context c) {
        if (cached == null) cached = detect(c);
        return cached;
    }

    // ------------------------------------------------------------ detection
    /**
     * Three layers, so phones sold under other names are recognised too:
     * 1) the system skin's own version property (POCO/Redmi = MIUI/HyperOS, OnePlus = ColorOS …),
     * 2) the brand / manufacturer name, 3) the brand's security app installed on the phone.
     * Anything else gets the standard Android steps (no extra hidden settings exist there).
     */
    private static PhoneSkin detect(Context c) {
        String man = lower(Build.MANUFACTURER), br = lower(Build.BRAND);
        String both = man + " " + br;
        String hyper = prop("ro.mi.os.version.name"), miui = prop("ro.miui.ui.version.name");
        String oneui = prop("ro.build.version.oneui");
        String vivoOs = prop("ro.vivo.os.build.display.id"), vivoVer = prop("ro.vivo.os.version");
        String oplus = firstNonEmpty(prop("ro.build.version.oplusrom"), prop("ro.build.version.opporom"));
        String magic = prop("ro.build.version.magic"), emui = prop("ro.build.version.emui");
        String harmony = prop("hw_sc.build.platform.version"), flyme = prop("ro.build.display.id");

        Family f;
        // 1) skin properties — the most reliable signal
        if (!hyper.isEmpty() || !miui.isEmpty()) f = Family.XIAOMI;
        else if (!oneui.isEmpty()) f = Family.SAMSUNG;
        else if (!vivoOs.isEmpty() || !vivoVer.isEmpty()) f = Family.VIVO;
        else if (!oplus.isEmpty()) f = Family.OPPO;
        else if (!magic.isEmpty() || has(both, "honor")) f = Family.HONOR;
        else if (!emui.isEmpty()) f = Family.HUAWEI;
        // 2) brand / manufacturer
        else if (has(both, "xiaomi", "redmi", "poco", "blackshark", "black shark")) f = Family.XIAOMI;
        else if (has(both, "samsung")) f = Family.SAMSUNG;
        else if (has(both, "vivo", "iqoo")) f = Family.VIVO;
        else if (has(both, "oppo", "realme", "oneplus", "oplus")) f = Family.OPPO;
        else if (has(both, "huawei")) f = Family.HUAWEI;
        else if (has(both, "tecno", "infinix", "itel", "transsion")) f = Family.TRANSSION;
        else if (has(both, "asus")) f = Family.ASUS;
        else if (has(both, "meizu")) f = Family.MEIZU;
        else if (has(both, "zte", "nubia", "redmagic")) f = Family.ZTE;
        else if (has(both, "lenovo")) f = Family.LENOVO;
        else if (has(both, "google")) f = Family.GOOGLE;
        else if (has(both, "motorola")) f = Family.MOTOROLA;
        // 3) the brand's security / power app on the phone (rebadged or unusual brand names)
        else if (installed(c, "com.miui.securitycenter")) f = Family.XIAOMI;
        else if (installed(c, "com.samsung.android.lool")) f = Family.SAMSUNG;
        else if (installed(c, "com.vivo.permissionmanager") || installed(c, "com.iqoo.secure")) f = Family.VIVO;
        else if (installed(c, "com.coloros.safecenter") || installed(c, "com.oplus.battery")) f = Family.OPPO;
        else if (installed(c, "com.hihonor.systemmanager")) f = Family.HONOR;
        else if (installed(c, "com.huawei.systemmanager")) f = Family.HUAWEI;
        else if (installed(c, "com.transsion.phonemaster")) f = Family.TRANSSION;
        else if (installed(c, "com.meizu.safe")) f = Family.MEIZU;
        else if (installed(c, "com.zte.heartyservice")) f = Family.ZTE;
        else if (installed(c, "com.asus.mobilemanager")) f = Family.ASUS;
        else f = Family.OTHER;

        String brand, skin = "";
        switch (f) {
            case XIAOMI:
                brand = has(both, "poco") ? "POCO" : has(both, "redmi") ? "Redmi" : "Xiaomi";
                if (!hyper.isEmpty()) skin = "HyperOS " + hyper.replaceFirst("(?i)^OS", "");
                else if (!miui.isEmpty()) {
                    String d = miui.replaceAll("[^0-9]", "");                // "140" → 14, "125" → 12.5
                    skin = "MIUI " + (d.length() == 3 ? d.substring(0, 2) + (d.charAt(2) == '0' ? "" : "." + d.charAt(2)) : d);
                } else skin = "MIUI / HyperOS";
                break;
            case SAMSUNG:
                brand = "Samsung";
                try {
                    int v = Integer.parseInt(oneui);                        // "60100" → 6.1
                    skin = "One UI " + (v / 10000) + "." + ((v / 100) % 100);
                } catch (Exception ignored) {
                    skin = "One UI";
                }
                break;
            case VIVO:
                brand = has(both + " " + lower(Build.MODEL) + " " + lower(prop("ro.vivo.market.name")), "iqoo") ? "iQOO" : "vivo";
                skin = (!vivoOs.isEmpty() ? vivoOs : prop("ro.vivo.os.name") + " " + vivoVer).replace('_', ' ').trim();
                if (skin.isEmpty()) skin = "Funtouch OS / OriginOS";
                break;
            case OPPO:
                brand = has(both, "oneplus") ? "OnePlus" : has(both, "realme") ? "realme" : "OPPO";
                String name = brand.equals("OnePlus") ? "OxygenOS" : brand.equals("realme") ? "realme UI" : "ColorOS";
                skin = (name + " " + oplus.replaceFirst("(?i)^V", "")).trim();
                break;
            case HONOR:
                brand = "HONOR";
                skin = magic.isEmpty() ? "MagicOS" : magic.replace('_', ' ').replace("MagicUI", "MagicOS").trim();
                break;
            case HUAWEI:
                brand = "Huawei";
                skin = !harmony.isEmpty() ? "HarmonyOS " + harmony
                        : emui.isEmpty() ? "EMUI" : emui.replace("EmotionUI_", "EMUI ").trim();
                break;
            case TRANSSION:
                brand = has(both, "tecno") ? "TECNO" : has(both, "infinix") ? "Infinix" : has(both, "itel") ? "itel" : cap(man);
                skin = brand.equals("TECNO") ? "HiOS" : brand.equals("Infinix") ? "XOS" : brand.equals("itel") ? "itel OS" : "HiOS / XOS";
                break;
            case MEIZU:
                brand = "Meizu";
                skin = flyme.toLowerCase(Locale.ROOT).contains("flyme") ? flyme : "Flyme";
                break;
            case ZTE:
                brand = has(both, "nubia", "redmagic") ? "nubia" : "ZTE";
                skin = "MyOS";
                break;
            case LENOVO:
                brand = "Lenovo";
                skin = "ZUI";
                break;
            case ASUS:
                brand = "ASUS";
                break;
            case GOOGLE:
                brand = "Google";
                break;
            case MOTOROLA:
                brand = "Motorola";
                break;
            default:
                brand = niceBrand(Build.BRAND, Build.MANUFACTURER);
                break;
        }
        String model = firstNonEmpty(prop("ro.product.marketname"), prop("ro.product.vendor.marketname"),
                prop("ro.vendor.oplus.market.name"), prop("ro.vivo.market.name"),
                prop("ro.config.marketing_name"), deviceName(c), Build.MODEL);
        // The name on the phone isn't enough: POCO C71, Redmi A-series… are Xiaomi phones with plain Android
        // (Go). Without the brand's own security app its hidden switches don't exist → standard Android steps
        if (f == Family.XIAOMI && !installed(c, "com.miui.securitycenter")
                || f == Family.VIVO && !installed(c, "com.vivo.permissionmanager") && !installed(c, "com.iqoo.secure")
                || f == Family.MEIZU && !installed(c, "com.meizu.safe")) {
            f = Family.OTHER;
            if (hyper.isEmpty() && miui.isEmpty()) skin = "";
        }
        return new PhoneSkin(f, brand, skin, model == null ? "" : model);
    }

    /** true if this brand hides extra settings (autostart / pop-ups / own battery saver). */
    boolean hasBrandProfile() {
        return autostartPath() != null || popupPath() != null || batteryPath() != null;
    }

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** "POCO X6 Pro · HyperOS 2.0 · Android 15" */
    String describe() {
        String m = model.trim();
        String name = m.isEmpty() ? brand : lower(m).contains(lower(brand)) ? m : brand + " " + m;
        StringBuilder b = new StringBuilder(name);
        if (!skin.isEmpty()) b.append(" · ").append(skin);
        b.append(" · Android ").append(Build.VERSION.RELEASE);
        return b.toString();
    }

    /** Brand as people know it: "Nokia" (not "HMD Global"), "LG" (not "LGE"). */
    private static String niceBrand(String brand, String man) {
        String b = brand == null ? "" : brand.trim(), m = man == null ? "" : man.trim();
        String x = !b.isEmpty() && !lower(b).equals("android") ? b : m;
        switch (lower(x)) {
            case "": return "Android";
            case "lge": case "lg": return "LG";
            case "htc": return "HTC";
            case "hmd global": return "Nokia";
            case "tcl": case "sharp": case "blu": case "zte": return x.toUpperCase(Locale.ROOT);
            default: return x.equals(lower(x)) || x.equals(x.toUpperCase(Locale.ROOT)) ? cap(lower(x)) : x;
        }
    }

    // ------------------------------------------------------------ restricted settings
    /** Reads the app-op Android uses for "restricted settings" (works for our own uid without any permission). */
    static Restrict restrict(Context c) {
        if (Build.VERSION.SDK_INT < 33) return Restrict.NONE;
        try {
            AppOpsManager ao = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            int mode = ao.unsafeCheckOpNoThrow("android:access_restricted_settings",
                    Process.myUid(), c.getPackageName());
            if (mode == AppOpsManager.MODE_ALLOWED) return Restrict.NONE;
            if (mode == AppOpsManager.MODE_IGNORED) return Restrict.MENU_READY;
            if (mode == AppOpsManager.MODE_ERRORED) return Restrict.NEED_TRIGGER;
        } catch (Throwable ignored) {
        }
        return Restrict.UNKNOWN;
    }

    // ------------------------------------------------------------ texts (AZ/EN)
    /** Where the SamirBeam switch lives in Accessibility on this phone. */
    String accessibilityPath() {
        switch (family) {
            case XIAOMI:
                return L.t("Ayarlar → Əlavə ayarlar → Əlçatanlıq → “Yüklənmiş tətbiqlər” → SamirBeam",
                        "Settings → Additional settings → Accessibility → “Downloaded apps” → SamirBeam");
            case SAMSUNG:
                return L.t("Ayarlar → Əlçatanlıq → Quraşdırılmış tətbiqlər → SamirBeam",
                        "Settings → Accessibility → Installed apps → SamirBeam");
            case VIVO:
                return L.t("Ayarlar → Qısayollar və əlçatanlıq → Əlçatanlıq → “Yüklənmiş xidmətlər” → SamirBeam",
                        "Settings → Shortcuts & accessibility → Accessibility → “Downloaded services” → SamirBeam");
            case OPPO:
                return L.t("Ayarlar → Əlçatanlıq (və ya Əlavə ayarlar → Əlçatanlıq) → “Yüklənmiş tətbiqlər” → SamirBeam",
                        "Settings → Accessibility (or Additional settings → Accessibility) → “Downloaded apps” → SamirBeam");
            case HUAWEI:
            case HONOR:
                return L.t("Ayarlar → Əlçatanlıq funksiyaları → Əlçatanlıq → SamirBeam",
                        "Settings → Accessibility features → Accessibility → SamirBeam");
            default:
                return L.t("Ayarlar → Əlçatanlıq → “Yüklənmiş / Quraşdırılmış tətbiqlər” → SamirBeam",
                        "Settings → Accessibility → “Downloaded / Installed apps” → SamirBeam");
        }
    }

    /** Short section name shown in the floating pointer above Settings. */
    String accessibilitySection() {
        switch (family) {
            case XIAOMI:
            case OPPO:
                return L.t("“Yüklənmiş tətbiqlər”", "“Downloaded apps”");
            case SAMSUNG:
                return L.t("“Quraşdırılmış tətbiqlər”", "“Installed apps”");
            case VIVO:
                return L.t("“Yüklənmiş xidmətlər”", "“Downloaded services”");
            default:
                return L.t("“Yüklənmiş tətbiqlər”", "“Downloaded apps”");
        }
    }

    /** Where "Allow restricted settings" sits on App info for this phone. */
    String restrictedWhere() {
        switch (family) {
            case XIAOMI:
                return L.t("SamirBeam səhifəsini ƏN AŞAĞIYA sürüşdür → “Məhdud ayarlara icazə ver” "
                                + "(bəzi versiyalarda sağ yuxarıda ⋮ içindədir)",
                        "scroll the SamirBeam page to the VERY BOTTOM → “Allow restricted settings” "
                                + "(on some versions it is under ⋮ top-right)");
            case SAMSUNG:
                return L.t("sağ yuxarıda ⋮ → “Məhdud ayarlara icazə ver” (One UI 6-da bəzən səhifənin aşağısında)",
                        "⋮ top-right → “Allow restricted settings” (on One UI 6 sometimes at the bottom of the page)");
            default:
                return L.t("sağ yuxarıda ⋮ → “Məhdud ayarlara icazə ver” (yoxdursa, səhifənin aşağısına bax)",
                        "⋮ top-right → “Allow restricted settings” (if it isn't there, look at the bottom of the page)");
        }
    }

    /** null if this brand has no separate autostart switch. */
    String autostartPath() {
        switch (family) {
            case XIAOMI:
                return L.t("Ayarlar → Tətbiqlər → Tətbiqləri idarə et → SamirBeam → “Avtomatik başlatma” → AÇ",
                        "Settings → Apps → Manage apps → SamirBeam → “Autostart” → ON");
            case VIVO:
                return L.t("Ayarlar → Tətbiqlər → Avtomatik başlatma (və ya i Manager → Tətbiq idarəsi → Avtostart) → SamirBeam → AÇ",
                        "Settings → Apps → Autostart (or i Manager → App manager → Autostart) → SamirBeam → ON");
            case OPPO:
                return L.t("Ayarlar → Tətbiqlər → Tətbiq idarəsi → SamirBeam → “Avtomatik başlatmaya icazə ver” → AÇ",
                        "Settings → Apps → App management → SamirBeam → “Allow auto launch” → ON");
            case HUAWEI:
            case HONOR:
                return L.t("Ayarlar → Batareya → Tətbiq başlatma → SamirBeam → “Əl ilə idarə et” → 3 açarın hamısı AÇIQ",
                        "Settings → Battery → App launch → SamirBeam → “Manage manually” → all 3 switches ON");
            case TRANSSION:
                return L.t("Phone Master → Tətbiq idarəsi → Avtomatik başlatma → SamirBeam → AÇ",
                        "Phone Master → App management → Auto-start → SamirBeam → ON");
            case ASUS:
                return L.t("Mobile Manager → Avtomatik başlatma meneceri → SamirBeam → AÇ",
                        "Mobile Manager → Auto-start Manager → SamirBeam → ON");
            case MEIZU:
                return L.t("Təhlükəsizlik → İcazələr → Arxa fonda işləmə (Avtostart) → SamirBeam → AÇ",
                        "Security → Permissions → Background running (Auto-start) → SamirBeam → ON");
            case ZTE:
                return L.t("Ayarlar → Tətbiqlər → Avtomatik başlatma → SamirBeam → AÇ",
                        "Settings → Apps → Auto-start → SamirBeam → ON");
            case LENOVO:
                return L.t("Ayarlar → Tətbiqlər → Arxa fon idarəsi → SamirBeam → İcazə ver",
                        "Settings → Apps → Background management → SamirBeam → Allow");
            default:
                return null;
        }
    }

    /** null if not needed on this brand. Pop-ups from the background (approve window, waking the screen). */
    String popupPath() {
        switch (family) {
            case XIAOMI:
                return L.t("SamirBeam → Digər icazələr → “Arxa fonda işləyərkən açılan pəncərələr” və "
                                + "“Kilid ekranında göstər” → İcazə ver",
                        "SamirBeam → Other permissions → “Display pop-up windows while running in the background” "
                                + "and “Show on Lock screen” → Allow");
            case VIVO:
                return L.t("i Manager → Tətbiq idarəsi → İcazələr → SamirBeam → “Arxa fonda açılan pəncərələr” "
                                + "və “Kilid ekranında göstər” → İcazə ver",
                        "i Manager → App manager → Permissions → SamirBeam → “Background pop-ups” "
                                + "and “Display on lock screen” → Allow");
            case MEIZU:
                return L.t("Təhlükəsizlik → İcazələr → SamirBeam → “Arxa fonda açılan pəncərə” → İcazə ver",
                        "Security → Permissions → SamirBeam → “Background pop-up” → Allow");
            default:
                return null;      // everyone else: Android's own "Display over other apps" opens the window
        }
    }

    /**
     * Is the brand's "open windows from the background" permission on? Read from the phone itself:
     * Xiaomi keeps it as app-op 10021, vivo in its permission manager. null = this phone doesn't tell.
     */
    static Boolean popupAllowed(Context c) {
        try {
            Family f = get(c).family;
            if (f == Family.XIAOMI) {
                AppOpsManager m = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
                Object v = AppOpsManager.class.getMethod("checkOpNoThrow", int.class, int.class, String.class)
                        .invoke(m, 10021, Process.myUid(), c.getPackageName());
                return ((Integer) v) == AppOpsManager.MODE_ALLOWED;
            }
            if (f == Family.VIVO) {
                try (android.database.Cursor q = c.getContentResolver().query(
                        Uri.parse("content://com.vivo.permissionmanager.provider.permission/start_bg_activity"),
                        null, "pkgname = ?", new String[]{c.getPackageName()}, null)) {
                    int col = q == null ? -1 : q.getColumnIndex("currentstate");
                    if (col >= 0 && q.moveToFirst()) return q.getInt(col) == 0;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Brand-specific "don't kill in background" path (on top of Android's own battery optimization). */
    String batteryPath() {
        switch (family) {
            case XIAOMI:
                return L.t("SamirBeam → Batareya qənaəti → “Məhdudiyyət yoxdur”",
                        "SamirBeam → Battery saver → “No restrictions”");
            // Samsung: its "Unrestricted" IS Android's battery optimization switch (own card already) → no extra step
            case VIVO:
                return L.t("Ayarlar → Batareya → Arxa fon enerji istifadəsi → SamirBeam → “Arxa fonda yüksək "
                                + "enerji istifadəsinə icazə ver”",
                        "Settings → Battery → Background power consumption management → SamirBeam → "
                                + "“Allow high background power consumption”");
            case OPPO:
                return L.t("SamirBeam → Batareya istifadəsi → “Arxa fon fəaliyyətinə icazə ver” AÇ",
                        "SamirBeam → Battery usage → “Allow background activity” ON");
            case TRANSSION:
                return L.t("SamirBeam → Batareya → “Məhdudiyyətsiz”; Phone Master-də SamirBeam-ı ağ siyahıya əlavə et",
                        "SamirBeam → Battery → “Unrestricted”; add SamirBeam to Phone Master's whitelist");
            default:
                return null;
        }
    }

    /** Brands that clear apps from Recents aggressively. */
    boolean needsRecentsLock() {
        return family == Family.XIAOMI || family == Family.VIVO || family == Family.OPPO
                || family == Family.HUAWEI || family == Family.HONOR || family == Family.TRANSSION
                || family == Family.MEIZU || family == Family.ZTE;
    }

    String recentsLockHow() {
        if (family == Family.XIAOMI)
            return L.t("Son tətbiqlər düyməsi → SamirBeam kartını basıb saxla (və ya aşağı çək) → 🔒 Kilidlə. "
                            + "HyperOS təmizlədikdə Əlçatanlıq özü söndürülə bilər — kilid bunu dayandırır.",
                    "Recents button → long-press (or pull down) the SamirBeam card → 🔒 Lock. "
                            + "When HyperOS clears it, Accessibility can be switched off by itself — the lock stops that.");
        return L.t("Son tətbiqlər düyməsi → SamirBeam kartını basıb saxla (və ya aşağı çək) → 🔒 Kilidlə.",
                "Recents button → long-press (or pull down) the SamirBeam card → 🔒 Lock.");
    }

    // ------------------------------------------------------------ the phone's own words
    /**
     * Reads labels straight from this phone's Settings app (in the phone's language), e.g. the real name
     * of the "Downloaded apps" section. Unknown resource names are skipped; returns "" if none exist.
     */
    private static final java.util.Map<String, String> LABELS = new java.util.HashMap<>();

    static String sysLabel(Context c, String... names) {
        return label(c, SETTINGS_APPS, names);
    }

    private static final String[] SETTINGS_APPS = {"com.android.settings", "com.samsung.android.settings"};

    private static String label(Context c, String[] apps, String... names) {
        String key = apps[0] + "|" + java.util.Arrays.toString(names) + "|" + Locale.getDefault();
        synchronized (LABELS) {
            String v = LABELS.get(key);
            if (v != null) return v;
        }
        String v = readLabel(c, apps, names);
        synchronized (LABELS) {
            LABELS.put(key, v);
        }
        return v;
    }

    private static String readLabel(Context c, String[] apps, String... names) {
        for (String pkg : apps) {
            try {
                android.content.res.Resources r = c.getPackageManager().getResourcesForApplication(pkg);
                for (String n : names) {
                    int id = r.getIdentifier(n, "string", pkg);
                    if (id != 0) {
                        String v = r.getString(id).trim();
                        if (!v.isEmpty() && v.length() < 60 && !v.contains("%") && !v.contains("^")) return v;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /** "“Downloaded apps”" — the phone's own name of the section when it can be read, ours otherwise. */
    String accessibilitySectionLive(Context c) {
        String live = sysLabel(c, "user_installed_services_category_title", "downloaded_services_category_title");
        return live.isEmpty() ? accessibilitySection() : "“" + live + "”";
    }

    /** The phone's own words for "Allow restricted settings" (empty if it can't be read). */
    static String allowRestrictedLive(Context c) {
        return sysLabel(c, "app_restricted_settings_lockscreen_title", "allow_restricted_settings");
    }

    /** Words the live pointer looks for on each brand screen, most specific first (several languages). */
    List<String> autostartWords(Context c) {
        List<String> w = words("autostart", "auto-start", "auto start", "auto launch", "auto-launch", "app launch",
                "avtomatik başla", "avtostart", "автозапуск", "otomatik başlat", "background running",
                "arxa fonda işlə", "запуск приложений");
        return w;
    }

    List<String> popupWords(Context c) {
        // all "@": they're only meaningful on SamirBeam's own permission page
        return words("@background pop", "@pop-up", "@popup", "@arxa fonda işləyərkən", "@açılan pəncərə",
                "@всплывающ", "@açılır pencere", "@show on lock", "@display on lock", "@kilid ekran",
                "@экране блокировки", "@kilit ekran",
                // the choice window that some phones open for it (Xiaomi: "Always allow")
                "always allow", "həmişə icazə ver", "разрешать всегда", "всегда разрешать", "her zaman izin ver");
    }

    /**
     * Words for the brand's own "don't kill this app" setting. Generic ones ("battery saver") carry "@":
     * the pointer uses them only on SamirBeam's own page, never on the phone-wide battery page where the
     * same words mean a power-saving MODE (turning that on would do the opposite).
     */
    List<String> batteryWords(Context c) {
        String unr = sysLabel(c, "manager_battery_usage_unrestricted_title", "battery_unrestricted_title",
                "manager_battery_usage_unrestricted_only");
        switch (family) {
            case XIAOMI:
                return words(unr, "no restrictions", "məhdudiyyət yoxdur", "без ограничений", "kısıtlama yok",
                        "@battery saver", "@batareya qənaəti", "@контроль активности", "@экономия заряда", "@pil tasarrufu");
            case VIVO:
                return words("allow high background", "high background power", "yüksək enerji", "высокое энергопотребление",
                        "yüksek arka plan", "background power", "arxa fon enerji", "фоновое энергопотребление",
                        "фоновым энергопотреблением", "arka plan güç");
            case OPPO:
                return words("allow background activity", "background activity", "arxa fon fəaliyyəti",
                        "фоновая активность", "фоновую активность", "arka plan etkinliği",
                        "@battery usage", "@batareya istifadəsi", "@использование батареи", "@pil kullanımı");
            case TRANSSION:
                return words(unr, "unrestricted", "no restrictions", "məhdudiyyətsiz", "без ограничений",
                        "kısıtlamasız", "@battery", "@batareya", "@батарея", "@pil");
            default:
                return words(unr, "unrestricted", "no restrictions", "məhdudiyyətsiz", "без ограничений", "kısıtlamasız");
        }
    }

    static List<String> overlayWords(Context c) {
        return words(sysLabel(c, "permit_draw_overlay", "allow_overlay_description"), Pointer.SOLE_SWITCH,
                "display over other apps", "appear on top", "üstündə göstər", "поверх других", "diğer uygulamaların üzerinde");
    }

    static List<String> storageWords(Context c) {
        return words(sysLabel(c, "permit_manage_external_storage"), Pointer.SOLE_SWITCH,
                "manage all files", "all files", "bütün fayllar", "всеми файлами", "tüm dosya");
    }

    static List<String> fullScreenWords(Context c) {
        return words(sysLabel(c, "permit_full_screen_intent", "full_screen_intent_title"), Pointer.SOLE_SWITCH,
                "full screen", "full-screen", "tam ekran", "полноэкранн");
    }

    private static final String[] PERM_APPS = {"com.google.android.permissioncontroller", "com.android.permissioncontroller"};

    /**
     * "Allow" buttons of permission dialogs: first by the button's system id (the same in every language),
     * then by the label this phone really shows, then by our own list ("Don't allow" is never framed).
     */
    static List<String> allowWords(Context c) {
        return words("#permission_allow_foreground_only_button", "#permission_allow_button", "#android:id/button1",
                label(c, PERM_APPS, "grant_dialog_button_allow_foreground"), label(c, PERM_APPS, "grant_dialog_button_allow"),
                androidLabel("allow"),
                "while using the app", "istifadə edərkən", "при использовании", "kullanırken",
                "allow", "icazə ver", "разрешить", "izin ver", "permitir", "zulassen");
    }

    static List<String> notificationWords(Context c) {
        return words(sysLabel(c, "notifications_enabled", "app_notifications_switch_label", "allow_notifications"),
                "allow notifications", "show notifications", "all samirbeam notifications", "bildirişlərə icazə",
                "bildirişləri göstər", "разрешить уведомления", "показывать уведомления", "bildirimlere izin");
    }

    private static List<String> deny;
    private static String denyFor;

    /** "Don't allow / Deny / Cancel" as this phone writes them (lower-case) — the pointer never frames these. */
    static synchronized List<String> denyWords(Context c) {
        String loc = Locale.getDefault().toString();
        if (deny == null || !loc.equals(denyFor)) {
            List<String> l = new ArrayList<>();
            for (String x : new String[]{label(c, PERM_APPS, "grant_dialog_button_deny"),
                    label(c, PERM_APPS, "grant_dialog_button_no_upgrade"), androidLabel("deny"), androidLabel("cancel")}) {
                String v = Pointer.norm(x.trim());
                if (v.length() >= 4 && !l.contains(v)) l.add(v);
            }
            deny = l;
            denyFor = loc;
        }
        return deny;
    }

    /** A text of Android itself in the phone's language. */
    private static String androidLabel(String name) {
        try {
            android.content.res.Resources r = android.content.res.Resources.getSystem();
            int id = r.getIdentifier(name, "string", "android");
            return id == 0 ? "" : r.getString(id);
        } catch (Throwable t) {
            return "";
        }
    }

    /** "Pop on screen" switches of a notification channel page. */
    static List<String> popWords(Context c) {
        return words(sysLabel(c, "notification_importance_high_title", "notification_importance_high",
                        "notification_importance_high_label"),
                "pop on screen", "pop-up", "popup", "banner", "floating notification", "show on screen",
                "heads-up", "ekranda göstər", "açılan bildiriş", "всплывающ", "баннер", "açılır", "ekranda göster",
                "allow notifications", "show notifications");
    }

    /** Android ≤10 app-permission page: the storage row. */
    static List<String> oldStorageWords() {
        return words(Pointer.OWN_PAGE, "storage", "files and media", "yaddaş", "fayllar", "память", "хранилище", "depolama", "dosyalar");
    }

    /** App info → Permissions → Microphone → Allow (whichever of them is on the screen). */
    static List<String> micWords(Context c) {
        String mic = "";
        try {                                       // Android's own name of the permission, in the phone's language
            android.content.pm.PackageManager pm = c.getPackageManager();
            mic = String.valueOf(pm.getPermissionGroupInfo("android.permission-group.MICROPHONE", 0).loadLabel(pm));
        } catch (Throwable ignored) {
        }
        return words("#allow_foreground_only_radio_button", "#allow_radio_button", Pointer.OWN_PAGE, mic, "microphone", "mikrofon", "микрофон",
                sysLabel(c, "permissions_label", "permission_settings"), "permissions", "icazələr", "разрешения", "izinler");
    }

    static List<String> installWords() {
        return words("install", "quraşdır", "установить", "yükle", "yüklə", "instalar", "installieren");
    }

    private static List<String> words(String... w) {
        List<String> l = new ArrayList<>();
        for (String x : w) if (x != null && !x.trim().isEmpty()) l.add(x);
        return l;
    }

    // ------------------------------------------------------------ intents
    /** Brand screens for autostart, in the order they should be tried. */
    List<Intent> autostartIntents(Context c) {
        List<Intent> l = new ArrayList<>();
        switch (family) {
            case XIAOMI:
                l.add(cmp("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
                break;
            case VIVO:
                l.add(cmp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"));
                l.add(cmp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"));
                l.add(cmp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"));
                break;
            case OPPO:
                l.add(cmp("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
                l.add(cmp("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"));
                l.add(cmp("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"));
                break;
            case HUAWEI:
                l.add(cmp("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
                l.add(cmp("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"));
                break;
            case HONOR:
                l.add(cmp("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
                l.add(cmp("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"));
                break;
            case TRANSSION:
                l.add(cmp("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"));
                break;
            case ASUS:
                l.add(cmp("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"));
                l.add(cmp("com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"));
                break;
            case MEIZU:
                l.add(cmp("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"));
                l.add(cmp("com.meizu.safe", "com.meizu.safe.security.HomeActivity"));
                break;
            case ZTE:
                l.add(cmp("com.zte.heartyservice", "com.zte.heartyservice.autorun.AppAutoRunManager"));
                break;
            case LENOVO:
                l.add(cmp("com.lenovo.security", "com.lenovo.security.purebackground.PureBackgroundActivity"));
                break;
            default:
                break;
        }
        l.add(appDetails(c));       // the brand's own App info page usually has the switch too
        return l;
    }

    List<Intent> popupIntents(Context c) {
        List<Intent> l = new ArrayList<>();
        String pkg = c.getPackageName();
        if (family == Family.XIAOMI) {
            Intent a = cmp("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity");
            a.setAction("miui.intent.action.APP_PERM_EDITOR");
            a.putExtra("extra_pkgname", pkg);
            l.add(a);
            Intent b = cmp("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity");
            b.setAction("miui.intent.action.APP_PERM_EDITOR");
            b.putExtra("extra_pkgname", pkg);
            l.add(b);
        } else if (family == Family.VIVO) {
            Intent a = cmp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity");
            a.putExtra("packagename", pkg);
            l.add(a);
            l.add(cmp("com.iqoo.secure", "com.iqoo.secure.safecenter.PermissionManager"));
        } else if (family == Family.MEIZU) {
            Intent a = cmp("com.meizu.safe", "com.meizu.safe.security.AppSecActivity");
            a.setAction("com.meizu.safe.security.SHOW_APPSEC");
            a.putExtra("packageName", pkg);
            l.add(a);
        }
        l.add(appDetails(c));
        return l;
    }

    List<Intent> batteryIntents(Context c) {
        List<Intent> l = new ArrayList<>();
        if (family == Family.XIAOMI) {
            Intent a = cmp("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity");
            a.putExtra("package_name", c.getPackageName());
            a.putExtra("package_label", "SamirBeam");
            l.add(a);
        } else if (family == Family.VIVO) {
            l.add(cmp("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"));
            l.add(cmp("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"));
        }
        l.add(appDetails(c));
        return l;
    }

    /** App info of SamirBeam (opened BY US — fine for battery/permissions, but NOT for the restricted ⋮). */
    static Intent appDetails(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    /**
     * The system list of all apps. Android hides “Allow restricted settings” when App info is opened
     * by the app itself, so for that step the user must tap SamirBeam in this list.
     */
    static List<Intent> appListIntents() {
        List<Intent> l = new ArrayList<>();
        l.add(new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
        l.add(new Intent(Settings.ACTION_APPLICATION_SETTINGS));
        l.add(new Intent(Settings.ACTION_SETTINGS));
        return l;
    }

    /** Starts the first intent that resolves; returns false if none could be opened. */
    static boolean startFirst(Context c, List<Intent> intents) {
        for (Intent i : intents) {
            try {
                if (!(c instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // no resolveActivity() pre-check: with Android 11+ package visibility it returns null for
                // other brands' screens even when they exist — an explicit start simply throws if missing
                c.startActivity(i);
                return true;
            } catch (Throwable ignored) {
                // SecurityException (not exported on this build) / ActivityNotFound → try the next one
            }
        }
        return false;
    }

    private static Intent cmp(String pkg, String cls) {
        Intent i = new Intent();
        i.setClassName(pkg, cls);
        return i;
    }

    // ------------------------------------------------------------ helpers
    /** System property without root: hidden API first, `getprop` as a fallback. */
    static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class).invoke(null, key);
            return v == null ? "" : v.toString().trim();        // empty = this phone doesn't have it; asking again with getprop took long
        } catch (Throwable ignored) {
        }
        java.lang.Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"getprop", key});
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String s = r.readLine();
                return s == null ? "" : s.trim();
            }
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static String deviceName(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 25) {
                String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String firstNonEmpty(String... s) {
        for (String x : s) if (x != null && !x.trim().isEmpty()) return x.trim();
        return "";
    }

    private static boolean has(String s, String... keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
