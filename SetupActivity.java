package az.samir.remote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
 * Setup wizard. Recognises the phone (brand + system skin, see {@link PhoneSkin}) and shows only
 * the steps that apply to it, with that brand's exact menu path. Checkable steps turn green by
 * themselves; brand-only steps that Android can't report are confirmed with "✓ Done".
 * For Android 13+'s "restricted settings" lock it reads the real state and highlights the one
 * step to do right now.
 */
public class SetupActivity extends Activity {
    private static final int REQ_NOTIF = 21, REQ_AUDIO = 22, REQ_STORAGE = 23;
    private static final String PREFS = "samir_remote", DONE = "wizard_done_";

    // card states
    private static final int READY = 0, NEEDED = 1, INFO = 2, MANUAL = 3;

    private LinearLayout list;
    private TextView banner;
    private PhoneSkin skin;

    private interface Check { int state(); }

    private static final class Req {
        String title, desc, done, todo, actionLabel, key;
        Check check;
        Runnable action;
        boolean sub;       // ①②③ sub-step (not numbered)
        boolean current;   // "do this now" highlight
        boolean passed;    // sub-step already behind us (dimmed, ✓)
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        skin = PhoneSkin.get(this);
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        sc.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        root.setPadding(p, p, p, p);
        sc.addView(root);

        root.addView(Ui.text(this, L.t("Quraşdırma sihirbazı", "Setup wizard"), 24, Ui.TEXT, true));
        TextView sub = Ui.text(this, L.t("Telefonu uzaqdan idarə olunan etmək üçün aşağıdakıları aç. "
                        + "Hər düymə səni düz ayara aparır.",
                "Turn on the items below to make this phone remotely controllable. "
                        + "Each button takes you straight to the right setting."), 13, Ui.MUTED, false);
        sub.setPadding(0, 0, 0, Ui.dp(this, 10));
        root.addView(sub);

        TextView dev = Ui.text(this, "📱 " + L.t("Bu telefon: ", "This phone: ") + skin.describe()
                + "\n" + (skin.hasBrandProfile()
                        ? L.t("✓ Tanındı: " + skin.brand + " öz gizli ayarları da aşağıda göstərilir.",
                        "✓ Recognised: " + skin.brand + "'s own hidden settings are shown below too.")
                        : L.t("✓ Tanındı: bu telefonda standart Android addımları kifayətdir.",
                        "✓ Recognised: the standard Android steps are enough on this phone."))
                + (skin.family == PhoneSkin.Family.OTHER
                        ? L.t("\nMenyu adları bir az fərqli ola bilər — düymələr özü düz ayarı açır.",
                        "\nMenu names may differ a little — the buttons open the right setting themselves.") : ""),
                13, Ui.TEXT, false);
        dev.setBackground(Ui.card(this, Ui.PANEL, 10, Ui.ACCENT_LINE));
        dev.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, -2);
        dl.bottomMargin = Ui.dp(this, 12);
        root.addView(dev, dl);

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
        OverlayGuide.stop(this);          // back in the wizard → the floating hint has done its job
        Pointer.stop();
        rebuild();
    }

    // ------------------------------------------------------------ list
    private List<Req> requirements() {
        List<Req> r = new ArrayList<>();

        Req ts = req(L.t("Tailscale qur (internet üçün)", "Install Tailscale (for internet)"),
                L.t("İnternet üzərindən qoşulmaq üçün ən vacib addım budur. Tailscale telefona 100.x.x.x "
                                + "ünvanı verir. Hər iki cihazda EYNİ hesabla daxil ol.",
                        "The most important step for connecting over the internet. Tailscale gives the phone a "
                                + "100.x.x.x address. Sign in with the SAME account on both devices."),
                L.t("Qurulub", "Installed"), L.t("Qurulmayıb — qur", "Not installed — install"),
                () -> isInstalled("com.tailscale.ipn") ? READY : NEEDED,
                L.t("Tailscale-i qur", "Install Tailscale"), this::openTailscale);
        r.add(ts);

        Req ov = req(L.t("Digər tətbiqlərin üstündə göstər", "Display over other apps"),
                L.t("Ekran oyaq qalsın deyə və Ayarlarda sənə yol göstərən üzən ipucu üçün lazımdır. "
                                + "Siyahıda SamirBeam-ı tap və icazə ver.",
                        "Keeps the screen awake while controlled and lets the floating hint guide you inside "
                                + "Settings. Find SamirBeam in the list and allow it."),
                L.t("Verilib", "Granted"), L.t("Verilməyib — ver", "Not granted — grant"),
                () -> OverlayGuide.canDraw(this) ? READY : NEEDED,
                L.t("İcazə ver", "Grant"), this::overlayFlow);
        r.add(ov);

        boolean accOn = RemoteInputService.isEnabled(this);
        PhoneSkin.Restrict rs = accOn ? PhoneSkin.Restrict.NONE : PhoneSkin.restrict(this);
        // Safety net: if Android reports "not restricted" but the user already went to Accessibility from
        // here and it is still off, some skin hides the real state → show all the restricted steps anyway.
        if (!accOn && rs == PhoneSkin.Restrict.NONE && Build.VERSION.SDK_INT >= 33
                && prefs().getBoolean("acc_tried", false)) rs = PhoneSkin.Restrict.UNKNOWN;
        String accHint = rs == PhoneSkin.Restrict.NONE && !accOn
                ? L.t("\n\nAçar bozdursa və ya “Məhdud ayar” çıxırsa — OK bas və bura qayıt, sihirbaz növbəti addımı göstərəcək.",
                "\n\nIf the switch is grey or “Restricted setting” appears — tap OK and come back here, the wizard "
                        + "will show the next step.") : "";
        Req acc = req(L.t("İdarə icazəsi (Əlçatanlıq)", "Control permission (Accessibility)"),
                L.t("Kompüter telefona toxunub yaza bilsin deyə lazımdır. Ən vacib addım budur.\n",
                        "Needed so the computer can tap and type on the phone. This is the most important step.\n")
                        + "📍 " + skin.accessibilityPath() + liveName(PhoneSkin.sysLabel(this,
                        "user_installed_services_category_title", "downloaded_services_category_title")) + accHint,
                L.t("Açıqdır", "On"), L.t("Bağlıdır — aç", "Off — turn on"),
                () -> RemoteInputService.isEnabled(this) ? READY : NEEDED,
                L.t("Əlçatanlığı aç", "Open Accessibility"), this::openAccessibilityGuided);
        r.add(acc);

        if (!accOn && rs != PhoneSkin.Restrict.NONE) restrictedSteps(r, rs);

        if (Build.VERSION.SDK_INT >= 33) {
            r.add(req(L.t("Bildiriş icazəsi", "Notification permission"),
                    L.t("Kimsə qoşulmaq istəyəndə “İcazə ver” bildirişi çıxsın deyə lazımdır.",
                            "Needed so an \"Allow\" notification appears when someone wants to connect."),
                    L.t("Verilib", "Granted"), L.t("Verilməyib — ver", "Not granted — grant"),
                    () -> checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                            == PackageManager.PERMISSION_GRANTED ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), this::notificationFlow));
        }

        r.add(req(L.t("Fayllara icazə", "File access"),
                L.t("Kompüterdən telefona fayl atmaq və telefondan fayl götürmək üçün.",
                        "For sending files to the phone and taking files from it."),
                L.t("Verilib", "Granted"), L.t("Verilməyib — ver", "Not granted — grant"),
                () -> HostPrefs.storageGranted(this) ? READY : NEEDED,
                L.t("İcazə ver", "Grant"), this::storageFlow));

        if (AudioCapture.supported()) {
            r.add(req(L.t("Səs icazəsi (mikrofon)", "Audio permission (microphone)"),
                    L.t("Telefonun səsini (video, musiqi) kompüterdə eşitmək üçün.",
                            "To hear the phone's sound (video, music) on the computer."),
                    L.t("Verilib", "Granted"), L.t("Verilməyib — ver", "Not granted — grant"),
                    () -> checkSelfPermission("android.permission.RECORD_AUDIO")
                            == PackageManager.PERMISSION_GRANTED ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), () -> askPermission("android.permission.RECORD_AUDIO", REQ_AUDIO)));
        }

        r.add(req(L.t("Batareya məhdudiyyətini söndür", "Turn off battery optimization"),
                L.t("Telefon arxa fonda proqramı bağlamasın deyə (qoşulma qırılmasın).",
                        "So the phone doesn't kill the app in the background (connection won't drop)."),
                L.t("Söndürülüb", "Turned off"), L.t("Tövsiyə olunur — söndür", "Recommended — turn off"),
                () -> {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()) ? READY : NEEDED;
                },
                L.t("Söndür", "Turn off"), this::batteryFlow));

        // ---- brand-only steps (Android can't report them → confirmed with "✓ Done")
        String brand = skin.brand;
        String as = skin.autostartPath();
        if (as != null) {
            r.add(manual("autostart", L.t("Avtomatik başlatma (" + brand + ")", "Autostart (" + brand + ")"),
                    L.t("Bu telefonda VACİBDİR: bunsuz telefon yenidən başlayanda və kiliddən sonra paylaşım "
                                    + "özü bərpa olunmur.\n", "REQUIRED on this phone: without it sharing doesn't come "
                                    + "back by itself after a restart or after locking.\n") + "📍 " + as,
                    L.t("Avtostart ayarını aç", "Open Autostart setting"),
                    () -> openBrand(skin.autostartIntents(this),
                            L.t("👇 SamirBeam-ı tap → Avtostart AÇ", "👇 Find SamirBeam → Autostart ON"), as,
                            skin.autostartWords(this), "autostart")));
        }
        String pp = skin.popupPath();
        if (pp != null) {
            r.add(manual("popup", L.t("Arxa fonda pəncərə (" + brand + ")", "Background pop-ups (" + brand + ")"),
                    L.t("“İcazə ver” pəncərəsi ekran bağlı və ya başqa proqram açıq olanda da çıxsın deyə.\n",
                            "So the \"Allow\" window can appear even when the screen is off or another app is open.\n")
                            + "📍 " + pp,
                    L.t("İcazələri aç", "Open permissions"),
                    () -> openBrand(skin.popupIntents(this),
                            L.t("👇 Arxa fonda pəncərə → İcazə ver", "👇 Background pop-ups → Allow"), pp,
                            skin.popupWords(this), "popup")));
        }
        String bp = skin.batteryPath();
        if (bp != null) {
            String bkey = "battery_" + skin.family.name().toLowerCase(java.util.Locale.ROOT);
            r.add(manual(bkey, L.t(brand + " batareya qənaəti", brand + " battery saver"),
                    L.t(brand + " Android-in öz batareya ayarından əlavə, özünün ayrıca qənaət rejimi ilə də "
                                    + "proqramları bağlayır.\n", brand + " also stops apps with its own saver on top of "
                                    + "Android's battery optimization.\n") + "📍 " + bp,
                    L.t("Batareya ayarını aç", "Open battery setting"),
                    () -> openBrand(skin.batteryIntents(this),
                            L.t("👇 Məhdudiyyət yoxdur / Unrestricted seç", "👇 Choose No restrictions / Unrestricted"), bp,
                            skin.batteryWords(this), bkey)));
        }
        if (skin.needsRecentsLock()) {
            Req lk = manual("recents_lock", L.t("Son tətbiqlərdə kilidlə 🔒", "Lock in Recents 🔒"),
                    L.t(brand + " “təmizlə” düyməsi ilə proqramı bağlayır. ", brand + "'s “clear all” closes the app. ")
                            + skin.recentsLockHow(), null, null);
            r.add(lk);
        }

        r.add(info(L.t("Google Play Protect", "Google Play Protect"),
                L.t("Tətbiqi qurarkən blok çıxırsa: Play Store → profil → Play Protect → ⚙ → "
                                + "“Tətbiqləri Play Protect ilə skan et” söndür.",
                        "If install is blocked: Play Store → profile → Play Protect → ⚙ → turn off "
                                + "\"Scan apps with Play Protect\"."),
                L.t("Play Protect ayarlarını aç", "Open Play Protect settings"), this::openPlayProtect));

        r.add(req(L.t("Paylaşımı başlat", "Start sharing"),
                L.t("Hər şey hazır olandan sonra: “Bütün ekranı paylaş” seç. Telefonun ünvanı görünəcək.",
                        "Once everything is ready: choose \"Share entire screen\". The phone's address will appear."),
                L.t("Açıqdır", "On"), L.t("Başlat", "Start"),
                () -> HostService.running ? READY : NEEDED,
                L.t("Əsas ekrana qayıt", "Back to main screen"), this::finish));
        return r;
    }

    /**
     * Android 13+ "restricted settings": the ⋮ item appears only after the "Restricted setting" dialog
     * was seen once, and NOT when App info is opened by the app itself — so step ② goes through the
     * system app list. The real state picks the step to highlight.
     */
    private void restrictedSteps(List<Req> r, PhoneSkin.Restrict rs) {
        boolean known = rs != PhoneSkin.Restrict.UNKNOWN;
        boolean step1Done = rs == PhoneSkin.Restrict.MENU_READY;

        Req s1 = info(L.t("① Açarı bir dəfə bas (kilidi oyat)", "① Tap the switch once (wake the lock)"),
                L.t("Əlçatanlıq açılacaq → SamirBeam → açarı bas. “Məhdud ayar” pəncərəsi çıxacaq → OK. "
                                + "Bu, ② addımdakı seçimi görünən edir. Sonra bura QAYIT.",
                        "Accessibility opens → SamirBeam → tap the switch. A “Restricted setting” window appears → OK. "
                                + "This makes the option in step ② visible. Then come BACK here."),
                L.t("Əlçatanlığı aç", "Open Accessibility"), this::openAccessibilityGuided);
        s1.sub = true;
        s1.passed = step1Done;
        s1.current = known && !step1Done;
        r.add(s1);

        Req s2 = info(L.t("② “Məhdud ayarlara icazə ver”", "② “Allow restricted settings”"),
                L.t("Tətbiqlər siyahısı açılacaq → SamirBeam-a ÖZÜN toxun (proqramın açdığı səhifədə Android bu "
                                + "seçimi gizlədir) → ", "The app list opens → tap SamirBeam YOURSELF (Android hides this "
                                + "option on a page the app opens itself) → ")
                        + skin.restrictedWhere() + liveName(PhoneSkin.allowRestrictedLive(this))
                        + L.t(" → PIN/barmaq izi.", " → PIN/fingerprint.")
                        + L.t("\nVə ya: ana ekranda SamirBeam ikonunu basıb saxla → ⓘ Tətbiq məlumatı.",
                        "\nOr: long-press the SamirBeam icon on the home screen → ⓘ App info."),
                L.t("Tətbiqlər siyahısını aç", "Open the app list"), this::openAppListForRestricted);
        s2.sub = true;
        s2.current = known && step1Done;
        s2.passed = false;
        r.add(s2);

        Req s3 = info(L.t("③ Əlçatanlığı yenidən aç", "③ Turn on Accessibility again"),
                L.t("İndi Əlçatanlıq → SamirBeam → açarı aç. Bu dəfə açılacaq.",
                        "Now Accessibility → SamirBeam → turn the switch on. It works now."),
                L.t("Əlçatanlığı aç", "Open Accessibility"), this::openAccessibilityGuided);
        s3.sub = true;
        r.add(s3);

        Req s4 = info(L.t("Yenə alınmırsa", "Still not working?"),
                L.t("a) SamirBeam-ı sil və APK-nı brauzerdən/Telegram-dan YOX, telefonun Fayl menecerindən "
                                + "(Yükləmələr qovluğu) aç və qur — çox telefonda kilid ümumiyyətlə qoyulmur.\n"
                                + "b) Kompüterdə ADB varsa: adb shell appops set " + getPackageName()
                                + " ACCESS_RESTRICTED_SETTINGS allow",
                        "a) Uninstall SamirBeam and install the APK from the phone's File manager (Downloads folder), "
                                + "NOT from the browser/Telegram — on many phones the lock isn't applied at all.\n"
                                + "b) If you have ADB on a computer: adb shell appops set " + getPackageName()
                                + " ACCESS_RESTRICTED_SETTINGS allow"),
                null, null);
        s4.sub = true;
        r.add(s4);
    }

    /** " (on this phone: “…”)" when the phone's own label could be read. */
    private static String liveName(String live) {
        return live == null || live.isEmpty() ? "" : L.t(" (bu telefonda: “", " (on this phone: “") + live + "”)";
    }

    private Req req(String title, String desc, String done, String todo, Check check, String label, Runnable action) {
        Req q = new Req();
        q.title = title;
        q.desc = desc;
        q.done = done;
        q.todo = todo;
        q.check = check;
        q.actionLabel = label;
        q.action = action;
        return q;
    }

    /** Ordered step that can't be checked, only shows the way (gray ○). */
    private Req info(String title, String desc, String label, Runnable action) {
        Req q = req(title, desc, "", "", () -> INFO, label, action);
        return q;
    }

    /** Brand step Android can't report — the user confirms it with "✓ Done". */
    private Req manual(String key, String title, String desc, String label, Runnable action) {
        Req q = req(title, desc, L.t("Etdin (sən təsdiqlədin)", "Done (confirmed by you)"),
                L.t("Et və “✓ Etdim” bas", "Do it, then tap “✓ Done”"),
                () -> prefs().getBoolean(DONE + key, false) ? READY : MANUAL, label, action);
        q.key = key;
        return q;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private void rebuild() {
        list.removeAllViews();
        int need = 0, manual = 0, n = 0;
        for (Req q : requirements()) {
            int s = q.check.state();
            if (s == NEEDED) need++;
            if (s == MANUAL) manual++;
            if (!q.sub) q.title = (++n) + ". " + q.title;
            list.addView(card(q, s));
        }
        boolean ready = need == 0;
        String txt = ready ? L.t("✓ Əsas addımlar hazırdır!", "✓ The main steps are done!")
                : L.t("Çatışmayan: ", "Missing: ") + need + L.t(" addım. Narıncı kartlara bax.", " step(s). See the orange cards.");
        if (manual > 0) txt += L.t("\nBu telefon üçün əl ilə: ", "\nManual for this phone: ") + manual
                + L.t(" (mavi kartlar)", " (blue cards)");
        txt += RemoteInputService.instance != null
                ? L.t("\n👉 Canlı göstərici açıqdır: düyməyə bas — ayarlarda düz yeri özü tapıb ekranın ortasına "
                        + "gətirir, çərçivə ilə göstərir, sən açanda “✓ Hazırdır” deyib səni bura qaytarır.",
                "\n👉 Live pointer is on: tap a button — it finds the right place in Settings, brings it to the middle "
                        + "of the screen, frames it, and when you turn it on says “✓ Done” and brings you back here.")
                : L.t("\nƏlçatanlıq açılandan sonra sihirbaz ayarlarda düz yeri özü tapıb göstərəcək.",
                "\nOnce Accessibility is on, the wizard will find and show the right place in Settings itself.");
        banner.setText(txt);
        banner.setTextColor(Ui.TEXT);
        banner.setBackground(Ui.round(this, ready ? Ui.GREEN : Ui.PANEL, 10));
    }

    private static final int BLUE = 0xff4a9eff;

    private View card(Req q, int state) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(q.current ? Ui.card(this, Ui.CARD, 12, Ui.ORANGE) : Ui.round(this, Ui.CARD, 12));
        int p = Ui.dp(this, 14);
        c.setPadding(p, p, p, p);
        if (q.passed) c.setAlpha(0.55f);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String dot = q.passed ? "✓  " : state == INFO ? "○  " : "●  ";
        int dc = q.passed || state == READY ? Ui.GREEN : state == NEEDED ? Ui.ORANGE : state == MANUAL ? BLUE : Ui.GRAY;
        head.addView(Ui.text(this, dot, 16, dc, true));
        head.addView(Ui.text(this, q.title, q.sub ? 15 : 16, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(head);

        if (q.current) {
            TextView now = Ui.text(this, L.t("👉 İNDİ BU ADDIM", "👉 DO THIS STEP NOW"), 12, Ui.ORANGE, true);
            now.setPadding(0, Ui.dp(this, 4), 0, 0);
            c.addView(now);
        }

        TextView desc = Ui.text(this, q.desc, 13, Ui.MUTED, false);
        desc.setPadding(0, Ui.dp(this, 4), 0, 0);
        desc.setTextIsSelectable(true);              // the ADB command can be copied
        c.addView(desc);

        if (state == READY || state == NEEDED || state == MANUAL) {
            TextView status = Ui.text(this, (state == READY ? "✓ " + q.done : (state == MANUAL ? "• " : "⚠ ") + q.todo), 13,
                    state == READY ? Ui.GREEN : state == MANUAL ? BLUE : Ui.ORANGE, true);
            status.setPadding(0, Ui.dp(this, 6), 0, 0);
            c.addView(status);
        }

        boolean showAction = q.action != null && q.actionLabel != null && !q.passed
                && (state != READY || q.key != null);   // manual steps keep their button (to check again)
        if (showAction) {
            Button b = Ui.button(this, q.actionLabel, state == NEEDED || q.current ? Ui.ACCENT : Ui.CARD_HOVER);
            b.setOnClickListener(v -> safe(q.action));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 10);
            c.addView(b, lp);
        }
        if (q.key != null) {                          // ✓ Done / undo for brand steps
            boolean done = state == READY;
            TextView t = Ui.text(this, done ? L.t("↺ Geri al", "↺ Undo") : L.t("✓ Etdim", "✓ Done"), 14,
                    done ? Ui.MUTED : Ui.TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Ui.card(this, done ? Ui.CARD : Ui.CARD_HOVER, 10, done ? Ui.BORDER : BLUE));
            t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            t.setOnClickListener(v -> {
                prefs().edit().putBoolean(DONE + q.key, !done).apply();
                rebuild();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 8);
            c.addView(t, lp);
        }

        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.bottomMargin = Ui.dp(this, q.sub ? 8 : 12);
        if (q.sub) cl.leftMargin = Ui.dp(this, 14);
        c.setLayoutParams(cl);
        return c;
    }

    private void safe(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
        }
    }

    // ------------------------------------------------------------ flows
    private void overlayFlow() {
        if (Build.VERSION.SDK_INT < 23) return;
        List<Intent> l = new ArrayList<>();
        l.add(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        l.add(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
        l.add(PhoneSkin.appDetails(this));
        if (!PhoneSkin.startFirst(this, l)) toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
        else {
            Context a = getApplicationContext();
            if (!Pointer.start(this, PhoneSkin.overlayWords(this), L.t("SamirBeam → açarı aç", "SamirBeam → turn on"),
                    () -> OverlayGuide.canDraw(a), null))
                toast(L.t("SamirBeam → “İcazə ver” açarını aç", "SamirBeam → turn on “Allow”"));
        }
    }

    private void notificationFlow() {
        // once refused twice Android stops showing the dialog → go to the app's notification page instead
        if (shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS")
                || !prefs().getBoolean("asked_notif", false)) {
            prefs().edit().putBoolean("asked_notif", true).apply();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            pointAt(PhoneSkin.allowWords(), L.t("İcazə ver", "Allow"), "android.permission.POST_NOTIFICATIONS");
        } else {
            openNotificationSettings();
            pointAt(PhoneSkin.notificationWords(this), L.t("bildirişləri aç", "turn notifications on"),
                    "android.permission.POST_NOTIFICATIONS");
        }
    }

    private void askPermission(String perm, int code) {
        String k = "asked_" + code;
        if (shouldShowRequestPermissionRationale(perm) || !prefs().getBoolean(k, false)) {
            prefs().edit().putBoolean(k, true).apply();
            requestPermissions(new String[]{perm}, code);
            pointAt(PhoneSkin.allowWords(), L.t("İcazə ver", "Allow"), perm);
        } else {                                      // "don't ask again" → app permissions page
            PhoneSkin.startFirst(this, single(PhoneSkin.appDetails(this)));
            if (!pointAt(PhoneSkin.micWords(), L.t("Mikrofon → İcazə ver", "Microphone → Allow"), perm))
                toast(L.t("İcazələr → Mikrofon → İcazə ver", "Permissions → Microphone → Allow"));
        }
    }

    private void storageFlow() {
        if (Build.VERSION.SDK_INT >= 30) {
            List<Intent> l = new ArrayList<>();
            l.add(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            l.add(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            if (!PhoneSkin.startFirst(this, l)) toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
            else {
                Context a = getApplicationContext();
                Pointer.start(this, PhoneSkin.storageWords(this), L.t("açarı aç", "turn on"),
                        () -> HostPrefs.storageGranted(a), null);
            }
        } else {
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_EXTERNAL_STORAGE"}, REQ_STORAGE);
        }
    }

    @SuppressWarnings("BatteryLife")
    private void batteryFlow() {
        List<Intent> l = new ArrayList<>();
        l.add(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        l.add(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        if (!PhoneSkin.startFirst(this, l)) {
            toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
            return;
        }
        Context a = getApplicationContext();
        Pointer.start(this, PhoneSkin.allowWords(), L.t("İcazə ver", "Allow"), () -> {
            PowerManager pm = (PowerManager) a.getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName());
        }, null);
    }

    /** Frames the right button of a permission dialog / page; finished when the permission is granted. */
    private boolean pointAt(List<String> words, String hint, String perm) {
        Context a = getApplicationContext();
        return Pointer.start(this, words, hint,
                () -> a.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED, null);
    }

    /** Opens a brand screen (first that exists) and floats the path above it. */
    private void openBrand(List<Intent> intents, String hintTitle, String path, List<String> words, String key) {
        if (PhoneSkin.startFirst(this, intents)) {
            guide(hintTitle, "📍 " + path, words, key);
        } else {
            toast(L.t("Bu ayarı əl ilə aç: ", "Open this setting manually: ") + path);
        }
    }

    /**
     * After the control permission is on, the live pointer reads the open Settings page, scrolls to the
     * right row and frames it. Before that (Android doesn't let any app read the screen yet) the
     * floating text hint is used instead.
     */
    private void guide(String title, String body, List<String> words, String doneKey) {
        if (Pointer.start(this, words, title.replace("👇", "").trim(), null, doneKey)) return;
        if (OverlayGuide.canDraw(this)) OverlayGuide.start(this, title, body, false);
        else toast(title);
    }

    private void openPlayProtect() {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setClassName("com.android.vending", "com.google.android.finsky.systemupdateactivity.PlayProtectSettingsActivity");
        if (PhoneSkin.startFirst(this, single(i))) return;
        Intent store = getPackageManager().getLaunchIntentForPackage("com.android.vending");
        if (store != null && PhoneSkin.startFirst(this, single(store))) {
            toast(L.t("Play Store → profil → Play Protect → ⚙", "Play Store → profile → Play Protect → ⚙"));
        } else {
            toast(L.t("Play Store-u aç → profil → Play Protect", "Open Play Store → profile → Play Protect"));
        }
    }

    /** Opens Accessibility (SamirBeam row highlighted where supported) + the floating pointer. */
    private void openAccessibilityGuided() {
        prefs().edit().putBoolean("acc_tried", true).apply();
        String comp = getPackageName() + "/" + RemoteInputService.class.getName();
        List<Intent> l = new ArrayList<>();
        Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        Bundle args = new Bundle();
        args.putString(":settings:fragment_args_key", comp);
        i.putExtra(":settings:fragment_args_key", comp);
        i.putExtra(":settings:show_fragment_args", args);
        l.add(i);
        l.add(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        l.add(new Intent(Settings.ACTION_SETTINGS));
        if (!PhoneSkin.startFirst(this, l)) {
            toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
            return;
        }
        String sec = skin.accessibilitySectionLive(this);
        if (OverlayGuide.canDraw(this)) {
            OverlayGuide.start(this, "👇 " + sec + " → SamirBeam", null, true);
        } else {
            toast(sec + " → SamirBeam → " + L.t("aç", "on"));
        }
    }

    /** Step ②: the system app list, so App info is opened by Settings (only then Android shows the option). */
    private void openAppListForRestricted() {
        if (!PhoneSkin.startFirst(this, PhoneSkin.appListIntents())) {
            toast(L.t("Ayarlar → Tətbiqlər → SamirBeam", "Settings → Apps → SamirBeam"));
            return;
        }
        String t = L.t("👇 Siyahıda SamirBeam-a toxun", "👇 Tap SamirBeam in the list");
        String live = PhoneSkin.allowRestrictedLive(this);
        String where = live.isEmpty() ? skin.restrictedWhere()
                : skin.restrictedWhere() + L.t("\nBu telefonda adı: “", "\nOn this phone it is called: “") + live + "”";
        if (OverlayGuide.canDraw(this)) OverlayGuide.start(this, t, "→ " + where, false);
        else toast(t);
    }

    private void openNotificationSettings() {
        List<Intent> l = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 26) {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            l.add(i);
        }
        l.add(PhoneSkin.appDetails(this));
        if (!PhoneSkin.startFirst(this, l)) toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
    }

    private static List<Intent> single(Intent i) {
        List<Intent> l = new ArrayList<>();
        l.add(i);
        return l;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private boolean isInstalled(String pkg) {
        PackageManager pm = getPackageManager();
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Exception ignored) {
        }
        try {
            if (pm.getLaunchIntentForPackage(pkg) != null) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Opens Tailscale's Play Store page (as a Play Market link). */
    private void openTailscale() {
        String url = "https://play.google.com/store/apps/details?id=com.tailscale.ipn";
        Intent store = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.android.vending");
        if (!PhoneSkin.startFirst(this, single(store))
                && !PhoneSkin.startFirst(this, single(new Intent(Intent.ACTION_VIEW, Uri.parse(url))))) {
            toast(L.t("Play Store açılmadı", "Couldn't open Play Store"));
            return;
        }
        Context a = getApplicationContext();
        Pointer.start(this, PhoneSkin.installWords(), L.t("Tailscale-i qur", "install Tailscale"), () -> {
            try {
                a.getPackageManager().getPackageInfo("com.tailscale.ipn", 0);
                return true;
            } catch (Exception e) {
                return false;
            }
        }, null);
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
