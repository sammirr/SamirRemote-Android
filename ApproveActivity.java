package az.samir.remote;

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
    static volatile boolean visible;      // HostService checks it: did the window really open?
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int id;
    private boolean answered;
    private TextView title, timer;
    private android.widget.CheckBox trust;          // 10.2: "Trust this device"
    private int left;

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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Ui.BG);
        int p = Ui.dp(this, 28);
        root.setPadding(p, p, p, p);

        TextView icon = Ui.text(this, "📱", 56, Ui.TEXT, false);
        icon.setGravity(Gravity.CENTER);
        root.addView(icon);
        title = Ui.text(this, "", 22, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 8));
        root.addView(title);
        TextView sub = Ui.text(this, L.t("İcazə versən, bu telefonun ekranını görəcək və idarə edəcək.\n"
                + "İstənilən vaxt bildirişdən \"Bağlantını kəs\" basa bilərsən.",
                "If you allow it, they will see and control this phone's screen.\n"
                + "You can tap \"Disconnect\" in the notification at any time."), 15, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);
        timer = Ui.text(this, "", 14, Ui.ORANGE, false);
        timer.setGravity(Gravity.CENTER);
        timer.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 24));
        root.addView(timer);

        trust = new android.widget.CheckBox(this);
        trust.setText(L.t("Bu cihaza etibar et (növbəti dəfə şifrəsiz və icazəsiz qoşulsun)",
                "Trust this device (next time it connects without password or approval)"));
        trust.setTextColor(Ui.TEXT);
        trust.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        trust.setTextSize(15);
        trust.setPadding(0, 0, 0, Ui.dp(this, 14));
        trust.setVisibility(android.view.View.GONE);
        root.addView(trust);
        Button allow = Ui.button(this, L.t("✓  İcazə ver", "✓  Allow"), Ui.GREEN);
        allow.setTextSize(18);
        allow.setOnClickListener(v -> answer(true));
        root.addView(allow, new LinearLayout.LayoutParams(-1, Ui.dp(this, 60)));
        Button deny = Ui.button(this, L.t("✕  Rədd et", "✕  Deny"), Ui.ACCENT);
        deny.setTextSize(18);
        deny.setOnClickListener(v -> answer(false));
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, Ui.dp(this, 60));
        dl.topMargin = Ui.dp(this, 12);
        root.addView(deny, dl);

        setContentView(root);
        load(getIntent());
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
        title.setText((name == null ? "?" : name) + L.t("\nqoşulmaq istəyir\n(", "\nwants to connect\n(") + (ip == null ? "" : ip) + ")");
        trust.setChecked(false);
        trust.setVisibility(i.getBooleanExtra("trust_ok", false) ? android.view.View.VISIBLE : android.view.View.GONE);
        left = (int) Math.max(1, (until - System.currentTimeMillis()) / 1000);
        timer.setText(left + L.t(" saniyə", " seconds"));
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 1000);
    }

    private void answer(boolean allow) {
        if (answered) return;
        answered = true;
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
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        answer(false);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(tick);
        super.onDestroy();
    }
}
