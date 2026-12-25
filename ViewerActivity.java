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
import android.view.DragEvent;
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
import android.widget.ScrollView;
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
    private VideoPlayer player;                      // 15.9
    private volatile int videoErrors;
    private volatile boolean videoWorked;            // the decoder has shown pictures in this connection
    private long videoErrorAt;                       // network thread
    private TextView status, waitText, qualityDot;
    private int autoRetries;
    private View waitBox, keysRow, phoneRow;
    private LinearLayout lostButtons;                // on-screen Back / Try-again buttons on the red "lost" screen
    private Button lostPrimary;
    private LinearLayout deviceChip;                 // pill: ● device name · status
    private TextView chipDot, chipText, infoBox;     // status dot, chip label, rounded ⚠ info card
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
        Ui.bars(this, false, 0xFF000000);                // this page is dark in every theme
        host = getIntent().getStringExtra("host");
        port = getIntent().getIntExtra("port", Proto.DEFAULT_PORT);
        int type = getIntent().getIntExtra("type", getIntent().getBooleanExtra("phone", false) ? 1 : -1);
        lastInfoPhone = type == 1;                       // 6.8: saved type — beam/texts correct from the start
        typeKnown = type >= 0;                           // 9.2: unknown ≠ computer (the "S24 shown as a PC" bug)
        Proto.remotePhone = lastInfoPhone;
        Proto.remoteKnown = typeKnown;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        net = NetWatch.start(this, this::networkChanged);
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
        android.view.TextureView tex = new android.view.TextureView(this);       // 15.9: H.264 pictures, below the touch view
        player = new VideoPlayer(tex, this::askWholePicture);
        stage.addView(tex, new FrameLayout.LayoutParams(-1, -1));
        view.setPlacer(player::place);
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
        statusBox = statusBar;

        fab = makeFab();                                 // full-screen phone view: shows / hides the buttons
        stage.addView(fab, new FrameLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46), Gravity.TOP | Gravity.START));

        LinearLayout wb = new LinearLayout(this);
        wb.setOrientation(LinearLayout.VERTICAL);
        wb.setGravity(Gravity.CENTER);
        beam = new BeamView(this);                       // 5.6: beam animation (instead of a ProgressBar)
        beam.setDevices(true, lastInfoPhone, !typeKnown);   // 6.8/9.2: 📱→📱 for phones, 📱→? while the type is unknown
        wb.addView(beam, new LinearLayout.LayoutParams(-1, Ui.dp(this, 120)));
        waitText = Ui.text(this, host + L.t(" — qoşulur…", " — connecting…"), 15, Ui.LIGHT, false);     // this page is dark in every theme
        waitText.setGravity(Gravity.CENTER);
        waitText.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), 0);
        wb.addView(waitText);

        deviceChip = new LinearLayout(this);             // ● device name · status pill (which device, and why)
        deviceChip.setOrientation(LinearLayout.HORIZONTAL);
        deviceChip.setGravity(Gravity.CENTER_VERTICAL);
        deviceChip.setVisibility(View.GONE);
        deviceChip.setBackground(Ui.card(this, 0x33000000, 16, Ui.BORDER));
        deviceChip.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
        chipDot = Ui.text(this, "●", 11, Ui.ORANGE, false);
        chipDot.setPadding(0, 0, Ui.dp(this, 7), 0);
        deviceChip.addView(chipDot);
        chipText = Ui.text(this, "", 13, Ui.LIGHT, false);
        deviceChip.addView(chipText);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.topMargin = Ui.dp(this, 14);
        clp.gravity = Gravity.CENTER;
        wb.addView(deviceChip, clp);

        infoBox = Ui.text(this, "", 13, Ui.LIGHT, false);   // rounded ⚠ card: which side the problem is on
        infoBox.setVisibility(View.GONE);
        infoBox.setBackground(Ui.card(this, 0x22000000, 12, Ui.BORDER));
        infoBox.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        infoBox.setLineSpacing(Ui.dp(this, 3), 1f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
        ilp.topMargin = Ui.dp(this, 18);
        ilp.leftMargin = Ui.dp(this, 28);
        ilp.rightMargin = Ui.dp(this, 28);
        wb.addView(infoBox, ilp);

        lostButtons = new LinearLayout(this);            // shown only on a terminal "lost" screen (no popup dialog)
        lostButtons.setOrientation(LinearLayout.HORIZONTAL);
        lostButtons.setVisibility(View.GONE);
        Button lb = Ui.button(this, L.t("Geri", "Back"), Ui.CARD);
        lb.setFocusable(false);
        lb.setOnClickListener(v -> finish());
        lostPrimary = Ui.button(this, L.t("Yenidən cəhd et", "Try again"), Ui.ACCENT);
        lostPrimary.setFocusable(false);
        // equal-width split; height adapts to the label (long translations wrap to 2 lines and BOTH grow together)
        int bmin = Ui.dp(this, 56);
        lb.setMinHeight(bmin); lb.setMaxLines(2); lb.setLineSpacing(Ui.dp(this, 1), 1f);
        lostPrimary.setMinHeight(bmin); lostPrimary.setMaxLines(2); lostPrimary.setLineSpacing(Ui.dp(this, 1), 1f);
        lostButtons.setBaselineAligned(false);
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lbp.rightMargin = Ui.dp(this, 7);
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rbp.leftMargin = Ui.dp(this, 7);
        lostButtons.addView(lb, lbp);
        lostButtons.addView(lostPrimary, rbp);
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(-1, -2);
        lblp.topMargin = Ui.dp(this, 22);
        lblp.leftMargin = Ui.dp(this, 28);
        lblp.rightMargin = Ui.dp(this, 28);
        wb.addView(lostButtons, lblp);
        ScrollView ws = new ScrollView(this);            // sideways everything doesn't fit: the buttons were squeezed to nothing
        ws.setFillViewport(true);
        ws.setFocusable(false);
        ws.addView(wb, new FrameLayout.LayoutParams(-1, -2));
        waitBox = ws;
        stage.addView(ws, new FrameLayout.LayoutParams(-1, -1));
        sizeBeam();

        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        bars = new LinearLayout(this);                   // all button rows: under the picture (computer) or over it (phone)
        bars.setOrientation(LinearLayout.VERTICAL);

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
        bars.addView(keysRow);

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
        bars.addView(phoneRow);

        // main bottom bar — buttons are reorderable (hold 2s → drag)
        rootLayout = root;
        view.setTouchpad(getSharedPreferences("samir_remote", MODE_PRIVATE).getBoolean("touchpad", false));
        barRow = row();
        barScroll = (HorizontalScrollView) wrap(barRow);
        buildBar();
        bars.addView(barScroll);
        root.addView(bars);

        outer = new FrameLayout(this);
        outer.setBackgroundColor(Color.BLACK);
        outer.addView(root, new FrameLayout.LayoutParams(-1, -1));
        outer.setOnApplyWindowInsetsListener((v, in) -> {                // keyboard
            int kb = 0;
            if (full && Build.VERSION.SDK_INT >= 30) kb = in.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            else if (full && in.getSystemWindowInsetBottom() > in.getStableInsetBottom()) kb = in.getSystemWindowInsetBottom();   // Android 7–10
            v.setPadding(0, 0, 0, kb);
            return in;
        });
        setContentView(outer);
    }

    private void sizeBeam() {
        android.view.ViewGroup.LayoutParams lp = beam.getLayoutParams();
        lp.height = Ui.dp(this, getResources().getConfiguration().screenHeightDp < 420 ? 72 : 120);
        beam.setLayoutParams(lp);
    }

    // ------------------------------------------------------------ full screen (the remote is a phone)
    private FrameLayout outer;
    private LinearLayout bars;
    private TextView fab;
    private View statusBox;
    private volatile boolean full;
    private volatile Boolean frameLand;               // the remote's picture is wide (its screen is turned sideways)

    /**
     * Phone remote: the picture takes the whole screen (camera area included) and the button rows lie over
     * it, opened with the small round button. Computer remote: the rows stay under the picture as before.
     */
    private void setFull(boolean on) {
        full = on;
        if (bars.getParent() != null) ((android.view.ViewGroup) bars.getParent()).removeView(bars);
        if (on) outer.addView(bars, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        else rootLayout.addView(bars, new LinearLayout.LayoutParams(-1, -2));
        showBars(!on);
        fab.setVisibility(on ? View.VISIBLE : View.GONE);
        WindowManager.LayoutParams wl = getWindow().getAttributes();
        if (Build.VERSION.SDK_INT >= 28) {
            wl.layoutInDisplayCutoutMode = !on ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    : Build.VERSION.SDK_INT >= 30 ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wl);
        }
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(!on);
        frameLand = null;
        if (!on) setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        else {
            outer.post(this::placeFab);
            android.content.SharedPreferences sp = getSharedPreferences("samir_remote", MODE_PRIVATE);
            if (!sp.getBoolean("full_hint", false)) {
                sp.edit().putBoolean("full_hint", true).apply();
                Toast.makeText(this, L.t("Düymələr ☰ altındadır — çəkib yerini dəyişə bilərsən",
                        "The buttons are under ☰ — you can drag it anywhere"), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void showBars(boolean show) {
        bars.setVisibility(show ? View.VISIBLE : View.GONE);
        statusBox.setVisibility(show ? View.VISIBLE : View.GONE);
        fab.setAlpha(show ? 1f : 0.55f);
    }

    /** Small round ☰: tap = show/hide the buttons, drag = move it out of the way (it sticks to an edge). */
    private TextView makeFab() {
        TextView f = Ui.text(this, "☰", 20, Ui.TEXT, true);
        f.setGravity(Gravity.CENTER);
        f.setBackground(Ui.card(this, Ui.PANEL, 23, Ui.ACCENT));
        f.setVisibility(View.GONE);
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] d = new float[4];
        final boolean[] moved = {false};
        f.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    d[0] = e.getRawX(); d[1] = e.getRawY(); d[2] = v.getX(); d[3] = v.getY();
                    moved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - d[0]) > slop || Math.abs(e.getRawY() - d[1]) > slop) moved[0] = true;
                    if (moved[0]) {
                        v.setX(d[2] + e.getRawX() - d[0]);
                        v.setY(d[3] + e.getRawY() - d[1]);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) {
                        showBars(bars.getVisibility() != View.VISIBLE);
                    } else {
                        getSharedPreferences("samir_remote", MODE_PRIVATE).edit()
                                .putBoolean("fab_left", v.getX() + v.getWidth() / 2f < outer.getWidth() / 2f)
                                .putFloat("fab_y", v.getY() / Math.max(1, outer.getHeight())).apply();
                        placeFab();
                    }
                    return true;
                default:
                    return true;
            }
        });
        return f;
    }

    private void placeFab() {
        int w = outer.getWidth(), h = outer.getHeight(), s = Ui.dp(this, 46), m = Ui.dp(this, 6);
        if (w == 0 || h == 0) return;
        android.content.SharedPreferences sp = getSharedPreferences("samir_remote", MODE_PRIVATE);
        fab.setX(sp.getBoolean("fab_left", false) ? m : w - s - m);
        float max = h - Ui.dp(this, 190);            // never under the opened button rows
        fab.setY(Math.max(Ui.dp(this, 40), Math.min(max, sp.getFloat("fab_y", 0.4f) * h)));
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        sizeBeam();
        if (full) outer.postDelayed(this::placeFab, 150);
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
            case "task": taskBtn = small(L.t("Tapşırıq meneceri", "Task Manager"), this::taskManager); return taskBtn;
            case "qual": return small(L.t("Keyfiyyət", "Quality"), this::chooseQuality);
            case "mon":  return small("Monitor", this::chooseMonitor);
            case "fit":  return small(L.t("⤢ Sığdır", "⤢ Fit"), () -> view.resetView());
            case "close": default: {
                Button c = small(L.t("✕ Bağla", "✕ Close"), this::askClose);
                c.setBackground(Ui.round(this, Ui.ACCENT, 6));
                c.setTextColor(Ui.ACCENT_DARK);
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
        installBarDrag();        // enable hold-to-drag reordering
        updateTouchpadBtn();     // tpBtn text + hide-for-phone
    }

    // --- hold a button 2s → Android drag-and-drop to move it; order is saved ---
    private Button pressBtn;                 // the button currently under the finger
    private float holdDownX, holdDownY;
    private final Runnable holdRun = this::startBarDrag;
    private Button dragBtn;                   // the button being dragged (invisible placeholder in the row)
    private boolean dragHintShown;

    private void attachBarTouch(Button b) {
        final int cancelSlop = ViewConfiguration.get(this).getScaledTouchSlop() * 4;   // tolerate hold jitter
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressBtn = b; holdDownX = e.getRawX(); holdDownY = e.getRawY();
                    ui.removeCallbacks(holdRun);
                    ui.postDelayed(holdRun, 2000);          // hold 2 seconds
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - holdDownX) > cancelSlop
                            || Math.abs(e.getRawY() - holdDownY) > cancelSlop)
                        ui.removeCallbacks(holdRun);         // a real scroll/scrub — not a hold
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressBtn = null;
                    ui.removeCallbacks(holdRun);
                    break;
            }
            return false;    // keep normal click + scroll working
        });
    }

    /** Fires 2s after a button is pressed: begin a system drag of that button. */
    private void startBarDrag() {
        final Button b = pressBtn;
        if (b == null || dragBtn != null) return;
        dragBtn = b;
        b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (!dragHintShown) {
            dragHintShown = true;
            Toast.makeText(this, L.t("Düyməni çəkib burax — yerini dəyişir", "Drag the button and drop — it moves"),
                    Toast.LENGTH_SHORT).show();
        }
        View.DragShadowBuilder shadow = new View.DragShadowBuilder(b);
        boolean ok = b.startDragAndDrop(null, shadow, b, 0);   // local drag; b is the local state
        if (ok) b.setVisibility(View.INVISIBLE);               // hide original; shadow follows the finger
        else dragBtn = null;
    }

    /** Set once on the bar: reorders the placeholder as the finger moves, saves on drop. */
    private void installBarDrag() {
        barRow.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return true;                 // we want the following events
                case DragEvent.ACTION_DRAG_ENTERED:
                case DragEvent.ACTION_DRAG_LOCATION:
                    moveDragTo(event.getX());
                    return true;
                case DragEvent.ACTION_DROP:
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    if (dragBtn != null) {
                        dragBtn.setVisibility(View.VISIBLE);
                        dragBtn = null;
                        saveBarOrder();
                    }
                    return true;
            }
            return true;
        });
    }

    /** Place the dragged button where the finger is (x is relative to the bar row). */
    private void moveDragTo(float x) {
        if (dragBtn == null) return;
        int want = 0;                 // how many non-dragged children sit left of the finger
        for (int i = 0; i < barRow.getChildCount(); i++) {
            View c = barRow.getChildAt(i);
            if (c == dragBtn || c.getVisibility() == View.GONE) continue;
            if (x > c.getLeft() + c.getWidth() / 2f) want++;
        }
        int cur = barRow.indexOfChild(dragBtn);
        // 'cur' counts GONE siblings too; recompute the dragged button's current slot the same way 'want' is counted
        int curSlot = 0;
        for (int i = 0; i < cur; i++) {
            View c = barRow.getChildAt(i);
            if (c.getVisibility() != View.GONE) curSlot++;
        }
        if (want == curSlot) return;  // already there → no churn
        barRow.removeView(dragBtn);
        // insert right after the 'want'-th visible (non-GONE) child
        int idx = 0, seen = 0;
        while (idx < barRow.getChildCount() && seen < want) {
            if (barRow.getChildAt(idx).getVisibility() != View.GONE) seen++;
            idx++;
        }
        barRow.addView(dragBtn, idx);
    }

    // ------------------------------------------------------------ 7.2: touchpad mode
    private Button tpBtn, taskBtn;

    private void toggleTouchpad() {
        boolean on = !view.isTouchpad();
        view.setTouchpad(on);
        getSharedPreferences("samir_remote", MODE_PRIVATE).edit().putBoolean("touchpad", on).apply();
        updateTouchpadBtn();
        if (!on) {
            Toast.makeText(this, L.t("Toxunuş rejimi: barmaq toxunduğun yerə klik edir", "Touch mode: your finger clicks where you touch"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        android.content.SharedPreferences sp = getSharedPreferences("samir_remote", MODE_PRIVATE);
        if (sp.getBoolean("tp_hint", false)) return;              // explained once, the button itself says on / off
        sp.edit().putBoolean("tp_hint", true).apply();
        new AlertDialog.Builder(this, Ui.dialogTheme())           // too long for a toast: Android shows only two lines
                .setMessage(L.t("Touchpad: barmağı sürüşdür — kursor gedir · toxun — klik · iki barmaqla toxun — sağ klik · "
                        + "iki dəfə toxunub saxla — sürüklə",
                        "Touchpad: slide a finger — the cursor moves · tap — click · two-finger tap — right click · "
                        + "double-tap and hold — drag"))
                .setPositiveButton(L.t("Aydındır", "Got it"), null)
                .show();
    }

    private void updateTouchpadBtn() {
        if (taskBtn != null) taskBtn.setVisibility(lastInfoPhone ? View.GONE : View.VISIBLE);      // a phone has no Task Manager
        if (tpBtn == null) return;
        tpBtn.setText(view.isTouchpad() ? L.t("🖱 Touchpad: açıq", "🖱 Touchpad: on")
                                        : L.t("🖱 Touchpad: bağlı", "🖱 Touchpad: off"));
        tpBtn.setBackground(Ui.round(this, view.isTouchpad() ? Ui.GREEN : Ui.CARD, 6));
        tpBtn.setTextColor(view.isTouchpad() ? Ui.ACCENT_DARK : Ui.TEXT);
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
    private volatile Proto.TrustOpts dialing;    // the attempt that is running now (onDestroy hangs up)
    private volatile Object[] typed;             // B11: {salt, key, remember, trust} — typed so slowly that the other side had hung up
    private volatile boolean connecting;         // 5.5: only one connection attempt at a time

    private void connect(boolean useSaved) {
        if (connecting || proto != null) return;     // 5.5: a second parallel connection evicts the old one on the PC → endless drops
        connecting = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideLostButtons();                            // a new attempt is starting — drop the terminal UI
        hideLostChip();
        if (infoBox != null) infoBox.setVisibility(View.GONE);
        waitBox.setVisibility(View.VISIBLE);
        if (autoRetries == 0) {
            waitBox.animate().cancel();
            waitBox.setAlpha(1f);
            waitBox.setBackground(null);
            waitText.setText(host + L.t(" — qoşulur…", " — connecting…"));
            beam.play(BeamView.CONNECTING, null);
            Fx.play(this, Fx.TICK);                       // 15.1: connecting sound (first attempt only)
        } else if (beam.mode() != BeamView.LOST) {
            beam.play(BeamView.RETRY, null);
        }
        final boolean[] usedSaved = {false};
        final String[] pendingSalt = {null};
        final byte[][] pendingKey = {null};
        final boolean[] remember = {false}, slow = {false};
        new Thread(() -> {
            // 10.2: trusted devices — this phone's key; "trusted there" → try without the password first
            final Proto.TrustOpts topts = new Proto.TrustOpts();
            dialing = topts;
            if (finishing) return;
            try {
                DeviceKey dk = DeviceKey.get(this);
                if (dk.ok()) topts.me = dk;
            } catch (Throwable ignored) {
            }
            Devices.Device known = Devices.get(this, host, port);
            topts.first = topts.me != null && known != null && known.trusted;
            try {
                Proto.canH264 = VideoPlayer.usable(this);
                videoErrors = 0;
                videoWorked = false;
                player.reset();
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
                    Object[] ty = typed;
                    typed = null;
                    if (ty != null && saltHex.equals(ty[0])) {
                        pendingSalt[0] = saltHex;
                        pendingKey[0] = (byte[]) ty[1];
                        remember[0] = (Boolean) ty[2];
                        topts.request = (Boolean) ty[3];
                        return (byte[]) ty[1];
                    }
                    long asked = android.os.SystemClock.elapsedRealtime();
                    String[] pw = askPassword(name, topts.offered);
                    if (pw == null) return null;
                    slow[0] = android.os.SystemClock.elapsedRealtime() - asked > 100_000;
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
                } else if ("busy".equals(e.code) && autoRetries > 0 && autoRetries < MAX_AUTO_RETRY && !finishing && !userClosed) {
                    // it is still "busy" with OUR own connection that broke a moment ago (it notices that after ~20 s) → go on trying
                    lastCloseReason = e.getMessage();
                    lastReasonNetwork = false;
                    lastNoRoute = false;
                    retryOrGiveUp(false);
                } else {
                    fail(e.getMessage(), true, e.code);   // ConnectError carries a definite reason (busy, rejected, …)
                }
            } catch (Exception e) {
                connecting = false;
                if (slow[0] && pendingKey[0] != null && !finishing && !userClosed) {
                    // the other side waits 2 minutes for a password; typed later → connect again with it, don't ask twice
                    typed = new Object[]{pendingSalt[0], pendingKey[0], remember[0], topts.request};
                    ui.post(() -> connect(false));
                } else if (autoRetries > 0 && !finishing && !userClosed) {
                    lastCloseReason = Proto.explainRetry(e);
                    lastReasonNetwork = !(e instanceof Proto.ConnectError);
                    lastNoRoute = e instanceof java.net.NoRouteToHostException
                            || e instanceof java.net.UnknownHostException;   // 6.1: retry reason (most likely first)
                    retryOrGiveUp(false);                 // don't break the loop — next attempt
                } else {
                    // 9.2: exact reason, so a screenshot tells us the cause; whose side it is on is found out by diagnose()
                    fail((RelayId.isId(host) ? "ID " + RelayId.pretty(RelayId.normalize(host)) : host + ":" + port) + " — " + Proto.shortReason(e));
                }
            }
        }, "connect").start();
    }

    /** Each connection gets its own listener: a late "closed" signal from an old (already replaced)
     *  connection must not make us forget the new one or start another connect (cause of endless drops in 5.4). */
    private Proto.Listener listenerFor(Proto p) {
        return new Proto.Listener() {
            @Override public void onFrame(int fw, int fh, List<Proto.Patch> patches) { ViewerActivity.this.onFrame(fw, fh, patches); }
            @Override public void onVideo(int w, int h, boolean key, byte[] d, int off, int len) {
                if (proto == p) ViewerActivity.this.onVideo(w, h, key, d, off, len);
            }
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
            CheckBox cb = Ui.tint(new CheckBox(this));
            cb.setText(L.t("Şifrəni yadda saxla", "Remember password"));
            cb.setTextColor(Ui.TEXT);
            cb.setChecked(true);
            box.addView(cb);
            CheckBox tr = Ui.tint(new CheckBox(this));                     // 10.2: trusted devices
            tr.setText(L.t("Bu cihaza etibar etsin (növbəti dəfə şifrəsiz qoşul)",
                    "Trust this device there (connect without a password next time)"));
            tr.setTextColor(Ui.TEXT);
            tr.setChecked(false);
            if (canTrust) box.addView(tr);
            AlertDialog dlg = new AlertDialog.Builder(this, Ui.dialogTheme())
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
        netChanged = false;
        if (!away && proto == p) wifi.acquire();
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
        if (quality > 0) sendEvent(Json.obj("t", "cfg", "preset", QUALITY[quality][0]));
        if (monitor >= 0 && p.info.get("monitors") instanceof List && monitor < ((List<?>) p.info.get("monitors")).size())
            sendEvent(Json.obj("t", "cfg", "monitor", monitor));
        setFull(lastInfoPhone);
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
        if (full) {                                      // the red screen has its own buttons
            showBars(false);
            fab.setVisibility(View.GONE);
        }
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
    private CharSequence lostBase = "";
    private String faultNote = "";
    private int diagId;

    /** Headline with an optional muted subtitle under it (bold title + reason), like the mockup. */
    private CharSequence headline(String title, String subtitle) {
        if (subtitle == null || subtitle.isEmpty()) {
            android.text.SpannableString t = new android.text.SpannableString(title);
            t.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, title.length(), 0);
            return t;
        }
        android.text.SpannableString sp = new android.text.SpannableString(title + "\n" + subtitle);
        int s = title.length() + 1;
        sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, title.length(), 0);
        sp.setSpan(new android.text.style.RelativeSizeSpan(0.8f), s, sp.length(), 0);
        sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFC99A9A), s, sp.length(), 0);
        return sp;
    }

    /** Show the on-screen buttons on the red "lost" screen (replaces the old pop-up dialog). */
    private void showLostButtons(String primaryLabel, Runnable primaryAction) {
        if (lostButtons == null) return;
        lostPrimary.setText(primaryLabel);
        lostPrimary.setOnClickListener(v -> primaryAction.run());
        lostButtons.setVisibility(View.VISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);     // nothing goes on by itself now → the screen may sleep
    }

    private void hideLostButtons() {
        if (lostButtons != null) lostButtons.setVisibility(View.GONE);
    }

    /** Saved name of the device we're connecting to (falls back to the address). */
    private String deviceLabel() {
        Devices.Device d = Devices.get(this, host, port);
        if (d != null && d.title() != null && !d.title().isEmpty()) return d.title();
        return host;
    }

    /** Show the "● name · status" pill on the lost screen. statusWord/dotColor may say "busy", etc. */
    private void showLostChip(String statusWord, int dotColor) {
        if (deviceChip == null) return;
        chipDot.setTextColor(dotColor);
        chipText.setText(statusWord == null || statusWord.isEmpty()
                ? deviceLabel() : deviceLabel() + "  ·  " + statusWord);
        deviceChip.setVisibility(View.VISIBLE);
    }

    private void hideLostChip() {
        if (deviceChip != null) deviceChip.setVisibility(View.GONE);
    }

    private void setLostText(CharSequence base) {
        lostBase = base;
        waitText.setText(base);                              // headline only; the ⚠ detail lives in its own card
        if (infoBox == null) return;
        if (faultNote.isEmpty()) {
            infoBox.setVisibility(View.GONE);
            return;
        }
        // rounded info card: the "⚠ … :" part bold-yellow, the explanation after it muted (like the mockup)
        infoBox.setTextColor(0xFFC2A3A3);
        int sep = faultNote.indexOf(": ");
        if (sep > 0) {
            android.text.SpannableString sp = new android.text.SpannableString(faultNote);
            sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD27A), 0, sep + 1, 0);
            sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, sep + 1, 0);
            infoBox.setText(sp);
        } else {
            infoBox.setTextColor(0xFFFFD27A);
            infoBox.setText(faultNote);
        }
        infoBox.setVisibility(View.VISIBLE);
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

    private void fail(String msg) { fail(msg, false, null); }
    private void fail(String msg, boolean definitive) { fail(msg, definitive, null); }

    /** Red animated "couldn't connect" screen (no pop-up). definitive = reason is known (code carries it:
     *  "busy", "rejected"…); otherwise run a side-diagnosis (which phone/computer is the problem on). */
    private void fail(String msg, boolean definitive, String code) {
        ui.post(() -> {
            if (isFinishing()) return;
            Fx.play(this, Fx.LOST);
            showLostBackdrop();
            beam.play(BeamView.LOST, null);
            beam.setFault(BeamView.FAULT_UNKNOWN);
            if ("busy".equals(code)) {
                faultNote = L.t("⚠ Başqa cihaz onu idarə edir: boşalan kimi yenidən qoşula bilərsən.",
                                "⚠ Another device is controlling it: reconnect once it's free.");
                setLostText(headline(L.t("Qoşulmaq olmadı", "Couldn't connect"),
                        msg != null && !msg.isEmpty() ? msg : L.t("Bu cihaz başqa bağlantıdadır.", "This device is busy.")));
                showLostChip(L.t("məşğul", "busy"), Ui.ORANGE);
            } else if (definitive) {
                faultNote = "";                              // the reason is already certain — no guess
                setLostText(headline(L.t("Qoşulmaq olmadı", "Couldn't connect"), msg));
                showLostChip(null, 0xFF9A9A9A);
            } else {
                setLostText(headline(L.t("Qoşulmaq olmadı", "Couldn't connect"), msg));
                showLostChip(null, 0xFF9A9A9A);
                diagnose(false);                             // fills the ⚠ which-side card
            }
            showLostButtons(L.t("Yenidən cəhd et", "Try again"), () -> {
                autoRetries = 0;
                connect(true);
            });
        });
    }

    // ------------------------------------------------------------ Proto.Listener (network thread)
    @Override
    public void onFrame(int fw, int fh, List<Proto.Patch> patches) {
        boolean whole;
        try {
            whole = view.applyFrame(fw, fh, patches);
        } catch (OutOfMemoryError big) {                 // no room for this one picture: that used to close the whole app
            whole = false;
        }
        turnWith(fw, fh);
        long now = android.os.SystemClock.elapsedRealtime();
        if (!whole && now - wholeAskedAt > 10_000) {     // only changed parts are sent: the hole would stay until that spot changes
            wholeAskedAt = now;
            askWholePicture();
        }
    }

    private long wholeAskedAt = -10_000;

    private void turnWith(int fw, int fh) {
        if (full && fw > 0 && fh > 0 && (frameLand == null || frameLand != fw > fh)) {   // turn with the remote phone
            boolean land = fw > fh;
            frameLand = land;
            ui.post(() -> {
                if (full && !isFinishing()) setRequestedOrientation(land
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
            });
        }
    }

    @Override
    public void onVideo(int w, int h, boolean key, byte[] d, int off, int len) {
        if (videoErrors >= 3) return;                    // already given up: JPEG is on its way
        try {
            if (player.feed(w, h, key, d, off, len)) videoShown(w, h);
        } catch (java.io.IOException e) {
            videoFailed(e);
        }
    }

    private void videoShown(int w, int h) {
        videoWorked = true;
        if (videoErrors > 0 && android.os.SystemClock.elapsedRealtime() - videoErrorAt > 60_000) videoErrors = 0;     // long over
        view.showVideo(w, h);
        turnWith(w, h);
    }

    /** Twice within a minute: start again with a new key frame. The third time: JPEG for this connection. If the decoder never gave a
     *  single picture, it is no good on this phone → JPEG also next time. */
    private void videoFailed(Exception e) {
        android.util.Log.w("SamirBeam", "H.264: " + e.getMessage());
        videoErrorAt = android.os.SystemClock.elapsedRealtime();
        if (++videoErrors < 3) {
            askWholePicture();
            return;
        }
        if (!videoWorked) VideoPlayer.markBroken(this);
        sendEvent(Json.obj("t", "video", "ok", false, "why", String.valueOf(e.getMessage())));
    }

    /** The size message makes the computer send a whole picture (a key frame). */
    private void askWholePicture() {
        if (proto == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int longSide = Math.max(dm.widthPixels, dm.heightPixels);
        sendEvent(Json.obj("t", "cfg", "view", Arrays.asList(longSide, longSide)));
    }

    @Override
    public void onStats(Map<String, Object> s) {
        if ("h264".equals(s.get("codec")) && videoErrors < 3) {
            try {
                if (player.check()) videoShown(player.width(), player.height());
            } catch (java.io.IOException e) {
                videoFailed(e);
            }
        }
        long fps = Math.round(s.get("fps") instanceof Number ? ((Number) s.get("fps")).doubleValue() : 0);
        long kb = Json.num(s.get("kbps"), 0);
        Object rtt = s.get("rtt");
        Object lvl = s.get("lvl");
        StringBuilder t = new StringBuilder();
        Proto p = proto;
        if (p != null && p.info != null) t.append(Json.text(p.info.get("name"), host)).append("  ·  ");
        t.append(fps).append(L.t(" kadr/san · ", " fps · ")).append(kb).append(" KB/s");
        if (rtt instanceof Number) t.append(L.t(" · gecikmə ", " · latency ")).append(((Number) rtt).longValue()).append(" ms");
        if (lvl instanceof Number) t.append(L.t(" · keyfiyyət ", " · quality ")).append(((Number) lvl).longValue())
                .append("/").append(Json.num(s.get("lvls"), 5));
        t.append("h264".equals(s.get("codec")) ? " · H.264" : " · JPEG");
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
            else col = Ui.DANGER_TEXT;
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
        wifi.release();
        if (finishing || userClosed) return;
        if (lastKicked) {                                 // 5.6: the remote disconnected on purpose — no auto-reconnect
            lastKicked = false;
            ui.post(() -> {
                if (isFinishing()) return;
                Fx.play(this, Fx.LOST);
                qualityDot.setTextColor(Ui.ORANGE);
                showLostBackdrop();
                beam.play(BeamView.LOST, null);
                setLostText(headline(L.t("Bağlantı kəsildi", "Disconnected"),
                        lastCloseReason != null ? lastCloseReason : L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection.")));
                showLostChip(null, 0xFF9A9A9A);
                diagnose(true);
                showLostButtons(L.t("Yenidən qoşul", "Reconnect"), () -> {
                    autoRetries = 0;
                    connect(true);
                });
            });
            return;
        }
        retryOrGiveUp(true);
    }

    /** Automatic reconnect. justLost — the connection just dropped (sound + break animation once). */
    private void retryOrGiveUp(boolean justLost) {
        ui.post(() -> {
            if (isFinishing() || userClosed || proto != null) return;
            if (away) {                                  // nobody is looking: it goes on when the user is back
                lostAway = true;
                return;
            }
            boolean known = netChanged || android.os.SystemClock.elapsedRealtime() - backAt < 5000;
            if (justLost && autoRetries == 0 && known) {
                quietly();
                return;
            }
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
                ui.postDelayed(retry, netChanged ? 200 : Math.min(5000L, 1200L * autoRetries));
                netChanged = false;
                return;
            }
            Fx.play(this, Fx.LOST);
            showLostBackdrop();
            beam.play(BeamView.LOST, null);
            setLostText(L.t("Avtomatik yenidən qoşulma alınmadı", "Automatic reconnect failed"));
            showLostChip(null, 0xFF9A9A9A);
            diagnose(false);
            showLostButtons(L.t("Yenidən qoşul", "Reconnect"), () -> {
                autoRetries = 0;
                connect(true);
            });
        });
    }

    // ------------------------------------------------------------ back from another app, another network
    // Android closes the connections of an app that is out of sight for a while, and those of a network that is gone. The reason is known
    // then: connect again at once, without the red screen and without waiting.
    private NetWatch net;
    private final WifiHold wifi = new WifiHold(this, true);
    private volatile boolean away, netChanged;           // this screen isn't visible; the phone has another network
    private boolean lostAway;                            // the connection ended meanwhile
    private long awayAt, backAt = -10_000;
    private final Runnable retry = () -> {
        if (isFinishing() || userClosed) return;
        if (away) lostAway = true;
        else connect(true);
    };

    /** UI thread. */
    private void quietly() {
        if (isFinishing() || userClosed || proto != null) return;
        netChanged = false;
        ui.removeCallbacks(retry);
        autoRetries = 1;
        qualityDot.setTextColor(Ui.ORANGE);
        waitBox.animate().cancel();
        if (linkAnim != null) linkAnim.cancel();
        waitBox.setAlpha(1f);
        waitBox.setBackground(null);
        waitText.setText(host + L.t(" — qoşulur…", " — connecting…"));
        if (beam.mode() == BeamView.LOST) beam.play(BeamView.RETRY, null);
        connect(true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        away = true;
        awayAt = android.os.SystemClock.elapsedRealtime();
        wifi.release();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!away) return;
        away = false;
        backAt = android.os.SystemClock.elapsedRealtime();
        final Proto p = proto;
        if (p != null) {
            wifi.acquire();
            if (backAt - awayAt < 8000) return;
            final long since = System.nanoTime();
            ui.postDelayed(() -> {                       // the other side sends something every second
                if (proto == p && p.lastRx - since < 0) new Thread(p::close).start();
            }, 2500);
        } else if (lostAway) {
            lostAway = false;
            quietly();
        }
    }

    /** From a system thread: this phone went over to another network. */
    private void networkChanged() {
        ui.post(() -> {
            if (isFinishing() || userClosed) return;
            Proto p = proto;
            if (p != null) {
                // on the same Wi-Fi as the other device it goes on as long as that Wi-Fi is there
                if (!RelayId.isId(host) && PhoneHost.stillHere(p.socket())) return;
                netChanged = true;
                new Thread(p::close).start();
            } else if (autoRetries > 0 && !away) {
                netChanged = true;
                Proto.TrustOpts d = dialing;
                if (!connecting) {
                    ui.removeCallbacks(retry);
                    retry.run();
                } else if (d != null) new Thread(d::cancel).start();       // it is calling over the old network
            }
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
            b.setTextColor(on ? Ui.ACCENT_DARK : Ui.TEXT);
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
        new AlertDialog.Builder(this, Ui.dialogTheme())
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
            if (s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1_000_000) {        // the other side would hang up
                Toast.makeText(this, L.t("Mətn çox böyükdür (1 MB-dan çox)", "The text is too big (over 1 MB)"), Toast.LENGTH_SHORT).show();
                return;
            }
            Proto p = proto;
            if (p != null) sender.execute(() -> p.sendClipboard(s));
            Toast.makeText(this, lastInfoPhone
                    ? L.t("Mətn qarşı telefona göndərildi — orada basıb saxla → Yapışdır", "Text sent to the other phone — long-press → Paste there")
                    : L.t("Mətn kompüterə göndərildi — orada Ctrl+V bas", "Text sent to the computer — press Ctrl+V there"), Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, L.t("Mətni oxumaq olmadı", "Couldn't read the text"), Toast.LENGTH_SHORT).show();
        }
    }

    private int quality;                             // chosen in this visit; sent again after a reconnect (the other side starts with "auto")
    private int monitor = -1;                        // the same for the monitor; -1 = not chosen, 0 = all screens

    private void chooseQuality() {
        String[] labels = new String[QUALITY.length];
        for (int i = 0; i < QUALITY.length; i++) labels[i] = QUALITY[i][1];
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle(L.t("Keyfiyyət", "Quality"))
                .setSingleChoiceItems(labels, quality, (d, w) -> {
                    quality = w;
                    sendEvent(Json.obj("t", "cfg", "preset", QUALITY[w][0]));
                    d.dismiss();
                })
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
        new AlertDialog.Builder(this, Ui.dialogTheme())
                .setTitle("Monitor")
                .setItems(labels, (d, w) -> {
                    monitor = w;
                    sendEvent(Json.obj("t", "cfg", "monitor", w));
                })
                .show();
    }

    private void askClose() {
        new AlertDialog.Builder(this, Ui.dialogTheme())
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
                | (full ? View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION : 0)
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
        if (net != null) net.stop();
        wifi.release();
        ui.removeCallbacks(retry);
        final VideoPlayer vp = player;
        new Thread(vp::reset).start();
        Proto p = proto;
        proto = null;
        if (p != null) new Thread(p::close).start();
        Proto.TrustOpts d = dialing;                 // left while it still asked "Allow" or the password → hang up at once
        if (d != null) new Thread(d::cancel).start();
        sender.shutdown();
        if (audioOut != null) audioOut.close();
        super.onDestroy();
    }
}
