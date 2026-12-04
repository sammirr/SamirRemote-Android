package az.samir.remote;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Captures the phone screen (for JPEG mode) — SamirBeam 5.2.
 *
 * New in 5.2: borrow()/giveBack(). Android 14+ allows only ONE VirtualDisplay per MediaProjection.
 * The H.264 encoder (VideoEncoder) no longer creates a second VirtualDisplay; it borrows this one:
 * resize() + setSurface(encoder surface). It gives it back when done.
 * If the screen rotates while borrowed only the size is updated — streamVideo() notices and restarts the encoder at the new size.
 */
final class ScreenCapture implements PhoneHost.Screen {
    private static final int MAX_LONG = 1600;

    private final Context ctx;
    private final MediaProjection mp;
    private final Object lock = new Object();
    private HandlerThread thread;
    private Handler handler;
    private ImageReader reader;
    private VirtualDisplay vd;
    private int cw, ch, dpi;
    private boolean landscape;
    private long lastRotationCheck;
    private Bitmap latest;
    private volatile int[] size;
    private volatile long version;
    private boolean borrowed;                 // the VirtualDisplay is currently with the H.264 encoder

    ScreenCapture(Context ctx, MediaProjection mp) {
        this.ctx = ctx;
        this.mp = mp;
    }

    void start(MediaProjection.Callback cb) {
        thread = new HandlerThread("screen-capture");
        thread.start();
        handler = new Handler(thread.getLooper());
        mp.registerCallback(cb, handler);
        computeSize();
        reader = newReader();
        vd = mp.createVirtualDisplay("SamirRemote", cw, ch, dpi, 16 /* AUTO_MIRROR */,
                reader.getSurface(), null, handler);
    }

    void stop() {
        try {
            if (vd != null) vd.release();
        } catch (Exception ignored) {
        }
        try {
            if (reader != null) reader.close();
        } catch (Exception ignored) {
        }
        try {
            mp.stop();
        } catch (Exception ignored) {
        }
        if (thread != null) thread.quitSafely();
        synchronized (lock) {
            if (latest != null) latest.recycle();
            latest = null;
        }
        size = null;
    }

    // ------------------------------------------------------------ borrowing for H.264 (5.2)

    /** Point the VirtualDisplay at the encoder surface. false → no VirtualDisplay. */
    synchronized boolean borrow(Surface target, int w, int h) {
        if (vd == null || target == null) return false;
        try {
            borrowed = true;
            vd.setSurface(null);
            vd.resize(w, h, dpi);
            vd.setSurface(target);
            return true;
        } catch (Exception e) {
            borrowed = false;
            restoreReader();
            return false;
        }
    }

    /** Return the VirtualDisplay to JPEG capture (ImageReader). */
    synchronized void giveBack() {
        if (!borrowed) return;
        borrowed = false;
        restoreReader();
    }

    private void restoreReader() {
        if (vd == null) return;
        try {
            vd.setSurface(null);
            computeSize();
            ImageReader old = reader;
            reader = newReader();                 // fresh reader — no old, stuck buffers
            vd.resize(cw, ch, dpi);
            vd.setSurface(reader.getSurface());
            if (old != null) old.close();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ size / rotation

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
        double k = Math.min(1.0, (double) MAX_LONG / Math.max(p.x, p.y));
        cw = Math.max(2, ((int) (p.x * k)) & ~1);
        ch = Math.max(2, ((int) (p.y * k)) & ~1);
        landscape = p.x > p.y;
    }

    void checkRotation() {
        long now = System.currentTimeMillis();
        if (now - lastRotationCheck < 700) return;
        lastRotationCheck = now;
        Point p = realSize();
        boolean land = p.x > p.y;
        if (land == landscape) return;
        handler.post(this::onRotated);
    }

    private synchronized void onRotated() {
        try {
            if (borrowed) {
                // The VirtualDisplay is with the encoder — don't touch it, only report the new size.
                // streamVideo() will notice the size change and restart the encoder at the new size.
                computeSize();
                size = new int[]{cw, ch};
                return;
            }
            computeSize();
            ImageReader old = reader;
            reader = newReader();
            vd.resize(cw, ch, dpi);
            vd.setSurface(reader.getSurface());
            old.close();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ kadrlar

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
            Image.Plane plane = img.getPlanes()[0];
            int ps = plane.getPixelStride();
            int rs = plane.getRowStride();
            int bw = rs / ps;
            int iw = img.getWidth(), ih = img.getHeight();
            ByteBuffer buf = plane.getBuffer();
            synchronized (lock) {
                if (latest == null || latest.getWidth() != bw || latest.getHeight() != ih) {
                    if (latest != null) latest.recycle();
                    latest = Bitmap.createBitmap(bw, ih, Bitmap.Config.ARGB_8888);
                }
                buf.rewind();
                latest.copyPixelsFromBuffer(buf);
                size = new int[]{iw, ih};
            }
            version++;
        } catch (Exception ignored) {
        } finally {
            if (img != null) {
                try {
                    img.close();
                } catch (Exception ignored) {
                }
            }
        }
        checkRotation();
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
            int w = Math.min(s[0], latest.getWidth());
            int h = Math.min(s[1], latest.getHeight());
            Bitmap crop = Bitmap.createBitmap(latest, 0, 0, w, h);
            if (tw == w && th == h) {
                bmp = crop == latest ? latest.copy(Bitmap.Config.ARGB_8888, false) : crop;
            } else {
                Bitmap sc = Bitmap.createScaledBitmap(crop, tw, th, true);
                if (crop != sc && crop != latest) crop.recycle();
                bmp = sc;
            }
        }
        return new PhoneHost.Img() {
            @Override
            public byte[] jpeg(int x, int y, int w, int h, int quality) {
                Bitmap part = (x == 0 && y == 0 && w == bmp.getWidth() && h == bmp.getHeight())
                        ? bmp : Bitmap.createBitmap(bmp, x, y, w, h);
                ByteArrayOutputStream bo = new ByteArrayOutputStream(65536);
                part.compress(Bitmap.CompressFormat.JPEG, quality, bo);
                if (part != bmp) part.recycle();
                return bo.toByteArray();
            }

            @Override
            public int[] pixels() {
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                return px;
            }

            @Override
            public void release() {
                bmp.recycle();
            }
        };
    }
}
