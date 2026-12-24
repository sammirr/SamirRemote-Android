package az.samir.remote;

import android.app.Activity;
import android.app.NotificationManager;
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
 * Setup wizard. Recognises the phone ({@link PhoneSkin}) and shows ONLY what this phone, this Android
 * version and the chosen connect mode really need — nothing else:
 *   • "Needed" cards (numbered): the steps without which control / reconnect / the "Allow" prompt fail;
 *   • "Extras" (folded by default): files, sound, overlay… — only for those features;
 *   • finished steps collapse into one "✓ Ready" line.
 * Android 13+'s "restricted settings" lock is read from the system and shown inside the control card as
 * the one step to do now (1/3 → 2/3 → 3/3).
 */
public class SetupActivity extends Activity {
    private static final int REQ_NOTIF = 21, REQ_AUDIO = 22, REQ_STORAGE = 23;
    private static final String PREFS = "samir_remote", DONE = "wizard_done_";

    // card states
    private static final int READY = 0, NEEDED = 1, MANUAL = 3;
    private static final int BLUE = 0xff4a9eff;

    private LinearLayout list;
    private TextView banner;
    private PhoneSkin skin;
    private DeviceScan scan;
    private boolean overlayForAsk;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private Check watching;                 // condition of the step the user is doing in Settings
    private long watchUntil, askedAt;

    private interface Check { int state(); }

    // ⚡ "Do everything": the steps still to do, run one after another by the live pointer in tap mode
    private static final List<Req> autoQ = new ArrayList<>();
    private static boolean autoOn;
    private static int autoTotal, autoNum;
    private static Req autoNow;                                    // the step the pointer was sent to
    private static final java.util.Set<String> autoFailed = new java.util.HashSet<>();   // titles: ⚡ tried, still off

    private static final class Req {
        String title, desc, shortName, actionLabel, action2Label, key, more, skipKey, skipLabel, undoKey;
        Check check;
        Runnable action, action2;
        boolean optional;
        boolean auto = true;   // ⚡ can do it (not: control, recents lock)
        String stepTag;    // "Step 1/3" inside the control card
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);
        skin = PhoneSkin.get(this);
        scan = DeviceScan.get(this);      // first look at what this phone really has, then build the steps
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Ui.BG);
        sc.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        root.setPadding(p, p, p, p);
        sc.addView(root);

        root.addView(Ui.text(this, L.t("Quraşdırma sihirbazı", "Setup wizard"), 24, Ui.TEXT, true));
        TextView dev = Ui.text(this, "📱 " + skin.describe(), 13, Ui.MUTED, false);
        dev.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 12));
        root.addView(dev);

        banner = Ui.text(this, "", 14, Ui.TEXT, true);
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
        stopWatch();
        prefs().edit().remove("wiz_return_until").apply();
        rebuild();
        ui.removeCallbacks(autoTick);
        ui.removeCallbacks(flowTick);
        if (autoOn) ui.postDelayed(autoTick, 900);      // back from one step → the next one
        else if (flowActive()) ui.postDelayed(flowTick, 900);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(flowTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopWatch();
        ui.removeCallbacks(autoTick);
        super.onDestroy();
    }

    // ------------------------------------------------------------ ⚡ one button: control first, then the rest
    private static final java.util.Set<String> flowTried = new java.util.HashSet<>();
    private static long flowUntil;

    private static boolean flowActive() {
        return android.os.SystemClock.uptimeMillis() < flowUntil;
    }

    private void startFlow() {
        flowTried.clear();
        autoFailed.clear();
        flowUntil = android.os.SystemClock.uptimeMillis() + 20 * 60_000L;
        flowStep();
    }

    private final Runnable flowTick = this::flowStep;

    /**
     * Next step of "Set everything up" while the control permission is still off. Every page is opened
     * once: coming back without having done it stops the flow, so the wizard never traps anybody.
     */
    private void flowStep() {
        if (!flowActive()) return;
        if (RemoteInputService.isEnabled(this)) {
            if (RemoteInputService.instance == null && flowTried.size() < 40) {   // on, but still connecting
                flowTried.add("wait" + flowTried.size());
                ui.postDelayed(flowTick, 700);
                return;
            }
            flowUntil = 0;
            List<Req> todo = new ArrayList<>();
            for (int pass = 0; pass < 2; pass++)
                for (Req q : requirements()) if (q.optional == (pass == 1) && q.check.state() != READY) todo.add(q);
            startAuto(todo);
            rebuild();
            return;
        }
        if (inCall()) {                               // Android 16+ refuses this permission during any call
            if (flowTried.add("call")) rebuild();     // the card now says "end the call first"
            ui.postDelayed(flowTick, 2000);
            return;
        }
        // "Display over other apps" first: with it the floating guide can show the way above Settings.
        // (Android 15+ may lock that switch for apps installed from a file → not asked for there.)
        if (Build.VERSION.SDK_INT < 35 && scan.overlayPage && !OverlayGuide.canDraw(this) && flowTried.add("overlay")) {
            overlayFlow();
            return;
        }
        if (flowTried.add("control " + PhoneSkin.restrict(this))) {
            Req q = controlCard();
            if (q.action != null) {
                safe(q.action);
                return;
            }
        }
        flowUntil = 0;
        rebuild();
    }

    /** A phone or voice-chat call (Discord, WhatsApp…) is on and this Android blocks the permission meanwhile. */
    private boolean inCall() {
        if (Build.VERSION.SDK_INT < 36) return false;
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int m = am == null ? 0 : am.getMode();
        return m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION;
    }

    private TextView section(String s, int color) {
        TextView t = Ui.text(this, s, 14, color, true);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), 0, Ui.dp(this, 10));
        return t;
    }

    /** "3 / 5" with a bar. */
    private View progress(int ready, int total) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        for (int i = 0; i < total; i++) {
            View seg = new View(this);
            seg.setBackground(Ui.round(this, i < ready ? Ui.ACCENT : Ui.CARD_HOVER, 3));
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, Ui.dp(this, 6), 1);
            sl.rightMargin = Ui.dp(this, 4);
            bar.addView(seg, sl);
        }
        row.addView(bar, new LinearLayout.LayoutParams(0, -2, 1));
        TextView t = Ui.text(this, ready + " / " + total, 13, ready == total ? Ui.GREEN : Ui.MUTED, true);
        t.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 4), 0);
        row.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(this, 14);
        row.setLayoutParams(lp);
        return row;
    }

    // ------------------------------------------------------------ ⚡ the steps after control is on
    private void startAuto(List<Req> pending) {
        autoQ.clear();
        for (Req q : pending) if (q.action != null && q.auto) autoQ.add(q);
        autoTotal = autoQ.size();
        autoNum = 0;
        autoOn = autoTotal > 0;
        if (autoOn) runNextAuto();
    }

    private void stopAuto() {
        autoOn = false;
        autoNow = null;
        flowUntil = 0;
        autoQ.clear();
        ui.removeCallbacks(flowTick);
        ui.removeCallbacks(autoTick);       // (a "this::runNextAuto" here was a NEW object → removed nothing)
        rebuild();
    }

    /** One fixed object, so removeCallbacks really cancels it. */
    private final Runnable autoTick = this::runNextAuto;

    private void runNextAuto() {
        if (!autoOn) return;
        if (RemoteInputService.instance == null) {    // the tapping needs the control permission
            stopAuto();
            return;
        }
        checkLast();
        while (!autoQ.isEmpty()) {
            Req q = autoQ.remove(0);
            autoNum++;
            int st;
            try {
                st = q.check.state();
            } catch (Throwable t) {
                st = NEEDED;
            }
            if (st == READY) continue;               // done meanwhile
            toast("⚡ " + autoNum + "/" + autoTotal + ": " + q.title);
            Pointer.autoNext = true;
            autoNow = q;
            safe(q.action);
            if (!Pointer.active()) Pointer.autoNext = false;
            return;
        }
        autoOn = false;
        toast(autoFailed.isEmpty() ? L.t("⚡ Avtomatik quraşdırma bitdi", "⚡ Automatic setup finished")
                : L.t("⚡ Bitdi. Qalanlarını özün et: ", "⚡ Finished. Do the rest yourself: ") + autoFailed.size());
        rebuild();
    }

    /** Did the last automatic step really switch its setting on? If not, it moves to "do it yourself". */
    private void checkLast() {
        Req q = autoNow;
        autoNow = null;
        if (q == null) return;
        try {
            if (q.check.state() != READY) autoFailed.add(q.title);
        } catch (Throwable ignored) {
            autoFailed.add(q.title);
        }
    }

    // ------------------------------------------------------------ coming back by itself
    /**
     * While the user is in Settings for a step, check its condition every second; once it's done, bring
     * the wizard back (works without the control permission too; if Android blocks it, nothing happens).
     */
    private void watch(Check done) {
        stopWatch();
        watching = done;
        watchUntil = android.os.SystemClock.uptimeMillis() + 180_000;
        ui.postDelayed(watchTick, 1000);
    }

    private void stopWatch() {
        watching = null;
        ui.removeCallbacks(watchTick);
    }

    private final Runnable watchTick = new Runnable() {
        @Override
        public void run() {
            Check w = watching;
            if (w == null || android.os.SystemClock.uptimeMillis() > watchUntil) return;
            int st;
            try {
                st = w.state();
            } catch (Throwable t) {
                st = NEEDED;
            }
            if (st == READY) {
                watching = null;
                bringBack(SetupActivity.this);
                return;
            }
            ui.postDelayed(this, 1000);
        }
    };

    static void bringBack(Context c) {
        try {
            c.startActivity(new Intent(c, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Throwable ignored) {
        }
    }

    /** Called when the control permission switches on: if the user went there from the wizard, go back. */
    static void returnIfWaiting(Context c, String what) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
            if (System.currentTimeMillis() < p.getLong("wiz_return_until", 0)) {
                p.edit().remove("wiz_return_until").apply();
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> bringBack(c), 900);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ what this phone needs
    static boolean askMode(Context c) {
        return !HostPrefs.MODE_PASSWORD.equals(HostPrefs.mode(c));
    }

    private static boolean granted(Context c, String perm) {
        return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    /** App notifications on and the "Connection requests" channel still pops up (importance HIGH). */
    static boolean askChannelOk(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return true;
            if (!nm.areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT < 26) return true;
            android.app.NotificationChannel ch = nm.getNotificationChannel(HostService.CH_ASK);
            return ch == null || ch.getImportance() >= NotificationManager.IMPORTANCE_HIGH;
        } catch (Throwable t) {
            return true;
        }
    }

    /** Android 14+: may this app show the full-screen "Allow" prompt? (false only when it was revoked) */
    static boolean fullScreenOk(Context c) {
        if (Build.VERSION.SDK_INT < 34) return true;
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
            return nm == null || nm.canUseFullScreenIntent();
        } catch (Throwable t) {
            return true;
        }
    }

    private List<Req> requirements() {
        List<Req> r = new ArrayList<>();
        boolean ask = askMode(this);
        String brand = skin.brand;

        // 1. control — the one thing without which nothing works
        r.add(controlCard());

        // 2. the "Allow" prompt (only in "ask" mode — with a password nobody needs to tap Allow)
        if (Build.VERSION.SDK_INT >= 33) {
            r.add(req(L.t("Bildiriş icazəsi", "Notification permission"),
                    ask ? L.t("Kimsə qoşulanda “İcazə ver” sorğusu buradan gəlir.",
                            "The \"Allow\" request arrives this way when someone connects.")
                            : L.t("Paylaşımın vəziyyəti bildirişdə görünsün deyə.", "Shows the sharing status in a notification."),
                    L.t("Bildiriş", "Notifications"),
                    () -> granted(this, "android.permission.POST_NOTIFICATIONS") ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), this::notificationFlow, !ask));
        }
        // the request itself must be able to appear: app notifications on + "Connection requests" channel
        // not silenced (vivo/Xiaomi and users often lower it) — without it nobody sees "Allow"
        if (ask && Build.VERSION.SDK_INT >= 26
                && (Build.VERSION.SDK_INT < 33 || granted(this, "android.permission.POST_NOTIFICATIONS"))) {
            HostService.ensureChannels(this);
            Req rq = req(L.t("Qoşulma sorğusu ekranda görünsün", "Connection request shows on screen"),
                    L.t("Kimsə qoşulanda “İcazə ver” sorğusu bildiriş kimi ekranın yuxarısında çıxmalıdır. "
                                    + "Bu telefonda o, səssiz və ya gizli qoyulub.",
                            "When someone connects, the \"Allow\" request must pop up at the top of the screen. "
                                    + "On this phone it is set to silent or hidden."),
                    L.t("Sorğu bildirişi", "Request notification"), () -> askChannelOk(this) ? READY : NEEDED,
                    L.t("Aç", "Open"), this::askChannelFlow, false);
            rq.action2Label = L.t("🔔 Sına: sınaq sorğusu göndər", "🔔 Test: send a test request");
            rq.action2 = this::testRequest;
            r.add(rq);
        }
        if (ask && Build.VERSION.SDK_INT >= 34 && !fullScreenOk(this)) {
            r.add(req(L.t("Tam ekran sorğu", "Full-screen request"),
                    L.t("Ekran kilidli olanda da “İcazə ver” pəncərəsi açılsın deyə.",
                            "So the \"Allow\" window opens even when the screen is locked."),
                    L.t("Tam ekran sorğu", "Full-screen request"), () -> fullScreenOk(this) ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), this::fullScreenFlow, false));
        }

        // 4. battery — one button: Android's own window, one tap on "Allow" (autostart is not asked for)
        r.add(batteryCard());

        // 5. the "Allow" window over other apps (ask mode) — on EVERY phone, the way that phone needs:
        //    • brands with their own "background pop-ups" switch (vivo/iQOO, Xiaomi/POCO, Meizu) → that switch;
        //    • all others → Android's "Display over other apps", which lets an app open its window from the
        //      background on any Android 10+ phone (Samsung, OPPO/realme/OnePlus, Huawei, Pixel, …).
        String pp = skin.popupPath();
        boolean brandPopup = pp != null && scan.popup.how != DeviceScan.How.NONE;
        overlayForAsk = ask && !brandPopup && scan.overlayPage;
        if (overlayForAsk) {
            r.add(req(L.t("“İcazə ver” pəncərəsi", "The \"Allow\" window"),
                    L.t("Kimsə qoşulanda “İcazə ver” pəncərəsi başqa proqramın üstündə açılsın deyə: "
                                    + "“Digər tətbiqlərin üstündə göstər” → SamirBeam → aç. (Ekranı da oyaq saxlayır.)",
                            "So the \"Allow\" window opens over other apps when someone connects: "
                                    + "\"Display over other apps\" → SamirBeam → on. (Also keeps the screen awake.)"),
                    L.t("İcazə pəncərəsi", "Allow window"), () -> OverlayGuide.canDraw(this) ? READY : NEEDED,
                    L.t("İcazə ver", "Allow"), this::overlayFlow, false));
        }
        if (ask && brandPopup) {
            Req pw = manual("popup", L.t("“İcazə ver” pəncərəsi", "The \"Allow\" window"),
                    L.t("{0}-da kimsə qoşulanda “İcazə ver” pəncərəsi yalnız bu icazə ilə ekranda açılır.",
                            "On {0} the \"Allow\" window opens on screen only with this permission.").replace("{0}", brand),
                    pp, L.t("İcazə pəncərəsi", "Allow window"), L.t("Aç", "Open"),
                    () -> openScanned(scan.popup,
                            L.t("👇 Arxa fonda pəncərə → İcazə ver", "👇 Background pop-ups → Allow"), pp,
                            skin.popupWords(this), "popup"), false);
            if (PhoneSkin.popupAllowed(this) != null) {       // the phone tells the real state → no "✓ Done" to press
                pw.key = null;
                pw.check = () -> Boolean.TRUE.equals(PhoneSkin.popupAllowed(this)) ? READY : NEEDED;
            }
            r.add(pw);
        }

        // ---- extras: only for a feature, folded by default
        r.add(req(L.t("Fayl ötürmə", "File transfer"),
                L.t("Yalnız kompüterlə fayl göndərib-almaq üçün.", "Only for sending and receiving files."),
                L.t("Fayllar", "Files"), () -> HostPrefs.storageGranted(this) ? READY : NEEDED,
                L.t("İcazə ver", "Grant"), this::storageFlow, true));
        if (AudioCapture.supported()) {
            r.add(req(L.t("Telefonun səsi", "Phone sound"),
                    L.t("Yalnız telefonun səsini (video, musiqi) kompüterdə eşitmək üçün.",
                            "Only to hear the phone's sound (video, music) on the computer."),
                    L.t("Səs", "Sound"), () -> granted(this, "android.permission.RECORD_AUDIO") ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), () -> askPermission("android.permission.RECORD_AUDIO", REQ_AUDIO), true));
        }
        if (scan.overlayPage && !overlayForAsk) {       // already asked above as the "Allow" window
            r.add(req(L.t("Ekran oyaq qalsın", "Keep the screen awake"),
                    L.t("İdarə zamanı ekran sönməsin deyə (“Digər tətbiqlərin üstündə göstər”).",
                            "So the screen doesn't turn off while controlled (\"Display over other apps\")."),
                    L.t("Ekran oyaq", "Screen awake"), () -> OverlayGuide.canDraw(this) ? READY : NEEDED,
                    L.t("İcazə ver", "Grant"), this::overlayFlow, true));
        }
        if (skin.needsRecentsLock()) {
            Req lk = manual("recents_lock", L.t("Son tətbiqlərdə kilidlə 🔒", "Lock in Recents 🔒"),
                    L.t("{0}-un “hamısını təmizlə” düyməsi proqramı bağlamasın deyə.",
                            "So {0}'s “clear all” doesn't close the app.").replace("{0}", brand),
                    skin.recentsLockHow(), L.t("Kilid", "Lock"), null, null, true);
            lk.auto = false;
            r.add(lk);
        }
        return r;
    }

    private boolean batteryOk() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /** Battery: like before — one button, Android's own window, one tap on "Allow". Checked automatically. */
    private Req batteryCard() {
        return req(L.t("Batareya məhdudiyyətini söndür", "Turn off battery optimization"),
                L.t("Telefon SamirBeam-ı arxa fonda bağlamasın, qoşulma qırılmasın. "
                                + "Düyməyə bas → açılan pəncərədə “İcazə ver”.",
                        "So the phone doesn't close SamirBeam in the background and the connection doesn't drop. "
                                + "Tap the button → “Allow” in the window."),
                L.t("Batareya", "Battery"), () -> batteryOk() ? READY : NEEDED,
                L.t("Söndür", "Turn off"), this::batteryFlow, false);
    }

    /**
     * The control card. When it's off, it shows only the step to do NOW, taken from Android's real
     * "restricted settings" state, instead of a list of sub-cards.
     */
    private Req controlCard() {
        boolean on = RemoteInputService.isEnabled(this);
        if (on && prefs().getBoolean("acc_tried", false)) prefs().edit().remove("acc_tried").apply();
        PhoneSkin.Restrict rs = on ? PhoneSkin.Restrict.NONE : PhoneSkin.restrict(this);
        // Android 15+ says "not decided yet" here. Installed from a store it is never locked → no "3 steps" for nothing
        if (rs == PhoneSkin.Restrict.UNKNOWN && fromStore()) rs = PhoneSkin.Restrict.NONE;
        // safety net: some skins report "not restricted" wrongly — if we already sent the user there and
        // it is still off, show the full way
        if (!on && rs == PhoneSkin.Restrict.NONE && Build.VERSION.SDK_INT >= 33
                && prefs().getBoolean("acc_tried", false)) rs = PhoneSkin.Restrict.UNKNOWN;

        String where = scan.accDetails
                ? L.t("Düymə birbaşa SamirBeam açarını açır.", "The button opens the SamirBeam switch directly.")
                : skin.accessibilityPath() + liveName(PhoneSkin.sysLabel(this,
                "user_installed_services_category_title", "downloaded_services_category_title"));
        Req q = req(L.t("İdarə icazəsi (Əlçatanlıq)", "Control permission (Accessibility)"), "",
                L.t("İdarə", "Control"), () -> RemoteInputService.isEnabled(this) ? READY : NEEDED,
                L.t("Əlçatanlığı aç", "Open Accessibility"), this::openAccessibilityGuided, false);
        q.auto = false;
        String why = L.t("Kompüter telefona toxunub yaza bilsin deyə. Ən vacib addım.",
                "So the computer can tap and type on the phone. The most important step.");
        switch (rs) {
            case NEED_TRIGGER:
                q.stepTag = L.t("Addım 1/3", "Step 1/3");
                q.desc = why + "\n\n" + L.t("Əlçatanlıq açılacaq → SamirBeam → açarı bas → “Məhdud ayar” çıxacaq → OK "
                                + "bas və bura QAYIT. (Bu, növbəti addımdakı seçimi açır.)",
                        "Accessibility opens → SamirBeam → tap the switch → “Restricted setting” appears → tap OK and "
                                + "come BACK here. (This unlocks the option for the next step.)")
                        + "\n📍 " + where;
                if (prefs().getBoolean("acc_tried", false)) {     // some skins never report "seen" → let them go on
                    q.desc += L.t("\n\n“Məhdud ayar” pəncərəsini artıq gördün və OK basdın? Onda 2-ci addıma keç:",
                            "\n\nAlready saw “Restricted setting” and tapped OK? Then go to step 2:");
                    q.action2Label = L.t("2-ci addım: Tətbiqlər siyahısı", "Step 2: App list");
                    q.action2 = this::openAppListForRestricted;
                }
                break;
            case MENU_READY:
                q.stepTag = L.t("Addım 2/3", "Step 2/3");
                q.desc = why + "\n\n" + L.t("Tətbiqlər siyahısı açılacaq → SamirBeam-a ÖZÜN toxun → ",
                        "The app list opens → tap SamirBeam YOURSELF → ")
                        + skin.restrictedWhere() + liveName(PhoneSkin.allowRestrictedLive(this))
                        + L.t(" → PIN/barmaq izi. Sonra bura qayıt.", " → PIN/fingerprint. Then come back here.");
                q.actionLabel = L.t("Tətbiqlər siyahısını aç", "Open the app list");
                q.action = this::openAppListForRestricted;
                break;
            case UNKNOWN:
                q.stepTag = L.t("3 addım", "3 steps");
                q.desc = why + "\n\n" + L.t("1) “Əlçatanlığı aç” → SamirBeam → açarı bas → “Məhdud ayar” → OK.\n"
                                + "2) “Tətbiqlər siyahısı” → SamirBeam-a özün toxun → ",
                        "1) “Open Accessibility” → SamirBeam → tap the switch → “Restricted setting” → OK.\n"
                                + "2) “App list” → tap SamirBeam yourself → ")
                        + skin.restrictedWhere() + liveName(PhoneSkin.allowRestrictedLive(this))
                        + L.t(".\n3) Yenə “Əlçatanlığı aç” → açarı aç.", ".\n3) “Open Accessibility” again → switch on.")
                        + "\n📍 " + where;
                q.action2Label = L.t("Tətbiqlər siyahısı", "App list");
                q.action2 = this::openAppListForRestricted;
                break;
            default:
                if (!on && Build.VERSION.SDK_INT >= 33 && prefs().getBoolean("acc_tried", false))
                    q.stepTag = L.t("Addım 3/3", "Step 3/3");
                q.desc = why + "\n📍 " + where;
                break;
        }
        if (!on && inCall()) {
            q.stepTag = L.t("Əvvəlcə zəngi bitir", "End the call first");
            q.desc = L.t("Zəng (Discord, WhatsApp da daxil) gedəndə Android bu icazəni açmağa qoymur. Zəng bitəndə sihirbaz özü davam edəcək.",
                    "During a call (Discord and WhatsApp too) Android doesn't let this permission be turned on. The wizard goes on by itself when the call ends.");
        } else if (!on) {
            q.desc += L.t("\n\n💻 Kompüterdə SamirBeam varsa: telefonu kabel ilə qoş → ☰ → “Telefonu avtomatik qur (USB)” — "
                            + "bu da daxil olmaqla bütün icazələri 10 saniyəyə özü verir.",
                    "\n\n💻 If SamirBeam is on a computer: connect the phone by cable → ☰ → “Set up the phone automatically (USB)” — "
                            + "it grants every permission, this one included, in 10 seconds.");
        }
        if (!on && rs != PhoneSkin.Restrict.NONE) {
            q.more = L.t("Yenə alınmırsa: SamirBeam-ı sil və APK-nı brauzerdən/Telegram-dan YOX, Fayl menecerindən "
                            + "(Yükləmələr) aç və qur — çox telefonda kilid ümumiyyətlə qoyulmur.\n"
                            + "Kompüterdə ADB varsa: adb shell appops set {0} ACCESS_RESTRICTED_SETTINGS allow",
                    "Still stuck: uninstall SamirBeam and install the APK from the File manager (Downloads), NOT from "
                            + "the browser/Telegram — on many phones the lock isn't applied then.\n"
                            + "With ADB on a computer: adb shell appops set {0} ACCESS_RESTRICTED_SETTINGS allow").replace("{0}", getPackageName());
        }
        return q;
    }

    private boolean fromStore() {
        if (Build.VERSION.SDK_INT < 33) return false;
        try {
            return getPackageManager().getInstallSourceInfo(getPackageName()).getPackageSource()
                    == android.content.pm.PackageInstaller.PACKAGE_SOURCE_STORE;
        } catch (Throwable e) {
            return false;
        }
    }

    /** " (on this phone: “…”)" when the phone's own label could be read. */
    private static String liveName(String live) {
        return live == null || live.isEmpty() ? "" : L.t(" (bu telefonda: “", " (on this phone: “") + live + "”)";
    }

    private Req req(String title, String desc, String shortName, Check check, String label, Runnable action,
                    boolean optional) {
        Req q = new Req();
        q.title = title;
        q.desc = desc;
        q.shortName = shortName;
        q.check = check;
        q.actionLabel = label;
        q.action = action;
        q.optional = optional;
        return q;
    }

    /** Brand step Android can't report — "✓ Done" (or ✓ by itself when the live pointer saw it). */
    private Req manual(String key, String title, String why, String path, String shortName, String label,
                       Runnable action, boolean optional) {
        Req q = req(title, why + "\n📍 " + path, shortName,
                () -> prefs().getBoolean(DONE + key, false) ? READY : MANUAL, label, action, optional);
        q.key = key;
        return q;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    // ------------------------------------------------------------ screen
    private void rebuild() {
        list.removeAllViews();
        List<Req> need = new ArrayList<>(), extra = new ArrayList<>(), done = new ArrayList<>();
        StringBuilder ready = new StringBuilder();
        for (Req q : requirements()) {
            int st = q.check.state();
            if (st == READY) {
                ready.append(ready.length() == 0 ? "" : " · ").append(q.shortName);
                done.add(q);
                continue;
            }
            (q.optional ? extra : need).add(q);
        }
        prefs().edit().putInt("wiz_left", need.size()).apply();   // main screen's "Setup complete" uses it

        boolean repOpen = prefs().getBoolean("wiz_scan_open", false);
        TextView rh = Ui.text(this, (repOpen ? "▾ " : "▸ ") + "🔍 " + L.t("Telefon yoxlandı: ", "Phone scanned: ")
                + scan.checked + L.t(" ayar yoxlanıldı, bu telefona lazım olanlar aşağıdadır", " settings checked, what this phone needs is below"),
                12, Ui.MUTED, false);
        rh.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 10));
        rh.setOnClickListener(v -> {
            prefs().edit().putBoolean("wiz_scan_open", !repOpen).apply();
            rebuild();
        });
        list.addView(rh);
        if (repOpen) {
            for (String line : scan.report(skin, askMode(this))) {
                TextView t = Ui.text(this, "    " + line, 12, Ui.MUTED, false);
                t.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 4));
                list.addView(t);
            }
            TextView sp = Ui.text(this, "", 6, Ui.MUTED, false);
            list.addView(sp);
        }

        int total = need.size();
        for (Req q : done) if (!q.optional) total++;
        list.addView(progress(total - need.size(), total));

        // ⚡ one button for everything: the control permission first (Android lets only the person turn it
        // on), then every other setting is opened and switched on by the pointer
        List<Req> autoable = new ArrayList<>();
        for (Req q : need) if (q.auto && q.action != null) autoable.add(q);
        for (Req q : extra) if (q.auto && q.action != null) autoable.add(q);
        boolean control = RemoteInputService.isEnabled(this), busy = autoOn || flowActive();
        if (busy || !control || !autoable.isEmpty()) {
            Button ab = Ui.button(this, busy ? L.t("⏹ Dayandır", "⏹ Stop") : L.t("⚡ Hamısını qur", "⚡ Set everything up"),
                    busy ? Ui.CARD_HOVER : Ui.ACCENT);
            ab.setTextSize(16);
            ab.setMinHeight(Ui.dp(this, 54));
            ab.setOnClickListener(v -> {
                if (busy) stopAuto();
                else startFlow();
            });
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
            al.bottomMargin = Ui.dp(this, 8);
            list.addView(ab, al);
            StringBuilder names = new StringBuilder();       // say exactly what will be switched on
            for (Req q : autoable) names.append(names.length() == 0 ? "" : " · ").append(q.shortName);
            String note = control ? "" : L.t("Əvvəlcə İdarə icazəsi: onu Android yalnız sənin barmağınla açır, yolu addım-addım göstərəcəyəm. ",
                    "First the Control permission: Android lets only you turn it on, I'll show the way step by step. ");
            if (names.length() > 0) note += L.t("Bunları ayarlarda özüm tapıb açacağam: ", "I'll find and turn these on in Settings myself: ") + names + ".";
            TextView an = Ui.text(this, note, 12, Ui.MUTED, false);
            an.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 14));
            list.addView(an);
        }

        // ✋ only the person can do these · ⚡ the wizard does these itself (folded, already named above)
        List<Req> mine = new ArrayList<>(), autos = new ArrayList<>();
        for (Req q : need) (q.auto && q.action != null && !autoFailed.contains(q.title) ? autos : mine).add(q);
        for (Req q : new ArrayList<>(extra)) if (autoFailed.contains(q.title)) {
            mine.add(q);
            extra.remove(q);
        }
        if (!mine.isEmpty()) {
            list.addView(section(L.t("✋ Bunu özün etməlisən · ", "✋ You need to do this · ") + mine.size(), Ui.ORANGE));
            int n = 0;
            for (Req q : mine) {
                if (autoFailed.contains(q.title) && q.stepTag == null)
                    q.stepTag = L.t("Avtomatik alınmadı — düyməyə bas, yolu göstərim", "Couldn't do it automatically — tap the button and I'll show the way");
                list.addView(card(q, q.check.state(), ++n));
            }
        }
        if (!autos.isEmpty()) {
            boolean open = prefs().getBoolean("wiz_autos_open", false);
            TextView h = section((open ? "▾ " : "▸ ") + L.t("⚡ Bunları sihirbaz özü edir · ", "⚡ The wizard does these itself · ") + autos.size(), Ui.MUTED);
            h.setOnClickListener(v -> {
                prefs().edit().putBoolean("wiz_autos_open", !open).apply();
                rebuild();
            });
            list.addView(h);
            if (open) for (Req q : autos) list.addView(card(q, q.check.state(), 0));
        }

        if (need.isEmpty()) {
            LinearLayout ok = new LinearLayout(this);
            ok.setOrientation(LinearLayout.VERTICAL);
            ok.setBackground(Ui.round(this, Ui.GREEN, 12));
            int p = Ui.dp(this, 16);
            ok.setPadding(p, p, p, p);
            ok.addView(Ui.text(this, L.t("✓ Telefon hazırdır!", "✓ The phone is ready!"), 18, Ui.ACCENT_DARK, true));
            TextView t = Ui.text(this, HostService.running
                    ? L.t("Paylaşım işləyir — kompüterdən qoşula bilərsən.", "Sharing is on — you can connect from the computer.")
                    : L.t("Əsas ekranda “Uzaqdan giriş”i aç — kompüterdən qoşula bilərsən.",
                    "Turn on \"Remote access\" on the main screen — then you can connect from the computer."), 13, Ui.ACCENT_DARK, false);
            t.setPadding(0, Ui.dp(this, 4), 0, 0);
            ok.addView(t);
            if (askMode(this)) {
                Button tb = Ui.button(this, L.t("🔔 Sorğunu sına", "🔔 Test the request"), Ui.CARD_HOVER);
                tb.setOnClickListener(v -> testRequest());
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
                tl.topMargin = Ui.dp(this, 12);
                ok.addView(tb, tl);
            }
            Button b = Ui.button(this, L.t("Əsas ekrana qayıt", "Back to main screen"), Ui.CARD_HOVER);
            b.setOnClickListener(v -> finish());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 12);
            ok.addView(b, lp);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
            cl.bottomMargin = Ui.dp(this, 12);
            list.addView(ok, cl);
        }

        if (!extra.isEmpty()) {
            boolean open = prefs().getBoolean("wiz_extras_open", false);
            TextView h = Ui.text(this, (open ? "▾  " : "▸  ") + L.t("Əlavə imkanlar (istəyə bağlı) · ", "Extras (optional) · ")
                    + extra.size(), 14, Ui.MUTED, true);
            h.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), 0, Ui.dp(this, 10));
            h.setOnClickListener(v -> {
                prefs().edit().putBoolean("wiz_extras_open", !open).apply();
                rebuild();
            });
            list.addView(h);
            if (open) for (Req q : extra) list.addView(card(q, q.check.state(), 0));
        }

        if (ready.length() > 0) {
            boolean open = prefs().getBoolean("wiz_ready_open", false);
            TextView rd = Ui.text(this, (open ? "▾ " : "▸ ") + "✓ " + L.t("Hazır: ", "Ready: ") + ready, 13, Ui.GREEN, false);
            rd.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), 0, Ui.dp(this, 4));
            rd.setOnClickListener(v -> {
                prefs().edit().putBoolean("wiz_ready_open", !open).apply();
                rebuild();
            });
            list.addView(rd);
            if (open) {                               // what you confirmed yourself can be taken back
                for (Req q : done) {
                    String undoKey = q.undoKey != null && prefs().getBoolean(q.undoKey, false) ? q.undoKey
                            : q.key != null ? DONE + q.key
                            : q.skipKey != null && prefs().getBoolean(q.skipKey, false) ? q.skipKey : null;
                    TextView row = Ui.text(this, "   ✓ " + q.title + (undoKey != null ? "   ↺ " + L.t("geri al", "undo") : ""),
                            13, Ui.MUTED, false);
                    row.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), 0, Ui.dp(this, 6));
                    if (undoKey != null) row.setOnClickListener(v -> {
                        prefs().edit().remove(undoKey).apply();
                        rebuild();
                    });
                    list.addView(row);
                }
            }
        }

        addDiagnostics();

        String txt = need.isEmpty() ? L.t("Bütün vacib addımlar hazırdır.", "All required steps are done.")
                : L.t("Bu telefon üçün qalan vacib addım: ", "Required steps left for this phone: ") + need.size();
        if (!need.isEmpty()) {
            txt += RemoteInputService.instance != null
                    ? L.t("\n👉 Düyməyə bas — lazım olan yeri ayarlarda özüm tapıb göstərəcəyəm.",
                    "\n👉 Tap a button — I'll find the right place in Settings and show it to you.")
                    : L.t("\nİdarə icazəsi açılandan sonra ayarlarda düz yeri özüm göstərəcəyəm.",
                    "\nOnce control is on, I'll show you the right place in Settings myself.");
        }
        banner.setText(txt);
        banner.setTextColor(need.isEmpty() ? Ui.ACCENT_DARK : Ui.TEXT);
        banner.setBackground(Ui.round(this, need.isEmpty() ? Ui.GREEN : Ui.PANEL, 10));
    }

    /** "🩺 Connection check": live state + what happened on the last connection attempts. */
    private void addDiagnostics() {
        boolean open = prefs().getBoolean("wiz_diag_open", false);
        TextView h = Ui.text(this, (open ? "▾ " : "▸ ") + "🩺 " + L.t("Qoşulma yoxlaması (sorğu gəlmirsə bura bax)",
                "Connection check (look here if the request doesn't come)"), 13, Ui.MUTED, true);
        h.setPadding(Ui.dp(this, 4), Ui.dp(this, 14), 0, Ui.dp(this, 6));
        h.setOnClickListener(v -> {
            prefs().edit().putBoolean("wiz_diag_open", !open).apply();
            rebuild();
        });
        list.addView(h);
        if (!open) return;
        StringBuilder b = new StringBuilder();
        b.append(HostService.running ? L.t("✓ Paylaşım işləyir", "✓ Sharing is running")
                : L.t("✕ Paylaşım dayanıb — əsas ekranda “Uzaqdan giriş”i aç, yoxsa sorğu gələ bilməz",
                "✕ Sharing is stopped — turn on \"Remote access\" on the main screen, otherwise no request can arrive")).append('\n');
        b.append(RemoteInputService.isEnabled(this) ? L.t("✓ İdarə icazəsi açıq (sorğu paneli işləyir)", "✓ Control is on (request panel works)")
                : L.t("• İdarə icazəsi bağlı — sorğu yalnız bildirişlə gəlir", "• Control is off — the request comes only as a notification")).append('\n');
        b.append(Build.VERSION.SDK_INT >= 30
                ? (RemoteInputService.isEnabled(this)
                    ? L.t("✓ Yuxarı panel (Wi-Fi, fonar) uzaqdan görünür — ekran şəkli ilə", "✓ Top panel (Wi-Fi, flashlight) is visible remotely — via screenshots")
                    : L.t("• Yuxarı panel uzaqdan görünmür — idarə icazəsi lazımdır", "• Top panel isn't visible remotely — control permission needed"))
                : L.t("• Bu Android (10 və köhnə) yuxarı paneli uzaqdan göstərə bilmir", "• This Android (10 or older) can't show the top panel remotely")).append('\n');
        if (askMode(this)) {
            b.append(askChannelOk(this) ? L.t("✓ Sorğu bildirişi ekranda görünür", "✓ Request notification pops up")
                    : L.t("✕ Sorğu bildirişi səssiz/bağlıdır", "✕ Request notification is silent/off")).append('\n');
        } else {
            b.append(L.t("• Şifrə rejimi: “İcazə ver” sorğusu yoxdur, şifrə ilə qoşulur", "• Password mode: no \"Allow\" request, connects with the password")).append('\n');
        }
        b.append(batteryOk() ? L.t("✓ Batareya: məhdudiyyətsiz", "✓ Battery: unrestricted")
                : L.t("✕ Batareya məhdudiyyəti var — telefon SamirBeam-ı dondura bilər", "✕ Battery is restricted — the phone may freeze SamirBeam")).append('\n');
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                if (am != null && am.isBackgroundRestricted())
                    b.append(L.t("✕ Arxa fon fəaliyyəti qadağandır (Batareya → Məhdudlaşdırılıb)", "✕ Background activity is restricted (Battery → Restricted)")).append('\n');
            } catch (Throwable ignored) {
            }
        }
        String log = prefs().getString("diag_log", "");
        b.append('\n').append(L.t("Son hadisələr:", "Recent events:")).append('\n')
                .append(log.isEmpty() ? L.t("(hələ heç bir qoşulma cəhdi gəlməyib — kompüter telefona çata bilmir: ünvanı və interneti yoxla)",
                        "(no connection attempt has arrived yet — the computer can't reach the phone: check the address and the internet)") : log);
        TextView t = Ui.text(this, b.toString(), 12, Ui.MUTED, false);
        t.setTextIsSelectable(true);
        t.setBackground(Ui.round(this, Ui.PANEL, 10));
        int p = Ui.dp(this, 12);
        t.setPadding(p, p, p, p);
        list.addView(t);
    }

    private View card(Req q, int state, int number) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(q.stepTag != null ? Ui.card(this, Ui.CARD, 12, Ui.ORANGE) : Ui.round(this, Ui.CARD, 12));
        int p = Ui.dp(this, 14);
        c.setPadding(p, p, p, p);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(this, "●  ", 16, state == MANUAL ? BLUE : Ui.ORANGE, true));
        head.addView(Ui.text(this, (number > 0 ? number + ". " : "") + q.title, 16, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(head);

        if (q.stepTag != null) {
            TextView st = Ui.text(this, "👉 " + q.stepTag, 12, Ui.ORANGE, true);
            st.setPadding(0, Ui.dp(this, 4), 0, 0);
            c.addView(st);
        }

        TextView desc = Ui.text(this, q.desc, 13, Ui.MUTED, false);
        desc.setPadding(0, Ui.dp(this, 4), 0, 0);
        c.addView(desc);

        if (q.action != null && q.actionLabel != null) {
            Button b = Ui.button(this, q.actionLabel, state == NEEDED ? Ui.ACCENT : Ui.CARD_HOVER);
            b.setOnClickListener(v -> safe(q.action));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 10);
            c.addView(b, lp);
        }
        if (q.action2 != null) {
            Button b = Ui.button(this, q.action2Label, Ui.CARD_HOVER);
            b.setOnClickListener(v -> safe(q.action2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 8);
            c.addView(b, lp);
        }
        if (q.key != null) {                          // brand step: the user confirms it
            TextView t = Ui.text(this, L.t("✓ Etdim", "✓ Done"), 14, Ui.TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Ui.card(this, Ui.CARD_HOVER, 10, BLUE));
            t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            t.setOnClickListener(v -> {
                prefs().edit().putBoolean(DONE + q.key, true).apply();
                rebuild();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, 8);
            c.addView(t, lp);
        }
        if (q.skipKey != null) {
            TextView sk = Ui.text(this, q.skipLabel, 13, Ui.MUTED, false);
            sk.setGravity(Gravity.CENTER);
            sk.setPadding(0, Ui.dp(this, 10), 0, 0);
            sk.setOnClickListener(v -> {
                prefs().edit().putBoolean(q.skipKey, true).apply();
                rebuild();
            });
            c.addView(sk);
        }
        if (q.more != null) {                         // rarely needed → folded
            TextView m = Ui.text(this, "▸ " + L.t("Yenə alınmırsa", "Still not working?"), 13, Ui.MUTED, true);
            m.setPadding(0, Ui.dp(this, 10), 0, 0);
            TextView body = Ui.text(this, q.more, 12, Ui.MUTED, false);
            body.setTextIsSelectable(true);           // the ADB command can be copied
            body.setVisibility(View.GONE);
            m.setOnClickListener(v -> {
                boolean show = body.getVisibility() != View.VISIBLE;
                body.setVisibility(show ? View.VISIBLE : View.GONE);
                m.setText((show ? "▾ " : "▸ ") + L.t("Yenə alınmırsa", "Still not working?"));
            });
            c.addView(m);
            c.addView(body);
        }

        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.bottomMargin = Ui.dp(this, 12);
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
            watch(() -> OverlayGuide.canDraw(a) ? READY : NEEDED);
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
            askedAt = android.os.SystemClock.uptimeMillis();
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            pointAt(PhoneSkin.allowWords(this), L.t("İcazə ver", "Allow"), "android.permission.POST_NOTIFICATIONS");
        } else {
            openNotificationSettings();
            watchPerm("android.permission.POST_NOTIFICATIONS");
            pointAt(PhoneSkin.notificationWords(this), L.t("bildirişləri aç", "turn notifications on"),
                    "android.permission.POST_NOTIFICATIONS");
        }
    }

    private void askPermission(String perm, int code) {
        String k = "asked_" + code;
        if (shouldShowRequestPermissionRationale(perm) || !prefs().getBoolean(k, false)) {
            prefs().edit().putBoolean(k, true).apply();
            askedAt = android.os.SystemClock.uptimeMillis();
            requestPermissions(new String[]{perm}, code);
            pointAt(PhoneSkin.allowWords(this), L.t("İcazə ver", "Allow"), perm);
        } else {                                      // "don't ask again" → app permissions page
            PhoneSkin.startFirst(this, single(PhoneSkin.appDetails(this)));
            watchPerm(perm);
            if (!pointAt(PhoneSkin.micWords(this), L.t("Mikrofon → İcazə ver", "Microphone → Allow"), perm))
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
                watch(() -> HostPrefs.storageGranted(a) ? READY : NEEDED);
                Pointer.start(this, PhoneSkin.storageWords(this), L.t("açarı aç", "turn on"),
                        () -> HostPrefs.storageGranted(a), null);
            }
        } else {
            askedAt = android.os.SystemClock.uptimeMillis();
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_EXTERNAL_STORAGE"}, REQ_STORAGE);
            pointAt(PhoneSkin.allowWords(this), L.t("İcazə ver", "Allow"), "android.permission.WRITE_EXTERNAL_STORAGE");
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
        // the window answers in place; on phones without it the battery list opens → come back by itself
        watch(() -> {
            PowerManager pm = (PowerManager) a.getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName()) ? READY : NEEDED;
        });
        Pointer.start(this, PhoneSkin.allowWords(this), L.t("İcazə ver", "Allow"), () -> {
            PowerManager pm = (PowerManager) a.getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(a.getPackageName());
        }, null);
    }

    private void watchPerm(String perm) {
        Context a = getApplicationContext();
        watch(() -> a.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED ? READY : NEEDED);
    }

    /** Frames the right button of a permission dialog / page; finished when the permission is granted. */
    private boolean pointAt(List<String> words, String hint, String perm) {
        Context a = getApplicationContext();
        return Pointer.start(this, words, hint,
                () -> a.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED, null);
    }

    /** Opens the way the scan found for this phone (brand screen / App info / Settings search). */
    private void openScanned(DeviceScan.Item it, String hint, String path, List<String> words, String key) {
        List<Intent> l = new ArrayList<>();
        if (it.intent != null) l.add(it.intent);
        l.add(PhoneSkin.appDetails(this));
        if (!PhoneSkin.startFirst(this, l)) {
            toast(L.t("Bu ayarı əl ilə aç: ", "Open this setting manually: ") + path);
            return;
        }
        if (it.how == DeviceScan.How.SEARCH) {       // the pointer types the word, then frames the result
            List<String> w = new ArrayList<>(words);
            w.add(0, it.searchWord);
            if (!Pointer.start(this, w, hint.replace("👇", "").trim(), null, key, it.searchWord))
                toast(L.t("Axtarışa yaz: ", "Type in the search: ") + it.searchWord + "  →  📍 " + path);
            return;
        }
        List<String> w = new ArrayList<>(words);
        if (it.how == DeviceScan.How.APP_INFO) w.add(Pointer.OWN_PAGE);
        Context a = getApplicationContext();
        if (PhoneSkin.popupAllowed(a) != null && "popup".equals(key)) {
            watch(() -> Boolean.TRUE.equals(PhoneSkin.popupAllowed(a)) ? READY : NEEDED);
            if (Pointer.start(this, w, hint.replace("👇", "").trim(), () -> Boolean.TRUE.equals(PhoneSkin.popupAllowed(a)), null)) return;
        }
        guide(hint, "📍 " + path, w, key);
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

    private void askChannelFlow() {
        Context a = getApplicationContext();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && !nm.areNotificationsEnabled()) {          // the whole app is muted
            openNotificationSettings();
            watch(() -> askChannelOk(a) ? READY : NEEDED);
            Pointer.start(this, PhoneSkin.notificationWords(this), L.t("bildirişləri aç", "turn notifications on"),
                    () -> askChannelOk(a), null);
            return;
        }
        List<Intent> l = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 26) {
            l.add(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, HostService.CH_ASK));
        }
        if (!PhoneSkin.startFirst(this, l)) {
            openNotificationSettings();
        }
        watch(() -> askChannelOk(a) ? READY : NEEDED);
        Pointer.start(this, PhoneSkin.popWords(this), L.t("açarı aç", "turn on"), () -> askChannelOk(a), null);
    }

    private void testRequest() {
        try {
            HostService.testRequest(this);
            toast(L.t("Sınaq sorğusu göndərildi — ekranın yuxarısında görünməlidir", "Test request sent — it should appear at the top of the screen"));
        } catch (Throwable t) {
            toast(L.t("Bildiriş göndərmək olmadı", "Couldn't send the notification"));
        }
    }

    /** Android 14+: the app's "full-screen notifications" switch. */
    private void fullScreenFlow() {
        List<Intent> l = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 34)
            l.add(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + getPackageName())));
        l.add(PhoneSkin.appDetails(this));
        if (!PhoneSkin.startFirst(this, l)) {
            toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
            return;
        }
        Context a = getApplicationContext();
        watch(() -> fullScreenOk(a) ? READY : NEEDED);
        Pointer.start(this, PhoneSkin.fullScreenWords(this),
                L.t("açarı aç", "turn on"), () -> fullScreenOk(a), null);
    }

    /** Opens Accessibility (SamirBeam row highlighted where supported) + the floating pointer. */
    private void openAccessibilityGuided() {
        prefs().edit().putBoolean("acc_tried", true)
                .putLong("wiz_return_until", System.currentTimeMillis() + 10 * 60_000L).apply();
        String comp = getPackageName() + "/" + RemoteInputService.class.getName();
        List<Intent> l = new ArrayList<>();
        if (scan.accDetails) {                        // Android 13+: straight to SamirBeam's own switch
            l.add(new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                    .putExtra(Intent.EXTRA_COMPONENT_NAME, comp));
        }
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
        String hint = scan.accDetails ? L.t("👇 SamirBeam açarını aç", "👇 Turn on the SamirBeam switch")
                : "👇 " + sec + " → SamirBeam";
        String sw = L.t("Açarı aç", "Turn the switch on");
        if (OverlayGuide.canDraw(this)) OverlayGuide.start(this, L.t("İdarə icazəsini aç", "Turn on the control permission"),
                L.t("“Məhdud ayar” çıxsa — OK bas və proqrama qayıt.", "If “Restricted setting” appears — tap OK and go back to the app."), true,
                scan.accDetails ? new String[]{sw} : new String[]{sec.replaceAll("[“”]", ""), "SamirBeam", sw});
        else toast(hint.replace("👇 ", ""));
    }

    /** Step ②: the system app list, so App info is opened by Settings (only then Android shows the option). */
    private void openAppListForRestricted() {
        if (!PhoneSkin.startFirst(this, PhoneSkin.appListIntents())) {
            toast(L.t("Ayarlar → Tətbiqlər → SamirBeam", "Settings → Apps → SamirBeam"));
            return;
        }
        Context a = getApplicationContext();
        watch(() -> PhoneSkin.restrict(a) == PhoneSkin.Restrict.NONE ? READY : NEEDED);   // allowed → back here
        String t = L.t("👇 Siyahıda SamirBeam-a toxun", "👇 Tap SamirBeam in the list");
        String live = PhoneSkin.allowRestrictedLive(this);
        String where = live.isEmpty() ? skin.restrictedWhere()
                : skin.restrictedWhere() + L.t("\nBu telefonda adı: “", "\nOn this phone it is called: “") + live + "”";
        if (OverlayGuide.canDraw(this)) OverlayGuide.start(this, L.t("Məhdudiyyəti götür", "Lift the restriction"), null, false,
                "SamirBeam", where, L.t("Təsdiqlə və proqrama qayıt", "Confirm and go back to the app"));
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

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean denied = res == null || res.length == 0 || res[0] != PackageManager.PERMISSION_GRANTED;
        // answered faster than a person can → Android didn't show the dialog at all ("don't ask again")
        if (denied && perms != null && perms.length > 0 && android.os.SystemClock.uptimeMillis() - askedAt < 450
                && !shouldShowRequestPermissionRationale(perms[0])) {
            // run after onResume (which comes right after this callback and would cancel the guide)
            final String perm = perms[0];
            ui.post(() -> openPermissionPage(code, perm));
            return;
        }
        rebuild();
    }

    private void openPermissionPage(int code, String perm) {
        Pointer.stop();
        toast(L.t("Android bu icazəni artıq soruşmur — ayarlarda özün aç", "Android no longer asks for this — turn it on in Settings"));
        if (code == REQ_NOTIF) {
            openNotificationSettings();
            watchPerm(perm);
            pointAt(PhoneSkin.notificationWords(this), L.t("bildirişləri aç", "turn notifications on"), perm);
        } else {
            PhoneSkin.startFirst(this, single(PhoneSkin.appDetails(this)));
            watchPerm(perm);
            pointAt(code == REQ_AUDIO ? PhoneSkin.micWords(this) : PhoneSkin.oldStorageWords(),
                    L.t("İcazələr → İcazə ver", "Permissions → Allow"), perm);
        }
    }

    /** The must-haves (control + the "Allow" prompt). Used to open the wizard automatically. */
    static boolean allReady(Context c) {
        boolean notif = Build.VERSION.SDK_INT < 33 || !askMode(c) || granted(c, "android.permission.POST_NOTIFICATIONS");
        return RemoteInputService.isEnabled(c) && notif;
    }

    /** Everything the wizard lists as required for this phone is done (main screen's "Setup complete"). */
    static boolean complete(Context c) {
        return allReady(c) && c.getSharedPreferences(PREFS, MODE_PRIVATE).getInt("wiz_left", 1) == 0;
    }
}
