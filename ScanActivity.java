package nxy.io.port2port;

import android.app.Activity;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.EnumMap;
import java.util.Map;

/** Reads a port2port QR code with the camera and connects right away. */
@SuppressWarnings("deprecation")
public class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Camera camera;
    private volatile boolean busy, done;
    private long lastTry;
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);
        Ui.bars(this, false, 0xFF000000);                // this page is dark in every theme
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        FrameLayout root = new FrameLayout(this);
        SurfaceView sv = new SurfaceView(this);
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        TextView hint = Ui.text(this, L.t("Qarşı telefondakı QR kodu kameraya tut", "Point the camera at the QR code on the other phone"), 16, Ui.LIGHT, true);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(0x99000000);
        hint.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        root.addView(hint, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        sv.getHolder().addCallback(this);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        try {
            camera = Camera.open();
            if (camera == null) throw new RuntimeException(L.t("kamera yoxdur", "no camera"));
            camera.setDisplayOrientation(90);
            Camera.Parameters p = camera.getParameters();
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);
            camera.setPreviewDisplay(holder);
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            Toast.makeText(this, L.t("Kameranı açmaq olmadı: ", "Couldn't open the camera: ") + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        release();
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        long now = System.currentTimeMillis();
        if (busy || done || now - lastTry < 250) return;
        lastTry = now;
        busy = true;
        Camera.Size s;
        try {
            s = cam.getParameters().getPreviewSize();
        } catch (Exception e) {
            busy = false;
            return;
        }
        final int w = s.width, h = s.height;
        final byte[] copy = data.clone();
        new Thread(() -> {
            try {
                PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(copy, w, h, 0, 0, w, h, false);
                Result r = reader.decode(new BinaryBitmap(new HybridBinarizer(src)), hints);
                Object[] a = Qr.parse(r.getText());
                if (a != null && !done) {
                    done = true;
                    ui.post(() -> open((String) a[0], (Integer) a[1], (Integer) a[2]));
                }
            } catch (Exception ignored) {
            } finally {
                reader.reset();
                busy = false;
            }
        }).start();
    }

    private void open(String host, int port, int type) {
        if (type < 0) {                                  // 9.2: old QR without a type — use what we already know
            Devices.Device known = Devices.get(this, host, port);
            if (known != null) type = known.type();
        }
        Intent i = new Intent(this, ViewerActivity.class);
        i.putExtra("host", host);
        i.putExtra("port", port);
        i.putExtra("type", type);
        startActivity(i);
        finish();
    }

    private void release() {
        if (camera != null) {
            try {
                camera.setPreviewCallback(null);
                camera.stopPreview();
            } catch (Exception ignored) {
            }
            camera.release();
            camera = null;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        release();
        finish();
    }
}
