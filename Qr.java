package nxy.io.port2port;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.Map;

/** Turns the address into a QR code. */
final class Qr {
    private Qr() {}

    static Bitmap bitmap(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 1);
        BitMatrix m = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        int w = m.getWidth(), h = m.getHeight();
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                px[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.setPixels(px, 0, w, 0, 0, w, h);
        return b;
    }

    /** "port2port://100.1.2.3:5900", "100.1.2.3:5900" or "100.1.2.3" → {host, port}; null if invalid. */
    static Object[] parse(String text) {
        if (text == null) return null;
        String t = text.trim();
        int s = t.indexOf("://");                        // whatever stands before the address (it was another word up to 18.0)
        if (s >= 0) t = t.substring(s + 3);
        int type = -1;                                   // 9.2: {host, port, type}  type: 1 phone, 0 pc, -1 unknown
        int q = t.indexOf('?');
        if (q >= 0) {
            String qs = t.substring(q + 1).toLowerCase();
            if (qs.contains("t=phone")) type = 1;
            else if (qs.contains("t=pc")) type = 0;
            t = t.substring(0, q);
        }
        if (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        try {
            Object[] a = Devices.parseAddress(t);
            return new Object[]{a[0], a[1], type};
        } catch (Exception e) {
            return null;
        }
    }
}
