package az.samir.remote;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Proqram açılanda çıxan qısa qarşılama ekranı. */
public class SplashActivity extends Activity {
    // ← Qarşılama sözünü burada dəyiş:
    private static final String WELCOME = "SamirBeam";
    private static final String SUBTITLE = "Samir tərəfindən hazırlanıb";
    private static final long SHOW_MS = 1500;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean went;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Ui.BG);
        root.setOnClickListener(v -> go());

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        int s = Ui.dp(this, 110);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(s, s);
        root.addView(icon, il);

        TextView title = Ui.text(this, WELCOME, 26, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(Ui.dp(this, 24), Ui.dp(this, 22), Ui.dp(this, 24), Ui.dp(this, 6));
        root.addView(title);

        TextView sub = Ui.text(this, SUBTITLE, 14, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);

        setContentView(root);

        // kiçik animasiya: ikon böyüyür, yazı yumşaq görünür
        animate(icon, title, sub);
        ui.postDelayed(this::go, SHOW_MS);
    }

    private void animate(View icon, View title, View sub) {
        icon.setScaleX(0.6f);
        icon.setScaleY(0.6f);
        icon.setAlpha(0f);
        ObjectAnimator.ofFloat(icon, "scaleX", 0.6f, 1f).setDuration(500).start();
        ObjectAnimator.ofFloat(icon, "scaleY", 0.6f, 1f).setDuration(500).start();
        ObjectAnimator a = ObjectAnimator.ofFloat(icon, "alpha", 0f, 1f);
        a.setDuration(450);
        a.start();
        for (View v : new View[]{title, sub}) {
            v.setAlpha(0f);
            v.setTranslationY(Ui.dp(this, 12));
            v.animate().alpha(1f).translationY(0).setStartDelay(220).setDuration(450)
                    .setInterpolator(new DecelerateInterpolator()).start();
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
        super.onDestroy();
    }
}
