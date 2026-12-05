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
    enum Family { XIAOMI, SAMSUNG, VIVO, OPPO, HUAWEI, HONOR, TRANSSION, ASUS, GOOGLE, MOTOROLA, OTHER }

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
    private static PhoneSkin detect(Context c) {
        String man = lower(Build.MANUFACTURER), br = lower(Build.BRAND);
        String both = man + " " + br;
        Family f;
        String brand, skin = "";
        if (has(both, "xiaomi", "redmi", "poco", "blackshark")) {
            f = Family.XIAOMI;
            brand = has(br, "poco") ? "POCO" : has(br, "redmi") ? "Redmi" : "Xiaomi";
            String hyper = prop("ro.mi.os.version.name");          // "OS2.0"
            String miui = prop("ro.miui.ui.version.name");         // "V140"
            if (!hyper.isEmpty()) skin = "HyperOS " + hyper.replaceFirst("(?i)^OS", "");
            else if (!miui.isEmpty()) {
                String d = miui.replaceAll("[^0-9]", "");                // "140" → 14, "125" → 12.5
                skin = "MIUI " + (d.length() == 3 ? d.substring(0, 2) + (d.charAt(2) == '0' ? "" : "." + d.charAt(2)) : d);
            }
        } else if (has(both, "samsung")) {
            f = Family.SAMSUNG;
            brand = "Samsung";
            String one = prop("ro.build.version.oneui");          // "60100" → 6.1
            try {
                int v = Integer.parseInt(one);
                skin = "One UI " + (v / 10000) + "." + ((v / 100) % 100);
            } catch (Exception ignored) {
                skin = "One UI";
            }
        } else if (has(both, "vivo", "iqoo")) {
            f = Family.VIVO;
            brand = has(br, "iqoo") ? "iQOO" : "vivo";
            String os = prop("ro.vivo.os.build.display.id");      // "OriginOS 4" / "FuntouchOS_14"
            if (os.isEmpty()) os = prop("ro.vivo.os.name") + " " + prop("ro.vivo.os.version");
            skin = os.replace('_', ' ').trim();
        } else if (has(both, "oppo", "realme", "oneplus", "oplus")) {
            f = Family.OPPO;
            brand = has(both, "oneplus") ? "OnePlus" : has(both, "realme") ? "realme" : "OPPO";
            String v = prop("ro.build.version.oplusrom");         // "V14.0"
            if (v.isEmpty()) v = prop("ro.build.version.opporom");
            String name = brand.equals("OnePlus") ? "OxygenOS" : brand.equals("realme") ? "realme UI" : "ColorOS";
            skin = (name + " " + v.replaceFirst("(?i)^V", "")).trim();
        } else if (has(both, "honor")) {
            f = Family.HONOR;
            brand = "HONOR";
            skin = prop("ro.build.version.magic").replace('_', ' ').replace("MagicUI", "MagicOS").trim();
        } else if (has(both, "huawei")) {
            f = Family.HUAWEI;
            brand = "Huawei";
            String harmony = prop("hw_sc.build.platform.version");
            skin = !harmony.isEmpty() ? "HarmonyOS " + harmony
                    : prop("ro.build.version.emui").replace("EmotionUI_", "EMUI ").trim();
        } else if (has(both, "tecno", "infinix", "itel", "transsion")) {
            f = Family.TRANSSION;
            brand = has(both, "tecno") ? "TECNO" : has(both, "infinix") ? "Infinix" : "itel";
            skin = brand.equals("TECNO") ? "HiOS" : brand.equals("Infinix") ? "XOS" : "itel OS";
        } else if (has(both, "asus")) {
            f = Family.ASUS;
            brand = "ASUS";
        } else if (has(both, "google")) {
            f = Family.GOOGLE;
            brand = "Google";
        } else if (has(both, "motorola", "lenovo")) {
            f = Family.MOTOROLA;
            brand = "Motorola";
        } else {
            f = Family.OTHER;
            brand = Build.MANUFACTURER == null ? "Android" : cap(Build.MANUFACTURER);
        }
        String model = firstNonEmpty(prop("ro.product.marketname"), prop("ro.product.vendor.marketname"),
                prop("ro.vendor.oplus.market.name"), prop("ro.vivo.market.name"),
                prop("ro.config.marketing_name"), deviceName(c), Build.MODEL);
        return new PhoneSkin(f, brand, skin, model == null ? "" : model);
    }

    /** "POCO X6 Pro · HyperOS 2.0 · Android 15" */
    String describe() {
        StringBuilder b = new StringBuilder();
        String m = model;
        if (m.isEmpty() || !lower(m).contains(lower(brand))) b.append(brand).append(' ');
        b.append(m);
        if (!skin.isEmpty()) b.append(" · ").append(skin);
        b.append(" · Android ").append(Build.VERSION.RELEASE);
        return b.toString().trim();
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
            default:
                return null;
        }
    }

    /** Brand-specific "don't kill in background" path (on top of Android's own battery optimization). */
    String batteryPath() {
        switch (family) {
            case XIAOMI:
                return L.t("SamirBeam → Batareya qənaəti → “Məhdudiyyət yoxdur”",
                        "SamirBeam → Battery saver → “No restrictions”");
            case SAMSUNG:
                return L.t("SamirBeam → Batareya → “Məhdudiyyətsiz”. Sonra: Ayarlar → Batareya → Arxa fon istifadə "
                                + "limitləri → “Heç vaxt yatmayan tətbiqlər” → + SamirBeam",
                        "SamirBeam → Battery → “Unrestricted”. Then: Settings → Battery → Background usage limits → "
                                + "“Never sleeping apps” → + SamirBeam");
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
                || family == Family.HUAWEI || family == Family.HONOR || family == Family.TRANSSION;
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
            if (v != null && !v.toString().trim().isEmpty()) return v.toString().trim();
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
