package az.samir.remote;
/** Only on the test branch: a game, in a process of its own. */
public class GameActivity extends android.app.Activity {
    protected void onCreate(android.os.Bundle b) { super.onCreate(b);
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (android.os.Build.VERSION.SDK_INT >= 28) getWindow().getAttributes().layoutInDisplayCutoutMode = 1;
            setContentView(new android.view.View(this) { int n; final android.graphics.Paint p = new android.graphics.Paint();
                protected void onSizeChanged(int w, int h, int a, int b) { android.util.Log.i("SBTEST", "GAME " + System.currentTimeMillis() + " " + w + "x" + h); }
                protected void onDraw(android.graphics.Canvas c) { if (n % 70 == 0) android.util.Log.i("SBTEST", "GAMEDRAW " + System.currentTimeMillis()); c.drawColor(0xFF286EC8); p.setColor(0xFFFFFFFF); n = (n + 7) % 200; float q = getHeight() / 2f; c.drawCircle(getWidth() / 2f + n - 100, q, q / 4, p); postInvalidateDelayed(50); }
                public boolean onTouchEvent(android.view.MotionEvent e) { android.util.Log.i("SBTEST", "touch " + e.getAction() + " " + e.getX() / getWidth() + " " + e.getY() / getHeight() + " w " + getWidth()); return true; } });     }
}
