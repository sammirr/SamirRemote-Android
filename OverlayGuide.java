package az.samir.remote;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Pointer floating ABOVE Settings: shows the way, saying "find SamirBeam and turn it on"
 * (like in Auto Clicker). Needs the "Display over other apps" permission.
 * Disappears by itself as soon as the permission is enabled in Accessibility.
 */
public class OverlayGuide extends Service {
    static final String ACTION_STOP = "stop";
    static final String EX_TITLE = "title", EX_BODY = "body", EX_WATCH_ACC = "watch_acc";
    private WindowManager wm;
    private View bubble;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int ticks;
    private TextView line1, line2;
    private boolean watchAcc = true;
    private String title, body;

    static boolean canDraw(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    static void start(Context c) {
        start(c, null, null, true);
    }

    /** Floating hint above the Settings screen we just opened. title/body null → the Accessibility texts. */
    static void start(Context c, String title, String body, boolean watchAccessibility) {
        if (!canDraw(c)) return;
        try {
            c.startService(new Intent(c, OverlayGuide.class).putExtra(EX_TITLE, title)
                    .putExtra(EX_BODY, body).putExtra(EX_WATCH_ACC, watchAccessibility));
        } catch (Exception ignored) {          // background-start limits: the hint is optional
        }
    }

    static void stop(Context c) {
        try {
            c.stopService(new Intent(c, OverlayGuide.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            title = intent.getStringExtra(EX_TITLE);
            body = intent.getStringExtra(EX_BODY);
            watchAcc = intent.getBooleanExtra(EX_WATCH_ACC, true);
        }
        ticks = 0;
        if (bubble == null) show();
        else applyTexts();
        return START_NOT_STICKY;
    }

    private void show() {
        try {
            L.load(this);
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Ui.round(this, Ui.PANEL, 14));
            int p = Ui.dp(this, 14);
            card.setPadding(p, p, p, p);
            card.setElevation(Ui.dp(this, 8));

            line1 = Ui.text(this, "", 15, Ui.TEXT, true);
            card.addView(line1);
            line2 = Ui.text(this, "", 12, Ui.MUTED, false);
            line2.setPadding(0, Ui.dp(this, 4), 0, 0);
            card.addView(line2);
            applyTexts();

            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, Ui.dp(this, 8), 0, 0);
            TextView back = Ui.text(this, L.t(" Proqrama qayıt ", " Back to the app "), 13, Ui.TEXT, true);
            back.setBackground(Ui.round(this, Ui.CARD_HOVER, 6));
            back.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
            back.setOnClickListener(v -> backToApp());
            row.addView(back);
            TextView close = Ui.text(this, L.t("   ✕ Bağla", "   ✕ Close"), 13, Ui.MUTED, true);
            close.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 8), Ui.dp(this, 7));
            close.setOnClickListener(v -> stopSelf());
            row.addView(close);
            card.addView(row);

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    Math.min(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 20), Ui.dp(this, 360)),
                    WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Ui.dp(this, 70);
            dragging(card, lp);
            wm.addView(card, lp);
            bubble = card;

            ui.postDelayed(poll, 1200);
        } catch (Exception e) {
            stopSelf();
        }
    }

    private void applyTexts() {
        if (line1 == null) return;
        line1.setTextColor(Ui.TEXT);
        line1.setText(title != null ? title
                : L.t("👇  Siyahıda “SamirBeam”-u tap", "👇  Find “SamirBeam” in the list"));
        line2.setText(body != null ? body
                : L.t("sonra açarı aç. “Məhdud ayar” çıxsa — OK bas və proqrama qayıt, sihirbaz növbəti addımı göstərəcək.",
                "then turn the switch on. If “Restricted setting” appears — tap OK and go back to the app, "
                        + "the wizard will show the next step."));
    }

    /** Drag with a finger to move it. */
    private void dragging(View v, WindowManager.LayoutParams lp) {
        v.setOnTouchListener(new View.OnTouchListener() {
            int ox, oy;
            float tx, ty;

            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        ox = lp.x;
                        oy = lp.y;
                        tx = e.getRawX();
                        ty = e.getRawY();
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = ox + (int) (e.getRawX() - tx);
                        lp.y = oy + (int) (e.getRawY() - ty);
                        try {
                            wm.updateViewLayout(v, lp);
                        } catch (Exception ignored) {
                        }
                        return false;
                    default:
                        return false;
                }
            }
        });
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            ticks++;
            if (watchAcc && RemoteInputService.isEnabled(OverlayGuide.this)) {
                if (line1 != null) {
                    line1.setText(L.t("✓ İdarə icazəsi açıldı!", "✓ Control permission enabled!"));
                    line1.setTextColor(Ui.GREEN);
                    line2.setText(L.t("İndi proqrama qayıt və paylaşımı başlat.", "Now go back to the app and start sharing."));
                }
                ui.postDelayed(() -> stopSelf(), 2500);
                return;
            }
            if (ticks > 90) {          // remove itself after ~110 seconds
                stopSelf();
                return;
            }
            ui.postDelayed(this, 1200);
        }
    };

    private void backToApp() {
        try {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        try {
            if (bubble != null && wm != null) wm.removeView(bubble);
        } catch (Exception ignored) {
        }
        bubble = null;
        super.onDestroy();
    }
}
