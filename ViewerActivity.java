package az.samir.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Remote screen window. */
public class ViewerActivity extends Activity implements RemoteView.Host, Proto.Listener {
    private static final int DLG = MainActivity.DIALOG_THEME;
    private final String[][] QUALITY = {
            {"auto", L.t("Avtomatik (tövsiyə olunur)", "Automatic (recommended)")}, {"low", L.t("Aşağı (zəif internet)", "Low (weak internet)")},
            {"medium", L.t("Orta", "Medium")}, {"high", L.t("Yüksək", "High")}, {"max", L.t("Maksimum", "Maximum")}};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private String host;
    private int port;
    private volatile Proto proto;
    private volatile boolean finishing;
    private boolean userClosed;

    private RemoteView view;
    private TextView status, waitText, qualityDot;
    private int autoRetries;
    private View waitBox, keysRow, phoneRow;
    private BeamView beam;
    private Button soundBtn;
    private boolean soundOn = true;
    private AudioOut audioOut;
    private final Set<String> sticky = new LinkedHashSet<>();
    private final List<Button> modButtons = new ArrayList<>();
    private String lastClipFromPc = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);
        host = getIntent().getStringExtra("host");
        port = getIntent().getIntExtra("port", Proto.DEFAULT_PORT);
        int type = getIntent().getIntExtra("type", getIntent().getBooleanExtra("phone", false) ? 1 : -1);
        lastInfoPhone = type == 1;                       // 6.8: saved type — beam/texts correct from the start
        typeKnown = type >= 0;                           // 9.2: unknown ≠ computer (the "S24 shown as a PC" bug)
        Proto.remotePhone = lastInfoPhone;
        Proto.remoteKnown = typeKnown;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        connect(true);
    }

    // ------------------------------------------------------------ view
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        FrameLayout stage = new FrameLayout(this);
        view = new RemoteView(this);
        view.setHost(this);
        view.setRemotePhone(lastInfoPhone);              // 6.8
        stage.addView(view, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout statusBar = new LinearLayout(this);
        statusBar.setGravity(Gravity.CENTER_VERTICAL);
        statusBar.setBackgroundColor(0x88000000);
        statusBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2));
        qualityDot = Ui.text(this, "●", 12, Ui.GRAY, true);
        qualityDot.setPadding(0, 0, Ui.dp(this, 5), 0);
        statusBar.addView(qualityDot);
        status = Ui.text(this, "", 11, Color.WHITE, false);
        statusBar.addView(status);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        stage.addView(statusBar, sp);

        LinearLayout wb = new LinearLayout(this);
        wb.setOrientation(LinearLayout.VERTICAL);
        wb.setGravity(Gravity.CENTER);
        beam = new BeamView(this);                       // 5.6: beam animation (instead of a ProgressBar)
        beam.setDevices(true, lastInfoPhone, !typeKnown);   // 6.8/9.2: 📱→📱 for phones, 📱→? while the type is unknown
        wb.addView(beam, new LinearLayout.LayoutParams(-1, Ui.dp(this, 120)));
        waitText = Ui.text(this, host + L.t(" — qoşulur…", " — connecting…"), 15, Ui.TEXT, false);
        waitText.setGravity(Gravity.CENTER);
        waitText.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), 0);
        wb.addView(waitText);
        waitBox = wb;
        stage.addView(wb, new FrameLayout.LayoutParams(-1, -1));

        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        // row of special keys (hidden)
        LinearLayout keys = row();
        for (String[] m : new String[][]{{"Ctrl", "ctrl_l"}, {"Alt", "alt_l"}, {"Shift", "shift"}, {"Win", "cmd"}}) {
            Button bt = small(m[0], () -> toggleSticky(m[1]));
            bt.setTag(m[1]);
            modButtons.add(bt);
            keys.addView(bt);
        }
        String[][] plain = {{"Esc", "esc"}, {"Tab", "tab"}, {"Enter", "enter"}, {"⌫", "backspace"}, {"Del", "delete"},
                {"←", "left"}, {"↑", "up"}, {"↓", "down"}, {"→", "right"}, {"Home", "home"}, {"End", "end"},
                {"PgUp", "page_up"}, {"PgDn", "page_down"}, {"PrtSc", "print_screen"}};
        for (String[] k : plain) keys.addView(small(k[0], () -> key(k[1], null)));
        for (int i = 1; i <= 12; i++) {
            final String f = "f" + i;
            keys.addView(small("F" + i, () -> key(f, null)));
        }
        keys.addView(small("Alt+Tab", () -> combo("alt_l", "tab")));
        keys.addView(small("Win+D", () -> comboCh("cmd", "d")));
        keys.addView(small("Ctrl+C", () -> comboCh("ctrl_l", "c")));
        keys.addView(small("Ctrl+V", () -> comboCh("ctrl_l", "v")));
        keys.addView(small("Ctrl+Z", () -> comboCh("ctrl_l", "z")));
        keysRow = wrap(keys);
        keysRow.setVisibility(View.GONE);
        root.addView(keysRow);

        // phone buttons (visible if the remote is a phone)
        LinearLayout ph = row();
        String[][] pk = {{L.t("☀ Ekranı yandır", "☀ Wake screen"), "wake"}, {L.t("◀ Geri", "◀ Back"), "back"}, {L.t("⬤ Ana ekran", "⬤ Home"), "home"},
                {L.t("▢ Son tətbiqlər", "▢ Recents"), "recents"}, {L.t("🔔 Bildirişlər", "🔔 Notifications"), "notifications"}, {"🔉", "vol_down"},
                {"🔊", "vol_up"}, {L.t("🔒 Kilidlə", "🔒 Lock"), "lock"}, {L.t("📸 Ekran şəkli", "📸 Screenshot"), "screenshot"},
                {L.t("⏻ Söndür menyusu", "⏻ Power menu"), "power"}};
        for (String[] k : pk) ph.addView(small(k[0], () -> sendEvent(Json.obj("t", "phone", "a", k[1]))));
        soundBtn = small(L.t("🔈 Səs: açıq", "🔈 Sound: on"), this::toggleSound);
        ph.addView(soundBtn);
        phoneRow = wrap(ph);
        phoneRow.setVisibility(View.GONE);
        root.addView(phoneRow);

        // main bottom bar — buttons are reorderable (hold 2s → drag)
        rootLayout = root;
        view.setTouchpad(getSharedPreferences("samir_remote", MODE_PRIVATE).getBoolean("touchpad", false));
        barRow = row();
        barScroll = (HorizontalScrollView) wrap(barRow);
        buildBar();
        root.addView(barScroll);

        setContentView(root);
    }

    // ------------------------------------------------------------ reorderable bottom bar
    private LinearLayout rootLayout;
    private HorizontalScrollView barScroll;
    private LinearLayout barRow;
    private static final String[] BAR_DEFAULT = {"kb", "tp", "keys", "clip", "task", "qual", "mon", "fit", "close"};

    private Button makeBarBtn(String key) {
        switch (key) {
            case "kb":   return small(L.t("⌨ Klaviatura", "⌨ Keyboard"), this::toggleKeyboard);
            case "tp":   tpBtn = small("", this::toggleTouchpad); return tpBtn;   // dynamic text/visibility
            case "keys": return small(L.t("Düymələr", "Keys"), () ->
                    keysRow.setVisibility(keysRow.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
            case "clip": return small(L.t("📋 Mətni göndər", "📋 Send text"), this::pushClipboard);
            case "task": return small(L.t("Tapşırıq meneceri", "Task Manager"), this::taskManager);
            case "qual": return small(L.t("Keyfiyyət", "Quality"), this::chooseQuality);
            case "mon":  return small("Monitor", this::chooseMonitor);
            case "fit":  return small(L.t("⤢ Sığdır", "⤢ Fit"), () -> view.resetView());
            case "close": default: {
                Button c = small(L.t("✕ Bağla", "✕ Close"), this::askClose);
                c.setBackground(Ui.round(this, Ui.ACCENT, 6));
                return c;
            }
        }
    }

    private List<String> loadBarOrder() {
        List<String> def = Arrays.asList(BAR_DEFAULT);
        List<String> out = new ArrayList<>();
        String s = getSharedPreferences("samir_remote", MODE_PRIVATE).getString("bar_order", "");
        if (!s.isEmpty())
            for (String k : s.split(","))
                if (def.contains(k) && !out.contains(k)) out.add(k);   // keep only known keys, no dups
        for (String k : def) if (!out.contains(k)) out.add(k);         // append any new/missing buttons
        return out;
    }

    private void saveBarOrder() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < barRow.getChildCount(); i++) {
            Object tag = barRow.getChildAt(i).getTag();
            if (tag instanceof String) { if (sb.length() > 0) sb.append(','); sb.append(tag); }
        }
        getSharedPreferences("samir_remote", MODE_PRIVATE).edit().putString("bar_order", sb.toString()).apply();
    }

    private void buildBar() {
        barRow.removeAllViews();
        for (String key : loadBarOrder()) {
            Button b = makeBarBtn(key);
            b.setTag(key);
            attachBarTouch(b);
            barRow.addView(b);
        }
        updateTouchpadBtn();     // tpBtn text + hide-for-phone
    }

    // --- hold-2s to enter reorder, then drag to move ---
    private boolean reordering;
    private View reorderHint;
    private final Runnable holdRun = this::enterReorder;
    private float holdDownX, holdDownY;
    private Button dragView;
    private float dragStartRawX, dragExtra;
    private Button pressBtn;          // the button currently under the finger (normal mode)
    private float pressRawX;          // its latest finger X — used to start the drag in place

    private void attachBarTouch(Button b) {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        b.setOnTouchListener((v, e) -> {
            if (reordering) return onReorderTouch(b, e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    holdDownX = e.getRawX(); holdDownY = e.getRawY();
                    pressBtn = b; pressRawX = e.getRawX();
                    ui.removeCallbacks(holdRun);
                    ui.postDelayed(holdRun, 2000);          // 2 seconds
                    break;
                case MotionEvent.ACTION_MOVE:
                    pressRawX = e.getRawX();
                    if (Math.abs(e.getRawX() - holdDownX) > slop || Math.abs(e.getRawY() - holdDownY) > slop)
                        ui.removeCallbacks(holdRun);         // a scroll/scrub, not a hold
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressBtn = null;
                    ui.removeCallbacks(holdRun);
                    break;
            }
            return false;    // let the button click + the scroll view scroll work normally
        });
    }

    private boolean onReorderTouch(Button b, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                barScroll.requestDisallowInterceptTouchEvent(true);
                dragView = b; dragStartRawX = e.getRawX(); dragExtra = 0;
                b.setTranslationZ(Ui.dp(this, 8));
                b.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.95f).setDuration(90).start();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragView != b) return true;
                barScroll.requestDisallowInterceptTouchEvent(true);
                b.setTranslationX((e.getRawX() - dragStartRawX) + dragExtra);
                maybeSwap(b);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragView == b) {
                    b.animate().translationX(0).scaleX(1f).scaleY(1f).alpha(1f).setDuration(120)
                            .withEndAction(() -> b.setTranslationZ(0)).start();
                    dragView = null; dragExtra = 0;
                    saveBarOrder();
                }
                return true;
        }
        return true;
    }

    private int occupied(View v) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        return v.getWidth() + lp.leftMargin + lp.rightMargin;
    }

    private void maybeSwap(Button b) {
        int cur = barRow.indexOfChild(b);
        if (cur < 0 || b.getWidth() == 0) return;
        float center = b.getLeft() + b.getTranslationX() + b.getWidth() / 2f;
        if (cur > 0) {
            View l = barRow.getChildAt(cur - 1);
            if (l.getVisibility() != View.GONE && center < l.getLeft() + l.getWidth() / 2f) {
                int w = occupied(l);
                barRow.removeViewAt(cur);
                barRow.addView(b, cur - 1);
                dragExtra += w;              // b's left drops by w → keep it under the finger
                return;
            }
        }
        if (cur < barRow.getChildCount() - 1) {
            View r = barRow.getChildAt(cur + 1);
            if (r.getVisibility() != View.GONE && center > r.getLeft() + r.getWidth() / 2f) {
                int w = occupied(r);
                barRow.removeViewAt(cur);
                barRow.addView(b, cur + 1);
                dragExtra -= w;
                return;
            }
        }
    }

    private void enterReorder() {
        if (reordering) return;
        reordering = true;
        barRow.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (reorderHint == null) {
            LinearLayout hb = new LinearLayout(this);
            hb.setOrientation(LinearLayout.HORIZONTAL);
            hb.setGravity(Gravity.CENTER_VERTICAL);
            hb.setBackgroundColor(Ui.PANEL);
            hb.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
            TextView t = Ui.text(this, L.t("Düymələri sürüşdürüb düz", "Drag to reorder the buttons"), 12, Ui.MUTED, false);
            hb.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            Button done = small(L.t("✓ Bitti", "✓ Done"), this::exitReorder);
            done.setBackground(Ui.round(this, Ui.ACCENT, 6));
            hb.addView(done);
            reorderHint = hb;
        }
        if (reorderHint.getParent() == null)
            rootLayout.addView(reorderHint, rootLayout.indexOfChild(barScroll));
        barScroll.setBackgroundColor((0x26 << 24) | (Ui.ACCENT & 0xFFFFFF));   // subtle accent tint

        // the finger is still down on a button → start dragging it right away (no need to lift & re-press),
        // and stop the scroll view from stealing the horizontal drag
        barScroll.requestDisallowInterceptTouchEvent(true);
        if (pressBtn != null) {
            dragView = pressBtn;
            dragStartRawX = pressRawX;
            dragExtra = 0;
            dragView.setTranslationZ(Ui.dp(this, 8));
            dragView.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.95f).setDuration(90).start();
        }
    }

    private void exitReorder() {
        if (!reordering) return;
        reordering = false;
        ui.removeCallbacks(holdRun);
        if (reorderHint != null && reorderHint.getParent() != null) rootLayout.removeView(reorderHint);
        barScroll.setBackgroundColor(Ui.PANEL);
        if (dragView != null) {
            dragView.setTranslationX(0); dragView.setTranslationZ(0);
            dragView.setScaleX(1f); dragView.setScaleY(1f); dragView.setAlpha(1f);
            dragView = null; dragExtra = 0;
        }
        saveBarOrder();
    }

    // ------------------------------------------------------------ 7.2: touchpad mode
    private Button tpBtn;

    private void toggleTouchpad() {
        boolean on = !view.isTouchpad();
        view.setTouchpad(on);
        getSharedPreferences("samir_remote", MODE_PRIVATE).edit().putBoolean("touchpad", on).apply();
        updateTouchpadBtn();
        Toast.makeText(this, on
                ? L.t("Touchpad: barmağı sürüşdür — kursor gedir · toxun — klik · iki barmaqla toxun — sağ klik · "
                        + "iki dəfə toxunub saxla — sürüklə",
                        "Touchpad: slide a finger — the cursor moves · tap — click · two-finger tap — right click · "
                        + "double-tap and hold — drag")
                : L.t("Toxunuş rejimi: barmaq toxunduğun yerə klik edir", "Touch mode: your finger clicks where you touch"),
                Toast.LENGTH_LONG).show();
    }

    private void updateTouchpadBtn() {
        if (tpBtn == null) return;
        tpBtn.setText(view.isTouchpad() ? L.t("🖱 Touchpad: açıq", "🖱 Touchpad: on")
                                        : L.t("🖱 Touchpad: bağlı", "🖱 Touchpad: off"));
        tpBtn.setBackground(Ui.round(this, view.isTouchpad() ? Ui.GREEN : Ui.CARD, 6));
        tpBtn.setVisibility(lastInfoPhone ? View.GONE : View.VISIBLE);   // a phone remote: a finger is a finger
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        return r;
    }

    private View wrap(LinearLayout r) {
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setBackgroundColor(Ui.PANEL);
        h.setHorizontalScrollBarEnabled(false);
        h.addView(r);
        return h;
    }

    private Button small(String text, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Ui.TEXT);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        b.setBackground(Ui.round(this, Ui.CARD, 6));
        b.setFocusable(false);                       // keep the keyboard on RemoteView
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    // ------------------------------------------------------------ connecting
    private volatile boolean connecting;         // 5.5: only one connection attempt at a time

    private void connect(boolean useSaved) {
        if (connecting || proto != null) return;     // 5.5: a second parallel connection evicts the old one on the PC → endless drops
        connecting = true;
        waitBox.setVisibility(View.VISIBLE);
        if (autoRetries == 0) {
            waitBox.animate().cancel();
            waitBox.setAlpha(1f);
            waitBox.setBackground(null);
            waitText.setText(host + L.t(" — qoşulur…", " — connecting…"));
            beam.play(BeamView.CONNECTING, null);
        } else if (beam.mode() != BeamView.LOST) {
            beam.play(BeamView.RETRY, null);
        }
        final boolean[] usedSaved = {false};
        final String[] pendingSalt = {null};
        final byte[][] pendingKey = {null};
        final boolean[] remember = {false};
        new Thread(() -> {
            // 10.2: trusted devices — this phone's key; "trusted there" → try without the password first
            final Proto.TrustOpts topts = new Proto.TrustOpts();
            try {
                DeviceKey dk = DeviceKey.get(this);
                if (dk.ok()) topts.me = dk;
            } catch (Throwable ignored) {
            }
            Devices.Device known = Devices.get(this, host, port);
            topts.first = topts.me != null && known != null && known.trusted;
            try {
                Proto p = Proto.connect(host, port, (salt, name) -> {
                    final boolean ph = Proto.remotePhone;      // 6.8: hello arrived — correct icon in the beam
                    ui.post(() -> {
                        if (ph != lastInfoPhone || !typeKnown) { lastInfoPhone = ph; typeKnown = true; beam.setDevices(true, ph); view.setRemotePhone(ph); updateTouchpadBtn(); }
                    });
                    String saltHex = Proto.hex(salt);
                    Devices.Device d = Devices.get(this, host, port);
                    if (useSaved && d != null && saltHex.equals(d.salt) && !d.key.isEmpty()) {
                        usedSaved[0] = true;
                        return Proto.unhex(d.key);
                    }
                    String[] pw = askPassword(name, topts.offered);
                    if (pw == null) return null;
                    topts.request = pw.length > 2 && pw[2] != null;
                    ui.post(() -> waitText.setText(L.t("Şifrə yoxlanılır…", "Checking password…")));
                    byte[] key = Proto.deriveKey(pw[0], salt);
                    pendingSalt[0] = saltHex;
                    pendingKey[0] = key;
                    remember[0] = pw[1] != null;
                    return key;
                }, Devices.clientName(this), () -> ui.post(() -> {
                        boolean ph = Proto.remotePhone;           // 6.8: type known from the hello
                        if (ph != lastInfoPhone || !typeKnown) { lastInfoPhone = ph; typeKnown = true; beam.setDevices(true, ph); view.setRemotePhone(ph); updateTouchpadBtn(); }
                        waitText.setText(ph
                                ? L.t("Qarşı telefonda \"İcazə ver\" basılmasını gözləyirik…\n(30 saniyə)", "Waiting for \"Allow\" on the other phone…\n(30 seconds)")
                                : L.t("Qarşı kompüterdə \"İcazə ver\" basılmasını gözləyirik…\n(30 saniyə)", "Waiting for \"Allow\" on the other computer…\n(30 seconds)"));
                    }), 10_000, true, topts);

                String pcName = Json.text(p.hello.get("name"), "");
                boolean isPhone = Json.bool(p.info.get("phone"));   // 6.8: remember the type
                boolean trustedNow = Json.bool(p.info.get("trusted"));
                Devices.update(this, host, port, d -> {
                    d.setPhone(isPhone);
                    d.trusted = trustedNow;                 // 10.2
                    if (!pcName.isEmpty() && (d.name == null || d.name.isEmpty())) d.name = pcName;
                    d.last = System.currentTimeMillis();
                    if (pendingKey[0] != null) {
                        d.salt = remember[0] ? pendingSalt[0] : "";
                        d.key = remember[0] ? Proto.hex(pendingKey[0]) : "";
                    }
                });
                if (finishing) {
                    connecting = false;
                    p.close();
                    return;
                }
                proto = p;
                connecting = false;
                ui.post(() -> onConnected(p));
                p.loop(listenerFor(p));                 // 5.5: only the closing of THIS connection counts
            } catch (Proto.Cancelled c) {
                connecting = false;
                ui.post(this::finish);
            } catch (Proto.ConnectError e) {
                connecting = false;
                if ("trust_revoked".equals(e.code) && topts.first) {
                    // 10.2: not trusted there any more → forget it and connect the normal way (saved key / password)
                    Devices.update(this, host, port, d -> d.trusted = false);
                    ui.post(() -> connect(true));
                } else if ("bad_pw".equals(e.code) && usedSaved[0]) {
                    Devices.update(this, host, port, d -> {
                        d.salt = "";
                        d.key = "";
                    });
                    ui.post(() -> connect(false));      // the saved password is outdated — ask again
                } else if ("bad_pw".equals(e.code)) {
                    ui.post(() -> {
                        Toast.makeText(this, L.t("Şifrə səhvdir", "Wrong password"), Toast.LENGTH_SHORT).show();
                        connect(false);
                    });
                } else {
                    fail(e.getMessage());
                }
            } catch (Exception e) {
                connecting = false;
                if (autoRetries > 0 && !finishing && !userClosed) {
                    lastCloseReason = Proto.explainRetry(e);
                    lastReasonNetwork = !(e instanceof Proto.ConnectError);
                    lastNoRoute = e instanceof java.net.NoRouteToHostException
                            || e instanceof java.net.UnknownHostException;   // 6.1: retry reason (most likely first)
                    retryOrGiveUp(false);                 // don't break the loop — next attempt
                } else {
                    fail(Proto.explain(e) + "\n\n" + L.t("Texniki: ", "Technical: ") + host + ":" + port
                            + " — " + Proto.shortReason(e));     // 9.2: exact reason, so a screenshot tells us the cause
                }
            }
        }, "connect").start();
    }

    /** Each connection gets its own listener: a late "closed" signal from an old (already replaced)
     *  connection must not make us forget the new one or start another connect (cause of endless drops in 5.4). */
    private Proto.Listener listenerFor(Proto p) {
        return new Proto.Listener() {
            @Override public void onFrame(int fw, int fh, List<Proto.Patch> patches) { ViewerActivity.this.onFrame(fw, fh, patches); }
            @Override public void onStats(Map<String, Object> st) { ViewerActivity.this.onStats(st); }
            @Override public void onResized(Map<String, Object> info) { ViewerActivity.this.onResized(info); }
            @Override public void onClipboard(String text) { ViewerActivity.this.onClipboard(text); }
            @Override public void onAudio(byte[] pkt) { ViewerActivity.this.onAudio(pkt); }
            @Override public void onClosed() {
                if (proto != p) return;                 // old connection — ignore
                lastCloseReason = p.closeReason;
                lastKicked = p.kicked;
                lastReasonNetwork = true;
                ViewerActivity.this.onClosed();
            }
        };
    }

    /** Called from the network thread, waits until the user answers. {password, remember?null} */
    private String[] askPassword(String pcName, boolean canTrust) throws InterruptedException {
        final String[][] result = {null};
        CountDownLatch latch = new CountDownLatch(1);
        ui.post(() -> {
            if (isFinishing()) {
                latch.countDown();
                return;
            }
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = Ui.dp(this, 20);
            box.setPadding(p, Ui.dp(this, 8), p, 0);
            EditText e = Ui.input(this, L.t("Şifrə", "Password"));
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            box.addView(e, new LinearLayout.LayoutParams(-1, -2));
            CheckBox cb = new CheckBox(this);
            cb.setText(L.t("Şifrəni yadda saxla", "Remember password"));
            cb.setTextColor(Ui.TEXT);
            cb.setChecked(true);
            box.addView(cb);
            CheckBox tr = new CheckBox(this);                     // 10.2: trusted devices
            tr.setText(L.t("Bu cihaza etibar etsin (növbəti dəfə şifrəsiz qoşul)",
                    "Trust this device there (connect without a password next time)"));
            tr.setTextColor(Ui.TEXT);
            tr.setChecked(false);
            if (canTrust) box.addView(tr);
            AlertDialog dlg = new AlertDialog.Builder(this, DLG)
                    .setTitle((pcName == null || pcName.isEmpty() ? host : pcName) + L.t(" — şifrə", " — password"))
                    .setView(box)
                    .setPositiveButton(L.t("Qoşul", "Connect"), (d, w) -> {
                        result[0] = new String[]{e.getText().toString(), cb.isChecked() ? "1" : null,
                                canTrust && tr.isChecked() ? "1" : null};
                        latch.countDown();
                    })
                    .setNegativeButton(L.t("Ləğv et", "Cancel"), (d, w) -> latch.countDown())
                    // 10.1: ANY way the dialog goes away (cancel, the screen closing, …) releases the connect thread —
                    // before, it could wait forever and keep the half-open connection
                    .setOnDismissListener(d -> latch.countDown())
                    .create();
            e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            e.setOnEditorActionListener((v, actionId, ev) -> {      // keyboard "✓/Enter" = Connect
                if (e.getText().length() == 0) return true;
                result[0] = new String[]{e.getText().toString(), cb.isChecked() ? "1" : null,
                        canTrust && tr.isChecked() ? "1" : null};
                latch.countDown();
                try { dlg.dismiss(); } catch (Exception ignored) {}
                return true;
            });
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            dlg.show();
            e.requestFocus();
        });
        latch.await();
        return result[0];
    }

    private void onConnected(Proto p) {
        boolean reconnect = autoRetries > 0;
        autoRetries = 0;
        Fx.play(this, Fx.CONNECTED);                      // 5.6
        lastInfoPhone = Json.bool(p.info.get("phone"));
        typeKnown = true;
        Proto.remotePhone = lastInfoPhone;
        Proto.remoteKnown = true;
        view.setRemotePhone(lastInfoPhone);                      // 6.8: a long press on a phone = "press and hold"
        updateTouchpadBtn();
        beam.setDevices(true, lastInfoPhone);                    // 5.8: from the phone (left) to the remote (right)
        beam.setFault(BeamView.FAULT_UNKNOWN);                   // 5.9
        lastNoRoute = false;
        faultNote = "";
        diagId++;
        if (reconnect) {                                  // reconnect — short effect
            beam.play(BeamView.CONNECTED, () -> {
                if (proto == p) waitBox.setVisibility(View.GONE);
            });
        } else {                                          // 5.8: 1.5 s green transition, then the screen opens
            showLinkBackdrop();
            beam.play(BeamView.LINK, () -> {
                if (proto == p) hideLinkBackdrop();
            });
        }
        waitText.setText(L.t("Qoşuldu", "Connected"));
        status.setText(Json.text(p.info.get("name"), host));
        // have the screen sent at the phone's size (saves data); long side in both orientations
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int longSide = Math.max(dm.widthPixels, dm.heightPixels);
        sendEvent(Json.obj("t", "cfg", "view", Arrays.asList(longSide, longSide)));
        if (Json.bool(p.info.get("phone"))) {
            phoneRow.setVisibility(View.VISIBLE);
            if (soundOn) startSound();
        }
        view.requestFocus();
        hideSystemBars();
    }

    // ------------------------------------------------------------ 5.8: green transition backdrop
    private android.animation.ValueAnimator linkAnim;

    private void showLinkBackdrop() {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        g.setColors(new int[]{0xFF0F4A30, 0xFF06281A});
        DisplayMetrics dm = getResources().getDisplayMetrics();
        g.setGradientRadius(Math.max(dm.widthPixels, dm.heightPixels) * 0.6f);
        g.setAlpha(0);
        waitBox.setBackground(g);
        waitBox.setAlpha(1f);
        waitBox.setVisibility(View.VISIBLE);
        if (linkAnim != null) linkAnim.cancel();
        linkAnim = android.animation.ValueAnimator.ofInt(0, 255);
        linkAnim.setDuration(Fx.animOn(this) ? 250 : 0);
        linkAnim.addUpdateListener(a -> g.setAlpha((int) a.getAnimatedValue()));
        linkAnim.start();
    }

    /** 5.8: disconnected — red backdrop (soft red glow in the middle). */
    private void showLostBackdrop() {
        waitBox.animate().cancel();
        if (linkAnim != null) linkAnim.cancel();
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        g.setColors(new int[]{0xFF4A1010, 0xFF1C0606});
        DisplayMetrics dm = getResources().getDisplayMetrics();
        g.setGradientRadius(Math.max(dm.widthPixels, dm.heightPixels) * 0.6f);
        boolean fresh = waitBox.getVisibility() != View.VISIBLE || !(waitBox.getBackground() instanceof
                android.graphics.drawable.GradientDrawable);
        waitBox.setBackground(g);
        waitBox.setAlpha(1f);
        waitBox.setVisibility(View.VISIBLE);
        if (fresh && Fx.animOn(this)) {
            g.setAlpha(0);
            linkAnim = android.animation.ValueAnimator.ofInt(0, 255);
            linkAnim.setDuration(300);
            linkAnim.addUpdateListener(a -> g.setAlpha((int) a.getAnimatedValue()));
            linkAnim.start();
        }
    }

    // ------------------------------------------------------------ 5.9: whose side is the problem on?
    private String lostBase = "";
    private String faultNote = "";
    private int diagId;

    private void setLostText(String base) {
        lostBase = base;
        if (faultNote.isEmpty()) {
            waitText.setText(base);
            return;
        }
        // 6.2: the ⚠ line is yellow and bold — so whose side the problem is on shows at once
        android.text.SpannableString sp = new android.text.SpannableString(base + "\n\n" + faultNote);
        int st = base.length() + 2;
        sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD27A), st, sp.length(), 0);
        sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, sp.length(), 0);
        waitText.setText(sp);
    }

    /** In the background: does this phone have internet? If yes the problem is on the remote, if not it's on this phone. */
    private void diagnose(boolean kicked) {
        final int id = ++diagId;
        new Thread(() -> {
            boolean ok = kicked || (!lastNoRoute && internetOk());
            ui.post(() -> {
                if (id != diagId || isFinishing() || proto != null) return;
                boolean remotePhone = lastInfoPhone;
                beam.setFault(ok ? BeamView.FAULT_RIGHT : BeamView.FAULT_LEFT);
                if (kicked) faultNote = "";
                else if (!ok) faultNote = L.t("⚠ Problem bu telefondadır: internet bağlantısı yoxdur.",
                        "⚠ The problem is on this phone: no internet connection.");
                else if (!typeKnown) faultNote = L.t("⚠ Problem qarşı cihazdadır və ya ünvan səhvdir: orada SamirBeam paylaşımı açıq deyil və ya ünvan fərqlidir.",
                        "⚠ The problem is on the other device or the address is wrong: SamirBeam sharing isn't on there or the address is different.");
                else if (remotePhone) faultNote = L.t("⚠ Problem qarşı telefondadır: ekran kilidlənib və ya ekran paylaşımı dayandı, internet kəsilib, SamirBeam bağlanıb.",
                        "⚠ The problem is on the other phone: the screen was locked or screen sharing stopped, the internet dropped, or SamirBeam was closed.");
                else faultNote = L.t("⚠ Problem kompüterdədir: kompüter sönülü və ya yuxudadır, SamirBeam bağlanıb və ya internet kəsilib.",
                        "⚠ The problem is on the computer: it's off or asleep, SamirBeam was closed, or the internet dropped.");
                setLostText(lostBase);
            });
        }, "diagnose").start();
    }

    private static boolean internetOk() {
        String[] hosts = {"1.1.1.1:443", "8.8.8.8:443", "1.1.1.1:53", "9.9.9.9:53"};
        for (String hp : hosts) {
            String[] a = hp.split(":");
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(a[0], Integer.parseInt(a[1])), 1500);
                return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private void hideLinkBackdrop() {
        if (linkAnim != null) linkAnim.cancel();
        waitBox.animate().alpha(0f).setDuration(Fx.animOn(this) ? 300 : 0).withEndAction(() -> {
            waitBox.setVisibility(View.GONE);
            waitBox.setAlpha(1f);
            waitBox.setBackground(null);
        }).start();
    }

    private void fail(String msg) {
        ui.post(() -> {
            if (isFinishing()) return;
            Fx.play(this, Fx.LOST);
            showLostBackdrop();
            beam.play(BeamView.LOST, null);
            setLostText(L.t("Qoşulmaq olmadı", "Couldn't connect"));
            diagnose(false);
            new AlertDialog.Builder(this, DLG)
                    .setTitle(L.t("Qoşulmaq olmadı", "Couldn't connect"))
                    .setMessage(msg)
                    .setPositiveButton(L.t("Yenidən cəhd et", "Try again"), (d, w) -> connect(true))
                    .setNegativeButton(L.t("Geri", "Back"), (d, w) -> finish())
                    .setOnCancelListener(d -> finish())
                    .show();
        });
    }

    // ------------------------------------------------------------ Proto.Listener (network thread)
    @Override
    public void onFrame(int fw, int fh, List<Proto.Patch> patches) {
        view.applyFrame(fw, fh, patches);
    }

    @Override
    public void onStats(Map<String, Object> s) {
        long fps = Math.round(s.get("fps") instanceof Number ? ((Number) s.get("fps")).doubleValue() : 0);
        long kb = Json.num(s.get("kbps"), 0);
        Object rtt = s.get("rtt");
        Object lvl = s.get("lvl");
        StringBuilder t = new StringBuilder();
        Proto p = proto;
        if (p != null && p.info != null) t.append(Json.text(p.info.get("name"), host)).append("  ·  ");
        t.append(fps).append(" kadr/san · ").append(kb).append(" KB/s");
        if (rtt instanceof Number) t.append(L.t(" · gecikmə ", " · latency ")).append(((Number) rtt).longValue()).append(" ms");
        if (lvl instanceof Number) t.append(L.t(" · keyfiyyət ", " · quality ")).append(((Number) lvl).longValue())
                .append("/").append(Json.num(s.get("lvls"), 5));
        if (Json.bool(s.get("overlay_hidden")))          // 6.4: the remote phone's panel is hidden from sharing
            t.append(L.t("  ·  ⚠ Qarşı telefonun yuxarı paneli görünmür (orada Əlçatımlılığı söndürüb yenidən aç)",
                    "  ·  ⚠ The other phone's top panel isn't visible (turn its Accessibility off and on again)"));
        if (Json.bool(s.get("fg_admin")))                // 5.5: an admin window is in the foreground on the PC
            t.append(L.t("  ·  ⚠ Admin pəncərə — idarə olunmur (PC-də Administrator rejimi lazımdır)", "  ·  ⚠ Admin window — can't control (enable Administrator mode on the PC)"));
        final long fpsF = fps;
        final long rttF = rtt instanceof Number ? ((Number) rtt).longValue() : -1;
        ui.post(() -> {
            status.setText(t.toString());
            int col;
            if (rttF < 0) col = Ui.GRAY;
            else if (rttF < 90 && fpsF >= 8) col = Ui.GREEN;
            else if (rttF < 200 && fpsF >= 3) col = Ui.ORANGE;
            else col = Ui.ACCENT;
            qualityDot.setTextColor(col);
        });
    }

    @Override
    public void onResized(Map<String, Object> info) {
        ui.post(() -> view.resetView());
    }

    @Override
    public void onAudio(byte[] pkt) {
        AudioOut a = audioOut;
        if (a != null) a.feed(pkt);
    }

    private void startSound() {
        if (audioOut == null) audioOut = new AudioOut();
        sendEvent(Json.obj("t", "audio", "on", true));
    }

    private void toggleSound() {
        soundOn = !soundOn;
        soundBtn.setText(soundOn ? L.t("🔈 Səs: açıq", "🔈 Sound: on") : L.t("🔇 Səs: bağlı", "🔇 Sound: off"));
        if (soundOn) startSound();
        else {
            sendEvent(Json.obj("t", "audio", "on", false));
            if (audioOut != null) audioOut.close();
            audioOut = null;
        }
    }

    @Override
    public void onClipboard(String text) {
        ui.post(() -> {
            try {
                lastClipFromPc = text;
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("SamirBeam", text));
            } catch (Exception ignored) {
            }
        });
    }

    private static final int MAX_AUTO_RETRY = 15;
    private volatile String lastCloseReason;
    private volatile boolean lastKicked;
    private boolean lastInfoPhone;
    private boolean typeKnown = true;               // 9.2: false until the remote said what it is
    private volatile boolean lastNoRoute;
    private volatile boolean lastReasonNetwork = true;   // 6.2: network reason — not shown separately, the ⚠ line is enough      // 6.1: no network on this phone → the problem is on this phone    // try for ~1 min to cover the lock/unlock gap

    @Override
    public void onClosed() {
        proto = null;
        if (finishing || userClosed) return;
        if (lastKicked) {                                 // 5.6: the remote disconnected on purpose — no auto-reconnect
            lastKicked = false;
            ui.post(() -> {
                if (isFinishing()) return;
                Fx.play(this, Fx.LOST);
                qualityDot.setTextColor(Ui.ORANGE);
                showLostBackdrop();
                beam.play(BeamView.LOST, null);
                setLostText(lastCloseReason != null ? lastCloseReason : L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection."));
                diagnose(true);
                new AlertDialog.Builder(this, DLG)
                        .setTitle(L.t("Bağlantı kəsildi", "Disconnected"))
                        .setMessage(lastCloseReason != null ? lastCloseReason : L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection."))
                        .setPositiveButton(L.t("Yenidən qoşul", "Reconnect"), (d, w) -> {
                            autoRetries = 0;
                            connect(true);
                        })
                        .setNegativeButton(L.t("Geri", "Back"), (d, w) -> finish())
                        .setOnCancelListener(d -> finish())
                        .show();
            });
            return;
        }
        retryOrGiveUp(true);
    }

    /** Automatic reconnect. justLost — the connection just dropped (sound + break animation once). */
    private void retryOrGiveUp(boolean justLost) {
        ui.post(() -> {
            if (isFinishing() || userClosed || proto != null) return;
            if (autoRetries < MAX_AUTO_RETRY) {
                boolean first = autoRetries == 0;
                autoRetries++;
                qualityDot.setTextColor(Ui.ORANGE);
                showLostBackdrop();
                if (justLost && first) {
                    Fx.play(this, Fx.LOST);
                    beam.play(BeamView.LOST, () -> {
                        if (proto == null && !isFinishing()) beam.play(BeamView.RETRY, null);
                    });
                } else if (beam.mode() != BeamView.LOST) {
                    beam.play(BeamView.RETRY, null);
                }
                String why = lastCloseReason;
                setLostText(L.t("Bağlantı qırıldı — avtomatik yenidən qoşulur… (", "Connection lost — reconnecting automatically… (") + autoRetries + "/" + MAX_AUTO_RETRY + ")"
                        + (why != null && !lastReasonNetwork ? "\n" + why : ""));   // 6.2: the network reason is in the ⚠ line
                diagnose(false);
                ui.postDelayed(() -> {
                    if (!isFinishing() && !userClosed) connect(true);
                }, Math.min(5000L, 1200L * autoRetries));
                return;
            }
            Fx.play(this, Fx.LOST);
            showLostBackdrop();
            beam.play(BeamView.LOST, null);
            setLostText(L.t("Bağlantı kəsildi", "Disconnected"));
            diagnose(false);
            new AlertDialog.Builder(this, DLG)
                    .setTitle(L.t("Bağlantı kəsildi", "Disconnected"))
                    .setMessage(!typeKnown
                            ? L.t("Avtomatik yenidən qoşulma alınmadı. Qarşı cihazda paylaşım dayandı və ya internet itdi.", "Automatic reconnect failed. Sharing stopped on the other device or the internet dropped.")
                            : lastInfoPhone
                            ? L.t("Avtomatik yenidən qoşulma alınmadı. Qarşı telefonda paylaşım dayandı və ya internet itdi.", "Automatic reconnect failed. Sharing stopped on the other phone or the internet dropped.")
                            : L.t("Avtomatik yenidən qoşulma alınmadı. Qarşı kompüter bağladı və ya internet itdi.", "Automatic reconnect failed. The other computer closed or the internet dropped."))
                    .setPositiveButton(L.t("Yenidən qoşul", "Reconnect"), (d, w) -> {
                        autoRetries = 0;
                        connect(true);
                    })
                    .setNegativeButton(L.t("Geri", "Back"), (d, w) -> finish())
                    .setOnCancelListener(d -> finish())
                    .show();
        });
    }

    // ------------------------------------------------------------ RemoteView.Host
    private void sendEvent(Map<String, Object> ev) {
        Proto p = proto;
        if (p == null) return;
        try {
            sender.execute(() -> p.event(ev));        // no network on the UI thread
        } catch (Exception ignored) {
        }
    }

    @Override
    public void mouse(String type, String button, float nx, float ny) {
        Map<String, Object> ev = Json.obj("t", type, "x", (double) nx, "y", (double) ny);
        if (button != null) ev.put("b", button);
        if ("down".equals(type)) pressSticky();
        sendEvent(ev);
        if ("up".equals(type)) releaseSticky();
    }

    @Override
    public void scroll(int dy) {
        sendEvent(Json.obj("t", "scroll", "dy", dy));
    }

    @Override
    public void key(String special, String ch) {
        pressSticky();
        Map<String, Object> d = Json.obj("t", "kd");
        Map<String, Object> u = Json.obj("t", "ku");
        if (special != null) {
            d.put("special", special);
            u.put("special", special);
        } else {
            d.put("ch", ch);
            u.put("ch", ch);
        }
        sendEvent(d);
        sendEvent(u);
        releaseSticky();
    }

    @Override
    public void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(30, 120));
            else v.vibrate(30);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ Ctrl/Alt/Shift/Win (sticky)
    private void toggleSticky(String k) {
        if (!sticky.remove(k)) sticky.add(k);
        paintMods();
    }

    private void pressSticky() {
        for (String k : sticky) sendEvent(Json.obj("t", "kd", "special", k));
    }

    private void releaseSticky() {
        if (sticky.isEmpty()) return;
        List<String> ks = new ArrayList<>(sticky);
        for (int i = ks.size() - 1; i >= 0; i--) sendEvent(Json.obj("t", "ku", "special", ks.get(i)));
        sticky.clear();
        ui.post(this::paintMods);
    }

    private void paintMods() {
        for (Button b : modButtons) {
            boolean on = sticky.contains((String) b.getTag());
            b.setBackground(Ui.round(this, on ? Ui.ACCENT : Ui.CARD, 6));
        }
    }

    private void combo(String mod, String special) {
        sendEvent(Json.obj("t", "kd", "special", mod));
        sendEvent(Json.obj("t", "kd", "special", special));
        sendEvent(Json.obj("t", "ku", "special", special));
        sendEvent(Json.obj("t", "ku", "special", mod));
    }

    private void comboCh(String mod, String ch) {
        sendEvent(Json.obj("t", "kd", "special", mod));
        sendEvent(Json.obj("t", "kd", "ch", ch));
        sendEvent(Json.obj("t", "ku", "ch", ch));
        sendEvent(Json.obj("t", "ku", "special", mod));
    }

    /** Ctrl+Shift+Esc (Windows doesn't accept Ctrl+Alt+Del from programs).
     *  5.5: asks first so it isn't pressed by accident, and explains the admin issue. */
    private void taskManager() {
        new AlertDialog.Builder(this, DLG)
                .setTitle(L.t("Tapşırıq meneceri (Task Manager)", "Task Manager"))
                .setMessage(L.t("Task Manager kompüterdə ADMİN hüququ ilə açılır. SamirBeam kompüterdə adi rejimdə "
                        + "işləyirsə, onu görəcəksən, amma klikləyə bilməyəcəksən (Windows qadağası).\n\n"
                        + "İdarə etmək üçün kompüterdə Administrator rejimi açıq olmalıdır: SamirBeam qurulanda "
                        + "\"Administrator rejimi\" seçimi, və ya SamirBeam → ⚙ Ayarlar → \"Administrator rejimi\" (bir dəfəlik).\n\n"
                        + "Açım?",
                        "Task Manager runs with ADMIN rights on the computer. If SamirBeam runs in normal mode there, "
                        + "you'll see it but won't be able to click it (a Windows restriction).\n\n"
                        + "To control it, Administrator mode must be on on the computer: the \"Administrator mode\" option "
                        + "when installing SamirBeam, or SamirBeam → ⚙ Settings → \"Administrator mode\" (once).\n\n"
                        + "Open it?"))
                .setPositiveButton(L.t("Aç", "Open"), (d, w) -> sendTaskManager())
                .setNegativeButton(L.t("Ləğv et", "Cancel"), null)
                .show();
    }

    private void sendTaskManager() {
        String[][] seq = {{"kd", "ctrl_l"}, {"kd", "shift"}, {"kd", "esc"}, {"ku", "esc"}, {"ku", "shift"}, {"ku", "ctrl_l"}};
        for (String[] s : seq) sendEvent(Json.obj("t", s[0], "special", s[1]));
    }

    // ------------------------------------------------------------ menyular
    private void toggleKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        view.requestFocus();
        if (getWindow().getDecorView().getRootWindowInsets() != null && Build.VERSION.SDK_INT >= 30
                && getWindow().getDecorView().getRootWindowInsets().isVisible(android.view.WindowInsets.Type.ime())) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        } else {
            imm.restartInput(view);
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void pushClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData c = cm.getPrimaryClip();
            CharSequence t = c != null && c.getItemCount() > 0 ? c.getItemAt(0).coerceToText(this) : null;
            if (t == null || t.length() == 0) {
                Toast.makeText(this, L.t("Telefonda kopyalanmış mətn yoxdur", "No copied text on the phone"), Toast.LENGTH_SHORT).show();
                return;
            }
            String s = t.toString();
            Proto p = proto;
            if (p != null) sender.execute(() -> p.sendClipboard(s));
            Toast.makeText(this, lastInfoPhone
                    ? L.t("Mətn qarşı telefona göndərildi — orada basıb saxla → Yapışdır", "Text sent to the other phone — long-press → Paste there")
                    : L.t("Mətn kompüterə göndərildi — orada Ctrl+V bas", "Text sent to the computer — press Ctrl+V there"), Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, L.t("Mətni oxumaq olmadı", "Couldn't read the text"), Toast.LENGTH_SHORT).show();
        }
    }

    private void chooseQuality() {
        String[] labels = new String[QUALITY.length];
        for (int i = 0; i < QUALITY.length; i++) labels[i] = QUALITY[i][1];
        new AlertDialog.Builder(this, DLG)
                .setTitle(L.t("Keyfiyyət", "Quality"))
                .setItems(labels, (d, w) -> sendEvent(Json.obj("t", "cfg", "preset", QUALITY[w][0])))
                .show();
    }

    @SuppressWarnings("unchecked")
    private void chooseMonitor() {
        Proto p = proto;
        if (p == null || !(p.info.get("monitors") instanceof List)) return;
        List<Object> mons = (List<Object>) p.info.get("monitors");
        if (mons.size() <= 2) {
            Toast.makeText(this, L.t("Qarşıda bir monitor var", "The other side has one monitor"), Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[mons.size()];
        for (int i = 0; i < mons.size(); i++) {
            Map<String, Object> m = (Map<String, Object>) mons.get(i);
            String size = Json.num(m.get("w"), 0) + "×" + Json.num(m.get("h"), 0);
            labels[i] = (i == 0 ? L.t("Bütün ekranlar", "All screens") : "Monitor " + i) + "  (" + size + ")";
        }
        new AlertDialog.Builder(this, DLG)
                .setTitle("Monitor")
                .setItems(labels, (d, w) -> sendEvent(Json.obj("t", "cfg", "monitor", w)))
                .show();
    }

    private void askClose() {
        new AlertDialog.Builder(this, DLG)
                .setTitle(L.t("Bağlantını kəs?", "Disconnect?"))
                .setPositiveButton(L.t("Bəli, kəs", "Yes, disconnect"), (d, w) -> {
                    userClosed = true;
                    finish();
                })
                .setNegativeButton(L.t("Xeyr", "No"), null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (reordering) {            // back exits reorder mode first
            exitReorder();
            return;
        }
        if (proto == null) {
            finish();
            return;
        }
        askClose();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && proto != null) hideSystemBars();
    }

    @Override
    protected void onDestroy() {
        finishing = true;
        Proto p = proto;
        proto = null;
        if (p != null) new Thread(p::close).start();
        sender.shutdown();
        if (audioOut != null) audioOut.close();
        super.onDestroy();
    }
}
