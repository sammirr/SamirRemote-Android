package nxy.io.port2port;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "Allow / Deny" panel drawn by the control service (an accessibility overlay). Used when the phone
 * blocks the normal "Allow" window from opening in the background (vivo / Xiaomi without the
 * "background pop-ups" permission): an accessibility overlay needs no such permission and appears over
 * any app. Without the control permission it can't be shown — then the notification is the way.
 */
final class AskPanel {
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static LinearLayout view;
    private static WindowManager wm;
    private static int shownId = -1;

    /** Show the panel for request id (main thread). false if the control service isn't running. */
    static boolean show(int id, String name, String ip, long until, boolean trustOk) {
        RemoteInputService s = RemoteInputService.instance;
        if (s == null || Build.VERSION.SDK_INT < 22) return false;
        hide();
        final boolean canTrust = trustOk && !HostService.deviceLocked(s);
        try {
            L.load(s);
            Ui.loadTheme(s);                      // no screen of the app may have been open yet
            LinearLayout root = new LinearLayout(s);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setBackground(Ui.card(s, Ui.BG, 18, Ui.ACCENT));
            int p = Ui.dp(s, 22);
            root.setPadding(p, p, p, p);
            // the texts scroll when they don't fit, the buttons always stay visible
            android.widget.ScrollView sc = new android.widget.ScrollView(s);
            LinearLayout texts = new LinearLayout(s);
            texts.setOrientation(LinearLayout.VERTICAL);
            sc.addView(texts);
            root.addView(sc, new LinearLayout.LayoutParams(-1, -2, 1f));

            TextView t = Ui.text(s, "📱 " + (name == null ? "?" : name)
                    + L.t(" qoşulmaq istəyir", " wants to connect") + "\n(" + (ip == null ? "" : ip) + ")", 19, Ui.TEXT, true);
            t.setGravity(Gravity.CENTER);
            texts.addView(t);
            TextView sub = Ui.text(s, L.t("İcazə versən, bu telefonun ekranını görəcək və idarə edəcək.",
                    "If you allow it, they will see and control this phone's screen.")
                    + (HostPrefs.storageGranted(s) && !HostPrefs.ownFolderOnly() ? "\n" + HostService.filesNote() : ""), 14, Ui.MUTED, false);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, Ui.dp(s, 8), 0, Ui.dp(s, 6));
            texts.addView(sub);
            TextView timer = Ui.text(s, "", 13, Ui.ORANGE_TEXT, false);
            timer.setGravity(Gravity.CENTER);
            timer.setPadding(0, 0, 0, Ui.dp(s, 14));
            texts.addView(timer);

            final android.widget.CheckBox trust = new android.widget.CheckBox(s);       // 10.2
            if (canTrust) {
                trust.setText(L.t("Bu cihaza etibar et (növbəti dəfə şifrəsiz və icazəsiz)",
                        "Trust this device (next time without password or approval)"));
                trust.setTextColor(Ui.TEXT);
                trust.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT_TEXT));
                trust.setPadding(0, 0, 0, Ui.dp(s, 10));
                texts.addView(trust);
            }
            Button allow = Ui.button(s, L.t("✓  İcazə ver", "✓  Allow"), Ui.GREEN);
            allow.setOnClickListener(v -> answer(id, true, canTrust && trust.isChecked()));
            root.addView(allow, new LinearLayout.LayoutParams(-1, Ui.dp(s, 56)));
            allow.setEnabled(false);             // appears suddenly over another app: a tap meant for that app must not allow it
            allow.setAlpha(0.5f);
            ui.postDelayed(() -> {
                allow.setEnabled(true);
                allow.setAlpha(1f);
            }, 700);
            Button deny = Ui.button(s, L.t("✕  Rədd et", "✕  Deny"), Ui.DANGER);
            deny.setOnClickListener(v -> answer(id, false, false));
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, Ui.dp(s, 56));
            dl.topMargin = Ui.dp(s, 10);
            root.addView(deny, dl);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            int m = Ui.dp(s, 16);
            lp.horizontalMargin = 0;
            root.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            LinearLayout outer = new LinearLayout(s);
            outer.setPadding(m, 0, m, 0);
            outer.addView(root);
            wm = (WindowManager) s.getSystemService(Context.WINDOW_SERVICE);
            wm.addView(outer, lp);
            view = outer;
            shownId = id;

            Runnable tick = new Runnable() {
                @Override
                public void run() {
                    if (view != outer) return;
                    long left = (until - System.currentTimeMillis()) / 1000;
                    if (HostService.pendingAskId != id || left <= 0) {
                        hide();
                        return;
                    }
                    timer.setText(left + L.t(" saniyə", " seconds"));
                    ui.postDelayed(this, 1000);
                }
            };
            ui.post(tick);
            return true;
        } catch (Throwable e) {
            view = null;
            return false;
        }
    }

    private static void answer(int id, boolean allow, boolean trust) {
        hide();
        HostService h = HostService.instance;
        if (h != null) h.answerFromPanel(id, allow, trust);
    }

    static void hide() {
        try {
            if (view != null && wm != null) wm.removeView(view);
        } catch (Throwable ignored) {
        }
        view = null;
        shownId = -1;
    }

    static boolean showing(int id) {
        return view != null && shownId == id;
    }
}
