package nxy.io.port2port;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** "Allow / Deny" dialog shown in the middle of the screen when someone wants to connect. */
public class ApproveActivity extends Activity {
    static volatile int answeredId;       // the question that was answered last
    static volatile boolean focused;      // …and is it really in front of everything (not behind the lock screen)?
    static volatile boolean visible;      // HostService checks it: did the window really open?
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int id;
    private boolean answered;
    private TextView title, timer, icon;
    private LinearLayout buttons;
    private String asks = "";
    private android.widget.CheckBox trust;          // 10.2: "Trust this device"
    private int left;
    private Button allow;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            left--;
            if (HostService.pendingAskId != id) {     // already answered or timed out
                finish();
                return;
            }
            if (left <= 0) {
                answer(false);
                return;
            }
            timer.setText(left + L.t(" saniyə", " seconds"));
            showTrust();                              // the phone was unlocked meanwhile
            ui.postDelayed(this, 1000);
        }
    };

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);                                    // language for this screen
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // texts scroll, the two buttons always stay on the screen (sideways or with big letters "Deny" was outside)
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);
        int p = Ui.dp(this, 28);
        page.setPadding(p, p / 2, p, p / 2);
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        sc.addView(root);
        page.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));

        icon = Ui.text(this, "📱", 56, Ui.TEXT, false);
        icon.setGravity(Gravity.CENTER);
        root.addView(icon);
        title = Ui.text(this, "", 22, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 8));
        root.addView(title);
        TextView sub = Ui.text(this, L.t("İcazə versən, bu telefonun ekranını görəcək və idarə edəcək.\n"
                + "İstənilən vaxt bildirişdən \"Bağlantını kəs\" basa bilərsən.",
                "If you allow it, they will see and control this phone's screen.\n"
                + "You can tap \"Disconnect\" in the notification at any time.")
                + (HostPrefs.storageGranted(this) && !HostPrefs.ownFolderOnly() ? "\n" + HostService.filesNote() : ""), 15, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);
        timer = Ui.text(this, "", 14, Ui.ORANGE_TEXT, false);
        timer.setGravity(Gravity.CENTER);
        timer.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 24));
        root.addView(timer);

        trust = new android.widget.CheckBox(this);
        trust.setText(L.t("Bu cihaza etibar et (növbəti dəfə şifrəsiz və icazəsiz qoşulsun)",
                "Trust this device (next time it connects without password or approval)"));
        trust.setTextColor(Ui.TEXT);
        trust.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT_TEXT));
        trust.setTextSize(15);
        trust.setPadding(0, 0, 0, Ui.dp(this, 14));
        trust.setVisibility(android.view.View.GONE);
        root.addView(trust);
        buttons = new LinearLayout(this);
        buttons.setPadding(0, Ui.dp(this, 10), 0, 0);
        page.addView(buttons, new LinearLayout.LayoutParams(-1, -2));
        allow = Ui.button(this, L.t("✓  İcazə ver", "✓  Allow"), Ui.GREEN);
        allow.setTextSize(18);
        allow.setOnClickListener(v -> answer(true));
        allow.setOnTouchListener((v, ev) -> {             // another app's window lies over the button: the tap may be tricked
            boolean covered = (ev.getFlags() & android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0;
            if (covered && ev.getActionMasked() == android.view.MotionEvent.ACTION_UP)
                android.widget.Toast.makeText(this, L.t("Başqa proqramın pəncərəsi bu düymənin üstündədir. Onu bağla və yenə bas.",
                        "Another app's window is over this button. Close it and tap again."), android.widget.Toast.LENGTH_LONG).show();
            return covered;
        });
        buttons.addView(allow);
        Button deny = Ui.button(this, L.t("✕  Rədd et", "✕  Deny"), Ui.DANGER);
        deny.setTextSize(18);
        deny.setOnClickListener(v -> answer(false));
        buttons.addView(deny);

        setContentView(page);
        load(getIntent());
    }

    /** Sideways the buttons stand side by side: one above the other they left no room for the address and "Trust this device". */
    private void arrange(android.content.res.Configuration c) {
        boolean low = c.screenHeightDp < 480;
        icon.setVisibility(low ? android.view.View.GONE : android.view.View.VISIBLE);
        title.setText(low ? asks.replace('\n', ' ') : asks);
        timer.setPadding(0, Ui.dp(this, low ? 4 : 12), 0, Ui.dp(this, low ? 6 : 24));
        buttons.setOrientation(low ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        for (int i = 0; i < 2; i++) {
            LinearLayout.LayoutParams l = low ? new LinearLayout.LayoutParams(0, Ui.dp(this, 60), 1f) : new LinearLayout.LayoutParams(-1, Ui.dp(this, 60));
            if (i == 1 && low) l.leftMargin = Ui.dp(this, 12);
            else if (i == 1) l.topMargin = Ui.dp(this, 12);
            buttons.getChildAt(i).setLayoutParams(l);
        }
    }

    /** The phone was turned while the question is open. */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        arrange(c);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        load(intent);
    }

    private void load(Intent i) {
        id = i.getIntExtra("id", -1);
        answered = false;
        String name = i.getStringExtra("name");
        String ip = i.getStringExtra("ip");
        long until = i.getLongExtra("until", System.currentTimeMillis() + 30_000);
        asks = (name == null ? "?" : name) + L.t("\nqoşulmaq istəyir\n(", "\nwants to connect\n(") + (ip == null ? "" : ip) + ")";
        arrange(getResources().getConfiguration());
        trust.setChecked(false);
        showTrust();
        left = (int) Math.max(1, (until - System.currentTimeMillis()) / 1000);
        timer.setText(left + L.t(" saniyə", " seconds"));
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 1000);
        allow.setEnabled(false);           // a new name has just appeared — a tap meant for the old one must not allow it
        allow.setAlpha(0.5f);
        ui.removeCallbacks(ready);
        ui.postDelayed(ready, 700);
    }

    /** Only the owner decides about trust: not on a locked phone. */
    private void showTrust() {
        trust.setVisibility(getIntent().getBooleanExtra("trust_ok", false) && !HostService.deviceLocked(this) ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private final Runnable ready = () -> {
        allow.setEnabled(true);
        allow.setAlpha(1f);
    };

    private void answer(boolean allow) {
        if (answered) return;
        answered = true;
        answeredId = id;
        ui.removeCallbacks(tick);
        Intent s = new Intent(this, HostService.class)
                .setAction(allow ? HostService.ACT_ALLOW : HostService.ACT_DENY)
                .putExtra("id", id)
                .putExtra("trust", allow && trust.getVisibility() == android.view.View.VISIBLE && trust.isChecked());
        try {
            startService(s);
        } catch (Exception ignored) {
        }
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        AskPanel.hide();                  // the window made it after all → no second panel
        HostService.askWindow(id, true);
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        focused = has;
        if (has && !answered) HostService.askWindow(id, true);
    }

    @Override
    protected void onPause() {
        visible = false;
        if (!answered) HostService.askWindow(id, false);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        answer(false);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
