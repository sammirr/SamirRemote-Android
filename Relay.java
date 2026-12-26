package nxy.io.port2port;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Relay transport: lets devices reach each other over the internet through the port2port
 * relay server, with no port-forwarding. The relay only pairs two sockets that share the
 * same 9-digit room id and then pipes bytes; the v3/TLS handshake stays end-to-end, so the
 * relay never sees plaintext. Direct IP connections keep working unchanged.
 */
final class Relay {
    static final String HOST = "31.57.156.77";
    static final int PORT = 443;

    private Relay() {}

    /** This device's own stable 9-digit id. */
    static String myId(Context c) {
        try { return RelayId.of(DeviceKey.get(c).pub()); }
        catch (Exception e) { return ""; }                  // no key → no ID (a made-up one would be shared by many phones)
    }

    static void sendLine(Socket s, String line) throws Exception {
        OutputStream os = s.getOutputStream();
        os.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
        os.flush();
    }

    /** Reads one line (up to '\n') directly from the stream, byte by byte (no buffering — must not steal paired bytes). */
    static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') return sb.toString().trim();
            if (sb.length() > 128) return null;
            sb.append((char) b);
        }
        return null;
    }

    /** Client side: open a relay socket paired to id, ready for the host handshake. quick = only a status check. */
    static Socket join(String id, int timeoutMs, boolean quick) throws Exception {
        // A device registers again after every visit (a status check, the end of a session). In that short moment the relay
        // says "no host" although the device is there → ask once more before calling it offline.
        // "Busy" can also be only another screen's short status check: wait a little and ask again (up to 3 times).
        for (int busy = 0, none = 0; ; Thread.sleep(700)) {
            try {
                Socket s = joinOnce(id, timeoutMs);
                if (s != null) return s;
                if (++none > 1) throw new ConnectException("relay: host offline");
            } catch (RelayBusyException b) {
                if (++busy > (quick ? 1 : 3)) throw b;
            }
        }
    }

    /** null = the relay knows no such device now. */
    private static Socket joinOnce(String id, int timeoutMs) throws Exception {
        Socket s = new Socket();
        boolean ok = false;
        try {
            Socket r = joinOn(s, id, timeoutMs);
            ok = r != null;
            return r;
        } finally {
            if (!ok) try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static Socket joinOn(Socket s, String id, int timeoutMs) throws Exception {
        s.connect(new InetSocketAddress(HOST, PORT), timeoutMs);
        s.setTcpNoDelay(true);
        try { s.setKeepAlive(true); } catch (Exception ignored) {}
        sendLine(s, "SBEAM1 JOIN " + id);
        s.setSoTimeout(timeoutMs);
        String resp = readLine(s.getInputStream());
        s.setSoTimeout(0);
        if (resp != null && resp.startsWith("ERR busy"))
            throw new RelayBusyException();                 // device online but in a session → "busy"
        return resp == null || !resp.startsWith("OK") ? null : s;
    }

    /** Direct TCP, or relay by 9-digit id. */
    static Socket openSocket(String host, int port, int timeoutMs) throws Exception {
        return openSocket(host, port, timeoutMs, false);
    }

    static Socket openSocket(String host, int port, int timeoutMs, boolean quick) throws Exception {
        if (RelayId.isId(host)) return join(RelayId.normalize(host), timeoutMs, quick);
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            return s;
        } catch (Exception e) {
            try { s.close(); } catch (Exception ignored) {}
            throw e;
        }
    }
}

/** A stable 9-digit id for a device, derived from its public key (same algorithm on PC and phone). */
final class RelayId {
    private RelayId() {}

    static String of(byte[] pub) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] h = md.digest(pub);
        long v = 0;
        for (int i = 0; i < 7; i++) v = (v << 8) | (h[i] & 0xff);   // 56-bit, always positive
        v = v % 900000000L + 100000000L;                           // always 9 digits, no leading zero
        return Long.toString(v);
    }

    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) if (Character.isDigit(s.charAt(i))) b.append(s.charAt(i));
        return b.toString();
    }

    /** True when the text is a 9-digit relay id (spaces/dashes allowed), not an IP/host. */
    static boolean isId(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isDigit(c) && c != ' ' && c != '-') return false;
        }
        return normalize(s).length() == 9;
    }

    static String pretty(String id) {
        return id != null && id.length() == 9
                ? id.substring(0, 3) + " " + id.substring(3, 6) + " " + id.substring(6, 9)
                : id;
    }
}

/** Thrown when the relay reports the device exists but is in a session ("ERR busy"). */
class RelayBusyException extends IOException { }
