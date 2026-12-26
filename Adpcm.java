package nxy.io.port2port;

import java.nio.ByteBuffer;

/**
 * IMA ADPCM (4 bit) — compresses audio 4x, also easy to decode with Python on the computer.
 * Packet ('O' message):  codec u8 (1) · channels u8 · rate u32 · start i16 · index u8 · sample count u16 · data
 */
public final class Adpcm {
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707,
            1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845,
            8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};

    private int pred, index;

    /** Turns mono 16-bit samples into a packet. */
    public byte[] encode(short[] s, int n, int rate) {
        ByteBuffer b = ByteBuffer.allocate(11 + (n + 1) / 2);
        b.put((byte) 1).put((byte) 1).putInt(rate).putShort((short) pred).put((byte) index).putShort((short) n);
        int acc = 0;
        for (int i = 0; i < n; i++) {
            int code = encodeSample(s[i]);
            if ((i & 1) == 0) acc = code;
            else b.put((byte) (acc | (code << 4)));
        }
        if ((n & 1) == 1) b.put((byte) acc);
        return b.array();
    }

    private int encodeSample(int sample) {
        int step = STEP[index];
        int diff = sample - pred;
        int code = 0;
        if (diff < 0) {
            code = 8;
            diff = -diff;
        }
        int delta = step >> 3;
        if (diff >= step) { code |= 4; diff -= step; delta += step; }
        step >>= 1;
        if (diff >= step) { code |= 2; diff -= step; delta += step; }
        step >>= 1;
        if (diff >= step) { code |= 1; delta += step; }
        pred += (code & 8) != 0 ? -delta : delta;
        if (pred > 32767) pred = 32767;
        else if (pred < -32768) pred = -32768;
        index += INDEX[code];
        if (index < 0) index = 0;
        else if (index > 88) index = 88;
        return code;
    }

    /** Decodes a packet; {rate, samples} — samples as short[]. */
    public static short[] decode(byte[] pkt, int[] outRate) {
        ByteBuffer b = ByteBuffer.wrap(pkt);
        int codec = b.get() & 0xff;
        b.get();
        int rate = b.getInt();
        int p = b.getShort();
        int idx = b.get() & 0xff;
        int n = b.getShort() & 0xffff;
        if (outRate != null) outRate[0] = rate;
        short[] out = new short[n];
        if (codec != 1) return out;
        for (int i = 0; i < n; i++) {
            int byt = pkt[11 + i / 2] & 0xff;
            int code = (i & 1) == 0 ? byt & 15 : byt >> 4;
            int step = STEP[idx];
            int delta = step >> 3;
            if ((code & 4) != 0) delta += step;
            if ((code & 2) != 0) delta += step >> 1;
            if ((code & 1) != 0) delta += step >> 2;
            p += (code & 8) != 0 ? -delta : delta;
            if (p > 32767) p = 32767;
            else if (p < -32768) p = -32768;
            idx += INDEX[code];
            if (idx < 0) idx = 0;
            else if (idx > 88) idx = 88;
            out[i] = (short) p;
        }
        return out;
    }
}
