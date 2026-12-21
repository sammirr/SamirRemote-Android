package az.samir.remote;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Splash screen (5.8): SplashView animation. No sound. Tap to skip. */
public class SplashActivity extends Activity {
    private static final long SHOW_MS = 1500;
    private static boolean splashShown = false;   // play the intro once per process: skip while the app stays in recents; replay after it's removed (process killed)

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean went;
    private ValueAnimator pulse;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (splashShown) {                         // warm start (app still in memory) → straight to the app, no intro
            went = true;
            startActivity(new Intent(this, MainActivity.class));
            overridePendingTransition(0, 0);
            finish();
            return;
        }
        splashShown = true;
        L.load(this);
        Ui.loadTheme(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Ui.BG);
        root.setOnClickListener(v -> go());

        // 5.8: opening animation (letters drop, light sweep, glowing beam, sparks) — silent
        SplashView anim = new SplashView(this, L.t("Uzaqdan idarə, bir toxunuşla", "Remote control, one tap away"));
        root.addView(anim, new LinearLayout.LayoutParams(-1, Ui.dp(this, 360)));

        TextView by = Ui.text(this, L.t("Samir tərəfindən hazırlanıb", "Made by Samir"), 11, Ui.GRAY, false);
        by.setGravity(Gravity.CENTER);
        by.setPadding(0, Ui.dp(this, 8), 0, 0);
        root.addView(by);

        setContentView(root);
        Fx.play(this, Fx.OPEN);                            // 6.3: opening sound ("Cosmic gate family")
        by.setAlpha(0f);
        by.animate().alpha(1f).setStartDelay(2600).setDuration(500).start();
        ui.postDelayed(this::go, Fx.animOn(this) ? SplashView.TOTAL_MS + 300 : 700);
    }

    private android.graphics.drawable.GradientDrawable ringDrawable(int color, int widthDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(0);
        g.setStroke(Ui.dp(this, widthDp), color);
        return g;
    }

    private void go() {
        if (went) return;
        went = true;
        startActivity(new Intent(this, MainActivity.class));
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, android.R.anim.fade_in, android.R.anim.fade_out);
        } else {
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (pulse != null) pulse.cancel();
        super.onDestroy();
    }
}
