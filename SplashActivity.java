package nxy.io.port2port;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/** The opening (SplashView) with its sound. A tap or a key skips it. */
public class SplashActivity extends Activity {
    private SplashView film;
    private boolean went, left;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ActivityManager.RecentTaskInfo task = b == null ? openBelow() : null;
        if (b != null || task != null) {           // made again by the system after the opening was left, or the program is still open → no opening
            went = true;
            ComponentName open = task == null ? null : task.baseActivity;
            String c = open == null ? "" : open.getClassName();
            // several pages are open (setup, main screen, a connection): the uppermost stays, a second main screen would lie over it
            if ((task == null || task.numActivities == 2) && !c.equals(MainActivity.class.getName()) && !c.equals(SplashActivity.class.getName()))
                startActivity(new Intent(this, MainActivity.class));
            overridePendingTransition(0, 0);
            finish();                              // what was open is seen again
            return;
        }
        L.load(this);
        Ui.loadTheme(this);
        android.content.Context app = getApplicationContext();
        new Thread(() -> DeviceKey.get(app), "device-key").start();      // slow on some phones → ready before the main screen asks for the ID
        fullWindow();
        // Android 12+: the system slides the first page up when it takes its start picture away; the film must stand still
        if (Build.VERSION.SDK_INT >= 31) getSplashScreen().setOnExitAnimationListener(v -> v.remove());
        film = new SplashView(this, Fx.animOn(this), () -> Fx.play(this, Fx.OPEN), this::go);
        film.setOnClickListener(v -> go());
        film.setFocusable(false);                  // Android lays a light veil over a focused view when no finger is used (keyboard, mouse)
        setContentView(film);
    }

    /** The task when a page of the program is under this one in it (opened from a notification, then the icon was tapped); null = opened anew.
     *  Asks the system, not a variable of the process: with sharing or Accessibility on, the process lives on after the program
     *  is removed from the recent apps. */
    @SuppressWarnings("deprecation")
    private ActivityManager.RecentTaskInfo openBelow() {
        if (isTaskRoot()) return null;
        try {
            for (ActivityManager.AppTask t : getSystemService(ActivityManager.class).getAppTasks()) {
                ActivityManager.RecentTaskInfo i = t.getTaskInfo();
                if (i.id == getTaskId() && i.numActivities > 1) return i;
            }
        } catch (Exception ignored) {
        }
        return null;                               // started inside the task of another app
    }

    /** The film goes behind the status and navigation bar and the camera hole; the bars are see-through with light icons. */
    @SuppressWarnings("deprecation")
    private void fullWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(SplashView.BACK));
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams p = w.getAttributes();
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(p);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (!e.isSystem() && e.getAction() == KeyEvent.ACTION_DOWN && film != null) {      // not Back, volume…
            go();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void go() {
        if (went || isFinishing()) return;
        went = true;
        film.stop();
        startActivity(new Intent(this, MainActivity.class));
        int in = Fx.animOn(this) ? android.R.anim.fade_in : 0, out = in == 0 ? 0 : R.anim.hold;
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, in, out);
        } else {
            overridePendingTransition(in, out);
        }
        finish();
    }

    /** The screen was locked or another app opened during the opening: it doesn't go on there, the program opens on return. */
    @Override
    protected void onStop() {
        super.onStop();
        if (film == null || went) return;
        left = true;
        film.stop();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (left) go();
    }

    @Override
    protected void onDestroy() {
        if (film != null) film.stop();
        super.onDestroy();
    }
}
