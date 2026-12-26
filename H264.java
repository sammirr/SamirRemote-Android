package nxy.io.port2port;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The encoder's output as it goes on the wire — the same as AnnexB in Pixels.cs on the computer: extras dropped, the header (SPS) rewritten so
 * that every decoder shows a picture at once instead of holding some back, and SPS+PPS in front of every key picture.
 */
final class H264 {
    private byte[] config;                          // the last SPS + PPS

    /** null = nothing to show in there. key[0] = a picture that needs no earlier one. */
    byte[] prepare(byte[] au, boolean[] key) {
        key[0] = false;
        ByteArrayOutputStream sps = new ByteArrayOutputStream(), pps = new ByteArrayOutputStream(), rest = new ByteArrayOutputStream(au.length + 64);
        for (int[] n : nals(au)) {
            int t = au[n[0]] & 31;
            if (t == 7) {
                byte[] f = fixSps(cut(au, n[0], n[1]));
                put(sps, f, 0, f.length);
            } else if (t == 8) put(pps, au, n[0], n[1]);
            else if (t != 6 && t != 9 && t != 12) {             // not needed: SEI, delimiter, filler
                if (t == 5) key[0] = true;
                put(rest, au, n[0], n[1]);
            }
        }
        if (sps.size() > 0 && pps.size() > 0) {
            byte[] p = pps.toByteArray();
            sps.write(p, 0, p.length);
            config = sps.toByteArray();
        }
        if (rest.size() == 0) return null;
        if (!key[0]) return rest.toByteArray();
        if (config == null) throw new IllegalStateException("key picture without a header");
        byte[] r = rest.toByteArray(), o = new byte[config.length + r.length];
        System.arraycopy(config, 0, o, 0, config.length);
        System.arraycopy(r, 0, o, config.length, r.length);
        return o;
    }

    private static byte[] cut(byte[] d, int off, int len) {
        byte[] r = new byte[len];
        System.arraycopy(d, off, r, 0, len);
        return r;
    }

    private static void put(ByteArrayOutputStream o, byte[] d, int off, int len) {
        o.write(0);
        o.write(0);
        o.write(0);
        o.write(1);
        o.write(d, off, len);
    }

    /** {offset, length} of every NAL unit between the start codes. */
    static List<int[]> nals(byte[] d) {
        List<int[]> l = new ArrayList<>();
        int start = -1;
        for (int i = 0; i + 2 < d.length; i++) {
            if (d[i + 2] > 1 || d[i + 2] < 0) {              // no start code can begin at i, i+1 or i+2
                i += 2;
                continue;
            }
            if (d[i] != 0 || d[i + 1] != 0 || d[i + 2] != 1) continue;
            if (start >= 0) add(l, d, start, i);
            start = i + 3;
            i += 2;
        }
        if (start >= 0) add(l, d, start, d.length);
        return l;
    }

    private static void add(List<int[]> l, byte[] d, int from, int to) {
        while (to > from && d[to - 1] == 0) to--;            // trailing zeros belong to the next start code
        if (to > from) l.add(new int[]{from, to - from});
    }

    // ------------------------------------------------------------ SPS
    static byte[] fixSps(byte[] nal) {
        try {
            return rewrite(nal);
        } catch (RuntimeException e) {                       // an unusual header stays as it is
            return nal;
        }
    }

    private static final class Bits {
        final byte[] d;
        int p;

        Bits(byte[] d) {
            this.d = d;
        }

        int bit() {
            if (p >= d.length * 8) throw new IllegalStateException("end");
            int b = d[p >> 3] >> (7 - (p & 7)) & 1;
            p++;
            return b;
        }

        long u(int n) {
            long v = 0;
            while (n-- > 0) v = v << 1 | bit();
            return v;
        }

        long ue() {
            int z = 0;
            while (bit() == 0) if (++z > 31) throw new IllegalStateException("ue");
            return (1L << z) - 1 + u(z);
        }
    }

    private static final class Out {
        final ByteArrayOutputStream o = new ByteArrayOutputStream();
        int cur, n;

        void bit(int b) {
            cur = cur << 1 | b;
            if (++n == 8) {
                o.write(cur);
                cur = n = 0;
            }
        }

        void u(long v, int bits) {
            for (int i = bits - 1; i >= 0; i--) bit((int) (v >> i & 1));
        }

        void ue(long v) {
            int len = 64 - Long.numberOfLeadingZeros(v + 1);
            u(0, len - 1);
            u(v + 1, len);
        }

        byte[] end() {
            bit(1);
            while (n != 0) bit(0);
            return o.toByteArray();
        }
    }

    private static long ue(Bits r, Out w) {
        long v = r.ue();
        w.ue(v);
        return v;
    }

    private static long u(Bits r, Out w, int n) {
        long v = r.u(n);
        w.u(v, n);
        return v;
    }

    private static byte[] rewrite(byte[] nal) {
        ByteArrayOutputStream clean = new ByteArrayOutputStream();
        for (int i = 1, z = 0; i < nal.length; i++) {        // remove the 00 00 03 escapes
            if (z >= 2 && nal[i] == 3) {
                z = 0;
                continue;
            }
            z = nal[i] == 0 ? z + 1 : 0;
            clean.write(nal[i]);
        }
        Bits r = new Bits(clean.toByteArray());
        Out w = new Out();
        int profile = (int) u(r, w, 8);
        u(r, w, 16);                                         // constraint flags + level
        ue(r, w);                                            // sps id
        switch (profile) {
            case 100: case 110: case 122: case 244: case 44: case 83: case 86: case 118: case 128:
                if (ue(r, w) == 3) u(r, w, 1);
                ue(r, w);
                ue(r, w);
                u(r, w, 1);
                if (u(r, w, 1) != 0) throw new IllegalStateException("scaling matrix");
                break;
            default:
                break;
        }
        ue(r, w);                                            // log2_max_frame_num
        long poc = ue(r, w);
        if (poc == 0) ue(r, w);
        else if (poc == 1) {
            u(r, w, 1);
            ue(r, w);                                        // signed values have the same bits as unsigned ones
            ue(r, w);
            long n = ue(r, w);
            if (n > 255) throw new IllegalStateException("poc cycle");
            for (long i = 0; i < n; i++) ue(r, w);
        }
        long refs = ue(r, w);
        u(r, w, 1);
        ue(r, w);
        ue(r, w);
        if (u(r, w, 1) == 0) u(r, w, 1);
        u(r, w, 1);
        if (u(r, w, 1) != 0) for (int i = 0; i < 4; i++) ue(r, w);      // cropping
        w.bit(1);                                            // our own VUI
        w.u(0, 2);                                           // no aspect ratio, no overscan
        w.bit(1);                                            // video signal type:
        w.u(5, 3);
        w.bit(0);                                            // limited range
        w.bit(1);
        w.u(0x010101, 24);                                   // BT.709
        w.u(0, 5);                                           // no chroma location, timing, HRD, pic_struct
        w.bit(1);                                            // bitstream restriction:
        w.bit(1);
        w.ue(0);
        w.ue(0);
        w.ue(16);
        w.ue(16);
        w.ue(0);                                             // pictures are never reordered
        w.ue(Math.max(1, refs));                             // …and never held back longer than needed
        byte[] body = w.end();
        ByteArrayOutputStream o = new ByteArrayOutputStream(body.length + 8);
        o.write(nal[0]);
        int zeros = 0;
        for (byte b : body) {
            if (zeros >= 2 && b >= 0 && b <= 3) {
                o.write(3);
                zeros = 0;
            }
            o.write(b);
            zeros = b == 0 ? zeros + 1 : 0;
        }
        return o.toByteArray();
    }
}
