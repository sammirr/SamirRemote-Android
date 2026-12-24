package az.samir.remote;
import android.app.Activity; import android.content.Intent; import android.graphics.*; import android.os.*; import android.view.View; import android.media.projection.MediaProjectionManager;
/** Only on the test branch. */
public class TestActivity extends Activity {
    static boolean moving = true; static View v; static int n;
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        VideoEncoder.allowSoftware = true;
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        v = new View(this) { final Paint p = new Paint(); protected void onDraw(Canvas c) { int w = getWidth(), h = getHeight(), q = Math.min(w, h) / 4; c.drawColor(Color.rgb(90, 90, 90));
            p.setColor(Color.RED); c.drawRect(0, 0, q, q, p); p.setColor(Color.GREEN); c.drawRect(w - q, 0, w, q, p); p.setColor(Color.BLUE); c.drawRect(0, h - q, q, h, p); p.setColor(Color.WHITE); c.drawRect(w - q, h - q, w, h, p);
            if (moving) n++; for (int i = 0; i < 12; i++) { p.setColor(Color.HSVToColor(new float[]{i * 30, 1, 1})); float x = (n * (6 + i) + i * 97) % w; c.drawRect(x, h / 2f - 6 * 30 + i * 30, x + 90, h / 2f - 6 * 30 + i * 30 + 26, p); }
            p.setColor(Color.BLACK); p.setTextSize(60); c.drawText("picture " + n, w / 2f - 160, h / 2f + 260, p); if (moving) postInvalidateOnAnimation(); } };
        setContentView(v);
        if (HostService.instance == null) { try { HostPrefs.setPassword(this, "test-pass-123"); HostPrefs.setMode(this, HostPrefs.MODE_PASSWORD); } catch (Exception e) { android.util.Log.e("SBTEST", "pw", e); }
            startActivityForResult(((MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE)).createScreenCaptureIntent(), 5); }
    }
    protected void onNewIntent(Intent i) { moving = i.getBooleanExtra("moving", true); if (i.getBooleanExtra("one", false)) n += 7; v.invalidate(); android.util.Log.i("SBTEST", "moving " + moving + " n " + n); }
    protected void onActivityResult(int q, int r, Intent d) { android.util.Log.i("SBTEST", "projection " + r + " " + d); if (d != null) startForegroundService(new Intent(this, HostService.class).setAction(HostService.ACT_START).putExtra("code", r).putExtra("data", d)); }
}
