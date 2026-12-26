package nxy.io.port2port;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.Window;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Main screen: type an address → Connect; saved computers below (cards). */
public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ExecutorService pool;
    private LinearLayout cards;
    private EditText address;
    private int generation;
    private final java.util.List<Runnable> cardProbes = new java.util.ArrayList<>();   // re-run to refresh each device card without rebuilding

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);
        builtMode = Ui.themeMode; builtAccent = Ui.accentIndex; builtEn = L.isEn();
        pendingAutoStart = b == null && getIntent() != null && getIntent().getBooleanExtra("autostart", false)
                && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0;
        if (getIntent() != null) getIntent().removeExtra("autostart");       // only once, not again after a theme change
        mainScroll = buildMainView();
        setContentView(mainPage);
        Ui.startWindow(this);
        HostService.unmuteLeftover(this);
        if (b != null && b.getBoolean("settings")) {      // made again by the system (dark mode, letter size…) while Settings was open
            inSettings = true;
            setContentView(buildSettingsView());
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("settings", inSettings);
    }

    private ScrollView buildMainView() {
        // 15.3: the globe stays still behind the page, the page scrolls over it; both are rebuilt when the theme changes
        world = new WorldView(this);
        glassCards.clear();
        ScrollView scroll = new ScrollView(this);
        mainPage = new FrameLayout(this);
        mainPage.addView(world, new FrameLayout.LayoutParams(-1, -1));
        mainPage.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 14);
        root.setPadding(p, p, p, p);
        if (Ui.soft()) {                                     // the shadows of the cards
            root.setClipChildren(false);
            root.setClipToPadding(false);
        }
        scroll.addView(root);

        // header
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Ui.Mark title = new Ui.Mark(this, Ui.soft() ? 26 : 22);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Runnable place = () -> {
            if (title.getHeight() == 0) return;
            world.setTitle(head.getTop() + title.getTop() + title.getHeight() / 2f - scroll.getScrollY(),
                    p + title.wide() + Ui.dp(this, 12));
        };
        title.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, i) -> ui.post(place));
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> place.run());
        TextView help = Ui.text(this, "  ?  ", 18, Ui.MUTED, true);
        help.setOnClickListener(v -> showHelp());
        if (!Ui.soft()) head.addView(help);
        TextView gear = Ui.text(this, "  ⚙  ", 20, Ui.MUTED, false);
        gear.setOnClickListener(v -> openSettings());     // language, theme and all options moved here
        if (!Ui.soft()) head.addView(gear);
        else {
            for (String s : new String[]{"help", "gear"}) {
                View t = Ui.lift(Ui.iconTile(this, s, 42, Ui.CARD, Ui.TEXT), 2);
                t.setContentDescription(s.equals("gear") ? L.t("Ayarlar", "Settings") : "?");
                t.setOnClickListener(v -> { if (s.equals("gear")) openSettings(); else showHelp(); });
                ((LinearLayout.LayoutParams) t.getLayoutParams()).leftMargin = Ui.dp(this, 9);
                head.addView(t);
            }
            head.setClipChildren(false);
        }
        root.addView(head);
        TextView sub = Ui.text(this, L.t("Telefondan kompüteri və telefonu idarə et", "Control a computer or phone from your phone"), Ui.soft() ? 13 : 11.5f, Ui.MUTED, false);
        sub.setPadding(0, 0, 0, Ui.dp(this, 12));
        overGlobe(sub);
        root.addView(sub);

        // ---- THIS PHONE card
        LinearLayout me = new LinearLayout(this);
        me.setOrientation(LinearLayout.VERTICAL);
        boolean soft = Ui.soft();
        if (soft) {                                          // this phone's ID stands on the accent colour
            GradientDrawable hero = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.ACCENT, Ui.ACCENT_TEXT});
            hero.setCornerRadius(Ui.dp(this, 22));
            me.setBackground(hero);
            Ui.lift(me, 5);
        } else me.setBackground(world.glass(Ui.PANEL, 14, Ui.ACCENT_LINE));
        if (soft) me.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 18));
        else me.setPadding(p, Ui.dp(this, 12), p, Ui.dp(this, 12));
        wizardBtn = Ui.button(this, L.t("🧭 Quraşdırma sihirbazı", "🧭 Setup wizard"), Ui.ACCENT);
        wizardBtn.setOnClickListener(v -> {
            if (!doubleTap()) startActivity(new Intent(this, SetupActivity.class));
        });
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
        if (soft) wl.topMargin = Ui.dp(this, 12); else wl.bottomMargin = Ui.dp(this, 10);
        if (!soft) me.addView(wizardBtn, wl);
        // BU TELEFON + Kopyala / QR chips
        LinearLayout iprow = new LinearLayout(this);
        iprow.setOrientation(LinearLayout.HORIZONTAL);
        iprow.setGravity(Gravity.CENTER_VERTICAL);
        int faint = Ui.blend(Ui.ACCENT, 0xFFFFFFFF, 0.9f);
        TextView mine = Ui.text(this, soft ? sentence(L.t("BU TELEFON", "THIS PHONE")) + " · ID" : L.t("BU TELEFON", "THIS PHONE"), soft ? 13.5f : 11, soft ? faint : Ui.MUTED, !soft);
        if (soft) me.addView(mine);
        else iprow.addView(mine, new LinearLayout.LayoutParams(0, -2, 1f));
        iprow.addView(chip(L.t("⧉ Kopyala", "⧉ Copy"), this::copyAddress));
        View qrChip = chip("▦ QR", this::showQr);
        ((LinearLayout.LayoutParams) qrChip.getLayoutParams()).leftMargin = Ui.dp(this, soft ? 10 : 6);
        iprow.addView(qrChip);
        if (!soft) me.addView(iprow);
        myAddr = Ui.text(this, "", soft ? 31 : 22, soft ? 0xFFFFFFFF : Ui.TEXT, true);
        myAddr.setTextIsSelectable(true);
        me.addView(myAddr);
        myAddrNote = Ui.text(this, "", soft ? 12 : 10.5f, soft ? faint : Ui.MUTED, false);
        me.addView(myAddrNote);
        if (soft) {
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
            il.topMargin = Ui.dp(this, 12);
            me.addView(iprow, il);
            me.addView(wizardBtn, wl);
        }
        root.addView(me);

        // ---- ACCESS TO THIS PHONE : two toggle rows
        root.addView(sectionLabel(L.t("BU TELEFONA GİRİŞ", "ACCESS TO THIS PHONE")));
        shareSwitch = makeToggle(false);
        shareState = Ui.text(this, "", soft ? 12.5f : 10.5f, Ui.MUTED, false);
        root.addView(permissionRow(L.t("Uzaqdan giriş", "Remote access"), shareState, shareSwitch, this::toggleSharing));
        // (Control / Accessibility toggle removed — control is granted once in the setup wizard; no on/off here)

        // ---- connect : input + button inline
        root.addView(sectionLabel(L.t("BAŞQA CİHAZA QOŞUL", "CONNECT TO ANOTHER")));
        LinearLayout crow = new LinearLayout(this);
        crow.setOrientation(LinearLayout.HORIZONTAL);
        crow.setGravity(Gravity.CENTER_VERTICAL);
        address = Ui.input(this, L.t("Ünvan (məs. 192.168.1.20)", "Address (e.g. 192.168.1.20)"));
        if (soft) {
            address.setTextSize(15);
            address.setMinHeight(Ui.dp(this, 48));
        } else address.setBackground(world.glass(Ui.CARD, 10, Ui.BORDER));
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setOnEditorActionListener((v, id, ev) -> { connectTyped(); return true; });
        crow.addView(address, new LinearLayout.LayoutParams(0, -2, 1f));
        View go = Ui.button(this, L.t("Qoşul →", "Connect →"), Ui.ACCENT);
        LinearLayout.LayoutParams gol = new LinearLayout.LayoutParams(-2, -2);
        gol.leftMargin = Ui.dp(this, soft ? 10 : 6);
        if (soft) {
            gol.height = Ui.dp(this, 48);
            ((TextView) go).setTextSize(15);
        }
        go.setLayoutParams(gol);
        go.setOnClickListener(v -> connectTyped());
        crow.addView(go);
        root.addView(crow);
        // visible QR-scan chip (right-aligned, same style as the top QR button)
        LinearLayout scanRow = new LinearLayout(this);
        scanRow.setOrientation(LinearLayout.HORIZONTAL);
        scanRow.setGravity(Gravity.END);
        scanRow.addView(chip(L.t("▦ QR kodu oxut", "▦ Scan QR code"), () -> {
            if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                startActivity(new Intent(this, ScanActivity.class));
            else requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
        }));
        LinearLayout.LayoutParams scanLp = new LinearLayout.LayoutParams(-1, -2);
        scanLp.topMargin = Ui.dp(this, 8);
        root.addView(scanRow, scanLp);

        TextView devTitle = Ui.text(this, L.t("Cihazlarım", "My devices"), soft ? 18 : 15, Ui.TEXT, true);
        devTitle.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 6));
        overGlobe(devTitle);
        root.addView(devTitle);
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setClipChildren(!soft);
        root.addView(cards);
        return scroll;
    }

    // ---------------------------------------------------------------- Settings page (⚙)
    void openSettings() {
        inSettings = true;
        slideSet(buildSettingsView(), true);     // slide in from the right
        refreshSettings();
    }

    void closeSettings() {
        inSettings = false;
        slideSet(mainPage, false);             // slide back to the left
        refreshHost();
        refresh();
    }

    @Override
    public void onBackPressed() {
        if (inSettings) { closeSettings(); return; }
        super.onBackPressed();
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        if (world != null) world.touch();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && world != null) world.wake();
    }

    /** A theme or language change: apply it in place and fade — no jarring full-screen restart. */
    private void applyThemeChange() {
        L.load(this);
        Ui.loadTheme(this);                      // re-read the just-saved theme from prefs
        Ui.startWindow(this);
        mainScroll = buildMainView();            // rebuild the main screen with the new colours/language
        inSettings = true;
        View sv = buildSettingsView();           // fresh settings with the new colours
        boolean moving = Fx.animOn(this);
        if (moving) sv.setAlpha(0f);
        setContentView(sv);
        if (moving) sv.animate().alpha(1f).setDuration(240).start();   // smooth cross-fade, not a white flash
        refreshSettings();
        refresh();                               // repopulate the (rebuilt) main screen behind
    }

    /** setContentView with a short slide + fade so navigation feels smooth. */
    private void slideSet(View v, boolean fromRight) {
        setContentView(v);
        if (!Fx.animOn(this)) {                  // animations are off: show it at once
            v.animate().cancel();
            v.setTranslationX(0f);
            v.setAlpha(1f);
            return;
        }
        float w = getResources().getDisplayMetrics().widthPixels * 0.12f;
        v.setTranslationX(fromRight ? w : -w);
        v.setAlpha(0f);
        v.animate().translationX(0f).alpha(1f).setDuration(200).start();
    }

    private View buildSettingsView() {
        int p = Ui.dp(this, 16);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p, Ui.dp(this, 10), p, p);
        sv.addView(root);

        // header: back + title
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View back = Ui.soft() ? Ui.lift(Ui.iconTile(this, "back", 42, Ui.CARD, Ui.TEXT), 2) : Ui.text(this, "  ‹  ", 26, Ui.TEXT, true);
        back.setOnClickListener(v -> closeSettings());
        head.addView(back);
        TextView pageTitle = Ui.text(this, L.t("Ayarlar", "Settings"), Ui.soft() ? 25 : 22, Ui.TEXT, true);
        if (Ui.soft()) {
            pageTitle.setPadding(Ui.dp(this, 14), 0, 0, 0);
            head.setClipChildren(false);
            root.setClipChildren(false);
            root.setClipToPadding(false);
        }
        head.addView(pageTitle);
        head.setPadding(0, 0, 0, Ui.dp(this, 10));
        root.addView(head);

        // ===== APPEARANCE =====
        root.addView(sectionLabel(L.t("GÖRÜNÜŞ", "APPEARANCE")));
        root.addView(themeModeCard());
        root.addView(accentCard());
        root.addView(animationsRow());
        root.addView(settingsRow("🌐", L.t("Dil", "Language"), langVal = valueText(L.name(L.lang())), () -> {
            final String[] codes = {"az", "en", "tr", "ru"};
            int sel = 0;
            for (int k = 0; k < codes.length; k++) if (codes[k].equals(L.lang())) sel = k;
            sheetPick(L.t("Dil seç", "Choose language"),
                    new String[]{"Azərbaycan", "English", "Türkçe", "Русский"},
                    null, sel,
                    i -> {
                        if (!codes[i].equals(L.lang())) { L.setLang(this, codes[i]); HostService.languageChanged(this); applyThemeChange(); }
                    });
        }));

        // ===== SOUND & VIDEO =====
        root.addView(sectionLabel(L.t("SƏS VƏ VİDEO", "SOUND & VIDEO")));
        if (AudioCapture.supported())
            root.addView(settingsRow("🔊", L.t("Səs", "Sound"), soundSub = valueText(""), () ->
                    sheetPick(L.t("Səs", "Sound"),
                            new String[]{L.t("Açıq", "On"), L.t("Bağlı", "Off")},
                            new String[]{L.t("Qarşı tərəf telefonun səsini eşidir", "The other side hears the phone's audio"),
                                    L.t("Səs göndərilmir", "No audio is sent")},
                            HostPrefs.audioEnabled(this) ? 0 : 1,
                            i -> {
                                HostPrefs.setAudioEnabled(this, i == 0);
                                if (i == 0 && !micGranted()) requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                                HostService.audioSettingChanged();
                                refreshSettings();
                            })));
        root.addView(settingsRow("🎞", L.t("Video", "Video"), h264Sub = valueText(""), () -> {
            String m = HostPrefs.videoMode(this);
            int cur = HostPrefs.VIDEO_AUTO.equals(m) ? 0 : HostPrefs.VIDEO_H264.equals(m) ? 1 : 2;
            sheetPick(L.t("Video rejimi", "Video mode") + nextConnection(),
                    new String[]{L.t("Avtomatik", "Automatic"), "H.264", "JPEG"},
                    new String[]{L.t("H.264 sınanır, alınmasa JPEG-ə keçir", "Tries H.264, falls back to JPEG"),
                            L.t("həmişə H.264 — daha keyfiyyətli", "always H.264 — better quality"),
                            L.t("həmişə JPEG — daha uyğun", "always JPEG — more compatible")},
                    cur,
                    i -> {
                        String next = i == 0 ? HostPrefs.VIDEO_AUTO : i == 1 ? HostPrefs.VIDEO_H264 : HostPrefs.VIDEO_JPEG;
                        HostPrefs.setVideoMode(this, next);
                        refreshSettings();
                    });
        }));
        root.addView(settingsRow("🔔", L.t("Telefonun adı və səslər", "Phone name & sounds"),
                valueText(L.t("açılış, qoşuldu…", "start, connected…")), this::showSettings));

        // ===== SECURITY =====
        root.addView(sectionLabel(L.t("TƏHLÜKƏSİZLİK", "SECURITY")));
        root.addView(settingsRow("🤝", L.t("Qəbul rejimi", "Accept mode"), modeSub = valueText(""), () ->
                sheetPick(L.t("Qəbul rejimi", "Accept mode"),
                        new String[]{L.t("Soruş", "Ask"), L.t("Şifrə + icazə", "Password + Allow"), L.t("Yalnız şifrə", "Password only")},
                        new String[]{L.t("Şifrə yoxdur, hər qoşulmada icazə soruşulur", "No password, permission is asked on every connection"),
                                L.t("Düzgün şifrədən sonra telefon səndən soruşur. Etibarlı cihaz birbaşa qoşulur", "After the right password the phone asks you. A trusted device connects directly"),
                                L.t("Şifrəni bilən hər cihaz soruşulmadan qoşulur", "Every device that knows the password connects without asking")},
                        java.util.Arrays.asList(MODES).indexOf(HostPrefs.mode(this)),
                        i -> {
                            if (i > 0 && !HostPrefs.hasPassword(this)) {
                                askNewPassword(MODES[i]);
                                return;
                            }
                            HostPrefs.setMode(this, MODES[i]);
                            HostService.modeChanged();
                            refreshHost();
                            if (i == 2) toast(L.t("Şifrəni bilən cihaz icazəsiz qoşulacaq. Bildiriş yenə görünəcək.",
                                    "A device that knows the password connects without asking. You'll still see a notification."));
                        },
                        L.t("Şifrəni dəyiş", "Change password"), this::askNewPassword)));
        root.addView(settingsRow("🔒", L.t("Şifrələmə", "Encryption"), tlsSub = valueText(""), () ->
                sheetPick(L.t("Şifrələmə", "Encryption") + nextConnection(),
                        new String[]{L.t("Avtomatik", "Automatic"), L.t("Məcburi", "Required")},
                        new String[]{L.t("Yeni proqram şifrəli qoşulur, köhnəyə də icazə var", "New app connects encrypted; older clients allowed too"),
                                L.t("Yalnız şifrəli (TLS) qoşulma qəbul olunur", "Only encrypted (TLS) connections are accepted")},
                        HostPrefs.tlsRequired(this) ? 1 : 0,
                        i -> { HostPrefs.setTlsRequired(this, i == 1); refreshSettings(); })));
        root.addView(settingsRow("🛡", L.t("Etibarlı cihazlar", "Trusted devices"), trustSub = valueText(""), this::showTrusted));

        // ===== SYSTEM =====
        root.addView(sectionLabel(L.t("SİSTEM", "SYSTEM")));
        root.addView(settingsRow("🔁", L.t("Avtostart", "Auto-start"), autoSub = valueText(""), () ->
                sheetPick(L.t("Avtostart", "Auto-start"),
                        new String[]{L.t("Açıq", "On"), L.t("Bağlı", "Off")},
                        new String[]{L.t("Telefon yananda \"Paylaşımı başlat\" bildirişi çıxır", "After reboot a \"Start sharing\" notification appears"),
                                L.t("Avtomatik başlatma söndürülüb", "Auto-start is off")},
                        HostPrefs.autoStart(this) ? 0 : 1,
                        i -> {
                            boolean on = (i == 0);
                            HostPrefs.setAutoStart(this, on);
                            if (on) {
                                PhoneSkin sk = PhoneSkin.get(this);
                                String path = sk.autostartPath();
                                if (path != null) {
                                    new AlertDialog.Builder(this, Ui.dialogTheme())      // too long for a toast (two lines)
                                            .setMessage(L.t("{0}-da bunun işləməsi üçün: ", "On {0} this also needs: ").replace("{0}", sk.brand) + path)
                                            .setPositiveButton(L.t("Aç", "Open"), (d, w) -> PhoneSkin.startFirst(this, sk.autostartIntents(this)))
                                            .setNegativeButton(L.t("Sonra", "Later"), null)
                                            .show();
                                }
                            }
                            refreshSettings();
                        })));
        if (HostPrefs.ownFolderOnly())
            root.addView(settingsRow("📤", L.t("Kompüter üçün fayl seç", "Choose files for the computer"),
                    valueText(L.t("seçilənlər port2port qovluğuna köçürülür", "they are copied to the port2port folder")), this::pickFiles));
        if (!HostPrefs.storageGranted(this))
            root.addView(settingsRow("📁", L.t("Fayllar (icazə)", "Files (access)"), storageSub = valueText(""), this::askStorage));
        root.addView(settingsRow("⬇", L.t("Yeniləmə", "Updates"), valueText(L.t("yoxla", "check")), this::openPlay));

        if (Ui.soft()) groupRows(root);
        return sv;
    }

    private static final String[] MODES = {HostPrefs.MODE_ASK, HostPrefs.MODE_BOTH, HostPrefs.MODE_PASSWORD};

    /** Second line of a list's title: the choice doesn't touch a connection that is running. */
    private static String nextConnection() {
        return "\n" + L.t("Növbəti qoşulmadan işləyir", "Works from the next connection");
    }

    private boolean micGranted() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void refreshSettings() {
        if (!inSettings) return;
        if (modeSub != null) {
            String am = HostPrefs.mode(this);
            setIfNew(modeSub, HostPrefs.MODE_PASSWORD.equals(am) ? L.t("yalnız şifrə", "password only")
                    : HostPrefs.MODE_BOTH.equals(am) ? L.t("şifrə + icazə", "password + Allow") : L.t("soruş", "ask"));
        }
        if (soundSub != null) setIfNew(soundSub, !HostPrefs.audioEnabled(this) ? L.t("bağlı", "off")
                : micGranted() ? L.t("açıq", "on") : L.t("⚠ açıq, amma səs icazəsi verilməyib", "⚠ on, but the audio permission is missing"));
        if (h264Sub != null) {
            String vm = HostPrefs.videoMode(this);
            setIfNew(h264Sub, HostPrefs.VIDEO_AUTO.equals(vm)
                    ? L.t("avto", "auto") + " · " + (HostPrefs.h264Enabled(this) ? "H.264" : "JPEG")
                    : HostPrefs.VIDEO_H264.equals(vm) ? "H.264" : "JPEG");
        }
        if (tlsSub != null) setIfNew(tlsSub, HostPrefs.tlsRequired(this) ? L.t("məcburi", "required") : L.t("avtomatik", "automatic"));
        if (autoSub != null) setIfNew(autoSub, HostPrefs.autoStart(this) ? L.t("açıq", "on") : L.t("bağlı", "off"));
        if (trustSub != null) setIfNew(trustSub, trustSubText());
    }

    // ---- small builders for the settings page ----
    /** "SƏS VƏ VİDEO" → "Səs və video" (light theme), by the rules of the language that is shown. */
    private static String sentence(String s) {
        java.util.Locale l = new java.util.Locale(L.lang());
        return s.isEmpty() ? s : s.substring(0, 1) + s.substring(1).toLowerCase(l);
    }

    /** Light theme: rows that follow each other share one white card, with thin lines between them. */
    private void groupRows(LinearLayout root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            Object kind = root.getChildAt(i).getTag();
            if (!"row".equals(kind) && !"look".equals(kind)) continue;
            LinearLayout g = new LinearLayout(this);
            g.setOrientation(LinearLayout.VERTICAL);
            g.setBackground(Ui.round(this, Ui.CARD, 18));
            g.setClipToOutline(true);
            Ui.lift(g, 3);
            while (i < root.getChildCount() && kind.equals(root.getChildAt(i).getTag())) {
                View v = root.getChildAt(i);
                root.removeViewAt(i);
                if (g.getChildCount() > 0 && "row".equals(kind)) {
                    View line = new View(this);
                    line.setBackgroundColor(0xFFE3E9F2);
                    LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(this, 1)));
                    ll.leftMargin = Ui.dp(this, 67);
                    g.addView(line, ll);
                }
                g.addView(v, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(this, "row".equals(kind) && i > 0 && root.getChildAt(i - 1) instanceof LinearLayout ? 12 : 3);
            root.addView(g, i, lp);
        }
    }

    private android.graphics.drawable.Drawable press() {
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x1A1A2F50), null, new ColorDrawable(0xFFFFFFFF));
    }

    private TextView sectionLabel(String s) {
        if (Ui.soft()) {
            TextView t = Ui.text(this, sentence(s), 14, 0xFF33435A, true);
            t.setPadding(Ui.dp(this, 4), Ui.dp(this, 18), 0, Ui.dp(this, 7));
            return overGlobe(t);
        }
        TextView t = Ui.text(this, s, 10.5f, Ui.MUTED, true);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), 0, Ui.dp(this, 5));
        return overGlobe(t);
    }

    private TextView valueText(String s) { return Ui.text(this, s, Ui.soft() ? 12.5f : 10, Ui.MUTED, false); }

    private View settingsRow(String emoji, String title, TextView value, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean soft = Ui.soft();
        if (soft) {
            row.setTag("row");
            row.setBackground(press());
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            row.addView(iconAtLeft(SoftIcon.of(emoji)));
        } else {
            row.setBackground(Ui.card(this, Ui.CARD, 12, Ui.BORDER));
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9));
            TextView ic = Ui.text(this, emoji, 15, Ui.TEXT, false);
            ic.setPadding(0, 0, Ui.dp(this, 10), 0);
            row.addView(ic);
        }
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.VERTICAL);
        tb.addView(Ui.text(this, title, soft ? 15 : 13, Ui.TEXT, true));
        if (value != null) tb.addView(value);
        row.addView(tb, new LinearLayout.LayoutParams(0, -2, 1f));
        if (soft) {
            android.widget.ImageView next = new android.widget.ImageView(this);
            next.setImageDrawable(new SoftIcon(this, "next", 19, Ui.GRAY));
            row.addView(next);
        } else row.addView(Ui.text(this, "›", 15, Ui.MUTED, false));
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, 6);
        row.setLayoutParams(lp);
        return row;
    }

    // ---- bottom-sheet picker (slides up from the bottom, with description + checkmark) ----
    interface Pick { void on(int i); }

    private void sheetPick(String title, String[] labels, String[] descs, int sel, Pick cb) {
        sheetPick(title, labels, descs, sel, cb, null, null);
    }

    private void sheetPick(String title, String[] labels, String[] descs, int sel, Pick cb,
                           String footer, Runnable footerAct) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD);
        float r = Ui.dp(this, 20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});   // round top corners only
        box.setBackground(bg);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, Ui.dp(this, 10), pad, Ui.dp(this, 18));

        // grab handle
        View grab = new View(this);
        grab.setBackground(Ui.round(this, Ui.MUTED, 2));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = Ui.dp(this, 12);
        grab.setLayoutParams(glp);
        box.addView(grab);

        android.text.SpannableString ts = new android.text.SpannableString(title);
        int nl = title.indexOf('\n');
        if (nl > 0) {                             // the second line is a small note
            ts.setSpan(new android.text.style.RelativeSizeSpan(0.75f), nl, title.length(), 0);
            ts.setSpan(new android.text.style.ForegroundColorSpan(Ui.MUTED), nl, title.length(), 0);
        }
        TextView tt = Ui.text(this, "", 15, Ui.TEXT, true);
        tt.setText(ts);
        tt.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 6));
        box.addView(tt);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean on = (i == sel);
            LinearLayout opt = new LinearLayout(this);
            opt.setOrientation(LinearLayout.HORIZONTAL);
            opt.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable ob = new GradientDrawable();
            ob.setColor(on ? Ui.TILEICON : Ui.CARD);
            ob.setCornerRadius(Ui.dp(this, 11));
            ob.setStroke(Ui.dp(this, on ? 1.5f : 1), on ? Ui.ACCENT : Ui.BORDER);
            opt.setBackground(ob);
            opt.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));

            LinearLayout tb = new LinearLayout(this);
            tb.setOrientation(LinearLayout.VERTICAL);
            tb.addView(Ui.text(this, labels[i], 13.5f, Ui.TEXT, on));
            if (descs != null && descs[i] != null && !descs[i].isEmpty()) {
                TextView ds = Ui.text(this, descs[i], 10.5f, Ui.MUTED, false);
                ds.setPadding(0, Ui.dp(this, 2), 0, 0);
                tb.addView(ds);
            }
            opt.addView(tb, new LinearLayout.LayoutParams(0, -2, 1f));
            if (on) opt.addView(Ui.text(this, "✓", 16, Ui.ACCENT_TEXT, true));

            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
            olp.topMargin = Ui.dp(this, 8);
            opt.setLayoutParams(olp);
            opt.setOnClickListener(v -> { d.dismiss(); cb.on(idx); });
            box.addView(opt);
        }

        if (footer != null) {
            TextView f = Ui.text(this, footer, 12.5f, Ui.ACCENT_TEXT, true);
            f.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
            flp.topMargin = Ui.dp(this, 12);
            f.setLayoutParams(flp);
            f.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2));
            f.setOnClickListener(v -> { d.dismiss(); if (footerAct != null) footerAct.run(); });
            box.addView(f);
        }

        ScrollView sc = new ScrollView(this);
        sc.addView(box);
        d.setContentView(sc);

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.55f);
        }
        d.show();
        if (!Fx.animOn(this)) return;
        // slide-up on show
        box.setTranslationY(Ui.dp(this, 420));
        box.animate().translationY(0).setDuration(240)
                .setInterpolator(new android.view.animation.DecelerateInterpolator());
    }

    /** 15.5: one switch for everything that moves — globe, lights, waves, transitions. It works at once. */
    private View animationsRow() {
        FrameLayout sw = makeToggle(Fx.animOn(this));
        View row = settingsRow("✨", L.t("Animasiyalar", "Animations"),
                valueText(L.t("Dünya, işıqlar və keçidlər. Telefon zəifdirsə söndür", "Globe, lights and transitions. Turn off on a slow phone")), null);
        LinearLayout r = (LinearLayout) row;
        r.removeViewAt(r.getChildCount() - 1);              // a switch instead of the arrow
        r.addView(sw);
        r.setOnClickListener(v -> {
            boolean on = !Fx.animOn(this);
            Fx.save(this, Fx.soundsOn(this), on, Fx.volume(this));
            setToggle(sw, on);
            if (world != null) world.setOn(on);
        });
        return row;
    }

    /** The icon in front of a row (light theme). */
    private View iconAtLeft(String icon) {
        View v = Ui.iconTile(this, icon, 40, Ui.TILEICON, Ui.ACCENT_TEXT);
        ((LinearLayout.LayoutParams) v.getLayoutParams()).rightMargin = Ui.dp(this, 13);
        return v;
    }

    private View themeModeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.card(this, Ui.CARD, 12, Ui.BORDER));
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        boolean soft = Ui.soft();
        if (soft) {
            card.setTag("look");
            card.setBackground(null);
            card.setPadding(Ui.dp(this, 16), Ui.dp(this, 15), Ui.dp(this, 16), Ui.dp(this, 6));
        }
        card.addView(Ui.text(this, L.t("Tema modu", "Theme mode"), soft ? 15 : 13, Ui.TEXT, true));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Ui.round(this, Ui.PANEL, soft ? 13 : 8));
        int sp = Ui.dp(this, soft ? 4 : 3);
        seg.setPadding(sp, sp, sp, sp);
        String[] names = { L.t("Qaranlıq", "Dark"), L.t("Tünd-boz", "Dim"), L.t("Açıq", "Light") };
        for (int i = 0; i < names.length; i++) {
            final int mi = i;
            boolean on = Ui.themeMode == i;
            TextView t = Ui.text(this, names[i], soft ? 13.5f : 11.5f, !on ? Ui.MUTED : soft ? Ui.ACCENT_TEXT : Ui.ACCENT_DARK, on);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
            if (soft) {
                t.setPadding(Ui.dp(this, 4), Ui.dp(this, 9), Ui.dp(this, 4), Ui.dp(this, 9));
                if (on) Ui.lift(t, 2).setBackground(Ui.round(this, Ui.CARD, 10));
            } else if (on) t.setBackground(Ui.round(this, Ui.ACCENT, 6));
            t.setOnClickListener(v -> {
                if (Ui.themeMode == mi) return;
                HostPrefs.setThemeMode(this, mi);
                applyThemeChange();
            });
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(this, 8);
        card.addView(seg, sl);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, 8);
        card.setLayoutParams(lp);
        return card;
    }

    private View accentCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.card(this, Ui.CARD, 12, Ui.BORDER));
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        boolean soft = Ui.soft();
        if (soft) {
            card.setTag("look");
            card.setBackground(null);
            card.setPadding(Ui.dp(this, 16), Ui.dp(this, 9), Ui.dp(this, 13), Ui.dp(this, 14));
        }
        card.addView(Ui.text(this, L.t("Vurğu rəngi", "Accent colour"), soft ? 15 : 13, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        int d = Ui.dp(this, soft ? 29 : 22);
        for (int i = 0; i < Ui.accentCount(); i++) {
            final int ai = i;
            int col = Ui.accentOf(i);
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(col);
            if (soft) {                                  // a ring with a gap around the chosen one
                GradientDrawable ring = new GradientDrawable();
                ring.setShape(GradientDrawable.OVAL);
                ring.setColor(0);
                if (Ui.accentIndex == i) ring.setStroke(Ui.dp(this, 2), Ui.TEXT);
                int in = Ui.dp(this, 4);
                dot.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{ring,
                        new android.graphics.drawable.InsetDrawable(g, in, in, in, in)}));
            } else {
                if (Ui.accentIndex == i) g.setStroke(Ui.dp(this, 2), Ui.TEXT);
                dot.setBackground(g);
            }
            dot.setOnClickListener(v -> {
                if (Ui.accentIndex == ai) return;
                HostPrefs.setThemeAccent(this, ai);
                applyThemeChange();
            });
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(d, d);
            dl.leftMargin = Ui.dp(this, soft ? 2 : 6);
            dots.addView(dot, dl);
        }
        card.addView(dots);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, 8);
        card.setLayoutParams(lp);
        return card;
    }

    // ---- main-screen compact widgets (match the concept video) ----
    /** Text that stands directly on the globe: a soft halo in the background colour keeps it readable. */
    private TextView overGlobe(TextView t) {
        t.setShadowLayer(Ui.dp(this, 5), 0, 0, Ui.BG);
        return t;
    }

    private View chip(String s, Runnable onClick) {
        if (Ui.soft()) {                                     // the sign in front of the text becomes a line icon
            TextView t = Ui.text(this, s.substring(2), 13.5f, Ui.ACCENT_TEXT, true);
            t.setCompoundDrawables(new SoftIcon(this, s.startsWith("▦") ? "qr" : "copy", 18, Ui.ACCENT_TEXT), null, null, null);
            t.setCompoundDrawablePadding(Ui.dp(this, 7));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(Ui.dp(this, 13), Ui.dp(this, 10), Ui.dp(this, 15), Ui.dp(this, 10));
            t.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x1A1A2F50), Ui.round(this, Ui.CARD, 13), null));
            t.setOnClickListener(v -> onClick.run());
            t.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
            return Ui.lift(t, 2);
        }
        TextView t = Ui.text(this, s, 11, Ui.TEXT, true);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
        t.setBackground(world.glass(Ui.CARD, 8, Ui.BORDER));
        t.setOnClickListener(v -> onClick.run());
        t.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        return t;
    }

    private FrameLayout makeToggle(boolean on) {
        FrameLayout t = new FrameLayout(this);
        t.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, Ui.soft() ? 52 : 46), Ui.dp(this, Ui.soft() ? 30 : 26)));
        View knob = new View(this);
        GradientDrawable kg = new GradientDrawable();
        kg.setShape(GradientDrawable.OVAL);
        kg.setColor(0xFFFFFFFF);
        knob.setBackground(kg);
        int kd = Ui.dp(this, Ui.soft() ? 24 : 20);
        FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(kd, kd);
        kp.gravity = Gravity.CENTER_VERTICAL;
        kp.leftMargin = Ui.dp(this, 3);
        kp.rightMargin = Ui.dp(this, 3);
        t.addView(knob, kp);
        setToggle(t, on);
        return t;
    }

    private void setToggle(FrameLayout t, boolean on) {
        GradientDrawable tg = new GradientDrawable();
        tg.setShape(GradientDrawable.RECTANGLE);
        tg.setCornerRadius(Ui.dp(this, 15));
        tg.setColor(on ? Ui.ACCENT : Ui.soft() ? 0xFF8A97AA : 0xFF39413C);
        t.setBackground(tg);
        View knob = t.getChildAt(0);
        FrameLayout.LayoutParams kp = (FrameLayout.LayoutParams) knob.getLayoutParams();
        kp.gravity = (on ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        knob.setLayoutParams(kp);
    }

    private View permissionRow(String title, TextView sub, FrameLayout toggle, Runnable onTap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(world.glass(Ui.CARD, 12, Ui.BORDER));
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        boolean soft = Ui.soft();
        if (soft) {
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
            row.addView(iconAtLeft("shield"));
            Ui.lift(row, 3);
        }
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.VERTICAL);
        tb.addView(Ui.text(this, title, soft ? 15.5f : 13, Ui.TEXT, true));
        if (sub != null) tb.addView(sub);
        row.addView(tb, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(toggle);
        row.setOnClickListener(v -> onTap.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, 6);
        row.setLayoutParams(lp);
        return row;
    }

    private void copyAddress() {
        String id = Relay.myId(this);                    // what the card shows (the local IP only if there is no ID)
        List<String> ips = id.isEmpty() ? localIps() : java.util.Collections.singletonList(id);
        if (ips.isEmpty()) { toast(L.t("İnternet yoxdur", "No internet")); return; }
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("ip", ips.get(0)));
        toast(L.t("Ünvan kopyalandı", "Address copied"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (world != null) world.wake();
        pool = Executors.newFixedThreadPool(4);
        refresh();
        ui.removeCallbacks(askTop);
        ui.postDelayed(askTop, 600);
        ui.post(hostTicker);
        ui.removeCallbacks(cardTicker);
        ui.postDelayed(cardTicker, 1500);                // first re-probe soon (clears "busy" left after returning from a session)
        ui.postDelayed(this::pushClipboardToController, 400);
        resumed = true;
        ui.removeCallbacks(trustCheck);
        ui.postDelayed(trustCheck, 1200);
        if (pendingAutoStart) {                  // opened from the boot notification → start sharing
            pendingAutoStart = false;
            if (!HostService.running) ui.postDelayed(this::toggleSharing, 300);
        }
        if (!wizardShown && !SetupActivity.allReady(this)
                && Prefs.app(this).getBoolean("wizard_auto", true)) {
            wizardShown = true;
            Prefs.app(this).edit().putBoolean("wizard_auto", false).apply();
            ui.postDelayed(() -> startActivity(new Intent(this, SetupActivity.class)), 500);
        }
    }

    /** Android 10+ only allows reading the clipboard when the app is in the foreground. */
    private void pushClipboardToController() {
        if (HostService.activeClient == null) return;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            android.content.ClipData c = cm.getPrimaryClip();
            if (c != null && c.getItemCount() > 0) {
                CharSequence t = c.getItemAt(0).coerceToText(this);
                if (t != null && HostService.shareText(t.toString(), false))
                    toast(L.t("Kopyalanan mətn qarşı cihaza göndərildi", "Copied text sent to the other device"));
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ accept rules / files / QR
    /** "Change password": the mode stays; from "ask" it becomes password + Allow. */
    private void askNewPassword() {
        askNewPassword(HostPrefs.MODE_PASSWORD.equals(HostPrefs.mode(this)) ? HostPrefs.MODE_PASSWORD : HostPrefs.MODE_BOTH);
    }

    private void askNewPassword(String mode) {
        final boolean only = HostPrefs.MODE_PASSWORD.equals(mode);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        EditText a = Ui.input(this, L.t("Yeni şifrə (ən azı 8 simvol)", "New password (at least 8 characters)"));
        a.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText b = Ui.input(this, L.t("Təkrar", "Repeat"));
        b.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(a, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = Ui.dp(this, 8);
        box.addView(b, bl);
        TextView note = Ui.text(this, !only
                ? L.t("Şifrəni yazan cihaz dərhal qoşulmur: bu telefon səndən icazə soruşur. Orada \"Bu cihaza etibar et\" seçsən, "
                        + "həmin cihaz növbəti dəfə şifrəsiz və icazəsiz qoşulur.",
                        "A device that types the password isn't connected at once: this phone asks you first. If you tick \"Trust this device\" "
                        + "there, that device connects without password or approval next time.")
                : L.t("Bu şifrəni yalnız öz kompüterinə yaz. Şifrəni bilən cihaz telefonda "
                + "\"İcazə ver\" gözləmədən qoşulur (paylaşım açıq olanda).",
                "Enter this password only on your own computer. A device that knows it connects without waiting for "
                + "\"Allow\" (while sharing is on)."), 12, Ui.MUTED, false);
        note.setPadding(0, Ui.dp(this, 8), 0, 0);
        TextView err = Ui.text(this, "", 13, Ui.themeMode == 2 ? Ui.DANGER : 0xFFFF6B6B, true);
        err.setPadding(0, Ui.dp(this, 6), 0, 0);
        err.setVisibility(View.GONE);
        box.addView(err);                       // right under the fields: at the bottom the keyboard hid it
        box.addView(note);
        ScrollView boxScroll = new ScrollView(this);
        boxScroll.addView(box);
        // 10.1: a mistake (too short / not the same) is shown INSIDE the window — before, the window closed
        // and everything typed was lost
        AlertDialog dlg = new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Şifrə təyin et", "Set password"))
                .setView(boxScroll)
                .setPositiveButton(L.t("Yadda saxla", "Save"), null)
                .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                .create();
        Runnable save = () -> {
            String x = a.getText().toString(), y = b.getText().toString();
            String problem = x.length() < 8 ? L.t("Şifrə ən azı 8 simvol olmalıdır", "Password must be at least 8 characters")
                    : !x.equals(y) ? L.t("Şifrələr eyni deyil", "Passwords don't match") : null;
            if (problem != null) {
                err.setText(problem);
                err.setVisibility(View.VISIBLE);
                (x.length() < 8 ? a : b).requestFocus();
                return;
            }
            dlg.dismiss();
            toast(L.t("Saxlanılır…", "Saving…"));
            new Thread(() -> {
                try {
                    HostPrefs.setPassword(this, x);
                    HostPrefs.setMode(this, mode);
                    HostService.modeChanged();
                    ui.post(() -> {
                        refreshHost();
                        toast(only ? L.t("Şifrə saxlandı — qəbul: yalnız şifrə", "Password saved — mode: password only")
                                : L.t("Şifrə saxlandı — qəbul: şifrə + icazə", "Password saved — mode: password + Allow"));
                        askForgetTrusted();
                    });
                } catch (Exception e) {
                    ui.post(() -> toast(L.t("Xəta: ", "Error: ") + e.getMessage()));
                }
            }).start();
        };
        a.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        b.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        b.setOnEditorActionListener((v, id, ev) -> {
            save.run();
            return true;
        });
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> save.run()));
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg.show();
        a.requestFocus();
    }

    /** A new password alone doesn't stop devices that are trusted: they connect without it. */
    private void askForgetTrusted() {
        Trust.Store st = HostPrefs.trustStore(this);
        if (isFinishing() || isDestroyed() || !HostPrefs.trustEnabled(this) || st.count() == 0) return;
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Etibarlı cihazlar", "Trusted devices"))
                .setMessage(L.t("Etibarlı cihazlar yeni şifrəni bilmədən də qoşulur. Onları da silək?",
                        "Trusted devices connect without knowing the new password. Remove them too?"))
                .setPositiveButton(L.t("Hamısını sil", "Remove all"), (d, w) -> {
                    st.clear();
                    HostService.trustRemoved(null);
                    refreshHost();
                })
                .setNegativeButton(L.t("Xeyr", "No"), null)
                .show();
    }

    private void askStorage() {
        requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
    }

    /** The other side sees only Download/port2port: what it should get is chosen here and copied there. */
    private void pickFiles() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_FILES);
        } catch (Exception e) {
            toast(L.t("Fayl seçicisi açılmadı", "Couldn't open the file picker"));
        }
    }

    private void copyPicked(Intent data) {
        final List<android.net.Uri> l = new java.util.ArrayList<>();
        android.content.ClipData cd = data.getClipData();
        if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) l.add(cd.getItemAt(i).getUri());
        else if (data.getData() != null) l.add(data.getData());
        if (l.isEmpty()) return;
        toast(L.t("Köçürülür…", "Copying…"));
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            int ok = 0;
            for (android.net.Uri u : l) if (PickedFiles.copy(app, u)) ok++;
            final int n = ok;
            ui.post(() -> android.widget.Toast.makeText(app, n == l.size()
                    ? n + L.t(" fayl hazırdır. Kompüterdə port2port qovluğundan götür.", " file(s) ready. Take them from the port2port folder on the computer.")
                    : (l.size() - n) + L.t(" fayl köçürülmədi (yer çatmır və ya oxunmur)", " file(s) couldn't be copied (no space or not readable)"),
                    android.widget.Toast.LENGTH_LONG).show());
        }, "picked").start();
    }

    private void showQr() {
        String ip = Relay.myId(this);
        if (ip.isEmpty() || ip.equals("—")) {
            toast(L.t("İnternet yoxdur", "No internet"));
            return;
        }
        String content = "port2port://" + ip + ":" + Proto.DEFAULT_PORT + "?t=phone";   // 9.2: the scanner knows it is a phone
        android.graphics.Bitmap bmp;
        try {
            bmp = Qr.bitmap(content, Ui.dp(this, 260));
        } catch (Exception e) {
            toast(L.t("QR yaradıla bilmədi", "Couldn't create QR"));
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 8));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageBitmap(bmp);
        box.addView(iv);
        TextView t = Ui.text(this, RelayId.pretty(ip), 20, Ui.TEXT, true);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 10), 0, 0);
        box.addView(t);
        TextView n = Ui.text(this, L.t("O biri telefonda port2port → \"QR kodu oxut\"",
                "On the other phone: port2port → \"Scan QR code\""), 13, Ui.MUTED, false);
        n.setGravity(android.view.Gravity.CENTER);
        box.addView(n);
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setView(box)
                .setPositiveButton(L.t("Bağla", "Close"), null)
                .show();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("autostart", false)) {
            pendingAutoStart = true;
            intent.removeExtra("autostart");
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(trustCheck);
        generation++;
        pool.shutdownNow();
        ui.removeCallbacks(askTop);
        ui.removeCallbacks(hostTicker);
        ui.removeCallbacks(cardTicker);
    }

    // ------------------------------------------------------------ THIS PHONE
    private static final int REQ_PROJECTION = 7, REQ_NOTIF = 8, REQ_STORAGE = 9, REQ_CAMERA = 10, REQ_MIC = 11, REQ_FILES = 12;
    private android.widget.Button wizardBtn;
    private TextView modeSub, soundSub, h264Sub, tlsSub, autoSub, trustSub, langVal, storageSub;
    private ScrollView mainScroll;
    private FrameLayout mainPage;                   // 15.3: globe + mainScroll on top of it
    private WorldView world;
    private final List<WorldView.Glass> glassCards = new java.util.ArrayList<>();   // backgrounds of the device cards (rebuilt in refresh)
    private boolean inSettings;
    private int builtMode, builtAccent;
    private boolean builtEn;
    private boolean wizardShown;
    private boolean pendingAutoStart;
    private TextView myAddr, myAddrNote, shareState;
    private FrameLayout shareSwitch;
    private boolean startAfterNotifPermission;

    private final Runnable askTop = () -> HostService.askAgain(this);
    private final Runnable hostTicker = new Runnable() {
        @Override
        public void run() {
            refreshHost();
            ui.postDelayed(this, 1500);
        }
    };

    // re-probe every device card on a timer so a stale status (e.g. "busy" left over after a session) self-corrects
    private final Runnable cardTicker = new Runnable() {
        @Override
        public void run() {
            if (pool != null) for (Runnable p : cardProbes) p.run();
            ui.postDelayed(this, 3000);
        }
    };

    private void refreshHost() {
        List<String> ips = localIps();
        setIfNew(myAddr, RelayId.pretty(Relay.myId(this)));        // the 9-digit id to share for internet connections
        setIfNew(myAddrNote, L.t("Bu ID-ni qarşı tərəfə de — o, port2port-da yazıb qoşulur.",
                "Tell the other side this ID — they type it into port2port to connect.")
                + (!ips.isEmpty() ? L.t("\nŞəbəkə IP: ", "\nLAN IP: ") + ips.get(0) : ""));
        if (wizardBtn != null) {
            boolean ready = SetupActivity.complete(this);
            setIfNew(wizardBtn, ready ? L.t("✓ Quraşdırma tamamdır", "✓ Setup complete")
                    : L.t("🧭 Quraşdırma sihirbazı (lazımdır)", "🧭 Setup wizard (needed)"));
            if (Ui.soft()) {                                 // white while it is needed, quiet when all is done
                wizardBtn.setBackground(Ui.round(this, ready ? 0x26000000 : Ui.CARD, 13));
                wizardBtn.setTextColor(ready ? 0xFFFFFFFF : Ui.ACCENT_TEXT);
            } else wizardBtn.setBackground(Ui.round(this, ready ? Ui.GREEN : Ui.ACCENT, 8));
        }
        boolean running = HostService.running;
        if (shareSwitch != null) setToggle(shareSwitch, running);
        if (shareState != null) {
            if (running) {
                String c = HostService.activeClient;
                setIfNew(shareState, c != null ? L.t("⚠ ", "⚠ ") + c + L.t(" idarə edir", " is controlling")
                        : L.t("açıqdır — qoşulmaları qəbul edir", "open — accepting connections"));
                shareState.setTextColor(c != null ? Ui.ORANGE_TEXT : Ui.ACCENT_TEXT);
            } else {
                String err = HostService.lastError;
                setIfNew(shareState, err != null ? err : L.t("qoşulmaları qəbul et", "accept connections"));
                shareState.setTextColor(err != null ? (Ui.themeMode == 2 ? Ui.DANGER : Ui.DANGER_TEXT) : Ui.MUTED);
            }
        }
        refreshSettings();      // Accept mode / Sound / Video / Encryption / Auto-start / Trusted are on the Settings page
    }

    /** The page is refreshed every 1.5 s; writing the same text again threw away a selection (copying the ID by hand). */
    private static void setIfNew(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    static List<String> localIps() {
        List<String> out = new java.util.ArrayList<>();
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) out.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void toggleSharing() {
        if (HostService.running) {
            startService(new Intent(this, HostService.class).setAction(HostService.ACT_STOP));
            ui.postDelayed(this::refreshHost, 400);
            return;
        }
        HostService.lastError = null;
        java.util.List<String> need = new java.util.ArrayList<>();
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add("android.permission.POST_NOTIFICATIONS");
        if (AudioCapture.supported() && HostPrefs.audioEnabled(this)
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.RECORD_AUDIO);
        if (!need.isEmpty()) {
            startAfterNotifPermission = true;
            requestPermissions(need.toArray(new String[0]), REQ_NOTIF);
            return;
        }
        askProjection();
    }

    private void askProjection() {
        android.media.projection.MediaProjectionManager mpm =
                (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        toast(L.t("Açılan pəncərədə \"Bütün ekran\" seç və \"Başla\" bas", "In the window, choose \"Entire screen\" and tap \"Start\""));
        Intent capture;
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // Android 14+: disable the "A single app" option — FULL SCREEN only. Otherwise the notification shade,
            // quick settings and other apps don't show on the computer ("single app" is the default on vivo/Samsung).
            capture = mpm.createScreenCaptureIntent(
                    android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            capture = mpm.createScreenCaptureIntent();
        }
        try {
            startActivityForResult(capture, REQ_PROJECTION);
        } catch (android.content.ActivityNotFoundException none) {
            toast(L.t("Bu cihazda ekran paylaşımı yoxdur", "This device has no screen sharing"));
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_NOTIF && startAfterNotifPermission) {
            startAfterNotifPermission = false;
            for (int i = 0; i < perms.length && i < res.length; i++) {
                if (android.Manifest.permission.RECORD_AUDIO.equals(perms[i])
                        && res[i] != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    toast(L.t("Səs icazəsi verilmədi — kompüterdə telefonun səsi eşidilməyəcək",
                            "Audio permission denied — phone sound won't be heard on the computer"));
            }
            askProjection();
        } else if (code == REQ_MIC) {
            HostService.audioSettingChanged();
            refreshSettings();
        } else if (code == REQ_STORAGE) {
            refreshHost();
        } else if (code == REQ_CAMERA) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
                startActivity(new Intent(this, ScanActivity.class));
            else toast(L.t("Kamera icazəsi verilmədi", "Camera permission denied"));
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_FILES && result == RESULT_OK && data != null) copyPicked(data);
        if (code != REQ_PROJECTION) return;
        if (result != RESULT_OK || data == null) {
            toast(L.t("Ekran icazəsi verilmədi", "Screen permission denied"));
            return;
        }
        Intent i = new Intent(this, HostService.class).setAction(HostService.ACT_START)
                .putExtra("code", result).putExtra("data", data);
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        ui.postDelayed(this::refreshHost, 800);
        if (!RemoteInputService.isEnabled(this)) {
            new AlertDialog.Builder(this, Ui.dialogTheme())
                    .setTitle(L.t("İdarə icazəsi bağlıdır", "Control is off"))
                    .setMessage(L.t("Qoşulan ekranı görəcək, amma toxuna bilməyəcək. İdarə üçün Əlçatımlılıq-da "
                            + "\"port2port\"-u aç.",
                            "The other side will see the screen but can't touch it. To allow control, enable "
                            + "\"port2port\" in Accessibility."))
                    .setPositiveButton(L.t("İndi aç", "Open now"), (d, w) -> openAccessibility())
                    .setNegativeButton(L.t("Sonra", "Later"), null)
                    .show();
        }
    }

    /**
     * The wizard knows this phone's brand, the real "restricted settings" state and the right path
     * (and opens App info the way Android still shows "Allow restricted settings"), so go there.
     */
    private void openAccessibility() {
        startActivity(new Intent(this, SetupActivity.class));
    }

    /** Updates come from Google Play. */
    private void openPlay() {
        for (String u : new String[]{"market://details?id=", "https://play.google.com/store/apps/details?id="}) try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u + getPackageName())));
            return;
        } catch (Exception ignored) {
        }
        toast(L.t("Google Play açılmadı", "Couldn't open Google Play"));
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            toast(L.t("Ayarları açmaq olmadı", "Couldn't open settings"));
        }
    }

    // ------------------------------------------------------------ kartlar
    private void refresh() {
        final int gen = ++generation;
        cardProbes.clear();
        cards.removeAllViews();
        for (WorldView.Glass g : glassCards) world.drop(g);
        glassCards.clear();
        List<Devices.Device> list = Devices.load(this);
        if (list.isEmpty()) {
            TextView t = Ui.text(this, L.t("Hələ cihaz yoxdur. Yuxarıda kompüterin və ya telefonun ünvanını yaz və \"Qoşul\" bas.",
                    "No devices yet. Enter the computer's or phone's address above and tap \"Connect\"."),
                    14, Ui.MUTED, false);
            overGlobe(t);
            cards.addView(t);
            return;
        }
        for (Devices.Device d : list) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            final WorldView.Glass cardBg = world.glass(Ui.CARD, 14, Ui.BORDER);   // edge is recolored by status below
            glassCards.add(cardBg);
            card.setBackground(cardBg);
            int p = Ui.dp(this, 14);
            card.setPadding(p, p, p, p);
            TextView dot = Ui.text(this, "●", 22, Ui.GRAY, false);
            dot.setPadding(0, 0, p, 0);
            final boolean soft = Ui.soft();
            final String where = RelayId.isId(d.host) && d.port == Proto.DEFAULT_PORT ? RelayId.pretty(d.host) : d.address();
            final android.widget.ImageView art = soft ? Ui.iconTile(this, "pc", 50, Ui.PANEL, Ui.GRAY) : null;
            final TextView pill = soft ? Ui.text(this, "", 12.5f, Ui.MUTED, true) : null;
            if (soft) {                                      // an icon tile instead of the dot, the state as a coloured label
                ((LinearLayout.LayoutParams) art.getLayoutParams()).rightMargin = Ui.dp(this, 13);
                card.addView(art);
                Ui.lift(card, 3);
                pill.setPadding(Ui.dp(this, 11), Ui.dp(this, 5), Ui.dp(this, 11), Ui.dp(this, 5));
                softState(art, pill, d.type(), "", L.t("  ·  yoxlanılır…", "  ·  checking…").replace("·", "").trim());
            } else card.addView(dot);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView title = Ui.text(this, (soft ? "" : d.type() == 1 ? "📱  " : d.type() == 0 ? "🖥  " : "❔  ") + d.title(), soft ? 16 : 17, Ui.TEXT, true);   // 6.8: saved type
            col.addView(title);
            TextView addr = Ui.text(this, soft ? where : d.address() + L.t("  ·  yoxlanılır…", "  ·  checking…"), 13, Ui.MUTED, false);
            col.addView(addr);
            card.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            Waves waves = new Waves(this);                       // animated "busy" indicator (shown only while busy)
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 18));
            wlp.leftMargin = Ui.dp(this, 6);
            card.addView(waves, wlp);
            if (soft) {
                LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
                pl.leftMargin = Ui.dp(this, 6);
                card.addView(pill, pl);
            }
            card.setOnClickListener(v -> openViewer(d.host, d.port, d.type()));
            card.setOnLongClickListener(v -> {
                deviceMenu(d);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = Ui.dp(this, 10);
            cards.addView(card, lp);

            final java.util.concurrent.atomic.AtomicBoolean asking = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable probe = () -> {
                if (!asking.compareAndSet(false, true)) return;     // the last check is still running — don't pile them up
                pool.execute(() -> {
                String[] st;
                try {
                    st = Proto.probe(d.host, d.port, 2500);
                } finally {
                    asking.set(false);
                }
                ui.post(() -> {
                    if (gen != generation) return;
                    switch (st[0]) {
                        case "online":
                        case "busy": {
                            boolean phone = st.length > 2 && "1".equals(st[2]);
                            String batt = st.length > 3 && !"-1".equals(st[3]) ? "  ·  🔋 " + st[3] + "%" : "";
                            boolean known = st.length > 2;           // old host doesn't send a type — keep the saved one
                            if (known && !soft) title.setText((phone ? "📱  " : "🖥  ") + d.title());
                            if (known && (phone != d.phone || d.kind.isEmpty())) {   // 6.8/6.9: remember the type (correct icon right away next time)
                                d.setPhone(phone);
                                Devices.update(this, d.host, d.port, x -> x.setPhone(phone));
                            }
                            boolean busy = "busy".equals(st[0]);
                            dot.setTextColor(busy ? Ui.ORANGE_TEXT : Ui.ACCENT_TEXT);
                            // 13.9: status-colored card edge, same as the Windows DeviceCard
                            cardBg.setStroke(Math.max(2, Ui.dp(this, 1.6f)), busy ? Ui.ORANGE : Ui.GREEN);
                            addr.setText(d.address() + "  ·  " + (busy ? L.t("məşğuldur", "busy") : L.t("onlayn", "online")) + batt);
                            if (soft) {
                                addr.setText(where + batt.replace(' ', '\u00a0'));
                                softState(art, pill, known ? phone ? 1 : 0 : d.type(), st[0], busy ? L.t("məşğuldur", "busy") : L.t("onlayn", "online"));
                            }
                            waves.setRunning(busy);              // animate waves while the device is being controlled
                            break;
                        }
                        default:
                            dot.setTextColor(Ui.GRAY);
                            cardBg.setStroke(Math.max(1, Ui.dp(this, 1)), Ui.BORDER);
                            addr.setText(d.address() + "  ·  " + L.t("oflayn (", "offline (") + reason(st[1]) + ")");
                            if (soft) {
                                addr.setText(where + "\n" + reason(st[1]));
                                softState(art, pill, d.type(), "offline", L.t("oflayn (", "offline (").replace("(", "").trim());
                            }
                            waves.setRunning(false);
                    }
                });
                });
            };
            probe.run();                       // probe now…
            cardProbes.add(probe);             // …and let the ticker re-probe it (no rebuild → no flicker)
        }
        TextView hint = Ui.text(this, L.t("Karta uzun bas: adını dəyiş, şifrəni unut, sil.",
                "Long-press a card: rename, forget password, delete."), 12, Ui.GRAY, false);
        overGlobe(hint);
        cards.addView(hint);
    }

    /** Light theme: the icon and the label of a device card by its state. */
    private void softState(android.widget.ImageView art, TextView pill, int type, String state, String word) {
        boolean online = "online".equals(state), busy = "busy".equals(state);
        art.setImageDrawable(new SoftIcon(this, type == 1 ? "phone" : type == 0 ? "pc" : "unknown", 28, online || busy ? Ui.ACCENT_TEXT : Ui.GRAY));
        art.setBackground(Ui.round(this, online || busy ? Ui.TILEICON : Ui.PANEL, 15));
        pill.setText(word.isEmpty() ? word : word.substring(0, 1).toUpperCase(new java.util.Locale(L.lang())) + word.substring(1));
        pill.setTextColor(online ? 0xFF0B6B3B : busy ? 0xFF7A4200 : 0xFF4C5A70);
        pill.setBackground(Ui.round(this, online ? 0xFFD8F3E5 : busy ? 0xFFFDEBD3 : Ui.PANEL, 14));
    }

    private String reason(String code) {
        switch (code) {
            case "refused": return L.t("port bağlıdır", "port closed");
            case "unreachable": return L.t("şəbəkə tapılmır", "network unreachable");
            case "old": return L.t("köhnə versiya", "old version");
            case "other": return L.t("başqa proqram", "other app");
            default: return L.t("cavab yoxdur", "no response");
        }
    }

    private void deviceMenu(Devices.Device d) {
        String[] items = {L.t("Adını dəyiş", "Rename"), L.t("Ünvanı dəyiş", "Change address"),
                L.t("Saxlanan şifrəni sil", "Forget saved password"), L.t("Siyahıdan sil", "Remove from list"),
                d.isPhone() ? L.t("🖥  Bu kompüterdir (ikonu dəyiş)", "🖥  This is a computer (change icon)")
                            : L.t("📱  Bu telefondur (ikonu dəyiş)", "📱  This is a phone (change icon)")};
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(d.title())
                .setItems(items, (dlg, which) -> {
                    if (which == 0) {
                        ask(L.t("Ad", "Name"), d.name, txt -> {
                            Devices.update(this, d.host, d.port, x -> x.name = txt.trim());
                            refresh();
                        });
                    } else if (which == 1) {
                        ask(L.t("Ünvan (IP və ya IP:port)", "Address (IP or IP:port)"), d.address(), txt -> {
                            try {
                                Object[] a = Devices.parseAddress(txt);
                                List<Devices.Device> list = Devices.load(this);
                                Devices.Device x = Devices.find(list, d.host, d.port);
                                if (x != null) {
                                    x.host = (String) a[0];
                                    x.port = (Integer) a[1];
                                    x.salt = "";
                                    x.key = "";
                                    Devices.save(this, list);
                                }
                                refresh();
                            } catch (IllegalArgumentException e) {
                                toast(e.getMessage());
                            }
                        });
                    } else if (which == 2) {
                        Devices.update(this, d.host, d.port, x -> {
                            x.salt = "";
                            x.key = "";
                        });
                        toast(L.t("Şifrə silindi", "Password forgotten"));
                    } else if (which == 3) {
                        Devices.remove(this, d.host, d.port);
                        refresh();
                    } else {
                        boolean p = !d.isPhone();                  // 6.9: set the type by hand
                        Devices.update(this, d.host, d.port, x -> x.setPhone(p));
                        refresh();
                    }
                })
                .show();
    }

    interface TextCb {
        void ok(String s);
    }

    private void ask(String title, String value, TextCb cb) {
        EditText e = Ui.input(this, "");
        e.setText(value);
        e.setSelection(e.getText().length());
        LinearLayout box = new LinearLayout(this);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(title)
                .setView(box)
                .setPositiveButton(L.t("Yadda saxla", "Save"), (dlg, w) -> cb.ok(e.getText().toString()))
                .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                .show();
    }

    // ------------------------------------------------------------ connecting
    private void connectTyped() {
        String t = address.getText().toString();
        if (RelayId.isId(t)) {                                  // a 9-digit id → connect through the relay server
            openViewer(RelayId.normalize(t), Proto.DEFAULT_PORT, -1);
            return;
        }
        try {
            Object[] a = Devices.parseAddress(t);
            Devices.Device known = Devices.get(this, (String) a[0], (Integer) a[1]);
            openViewer((String) a[0], (Integer) a[1], known != null ? known.type() : -1);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
        }
    }

    private long lastOpen;

    /** A quick double tap opened the next screen twice; two viewers of one device then kept throwing each other out. */
    private boolean doubleTap() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastOpen < 1000) return true;
        lastOpen = now;
        return false;
    }

    private void openViewer(String host, int port, int type) {
        if (doubleTap()) return;
        Intent i = new Intent(this, ViewerActivity.class);
        i.putExtra("host", host);
        i.putExtra("port", port);
        i.putExtra("type", type);                    // 9.2: 1 phone / 0 computer / -1 unknown (unknown is NOT a computer)
        startActivity(i);
    }

    /** Settings: phone name + 5.6 sound/animation options. */
    private void showSettings() {
        int p = Ui.dp(this, 20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, Ui.dp(this, 8), p, 0);
        box.addView(Ui.text(this, L.t("Bu telefonun adı (qarşı cihazda görünür)",
                "This phone's name (shown on the other device)"), 13, Ui.MUTED, false));
        EditText e = Ui.input(this, "");
        e.setText(Devices.clientName(this));
        e.setSelection(e.getText().length());
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));

        android.widget.CheckBox sounds = Ui.tint(new android.widget.CheckBox(this));
        sounds.setText(L.t("Səslər — \"Nebula\" (açılış, qoşulur, qoşuldu, çıxış, qopdu)", "Sounds — \"Nebula\" (start, connecting, connected, leaving, lost)"));
        sounds.setTextColor(Ui.TEXT);
        sounds.setChecked(Fx.soundsOn(this));
        TextView volLbl = Ui.text(this, "", 13, Ui.MUTED, false);
        android.widget.SeekBar vol = new android.widget.SeekBar(this);
        vol.setMax(100);
        vol.setProgress(Fx.volume(this));
        vol.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT_TEXT));      // it stayed green with every accent
        vol.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT_TEXT));
        volLbl.setText(L.t("Səs səviyyəsi: ", "Volume: ") + vol.getProgress() + "%");
        vol.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar sb, int v, boolean user) {
                volLbl.setText(L.t("Səs səviyyəsi: ", "Volume: ") + v + "%");
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                if (!sounds.isChecked()) return;
                Fx.play(MainActivity.this, Fx.CONNECTED, sb.getProgress());      // a test; saved only with "Save"
            }
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = Ui.dp(this, 12);
        box.addView(sounds, gap);
        LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(-1, -2);
        gap2.topMargin = Ui.dp(this, 6);
        box.addView(volLbl, gap2);
        box.addView(vol, new LinearLayout.LayoutParams(-1, -2));
        TextView note = Ui.text(this, L.t("Bu səslər telefonun zəng səsinin səviyyəsinə tabedir (media səsinə yox). Telefon səssiz rejimdədirsə çalınmır.",
                "These sounds follow the phone's ring volume (not the media volume). Nothing plays when the phone is on silent."), 11, Ui.GRAY, false);
        note.setPadding(0, Ui.dp(this, 4), 0, 0);
        box.addView(note);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Ayarlar", "Settings"))
                .setView(sv)
                .setPositiveButton(L.t("Yadda saxla", "Save"), (dlg, w) -> {
                    Devices.setClientName(this, e.getText().toString());
                    Fx.save(this, sounds.isChecked(), Fx.animOn(this), vol.getProgress());
                    toast(L.t("Yadda saxlandı", "Saved"));
                })
                .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                .show();
    }

    private void showHelp() {
        String msg = L.t("BU TELEFONU İDARƏ ETDİRMƏK (AnyDesk kimi):\n"
                + "• \"Uzaqdan giriş\" düyməsini aç → \"Bütün ekran\" → Başla.\n"
                + "• \"Quraşdırma sihirbazı\" idarə icazəsini açmağa kömək edir (bir dəfəlik).\n"
                + "• Yuxarıdakı ünvanı qarşı tərəfə de. O, kompüterdəki və ya telefondakı "
                + "port2port-da bu ünvanı yazıb qoşulur.\n"
                + "• Bildirişdə \"✓ İcazə ver\" basanda idarə başlayır. Sol klik = toxunuş, sağ klik = Geri, "
                + "təkər = sürüşdürmə, Win düyməsi = Ana ekran, Esc = Geri.\n"
                + "• İstənilən vaxt bildirişdən \"Bağlantını kəs\".\n\n"
                + "BAŞQA CİHAZA QOŞULMAQ:\n"
                + "1) İdarə olunacaq kompüterdə port2port açıq olsun, şifrə təyin edilsin və "
                + "\"Uzaqdan girişə icazə\" yaşıl olsun.\n\n"
                + "2) Kompüterdə görünən ünvanı burada yaz və \"Qoşul\" bas.\n\n"
                + "İDARƏ:\n"
                + "• Toxun = sol klik  (iki dəfə toxun = cüt klik)\n"
                + "• Uzun bas = sağ klik\n"
                + "• Bir barmaqla sürüşdür = sıxıb dartmaq (pəncərə, seçim)\n"
                + "• İki barmaqla yuxarı/aşağı = sürüşdürmə (scroll)\n"
                + "• İki barmaqla aç/yığ = böyüt/kiçilt; böyüdəndə iki barmaq ekranı gəzdirir\n"
                + "• Aşağıdakı ⌨ — klaviatura, \"Düymələr\" — Ctrl, Alt, Win, Esc, F1…\n"
                + "• 📋 — telefondakı kopyalanmış mətni kompüterə göndərir. Kompüterdə kopyalanan "
                + "mətn özü telefona gəlir.",
                "LET OTHERS CONTROL THIS PHONE (like AnyDesk):\n"
                + "• Turn on \"Remote access\" → \"Entire screen\" → Start.\n"
                + "• The \"Setup wizard\" helps you turn on the control permission (once).\n"
                + "• Tell the other side the address above. They type it into port2port on their "
                + "computer or phone and connect.\n"
                + "• When you tap \"✓ Allow\" in the notification, control begins. Left click = tap, right click = Back, "
                + "wheel = scroll, Win key = Home, Esc = Back.\n"
                + "• Disconnect anytime from the notification.\n\n"
                + "CONNECT TO ANOTHER DEVICE:\n"
                + "1) On the computer to be controlled, keep port2port open, set a password and make "
                + "\"Allow remote access\" green.\n\n"
                + "2) Type the address shown on the computer here and tap \"Connect\".\n\n"
                + "CONTROLS:\n"
                + "• Tap = left click (double tap = double click)\n"
                + "• Long press = right click\n"
                + "• Drag with one finger = click-and-drag (window, selection)\n"
                + "• Two fingers up/down = scroll\n"
                + "• Pinch = zoom; while zoomed, two fingers pan the screen\n"
                + "• ⌨ below — keyboard, \"Keys\" — Ctrl, Alt, Win, Esc, F1…\n"
                + "• 📋 — sends the phone's copied text to the computer. Text copied on the computer comes to the phone automatically.");
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Necə işləyir?", "How does it work?"))
                .setMessage(msg)
                .setPositiveButton(L.t("Aydındır", "Got it"), null)
                .show();
    }

    /** D2 card: green icon circle + title + subtitle. */
    // ------------------------------------------------------------ 10.2: trusted devices (this phone as host)
    private String trustSubText() {
        if (!HostPrefs.trustEnabled(this)) return L.t("söndürülüb", "off");
        int n = HostPrefs.trustStore(this).count();
        return n == 0 ? L.t("yoxdur", "none") : String.valueOf(n);
    }

    /** "2 hours ago" in the language of the app (the system's own text comes in the phone's language). */
    private static String ago(long at) {
        long min = Math.max(0, System.currentTimeMillis() - at) / 60_000L;
        if (min < 1) return L.t("indicə", "just now");
        if (min < 60) return L.t("{0} dəq əvvəl", "{0} min ago").replace("{0}", String.valueOf(min));
        if (min < 1440) return L.t("{0} saat əvvəl", "{0} h ago").replace("{0}", String.valueOf(min / 60));
        if (min < 43_200) return L.t("{0} gün əvvəl", "{0} days ago").replace("{0}", String.valueOf(min / 1440));
        return new java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.ROOT).format(new java.util.Date(at));
    }

    private static boolean trustOffered;                     // once per start of the app
    private boolean resumed;
    private final Runnable trustCheck = this::offerTrustCheck;

    /** 16.8: up to 16.7 a visitor who knew the password could put itself on the list of trusted devices. As long as there are such
     *  devices that the owner hasn't seen in the list, say so when the app is opened. */
    private void offerTrustCheck() {
        if (trustOffered || !resumed || isFinishing() || isDestroyed() || !HostPrefs.trustEnabled(this)) return;
        int n = HostPrefs.trustStore(this).unchecked();
        if (n == 0) return;
        if (!hasWindowFocus()) {                              // another message is open (an update, a permission) → after it
            ui.removeCallbacks(trustCheck);
            ui.postDelayed(trustCheck, 1000);
            return;
        }
        trustOffered = true;
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Etibarlı cihazları yoxla", "Check the trusted devices"))
                .setMessage(L.t("{0} cihaz bu telefona şifrəsiz qoşula bilir və köhnə versiyada əlavə olunub. O vaxt qarşı tərəf özünü özü əlavə edə bilərdi — tanımadığını sil.",
                        "{0} device(s) can connect to this phone without the password and were added in an older version. Back then the other side could add itself — remove the ones you don't know.")
                        .replace("{0}", String.valueOf(n)))
                .setPositiveButton(L.t("Siyahıya bax", "Open the list"), (d, w) -> showTrusted())
                .setNegativeButton(L.t("Sonra", "Later"), null)
                .show();
    }

    private void showTrusted() {
        final Trust.Store store = HostPrefs.trustStore(this);
        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, Ui.dp(this, 8), p, Ui.dp(this, 4));
        sc.addView(box);

        TextView info = Ui.text(this, L.t("Etibarlı cihaz bu telefona şifrəsiz qoşulur. Bunu yalnız sən seçirsən: \"İcazə ver\" "
                        + "pəncərəsində \"Bu cihaza etibar et\" işarələ. Qarşı tərəf özünü əlavə edə bilməz. Qəbul rejimi "
                        + "\"Yalnız şifrə\" olanda bu pəncərə çıxmır — etibar etmək üçün \"Şifrə + icazə\" və ya \"Soruş\" seç. Şifrə saxlanmır — hər cihazın öz gizli açarı var.",
                "A trusted device connects to this phone without the password. Only you decide that: "
                        + "tick \"Trust this device\" in the \"Allow\" window. The other side can't add itself. In the accept mode "
                        + "\"Password only\" that window doesn't appear — choose \"Password + Allow\" or \"Ask\" to trust a device. No password is stored — every device has its own secret key."),
                12.5f, Ui.MUTED, false);
        box.addView(info);

        CheckBox en = Ui.tint(new CheckBox(this));
        en.setText(L.t("Etibarlı cihazlara icazə ver", "Allow trusted devices"));
        en.setTextColor(Ui.TEXT);
        en.setChecked(HostPrefs.trustEnabled(this));
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = Ui.dp(this, 10);
        box.addView(en, el);
        CheckBox skip = Ui.tint(new CheckBox(this));
        skip.setText(L.t("\"İcazə ver\" də soruşulmasın", "Don't ask \"Allow\" either"));
        skip.setTextColor(Ui.TEXT);
        skip.setChecked(HostPrefs.trustSkipAsk(this));
        box.addView(skip);

        box.addView(Ui.text(this, L.t("Etibar müddəti (əlavə edildiyi gündən):", "Trust lasts (from the day it was added):"),
                12.5f, Ui.MUTED, false));
        final int[] dayValues = {0, 30, 90};
        android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        rg.setOrientation(android.widget.RadioGroup.VERTICAL);      // with big letters the third one didn't fit in a row
        String[] dayNames = {L.t("müddətsiz", "no expiry"), L.t("30 gün", "30 days"), L.t("90 gün", "90 days")};
        int curDays = HostPrefs.trustDays(this);
        for (int i = 0; i < 3; i++) {
            android.widget.RadioButton rb = Ui.tint(new android.widget.RadioButton(this));
            rb.setId(1000 + i);
            rb.setText(dayNames[i]);
            rb.setTextColor(Ui.TEXT);
            rg.addView(rb);
            if (dayValues[i] == curDays) rb.setChecked(true);
        }
        if (rg.getCheckedRadioButtonId() == -1) rg.check(1000);
        box.addView(rg);

        TextView lh = Ui.text(this, L.t("Siyahı:", "List:"), 12.5f, Ui.MUTED, true);
        lh.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        box.addView(lh);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);

        final java.util.Set<String> seen = new java.util.HashSet<>();      // the devices this window has shown
        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            list.removeAllViews();
            List<Trust.Device> items = store.list();
            for (Trust.Device d : items) seen.add(d.id);
            int days = HostPrefs.trustDays(this);
            if (items.isEmpty()) {
                list.addView(Ui.text(this, L.t("Hələ etibarlı cihaz yoxdur.", "No trusted devices yet."), 13, Ui.MUTED, false));
            }
            for (Trust.Device d : items) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(Ui.card(this, Ui.CARD, 10, Ui.BORDER));
                int rp = Ui.dp(this, 10);
                row.setPadding(rp, rp, rp, rp);
                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.addView(Ui.text(this, ("phone".equals(d.kind) ? "📱  " : "🖥  ") + d.name, 14, Ui.TEXT, true));
                String exp;
                if (Trust.Store.expired(d, days)) exp = L.t("müddəti bitib", "expired");
                else if (days > 0) {
                    long left = Math.max(1, (d.added + days * 86_400_000L - System.currentTimeMillis() + 86_399_999L) / 86_400_000L);
                    exp = L.t("{0} gün qalıb", "{0} days left").replace("{0}", String.valueOf(left));
                } else exp = L.t("müddətsiz", "no expiry");
                String ago = ago(d.last);
                col.setPadding(0, 0, rp, 0);         // the text ran into the button
                col.addView(Ui.text(this, (d.ip.isEmpty() ? "" : d.ip + " · ") + ago + " · " + exp, 11.5f, Ui.MUTED, false));
                if (!d.owner)
                    col.addView(Ui.text(this, L.t("⚠ Köhnə versiyada əlavə olunub — tanımırsansa, sil", "⚠ Added in an older version — remove it if you don't know it"), 11.5f, Ui.ORANGE_TEXT, false));
                row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
                android.widget.Button del = Ui.button(this, L.t("Sil", "Remove"), Ui.ACCENT);
                final String id = d.id, nm = d.name;
                del.setOnClickListener(v -> new AlertDialog.Builder(this, Ui.dialogTheme())
                        .setMessage(L.t("\"{0}\" etibarlı cihazlardan silinsin? Növbəti dəfə şifrə soruşulacaq.",
                                "Remove \"{0}\" from the trusted devices? It will be asked for the password next time.").replace("{0}", nm))
                        .setPositiveButton(L.t("Sil", "Remove"), (dd, w) -> {
                            store.remove(id);
                            HostService.trustRemoved(id);
                            fill[0].run();
                            refreshHost();
                        })
                        .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                        .show());
                row.addView(del, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.bottomMargin = Ui.dp(this, 6);
                list.addView(row, rl);
            }
        };
        fill[0].run();

        Runnable syncEnabled = () -> {
            skip.setEnabled(en.isChecked());
            for (int i = 0; i < rg.getChildCount(); i++) rg.getChildAt(i).setEnabled(en.isChecked());
        };
        syncEnabled.run();
        en.setOnCheckedChangeListener((b, on) -> {
            HostPrefs.setTrustEnabled(this, on);
            if (!on) HostService.trustRemoved(null);      // like "Remove": a trusted device that is connected now goes too
            syncEnabled.run();
            refreshHost();
        });
        skip.setOnCheckedChangeListener((b, on) -> HostPrefs.setTrustSkipAsk(this, on));
        rg.setOnCheckedChangeListener((g, checkedId) -> {
            int i = checkedId - 1000;
            if (i >= 0 && i < 3) HostPrefs.setTrustDays(this, dayValues[i]);
            fill[0].run();
        });

        // a device added while this window is open (someone just connected) shows up at once
        store.onChange = () -> ui.post(() -> {
            fill[0].run();
            refreshHost();
        });
        AlertDialog dlg = new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Etibarlı cihazlar", "Trusted devices"))
                .setView(sc)
                .setPositiveButton(L.t("Bağla", "Close"), null)
                .setNeutralButton(L.t("Hamısını sil", "Remove all"), null)
                .create();
        dlg.setOnDismissListener(d -> {
            store.onChange = null;
            store.keep(seen);                              // looked at and not removed
        });
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (store.count() == 0) return;
            new AlertDialog.Builder(this, Ui.dialogTheme())
                    .setMessage(L.t("Bütün etibarlı cihazlar silinsin? Hamısı yenə şifrə soruşacaq.",
                            "Remove all trusted devices? All of them will be asked for the password again."))
                    .setPositiveButton(L.t("Hamısını sil", "Remove all"), (dd, w) -> {
                        store.clear();
                        HostService.trustRemoved(null);
                        fill[0].run();
                        refreshHost();
                    })
                    .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                    .show();
        }));
        dlg.show();
    }

    private LinearLayout tile(String emoji, String title, TextView sub, Runnable onClick) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.card(this, Ui.CARD, 14, Ui.BORDER));
        int p = Ui.dp(this, 10);
        card.setPadding(p, p, p, p);
        TextView ic = Ui.text(this, emoji, 15, Ui.TEXT, false);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.card(this, Ui.TILEICON, 18, Ui.ACCENT_LINE));
        int d = Ui.dp(this, 36);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(d, d);
        il.rightMargin = Ui.dp(this, 10);
        card.addView(ic, il);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Ui.text(this, title, 12.5f, Ui.TEXT, true));
        if (sub != null) col.addView(sub);
        card.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
