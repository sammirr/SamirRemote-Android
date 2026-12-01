package az.samir.remote;

import android.animation.ObjectAnimator;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Açılış ekranı: yaşıl halqa içində loqo, "Samir" + yaşıl "Beam", yumşaq animasiya. */
public class SplashActivity extends Activity {
    private static final long SHOW_MS = 1600;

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

        // loqo: nəbz edən xarici halqa + yaşıl çərçivəli dairə + ikon
        FrameLayout logo = new FrameLayout(this);
        int outer = Ui.dp(this, 150), inner = Ui.dp(this, 112), icon = Ui.dp(this, 78);
        View halo = new View(this);
        halo.setBackground(ringDrawable(Ui.ACCENT_LINE, 2));
        logo.addView(halo, new FrameLayout.LayoutParams(outer, outer, Gravity.CENTER));
        View ring = new View(this);
        android.graphics.drawable.GradientDrawable rd = ringDrawable(Ui.ACCENT, 2);
        rd.setColor(Ui.TILEICON);
        ring.setBackground(rd);
        logo.addView(ring, new FrameLayout.LayoutParams(inner, inner, Gravity.CENTER));
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.mipmap.ic_launcher);
        logo.addView(iv, new FrameLayout.LayoutParams(icon, icon, Gravity.CENTER));
        root.addView(logo, new LinearLayout.LayoutParams(outer, outer));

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
        animate(logo, halo, title, sub, by);
        ui.postDelayed(this::go, SHOW_MS);
    }

    private android.graphics.drawable.GradientDrawable ringDrawable(int color, int widthDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(0);
        g.setStroke(Ui.dp(this, widthDp), color);
        return g;
    }

    private void animate(View logo, View halo, View title, View sub, View by) {
        logo.setScaleX(0.7f);
        logo.setScaleY(0.7f);
        logo.setAlpha(0f);
        logo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(520)
                .setInterpolator(new DecelerateInterpolator()).start();
        pulse = ValueAnimator.ofFloat(0.85f, 1.08f);          // xarici halqa yavaşca "nəfəs alır"
        pulse.setDuration(900);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            halo.setScaleX(v);
            halo.setScaleY(v);
            halo.setAlpha(1.6f - v);
        });
        pulse.start();
        long delay = 200;
        for (View v : new View[]{title, sub, by}) {
            v.setAlpha(0f);
            v.setTranslationY(Ui.dp(this, 14));
            v.animate().alpha(1f).translationY(0).setStartDelay(delay).setDuration(450)
                    .setInterpolator(new DecelerateInterpolator()).start();
            delay += 120;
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
