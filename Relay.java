package az.samir.remote;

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
 * Relay transport: lets devices reach each other over the internet through the SamirBeam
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
        catch (Exception e) { return "000000000"; }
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

    /** Client side: open a relay socket paired to id, ready for the host handshake. */
    static Socket join(String id, int timeoutMs) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(HOST, PORT), timeoutMs);
        s.setTcpNoDelay(true);
        try { s.setKeepAlive(true); } catch (Exception ignored) {}
        sendLine(s, "SBEAM1 JOIN " + id);
        s.setSoTimeout(timeoutMs);
        String resp = readLine(s.getInputStream());
        s.setSoTimeout(0);
        if (resp != null && resp.startsWith("ERR busy")) {
            try { s.close(); } catch (Exception ignored) {}
            throw new RelayBusyException();                 // device online but in a session → "busy"
        }
        if (resp == null || !resp.startsWith("OK")) {
            try { s.close(); } catch (Exception ignored) {}
            throw new ConnectException("relay: host offline");
        }
        return s;
    }

    /** Direct TCP, or relay by 9-digit id. */
    static Socket openSocket(String host, int port, int timeoutMs) throws Exception {
        if (RelayId.isId(host)) return join(RelayId.normalize(host), timeoutMs);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), timeoutMs);
        s.setTcpNoDelay(true);
        return s;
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
