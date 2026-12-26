package az.samir.remote;

import android.content.Context;
import android.graphics.Bitmap;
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
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Captures the phone screen (for JPEG mode) — port2port 5.2.
 *
 * borrow()/giveBack(): Android 14+ allows only ONE VirtualDisplay per MediaProjection, so the H.264 encoder (VideoEncoder) doesn't make a second
 * one; this one draws for it meanwhile (setSurface).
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
    private long lastRotationCheck;
    private Bitmap latest;
    private volatile int[] size;
    private volatile long version;
    private boolean active;                   // somebody is connected; otherwise no pictures are made (battery)
    private volatile long activeAt;                    // when it was switched on, 0 = the first picture has arrived
    private int nudges;
    private int realW, realH;
    private Target borrower;                  // the VirtualDisplay currently draws for the H.264 encoder

    /** Turned: known at once. Asking for the size now and then (checkRotation) was up to a second late, with a tall picture of a sideways game. */
    private final Runnable look = this::onRotated;
    private final DisplayManager.DisplayListener turned = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayChanged(int id) {
            if (id != Display.DEFAULT_DISPLAY || !active) return;
            handler.removeCallbacks(look);
            onRotated();
            for (int ms : new int[]{20, 50, 100, 200, 400}) handler.postDelayed(look, ms);      // Android 12+ tells this app the new size a little later
        }

        @Override
        public void onDisplayAdded(int id) { }

        @Override
        public void onDisplayRemoved(int id) { }
    };

    /** Who gets the display instead of the JPEG reader. */
    interface Target {
        void resized(int w, int h);           // the screen turned: this is the size of the pictures from now on
    }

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
        vd = mp.createVirtualDisplay("port2port", cw, ch, dpi, 16 /* AUTO_MIRROR */,
                reader.getSurface(), null, handler);
        size = new int[]{cw, ch};
        setActive(false);
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) dm.registerDisplayListener(turned, handler);
    }

    /**
     * Sharing can be on for hours with nobody connected. The whole screen used to be copied all that time, 60–120 times a
     * second. Now the virtual display gets its surface only while somebody is connected (it is never created again:
     * Android 14+ allows only one).
     */
    synchronized void setActive(boolean on) {
        active = on;
        nudges = 0;
        activeAt = on ? System.currentTimeMillis() : 0;
        if (vd == null || borrower != null) return;
        if (on) {
            synchronized (lock) {                     // an old picture must not be the first thing the visitor sees
                if (latest != null) latest.recycle();
                latest = null;
            }
            restoreReader();
            size = new int[]{cw, ch};
        } else {
            try {
                vd.setSurface(null);
            } catch (Exception ignored) {
            }
        }
    }

    /** No picture although somebody is connected (seen from the stream thread): give the surface once more. */
    private synchronized void nudge() {
        if (!active || borrower != null || activeAt == 0 || nudges >= 3) return;
        if (System.currentTimeMillis() - activeAt < 1500) return;
        nudges++;
        activeAt = System.currentTimeMillis();
        restoreReader();
    }

    void stop() {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) dm.unregisterDisplayListener(turned);
        } catch (Exception ignored) {
        }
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

    /** The VirtualDisplay draws into this surface from now on. false → no VirtualDisplay. */
    synchronized boolean borrow(Surface target, Target who) {
        if (vd == null || target == null) return false;
        try {
            borrower = who;
            vd.setSurface(null);
            who.resized(cw, ch);
            vd.resize(cw, ch, dpi);
            vd.setSurface(target);
            size = new int[]{cw, ch};             // turned just before: no JPEG picture came any more that would have said so
            return true;
        } catch (Exception e) {
            borrower = null;
            restoreReader();
            return false;
        }
    }

    /** Return the VirtualDisplay to JPEG capture (ImageReader). */
    synchronized void giveBack(Target who) {
        if (borrower != who) return;
        borrower = null;
        synchronized (lock) {                         // from before the video
            if (latest != null) latest.recycle();
            latest = null;
        }
        nudges = 0;
        activeAt = active ? System.currentTimeMillis() : 0;
        restoreReader();
    }

    Handler handler() {
        return handler;
    }

    private void restoreReader() {
        if (vd == null) return;
        try {
            vd.setSurface(null);
            computeSize();
            ImageReader old = reader;
            reader = newReader();                 // fresh reader — no old, stuck buffers
            vd.resize(cw, ch, dpi);
            if (active) vd.setSurface(reader.getSurface());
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
        realW = p.x;
        realH = p.y;
    }

    void checkRotation() {
        long now = System.currentTimeMillis();
        if (now - lastRotationCheck < 700) return;
        lastRotationCheck = now;
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;      // turned, unfolded, or another resolution was chosen
        handler.post(this::onRotated);
    }

    private synchronized void onRotated() {
        android.util.Log.i("SBTEST", "ROTATED " + System.currentTimeMillis() + " real " + realSize() + " had " + realW + "x" + realH);
        try {
            Point p = realSize();
            if (vd == null || p.x == realW && p.y == realH) return;      // another change of the display, or already done
            if (borrower != null) {
                // streamVideo() notices the new size and starts the encoder again with it
                computeSize();
                borrower.resized(cw, ch);
                vd.resize(cw, ch, dpi);
                size = new int[]{cw, ch};
                return;
            }
            computeSize();
            ImageReader old = reader;
            reader = newReader();
            // the surface first: Android 14+ fits the screen into the one it has when the size changes, and left the picture cut off otherwise
            if (active) vd.setSurface(reader.getSurface());
            else size = new int[]{cw, ch};
            vd.resize(cw, ch, dpi);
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

    private synchronized void onImage(ImageReader r) {
        android.util.Log.i("SBTEST", "LATE? " + System.currentTimeMillis() + " " + (r != reader) + " " + (borrower != null) + " " + r.getWidth() + "x" + r.getHeight());
        if (r != reader || borrower != null) return;      // late, from before the turn or before H.264: its size would be taken for the present one
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            Image.Plane plane = img.getPlanes()[0];
            int ps = plane.getPixelStride();
            int rs = plane.getRowStride();
            int bw = rs / ps;
            int iw = img.getWidth(), ih = img.getHeight();
            android.util.Log.i("SBTEST", "IMAGE " + System.currentTimeMillis() + " " + iw + "x" + ih);
            ByteBuffer buf = plane.getBuffer();
            synchronized (lock) {
                if (latest == null || latest.getWidth() != bw || latest.getHeight() != ih) {
                    if (latest != null) latest.recycle();
                    latest = null;
                    latest = Bitmap.createBitmap(bw, ih, Bitmap.Config.ARGB_8888);
                }
                buf.rewind();
                latest.copyPixelsFromBuffer(buf);
                size = new int[]{iw, ih};
            }
            version++;
            activeAt = 0;
        } catch (Exception | OutOfMemoryError ignored) {      // no memory: this one picture is left out, not the whole app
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
            if (latest == null || s == null) {
                if (handler != null) handler.post(this::nudge);
                return null;
            }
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
