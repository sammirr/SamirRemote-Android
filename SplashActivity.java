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

/** Açılış ekranı (5.6): "SamirBeam" hərfləri yığılır, telefon ⇄ kompüter şüası çəkilir, 3 notlu səs. */
public class SplashActivity extends Activity {
    private static final long SHOW_MS = 1700;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean went;
    private ValueAnimator pulse;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Ui.BG);
        root.setOnClickListener(v -> go());

        // 5.6: şüa animasiyası (telefon ⇄ kompüter)
        BeamView beam = new BeamView(this);
        root.addView(beam, new LinearLayout.LayoutParams(-1, Ui.dp(this, 130)));

        TextView title = Ui.text(this, "", 30, Ui.TEXT, true);
        title.setText(Ui.brand());
        title.setGravity(Gravity.CENTER);
        title.setLetterSpacing(0.04f);
        title.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 4));
        root.addView(title);

        TextView sub = Ui.text(this, L.t("Uzaqdan idarə, bir toxunuşla", "Remote control, one tap away"),
                14, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);

        TextView by = Ui.text(this, L.t("Samir tərəfindən hazırlanıb", "Made by Samir"), 11, Ui.GRAY, false);
        by.setGravity(Gravity.CENTER);
        by.setPadding(0, Ui.dp(this, 36), 0, 0);
        root.addView(by);

        setContentView(root);
        boolean anim = Fx.animOn(this);
        animate(title, sub, by, anim);
        beam.play(BeamView.OPEN, null);
        Fx.play(this, Fx.OPEN);
        ui.postDelayed(this::go, anim ? SHOW_MS : 700);
    }

    private android.graphics.drawable.GradientDrawable ringDrawable(int color, int widthDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(0);
        g.setStroke(Ui.dp(this, widthDp), color);
        return g;
    }

    /** Hərflər aralı və görünməz başlayır, sonra yerinə yığılır (şüa ilə eyni anda). */
    private void animate(TextView title, View sub, View by, boolean anim) {
        if (!anim) return;
        title.setAlpha(0f);
        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(900);
        pulse.setInterpolator(new DecelerateInterpolator());
        pulse.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            title.setAlpha(v);
            title.setLetterSpacing(0.04f + 0.6f * (1f - v));
        });
        pulse.start();
        long delay = 500;
        for (View v : new View[]{sub, by}) {
            v.setAlpha(0f);
            v.setTranslationY(Ui.dp(this, 14));
            v.animate().alpha(1f).translationY(0).setStartDelay(delay).setDuration(450)
                    .setInterpolator(new DecelerateInterpolator()).start();
            delay += 150;
        }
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
