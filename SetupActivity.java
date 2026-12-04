package az.samir.remote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Setup wizard: checks the permissions needed to make the phone controllable
 * and takes you straight to each setting with a button. Explains the three-dot trick itself.
 */
public class SetupActivity extends Activity {
    private static final int REQ_NOTIF = 21, REQ_AUDIO = 22, REQ_STORAGE = 23;
    private LinearLayout list;
    private TextView banner;

    // one requirement
    private interface Check { int state(); }   // 0=ready(green) · 1=needed(orange) · 2=info(gray)
    private static final class Req {
        String title, desc, done, todo;
        Check check;
        Runnable action;
        String actionLabel;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        sc.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        root.setPadding(p, p, p, p);
        sc.addView(root);

        TextView title = Ui.text(this, L.t("Quraşdırma sihirbazı", "Setup wizard"), 24, Ui.TEXT, true);
        root.addView(title);
        TextView sub = Ui.text(this, L.t("Telefonu uzaqdan idarə olunan etmək üçün aşağıdakıları aç. "
                + "Hər düymə səni düz ayara aparır.",
                "Turn on the items below to make this phone remotely controllable. "
                + "Each button takes you straight to the right setting."), 13, Ui.MUTED, false);
        sub.setPadding(0, 0, 0, Ui.dp(this, 14));
        root.addView(sub);

        banner = Ui.text(this, "", 15, Ui.TEXT, true);
        banner.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.bottomMargin = Ui.dp(this, 14);
        root.addView(banner, bl);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        setContentView(sc);
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuild();
    }

    // ------------------------------------------------------------ list
    private List<Req> requirements() {
        List<Req> r = new ArrayList<>();

        Req ts = new Req();
        ts.title = L.t("1. Tailscale qur (internet üçün)", "1. Install Tailscale (for internet)");
        ts.desc = L.t("İnternet üzərindən qoşulmaq üçün ən vacib addım budur. Tailscale telefona 100.x.x.x "
                + "ünvanı verir. Hər iki cihazda EYNİ hesabla daxil ol.",
                "The most important step for connecting over the internet. Tailscale gives the phone a "
                + "100.x.x.x address. Sign in with the SAME account on both devices.");
        ts.done = L.t("Qurulub", "Installed");
        ts.todo = L.t("Qurulmayıb — qur", "Not installed — install");
        ts.check = () -> isInstalled("com.tailscale.ipn") ? 0 : 1;
        ts.actionLabel = L.t("Tailscale-i qur", "Install Tailscale");
        ts.action = this::openTailscale;
        r.add(ts);

        Req acc = new Req();
        acc.title = L.t("2. İdarə icazəsi (Əlçatımlılıq)", "2. Control permission (Accessibility)");
        acc.desc = L.t("Kompüter telefona toxunub yaza bilsin deyə lazımdır. Ən vacib addım budur.",
                "Needed so the computer can tap and type on the phone. This is the most important step.");
        acc.done = L.t("Açıqdır", "On");
        acc.todo = L.t("Bağlıdır — aç", "Off — turn on");
        acc.check = () -> RemoteInputService.isEnabled(this) ? 0 : 1;
        acc.actionLabel = L.t("Accessibility-ni aç", "Open Accessibility");
        acc.action = this::openAccessibilityHighlighted;
        r.add(acc);

        // If Accessibility is off — 3 CONSECUTIVE steps to lift the "three dots ⋮" restriction.
        // Each button opens exactly the right screen; once enabled these steps disappear by themselves.
        if (!RemoteInputService.isEnabled(this)) {
            r.add(info(L.t("① Addım 1 — açarı sına (məhdudiyyəti oyat)",
                            "① Step 1 — try the toggle (wake the restriction)"),
                    L.t("Accessibility açılacaq. SamirBeam açarını bas. “Restricted setting / giriş "
                            + "verilmədi” çıxarsa OK bas (bu, üç nöqtəni ⋮ oyadır), sonra GERİ qayıt.",
                            "Accessibility will open. Tap the SamirBeam toggle. If \"Restricted setting\" "
                            + "appears, tap OK (this wakes the ⋮ menu), then go BACK."),
                    L.t("Accessibility-ni aç", "Open Accessibility"), this::openAccessibilityHighlighted));
            r.add(info(L.t("② Addım 2 — üç nöqtə ⋮ → məhdudiyyəti sil",
                            "② Step 2 — three-dot ⋮ → allow restricted"),
                    L.t("App məlumat səhifəsi açılacaq. Sağ yuxarıda üç nöqtə ⋮ → “Allow restricted "
                            + "settings / Məhdud ayarlara icazə ver” → PIN/barmaq izi ilə təsdiq et.",
                            "The app info page will open. Top-right three-dot ⋮ → \"Allow restricted "
                            + "settings\" → confirm with PIN/fingerprint."),
                    L.t("⋮ App məlumatını aç", "⋮ Open app info"), this::openAppDetails));
            r.add(info(L.t("③ Addım 3 — Accessibility-ni yenidən aç",
                            "③ Step 3 — turn on Accessibility again"),
                    L.t("İndi Accessibility → SamirBeam → açarı aç. Bu dəfə açılacaq.",
                            "Now Accessibility → SamirBeam → turn on the toggle. It works now."),
                    L.t("Accessibility-ni aç", "Open Accessibility"), this::openAccessibilityHighlighted));
        }

        if (Build.VERSION.SDK_INT >= 33) {
            Req n = new Req();
            n.title = L.t("3. Bildiriş icazəsi", "3. Notification permission");
            n.desc = L.t("Kimsə qoşulmaq istəyəndə “İcazə ver” bildirişi çıxsın deyə lazımdır.",
                    "Needed so an \"Allow\" notification appears when someone wants to connect.");
            n.done = L.t("Verilib", "Granted");
            n.todo = L.t("Verilməyib — ver", "Not granted — grant");
            n.check = () -> checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED ? 0 : 1;
            n.actionLabel = L.t("İcazə ver", "Grant");
            n.action = () -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            r.add(n);
        }

        Req st = new Req();
        st.title = L.t("4. Fayllara icazə", "4. File access");
        st.desc = L.t("Kompüterdən telefona fayl atmaq və telefondan fayl götürmək üçün.",
                "For sending files to the phone and taking files from it.");
        st.done = L.t("Verilib", "Granted");
        st.todo = L.t("Verilməyib — ver", "Not granted — grant");
        st.check = () -> HostPrefs.storageGranted(this) ? 0 : 1;
        st.actionLabel = L.t("İcazə ver", "Grant");
        st.action = this::storageFlow;
        r.add(st);

        if (AudioCapture.supported()) {
            Req au = new Req();
            au.title = L.t("5. Səs icazəsi (mikrofon)", "5. Audio permission (microphone)");
            au.desc = L.t("Telefonun səsini (video, musiqi) kompüterdə eşitmək üçün.",
                    "To hear the phone's sound (video, music) on the computer.");
            au.done = L.t("Verilib", "Granted");
            au.todo = L.t("Verilməyib — ver", "Not granted — grant");
            au.check = () -> checkSelfPermission("android.permission.RECORD_AUDIO")
                    == PackageManager.PERMISSION_GRANTED ? 0 : 1;
            au.actionLabel = L.t("İcazə ver", "Grant");
            au.action = () -> requestPermissions(new String[]{"android.permission.RECORD_AUDIO"}, REQ_AUDIO);
            r.add(au);
        }

        Req bat = new Req();
        bat.title = L.t("6. Batareya məhdudiyyətini söndür", "6. Turn off battery optimization");
        bat.desc = L.t("Telefon arxa fonda proqramı bağlamasın deyə (qoşulma qırılmasın).",
                "So the phone doesn't kill the app in the background (connection won't drop).");
        bat.done = L.t("Söndürülüb", "Turned off");
        bat.todo = L.t("Tövsiyə olunur — söndür", "Recommended — turn off");
        bat.check = () -> {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()) ? 0 : 1;
        };
        bat.actionLabel = L.t("Söndür", "Turn off");
        bat.action = this::batteryFlow;
        r.add(bat);

        Req aus = new Req();
        aus.title = L.t("7. Avtomatik işə düşmə (Xiaomi/POCO/Oppo…)", "7. Auto-launch (Xiaomi/POCO/Oppo…)");
        aus.desc = L.t("Bu telefonlarda VACİBDİR: avtomatik başlat və kiliddən sonra yenidən "
                + "qoşulma yalnız “Avtostart / Auto-launch” icazəsi açıq olanda işləyir. "
                + "Düyməyə bas → siyahıda SamirBeam-u tap → AÇ. (Proqramla açmaq mümkün deyil.)",
                "REQUIRED on these phones: auto-start and reconnect-after-lock only work if the "
                + "\"Autostart / Auto-launch\" permission is ON. Tap the button → find SamirBeam "
                + "in the list → turn it ON. (This can't be done programmatically.)");
        aus.done = "";
        aus.todo = "";
        aus.check = () -> 2;                      // can't be checked, only shows the way
        aus.actionLabel = L.t("Avtostart ayarını aç", "Open Autostart setting");
        aus.action = this::openAutostart;
        r.add(aus);

        Req pp = new Req();
        pp.title = L.t("8. Google Play Protect", "8. Google Play Protect");
        pp.desc = L.t("Tətbiqi qurarkən blok çıxırsa: Play Store → profil → Play Protect → ⚙ → "
                + "“Scan apps with Play Protect” və “Improve harmful app detection” söndür.",
                "If install is blocked: Play Store → profile → Play Protect → ⚙ → turn off "
                + "\"Scan apps with Play Protect\" and \"Improve harmful app detection\".");
        pp.done = "";
        pp.todo = "";
        pp.check = () -> 2;                       // can't be checked, info only
        pp.actionLabel = L.t("Play Protect ayarlarını aç", "Open Play Protect settings");
        pp.action = this::openPlayProtect;
        r.add(pp);

        Req sh = new Req();
        sh.title = L.t("9. Paylaşımı başlat", "9. Start sharing");
        sh.desc = L.t("Hər şey hazır olandan sonra: “Bütün ekranı paylaş” seç. Telefonun ünvanı görünəcək.",
                "Once everything is ready: choose \"Share entire screen\". The phone's address will appear.");
        sh.done = L.t("Açıqdır", "On");
        sh.todo = L.t("Başlat", "Start");
        sh.check = () -> HostService.running ? 0 : 1;
        sh.actionLabel = L.t("Əsas ekrana qayıt", "Back to main screen");
        sh.action = this::finish;
        r.add(sh);

        return r;
    }

    /** Ordered step that can't be checked, only shows the way (gray ○, with a button). */
    private Req info(String title, String desc, String label, Runnable action) {
        Req q = new Req();
        q.title = title;
        q.desc = desc;
        q.done = "";
        q.todo = "";
        q.check = () -> 2;
        q.actionLabel = label;
        q.action = action;
        return q;
    }

    private void rebuild() {
        list.removeAllViews();
        List<Req> reqs = requirements();
        int need = 0, needReady = 0;
        for (Req q : reqs) {
            int s = q.check.state();
            if (s != 2) {
                needReady++;
                if (s == 1) need++;
            }
            list.addView(card(q, s));
        }
        boolean ready = need == 0;
        banner.setText(ready ? L.t("✓ Hər şey hazırdır! Telefon idarəyə hazırdır.", "✓ All set! The phone is ready to be controlled.")
                : L.t("Çatışmayan: ", "Missing: ") + need + L.t(" addım. Narıncı düymələrə bas.", " step(s). Tap the orange buttons."));
        banner.setTextColor(ready ? Ui.TEXT : Ui.TEXT);
        banner.setBackground(Ui.round(this, ready ? Ui.GREEN : Ui.PANEL, 10));
    }

    private View card(Req q, int state) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(this, Ui.CARD, 12));
        int p = Ui.dp(this, 14);
        c.setPadding(p, p, p, p);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String dot = state == 0 ? "●  " : state == 1 ? "●  " : "○  ";
        TextView d = Ui.text(this, dot, 16, state == 0 ? Ui.GREEN : state == 1 ? Ui.ORANGE : Ui.GRAY, true);
        head.addView(d);
        head.addView(Ui.text(this, q.title, 16, Ui.TEXT, true));
        c.addView(head);

        TextView desc = Ui.text(this, q.desc, 13, Ui.MUTED, false);
        desc.setPadding(0, Ui.dp(this, 4), 0, 0);
        c.addView(desc);

        if (state != 2) {
            TextView status = Ui.text(this, state == 0 ? "✓ " + q.done : "⚠ " + q.todo, 13,
                    state == 0 ? Ui.GREEN : Ui.ORANGE, true);
            status.setPadding(0, Ui.dp(this, 6), 0, 0);
            c.addView(status);
        }

        if (state != 0) {                        // show a button if not ready
            Button b = Ui.button(this, q.actionLabel, state == 1 ? Ui.ACCENT : Ui.CARD_HOVER);
            b.setOnClickListener(v -> q.action.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 10);
            c.addView(b, lp);
        }

        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.bottomMargin = Ui.dp(this, 12);
        c.setLayoutParams(cl);
        return c;
    }

    // ------------------------------------------------------------ flows
    private void storageFlow() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                open(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            }
        } else {
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_EXTERNAL_STORAGE"}, REQ_STORAGE);
        }
    }

    @SuppressWarnings("BatteryLife")
    private void batteryFlow() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        }
    }

    /** Tries to open the OEM "Autostart / Auto-launch" page (MIUI/POCO, Oppo, Vivo, Huawei…). */
    private void openAutostart() {
        String[][] comps = {
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
        };
        for (String[] cmp : comps) {
            try {
                Intent i = new Intent();
                i.setClassName(cmp[0], cmp[1]);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getPackageManager().resolveActivity(i, 0) != null) {
                    startActivity(i);
                    Toast.makeText(this, L.t("Siyahıda SamirBeam-u tap və Avtostart-ı AÇ",
                            "Find SamirBeam in the list and turn Autostart ON"), Toast.LENGTH_LONG).show();
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        // not found — app details page + explanation
        openAppDetails();
        Toast.makeText(this, L.t("Avtomatik işə düşmə / Auto-launch ayarını əl ilə aç",
                "Open the Autostart / Auto-launch setting manually"), Toast.LENGTH_LONG).show();
    }

    private void openPlayProtect() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setClassName("com.android.vending",
                    "com.google.android.finsky.systemupdateactivity.PlayProtectSettingsActivity");
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(getPackageManager().getLaunchIntentForPackage("com.android.vending"));
                Toast.makeText(this, L.t("Play Store → profil → Play Protect → ⚙", "Play Store → profile → Play Protect → ⚙"), Toast.LENGTH_LONG).show();
            } catch (Exception ex) {
                Toast.makeText(this, L.t("Play Store-u aç → profil → Play Protect", "Open Play Store → profile → Play Protect"), Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Opens accessibility settings and highlights the SamirBeam row. */
    private void openAccessibilityHighlighted() {
        String comp = getPackageName() + "/" + RemoteInputService.class.getName();
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            android.os.Bundle args = new android.os.Bundle();
            args.putString(":settings:fragment_args_key", comp);
            i.putExtra(":settings:fragment_args_key", comp);
            i.putExtra(":settings:show_fragment_args", args);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            open(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        }
    }

    /** Opens the app's notification page directly. */
    private void openNotificationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Exception e) {
            openAppDetails();
        }
    }

    private void open(String action) {
        try {
            startActivity(new Intent(action));
        } catch (Exception e) {
            Toast.makeText(this, L.t("Ayarları açmaq olmadı", "Couldn't open settings"), Toast.LENGTH_SHORT).show();
        }
    }

    private void openAppDetails() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, L.t("Ayarları açmaq olmadı", "Couldn't open settings"), Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isInstalled(String pkg) {
        PackageManager pm = getPackageManager();
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Exception ignored) {
        }
        // fallback: if there's a launch intent it's installed
        try {
            if (pm.getLaunchIntentForPackage(pkg) != null) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Opens Tailscale's Play Store page (as a Play Market link). */
    private void openTailscale() {
        String url = "https://play.google.com/store/apps/details?id=com.tailscale.ipn";
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.setPackage("com.android.vending");          // directly in the Play Market app
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));   // in the browser
            } catch (Exception e2) {
                Toast.makeText(this, L.t("Play Store açılmadı", "Couldn't open Play Store"), Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        rebuild();
    }

    static boolean allReady(Context c) {
        boolean notif = Build.VERSION.SDK_INT < 33
                || c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        return RemoteInputService.isEnabled(c) && notif;
    }
}
