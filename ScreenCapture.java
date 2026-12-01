package az.samir.remote;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** MediaProjection ilə telefon ekranını tutur. Ekran yalnız dəyişəndə yeni kadr gəlir. */
final class ScreenCapture implements PhoneHost.Screen {
    private static final int MAX_LONG = 1600;     // tutma ölçüsü (yaddaş və sürət üçün)

    private final Context ctx;
    private final MediaProjection mp;
    private HandlerThread thread;
    private Handler handler;
    private VirtualDisplay vd;
    private ImageReader reader;
    private int cw, ch, dpi;
    private boolean landscape;

    private final Object lock = new Object();
    private Bitmap latest;                        // eni rowStride/pixelStride ola bilər — cw qədərini götürürük
    private volatile long version;
    private volatile int[] size;
    private long lastRotationCheck;

    ScreenCapture(Context ctx, MediaProjection mp) {
        this.ctx = ctx;
        this.mp = mp;
    }

    void start(MediaProjection.Callback onStop) {
        thread = new HandlerThread("screen-capture");
        thread.start();
        handler = new Handler(thread.getLooper());
        mp.registerCallback(onStop, handler);     // Android 14: virtual display-dən əvvəl lazımdır
        computeSize();
        reader = newReader();
        vd = mp.createVirtualDisplay("SamirRemote", cw, ch, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
    }

    void stop() {
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        try { mp.stop(); } catch (Exception ignored) {}
        if (thread != null) thread.quitSafely();
        synchronized (lock) {
            if (latest != null) latest.recycle();
            latest = null;
        }
        size = null;
    }

    private Point realSize() {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        wm.getDefaultDisplay().getRealSize(p);
        return p;
    }

    private void computeSize() {
        Point p = realSize();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        dpi = dm.densityDpi;
        double k = Math.min(1.0, MAX_LONG / (double) Math.max(p.x, p.y));
        cw = Math.max(2, ((int) (p.x * k)) & ~1);
        ch = Math.max(2, ((int) (p.y * k)) & ~1);
        landscape = p.x > p.y;
    }

    private ImageReader newReader() {
        ImageReader r = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2);
        r.setOnImageAvailableListener(this::onImage, handler);
        return r;
    }

    private void onImage(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            Image.Plane pl = img.getPlanes()[0];
            int pixelStride = pl.getPixelStride();
            int rowStride = pl.getRowStride();
            int bw = rowStride / pixelStride;
            int w = img.getWidth(), h = img.getHeight();
            ByteBuffer buf = pl.getBuffer();
            synchronized (lock) {
                if (latest == null || latest.getWidth() != bw || latest.getHeight() != h) {
                    if (latest != null) latest.recycle();
                    latest = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888);
                }
                buf.rewind();
                latest.copyPixelsFromBuffer(buf);
                size = new int[]{w, h};
            }
            version++;
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
        checkRotation();
    }

    /** Telefon döndərilibsə tutma ölçüsünü dəyişir. */
    void checkRotation() {
        long now = System.currentTimeMillis();
        if (now - lastRotationCheck < 700) return;
        lastRotationCheck = now;
        Point p = realSize();
        boolean land = p.x > p.y;
        if (land == landscape) return;
        handler.post(() -> {
            try {
                computeSize();
                ImageReader old = reader;
                reader = newReader();
                vd.resize(cw, ch, dpi);
                vd.setSurface(reader.getSurface());
                old.close();
            } catch (Exception ignored) {
            }
        });
    }

    // ------------------------------------------------------------ PhoneHost.Screen
    @Override
    public int[] size() {
        if (handler != null && System.currentTimeMillis() - lastRotationCheck > 1000) checkRotation();
        return size;
    }

    @Override
    public long version() {
        return version;
    }

    @Override
    public PhoneHost.Img scaled(int tw, int th) {
        final Bitmap bmp;
        synchronized (lock) {
            int[] s = size;
            if (latest == null || s == null) return null;
            int sw = Math.min(s[0], latest.getWidth()), sh = Math.min(s[1], latest.getHeight());
            Bitmap cropped = Bitmap.createBitmap(latest, 0, 0, sw, sh);    // kopya (latest dəyişə bilər)
            if (tw == sw && th == sh) {
                bmp = cropped == latest ? latest.copy(Bitmap.Config.ARGB_8888, false) : cropped;
            } else {
                bmp = Bitmap.createScaledBitmap(cropped, tw, th, true);
                if (cropped != bmp && cropped != latest) cropped.recycle();
            }
        }
        return new PhoneHost.Img() {
            @Override
            public int[] pixels() {
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                return px;
            }

            @Override
            public byte[] jpeg(int x, int y, int w, int h, int quality) {
                Bitmap sub = (x == 0 && y == 0 && w == bmp.getWidth() && h == bmp.getHeight())
                        ? bmp : Bitmap.createBitmap(bmp, x, y, w, h);
                ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
                sub.compress(Bitmap.CompressFormat.JPEG, quality, out);
                if (sub != bmp) sub.recycle();
                return out.toByteArray();
            }

            @Override
            public void release() {
                bmp.recycle();
            }
        };
    }
}
