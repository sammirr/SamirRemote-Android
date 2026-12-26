package nxy.io.port2port;

import java.io.*;
import java.net.InetAddress;
import java.net.Socket;
import java.security.*;
import java.security.cert.*;
import java.security.cert.Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import javax.net.ssl.*;

/** TLS transport — for PhoneHost (server) and Viewer (client).
 *  Same self-signed EC certificate on both sides. The client pins the fingerprint. */
public final class Tls {
    public static final int TLS_HELLO = 0x16;   // first byte of a ClientHello
    public static final String PIN_SHA256 = "c6aac8d75c2312c1ac138349ea4d949cba223b5f3c40b8d6e8f042c24ee52b7d";

    private static final String CERT_B64 = "MIIBoDCCAUegAwIBAgIUKkLmbm+Wvc0RoN2zkdeHEQ/m+AQwCgYIKoZIzj0EAwIwFjEUMBIGA1UEAwwLU2FtaXJSZW1vdGUwIBcNMjYxMjAxMDEwNzQzWhgPMjEyNjExMDcwMTA3NDNaMBYxFDASBgNVBAMMC1NhbWlyUmVtb3RlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEbNhqAkmWrCY76gO3wvSXQMaMWYenIG3Euhxb5XFSw5I3TmcaGKQP+eCLUpRp6eLnmbbKOOKi/FCedslvpAwxSaNxMG8wHQYDVR0OBBYEFP+6ac1Gf//5J1xuK/AfKA8eU8IaMB8GA1UdIwQYMBaAFP+6ac1Gf//5J1xuK/AfKA8eU8IaMA8GA1UdEwEB/wQFMAMBAf8wHAYDVR0RBBUwE4ILU2FtaXJSZW1vdGWHBH8AAAEwCgYIKoZIzj0EAwIDRwAwRAIgGBxHx1YYwfrTpTWJiZDhgGqwmLI7suirP3AbvuLNgg4CIBgmb1fqmE1UbDkIwWt3epr0x0U6pPck5eRquEoiFhna";
    private static final String KEY_B64  = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgdmcrq49dsg4ZDTyrT3jtPVbbzutKxop09DlTbUU9JoqhRANCAARs2GoCSZasJjvqA7fC9JdAxoxZh6cgbcS6HFvlcVLDkjdOZxoYpA/54ItSlGnp4ueZtso44qL8UJ52yW+kDDFJ";

    private static X509Certificate sCert;
    private static PrivateKey sKey;

    private static synchronized void load() throws Exception {
        if (sCert != null) return;
        byte[] cder = b64(CERT_B64);
        byte[] kder = b64(KEY_B64);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        sCert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(cder));
        KeyFactory kf = KeyFactory.getInstance("EC");
        sKey = kf.generatePrivate(new PKCS8EncodedKeySpec(kder));
    }

    /** java.util.Base64 doesn't exist before Android 8 — using it closed the app on Android 7 at every connection. */
    private static byte[] b64(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() * 3 / 4);
        int bits = 0, n = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(s.charAt(i));
            if (v < 0) break;                               // '=' at the end
            bits = (bits << 6) | v;
            n += 6;
            if (n >= 8) out.write(bits >> (n -= 8));
        }
        return out.toByteArray();
    }

    private static String fp(Certificate c) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Server SSLContext — our key+certificate in the KeyManager. */
    public static SSLContext serverContext() throws Exception {
        load();
        char[] pw = "x".toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("k", sKey, pw, new Certificate[]{sCert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("PKIX");
        kmf.init(ks, pw);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    /** Client SSLContext — TrustManager that pins the fingerprint. */
    public static SSLContext clientContext() throws Exception {
        load();
        TrustManager tm = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] chain, String a) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0) throw new CertificateException("empty chain");
                    if (!PIN_SHA256.equals(fp(chain[0])))
                        throw new CertificateException("TLS fingerprint mismatch (MITM?)");
                } catch (CertificateException e) { throw e; }
                  catch (Exception e) { throw new CertificateException(e); }
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{tm}, null);
        return ctx;
    }

    /** A connection within this phone: what arrives from plain comes out of it (first the byte that was read already), and the other way round.
     *  Still encrypted from end to end: only the encrypted bytes pass through here. */
    private static Socket bridge(final Socket plain, int firstByte, Runnable[] last) throws java.io.IOException {
        final Socket near = new Socket(), far;
        InetAddress self = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        try (java.net.ServerSocket door = new java.net.ServerSocket(0, 4, self)) {
            door.setSoTimeout(3000);
            near.connect(door.getLocalSocketAddress(), 3000);
            while (true) {                       // another app on this phone could knock as well
                Socket s = door.accept();
                if (s.getPort() == near.getLocalPort()) {
                    far = s;
                    break;
                }
                s.close();
            }
        } catch (java.io.IOException e) {
            near.close();
            throw e;
        }
        near.setTcpNoDelay(true);
        far.setTcpNoDelay(true);
        plain.setSoTimeout(0);                   // the time limits are watched on the encrypted side
        near.getOutputStream().write(firstByte);
        carry(plain, near, "tls-in");
        final Thread out = carry(near, plain, "tls-out");
        final Socket end = far;
        last[0] = () -> {
            try { end.shutdownOutput(); } catch (Exception ignored) {}
            try { out.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        return far;
    }

    private static Thread carry(final Socket from, final Socket to, String name) {
        Thread t = new Thread(() -> {
            byte[] b = new byte[32 * 1024];
            try {
                java.io.InputStream in = from.getInputStream();
                java.io.OutputStream out = to.getOutputStream();
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                to.shutdownOutput();             // the end, in this direction
            } catch (Exception over) {
                try { from.close(); } catch (Exception ignored) {}
                try { to.close(); } catch (Exception ignored) {}
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** Wraps an accepted plain socket as an SSL server. If firstByte >= 0, that byte
     *  (the already-read TLS ClientHello byte) is fed back into the handshake. Android
     *  has no createSocket(Socket,InputStream,boolean), so PrefixSocket is used.
     *  last[0] (null = not needed): to be run before the plain socket is closed, waits a moment until the last message ("declined",
     *  "disconnected") is really out. Without it Android 9 and older often lost it, and the other side called again by itself. */
    public static SSLSocket wrapServer(Socket plain, int firstByte, Runnable[] last) throws Exception {
        Socket src = (firstByte >= 0) ? new PrefixSocket(plain, firstByte) : plain;
        SSLSocketFactory f = serverContext().getSocketFactory();
        InetAddress ia = plain.getInetAddress();
        String peer = ia != null ? ia.getHostAddress() : "";
        SSLSocket ss = null;
        if (android.os.Build.VERSION.SDK_INT >= 29 || firstByte < 0) ss = (SSLSocket) f.createSocket(src, peer, plain.getPort(), true);
        // Android 9 and older read straight from the system's connection and know nothing of the byte that was read already: "Socket is
        // closed", every time. There the encryption gets a real connection inside this phone that carries the same bytes.
        if (firstByte >= 0 && (ss == null || ss.getClass().getName().contains("FileDescriptor")))
            ss = (SSLSocket) f.createSocket(bridge(plain, firstByte, last), peer, plain.getPort(), true);
        ss.setUseClientMode(false);
        ss.setSoTimeout(15_000);                 // a silent visitor must not hold the only relay connection
        ss.startHandshake();
        return ss;
    }

    /** Socket wrapper: getInputStream() first returns the already-read byte, everything else goes to the real socket. */
    private static final class PrefixSocket extends Socket {
        private final Socket d;
        private final InputStream in;
        PrefixSocket(Socket d, int firstByte) throws IOException {
            this.d = d;
            this.in = new SequenceInputStream(
                    new ByteArrayInputStream(new byte[]{(byte) firstByte}), d.getInputStream());
        }
        @Override public InputStream getInputStream() { return in; }
        @Override public OutputStream getOutputStream() throws IOException { return d.getOutputStream(); }
        @Override public void setSoTimeout(int t) throws java.net.SocketException { d.setSoTimeout(t); }
        @Override public int getSoTimeout() throws java.net.SocketException { return d.getSoTimeout(); }
        @Override public void setTcpNoDelay(boolean b) throws java.net.SocketException { d.setTcpNoDelay(b); }
        @Override public boolean getTcpNoDelay() throws java.net.SocketException { return d.getTcpNoDelay(); }
        @Override public void setKeepAlive(boolean b) throws java.net.SocketException { d.setKeepAlive(b); }
        @Override public InetAddress getInetAddress() { return d.getInetAddress(); }
        @Override public InetAddress getLocalAddress() { return d.getLocalAddress(); }
        @Override public int getPort() { return d.getPort(); }
        @Override public int getLocalPort() { return d.getLocalPort(); }
        @Override public java.net.SocketAddress getRemoteSocketAddress() { return d.getRemoteSocketAddress(); }
        @Override public java.net.SocketAddress getLocalSocketAddress() { return d.getLocalSocketAddress(); }
        @Override public boolean isConnected() { return d.isConnected(); }
        @Override public boolean isBound() { return d.isBound(); }
        @Override public boolean isClosed() { return d.isClosed(); }
        @Override public void shutdownInput() throws IOException { d.shutdownInput(); }
        @Override public void shutdownOutput() throws IOException { d.shutdownOutput(); }
        @Override public void close() throws IOException { d.close(); }
    }

    /** Wraps a plain socket as an SSL client + checks the pin (thrown during the handshake).
     *  timeoutMs: without it a remote that is connected but silent kept "connecting…" on the screen for ever. */
    public static SSLSocket wrapClient(Socket plain, String host, int port, int timeoutMs) throws Exception {
        plain.setSoTimeout(timeoutMs);
        SSLSocketFactory f = clientContext().getSocketFactory();
        SSLSocket ss = (SSLSocket) f.createSocket(plain, host, port, true);
        ss.setUseClientMode(true);
        ss.setSoTimeout(timeoutMs);
        ss.startHandshake();
        return ss;
    }
}
