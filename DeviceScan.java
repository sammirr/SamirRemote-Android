package az.samir.remote;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scans THIS phone before the wizard is drawn: which settings screens really exist and can be opened
 * (brand security apps, Android's own pages). The wizard then shows only the steps this phone has, and
 * each button goes the way that works here:
 *   DIRECT   – the brand's own screen for that switch exists → open it;
 *   APP_INFO – this brand keeps the switch on SamirBeam's App info page → open that;
 *   SEARCH   – the setting exists on this brand but no screen can be opened directly → Settings search
 *              (the live pointer types the word and frames the result);
 *   NONE     – this phone has no such setting → the step is not shown at all.
 */
final class DeviceScan {
    enum How { DIRECT, APP_INFO, SEARCH, NONE }

    static final class Item {
        How how = How.NONE;
        Intent intent;           // what the button opens
        String found = "";       // name of the screen found (for the scan report)
        String searchWord = "";  // typed into Settings search (SEARCH)
    }

    final Item autostart, popup, battery;
    final boolean accDetails;     // Android 13+: opens SamirBeam's own Accessibility switch directly
    final boolean overlayPage, allFilesPage, fullScreenPage, notifPage, batteryDialog, settingsSearch;
    final int checked;            // how many things were checked (shown in the report)

    private static DeviceScan cached;

    static synchronized DeviceScan get(Context c) {
        if (cached == null) cached = new DeviceScan(c.getApplicationContext() != null ? c.getApplicationContext() : c);
        return cached;
    }

    private int n;

    private DeviceScan(Context c) {
        PhoneSkin s = PhoneSkin.get(c);
        String pkg = c.getPackageName();
        Uri me = Uri.parse("package:" + pkg);

        accDetails = Build.VERSION.SDK_INT >= 33 && s.family != PhoneSkin.Family.XIAOMI && opens(c, new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS"));
        // Android Go (little memory) can never grant this → don't ask for it, or the wizard is never finished
        android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        boolean go = Build.VERSION.SDK_INT >= 29 && am != null && am.isLowRamDevice();
        overlayPage = Build.VERSION.SDK_INT >= 23 && !go && opens(c, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, me));
        allFilesPage = Build.VERSION.SDK_INT >= 30 && opens(c, new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, me));
        fullScreenPage = Build.VERSION.SDK_INT >= 34 && opens(c, new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", me));
        notifPage = Build.VERSION.SDK_INT >= 26 && opens(c, new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, pkg));
        batteryDialog = opens(c, new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me));
        settingsSearch = Build.VERSION.SDK_INT >= 26 && opens(c, new Intent("android.settings.APP_SEARCH_SETTINGS"));

        autostart = item(c, s.autostartIntents(c), s.autostartPath() != null,
                s.family == PhoneSkin.Family.XIAOMI || s.family == PhoneSkin.Family.OPPO,
                word("Autostart", "Автозапуск", "Otomatik başlat"));
        popup = item(c, s.popupIntents(c), s.popupPath() != null,
                s.family == PhoneSkin.Family.XIAOMI,
                word("pop-up", "всплывающ", "açılır pencere"));
        battery = item(c, s.batteryIntents(c), s.batteryPath() != null,
                s.family == PhoneSkin.Family.XIAOMI || s.family == PhoneSkin.Family.OPPO
                        || s.family == PhoneSkin.Family.TRANSSION,
                s.family == PhoneSkin.Family.VIVO ? word("Background power", "Фоновое энергопотребление", "Arka plan güç")
                        : word("Battery", "Батарея", "Pil"));
        checked = n;
    }

    /** First brand screen that exists; otherwise App info (if the brand keeps it there) or Settings search. */
    private Item item(Context c, List<Intent> candidates, boolean brandHasIt, boolean onAppInfo, String searchWord) {
        Item it = new Item();
        it.searchWord = searchWord;
        if (!brandHasIt) return it;                              // NONE: not a thing on this phone
        for (Intent i : candidates) {
            if (isAppDetails(i)) continue;
            if (opens(c, i)) {
                it.how = How.DIRECT;
                it.intent = i;
                it.found = label(c, i);
                return it;
            }
        }
        if (onAppInfo) {
            it.how = How.APP_INFO;
            it.intent = PhoneSkin.appDetails(c);
            it.found = L.t("SamirBeam tətbiq məlumatı", "SamirBeam App info");
            return it;
        }
        if (settingsSearch) {
            it.how = How.SEARCH;
            it.intent = new Intent("android.settings.APP_SEARCH_SETTINGS");
            it.found = L.t("Ayarlar axtarışı", "Settings search");
            return it;
        }
        it.how = How.APP_INFO;                                    // last resort: still somewhere near the app
        it.intent = PhoneSkin.appDetails(c);
        it.found = L.t("SamirBeam tətbiq məlumatı", "SamirBeam App info");
        return it;
    }

    private static boolean isAppDetails(Intent i) {
        return Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(i.getAction()) && i.getComponent() == null;
    }

    /** Does this intent lead to a screen that exists, is exported and may be opened by us? */
    private boolean opens(Context c, Intent i) {
        n++;
        PackageManager pm = c.getPackageManager();
        try {
            ComponentName cn = i.getComponent();
            if (cn != null) {
                ActivityInfo ai = pm.getActivityInfo(cn, 0);
                return ai != null && ai.exported && ai.enabled
                        && (ai.permission == null || c.checkSelfPermission(ai.permission) == PackageManager.PERMISSION_GRANTED);
            }
            ResolveInfo ri = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            // the page can exist and still be closed to us: Android keeps "one accessibility service" for its own apps
            return ri != null && ri.activityInfo != null && ri.activityInfo.exported && ri.activityInfo.enabled
                    && (ri.activityInfo.permission == null
                        || c.checkSelfPermission(ri.activityInfo.permission) == PackageManager.PERMISSION_GRANTED);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String label(Context c, Intent i) {
        try {
            ComponentName cn = i.getComponent();
            if (cn != null) {
                PackageManager pm = c.getPackageManager();
                CharSequence l = pm.getApplicationLabel(pm.getApplicationInfo(cn.getPackageName(), 0));
                if (l != null && l.length() > 0) return l.toString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** The search word in the phone's language (Settings search only understands its own language). */
    private static String word(String en, String ru, String tr) {
        String lang = Locale.getDefault().getLanguage();
        if ("ru".equals(lang)) return ru;
        if ("tr".equals(lang)) return tr;
        return en;
    }

    /** One line per check for the wizard's "what was found" report. */
    List<String> report(PhoneSkin s, boolean ask) {
        List<String> r = new ArrayList<>();
        r.add(line(accDetails, L.t("İdarə açarı birbaşa açılır", "Control switch opens directly"),
                L.t("İdarə: Əlçatanlıq siyahısı ilə", "Control: through the Accessibility list")));
        r.add(line(batteryDialog, L.t("Batareya: bir toxunuşla “İcazə ver” pəncərəsi", "Battery: one-tap “Allow” window"),
                L.t("Batareya: siyahı ilə", "Battery: through the list")));
        if (!ask) return r;                       // password mode: there is no "Allow" window
        if (popup.how != How.NONE)
            r.add(brand(L.t("“İcazə ver” pəncərəsi (arxa fonda pəncərə)", "\"Allow\" window (background pop-ups)"), popup));
        else
            r.add(line(overlayPage, L.t("“İcazə ver” pəncərəsi: “Digər tətbiqlərin üstündə göstər” ilə", "\"Allow\" window: via \"Display over other apps\""),
                    L.t("“İcazə ver” pəncərəsi: bildiriş ilə", "\"Allow\" window: via the notification")));
        return r;
    }

    private static String line(boolean ok, String yes, String no) {
        return (ok ? "✓ " : "• ") + (ok ? yes : no);
    }

    private static String brand(String name, Item it) {
        switch (it.how) {
            case DIRECT:
                return "✓ " + name + ": " + L.t("ekranı tapıldı", "screen found") + (it.found.isEmpty() ? "" : " (" + it.found + ")");
            case APP_INFO:
                return "✓ " + name + ": " + L.t("tətbiq məlumatında", "on App info");
            case SEARCH:
                return "• " + name + ": " + L.t("birbaşa ekran yoxdur → ayarlar axtarışı ilə", "no direct screen → via Settings search");
            default:
                return "— " + name + ": " + L.t("bu telefonda yoxdur, göstərilmir", "not on this phone, not shown");
        }
    }
}
