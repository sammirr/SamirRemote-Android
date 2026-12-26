package nxy.io.port2port;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The phone's "server" side — same protocol (v3) as host.py on the computer + phone extras.
 * port2port on the computer and on phones connects to it like to a normal computer.
 *   • "ask" mode: "Allow" is pressed on the phone for every connection
 *   • "both" mode: first the correct password, then "Allow" on the phone
 *   • "password" mode: accepted automatically with the correct password
 *   • a trusted device (Trust.java) needs neither
 * No Android dependency (so it can be tested on a computer).
 */
public final class PhoneHost {
    /** Wire token for a cancelled transfer (clients compare against it) — kept as-is for compatibility. */
    static final String CANCELLED_ERR = "ləğv edildi";   // internal wire token (never shown) — must match Client.cs/Host.cs for cross-platform cancel


    // ------------------------------------------------------------ interfaces
    /** Screen source (MediaProjection on Android). */
    public interface Screen {
        int[] size();                       // {width, height} or null
        long version();                     // increments on every new frame
        Img scaled(int tw, int th);         // image of size tw×th, may be null
    }

    public interface Img {
        int[] pixels();                     // ARGB, width*height
        byte[] jpeg(int x, int y, int w, int h, int quality);
        void release();
    }

    /** Mouse/keyboard/buttons (Accessibility on Android). Coordinates 0..1. */
    public interface Input {
        void pointer(String type, String button, double nx, double ny);
        void scroll(int dy);
        void key(boolean down, String special, String ch);
        void clipboard(String text);
        void phoneAction(String action);
        void release();
    }

    /** H.264 of the screen (VideoEncoder on Android). Everything except wake's callback runs on the stream thread; a failure is a RuntimeException. */
    public interface VideoSource {
        int[] fit(int w, int h);                        // the nearest size the encoder takes
        int maxFps(int w, int h);
        void open(int w, int h, int fps, int bitrate);  // (again) with this size; the first picture is a key picture
        void wake(Runnable r);                          // called from another thread when the screen has a new picture
        boolean fresh();                                // a new picture of the screen is waiting
        boolean draw(boolean key);                      // the newest picture (or the same again) goes into the encoder; false = none yet
        int pending();                                  // pictures inside the encoder
        double lag();                                   // seconds the last finished picture was in there
        byte[] poll(boolean[] key, long timeoutMs);     // the next encoded picture as it goes on the wire, or null
        void setBitrate(int bitrate);
        void again();                                   // no picture came at all: ask the display once more
        void broken();                                  // it never worked here: don't try next time
        void stop();
    }

    public interface Callbacks {
        boolean askApproval(String name, String ip);          // blocking
        void sessionStarted(String name, String ip);
        void sessionEnded(String name);
        void audioWanted(boolean on);                          // whether the client wants audio
        void filesReceived(List<String> paths, int count, List<String> errors);
        Map<String, Object> deviceInfo();                      // battery etc.
        VideoSource createVideoSource();                       // if H.264 is supported, otherwise null
        void log(String msg);
        default boolean tlsRequired() { return false; }        // accept encrypted connections only
        default void audioMute(boolean mute) { }               // 6.4: mute the phone itself while audio goes to the computer
        /** 6.4: image of the system panel if it's open (when screen sharing doesn't show it), otherwise null. */
        default Img overlayFrame(int tw, int th) { return null; }
        default boolean overlayHidden() { return false; }        // the panel is open but taking a screenshot failed
        default void videoOut(int bytes) { }                     // 6.7: H.264 output (for the "is the panel visible?" check)
        // 10.2: trusted devices (Trust.java). null store / null hid = feature off.
        default Trust.Store trustStore() { return null; }
        default String trustHid() { return null; }               // this phone's device id
        default boolean trustSkipAsk() { return true; }          // a trusted device doesn't wait for "Allow"
        default int trustDays() { return 0; }                    // 0 = never expires
        /** "Allow / Deny" with an optional "Trust this device" box. trustOut[0] = ticked. Blocking. */
        default boolean askApproval(String name, String ip, boolean canTrust, boolean[] trustOut) {
            return askApproval(name, ip);
        }
        default void trustedConnected(String name) { }
    }

    /** Files: root folders and the inbox folder. */
    public interface Storage {
        String deniedReason();                                 // null = allowed
        List<String[]> roots();                                // {name, path}
        File inbox();
    }

    /** Password settings. mode: "ask", "password" or "both". */
    public static final class Auth {
        public final String mode;
        public final byte[] salt, key;

        public Auth(String mode, byte[] salt, byte[] key) {
            this.mode = mode;
            this.salt = salt;
            this.key = key;
        }

        boolean password() {
            return ("password".equals(mode) || "both".equals(mode)) && key != null && key.length > 0;
        }

        /** Must "Allow" be pressed on the phone? */
        boolean asks() {
            return !password() || "both".equals(mode);
        }
    }

    public interface AuthProvider {
        Auth get();
    }

    // ------------------------------------------------------------ constants
    private static final int PROTO_VERSION = 3;
    private static final int SERVER_MAX_MSG = 1024 * 1024;
    private static final int CHUNK = 32 * 1024;
    private static final int TILE = 64;
    private static final int MAX_LIST = 5000;
    private static final int RELAY_RENEW_MS = 4 * 60_000;
    private static final long AGAIN_MS = 3 * 60_000L;    // a device that was allowed and lost its line isn't asked about again

    // quality: max of the long side (0 = original), JPEG, fps
    private static final Object[][] PRESETS = {
            {"auto", 1280, 60, 15}, {"low", 960, 45, 10}, {"medium", 1280, 65, 15},
            {"high", 0, 80, 20}, {"max", 0, 92, 20}};

    // levels for "auto" mode: {maxLongEdge(0=full), jpegQuality, fps}.
    // Goes up/down by itself based on RTT — smoother on fast internet, less latency on weak.
    private static final int[][] AUTO_LEVELS = {
            {960, 45, 12}, {1280, 55, 15}, {1600, 62, 20}, {0, 70, 25}, {0, 80, 30}};
    private static final int AUTO_START = 2;
    private static final int MAX_RELAY_VISITORS = 8;      // through the relay at the same time, the running session included

    private final Screen screen;
    private final Input input;
    private final Callbacks cb;
    private final Storage storage;
    private final AuthProvider auth;
    private final String name;
    private final int port;
    private final String relayId;              // this device's 9-digit relay id ("" disables relay)
    private ServerSocket server;
    private volatile Socket relayConn;          // the relay connection currently waiting for a joiner
    private boolean relayRenew;                 // register again without the usual pause (under open)
    private final Set<Socket> open = new HashSet<>();        // every connection that is being handled (under open)
    private volatile boolean running;
    private volatile Session session;
    private final Object sessionLock = new Object();
    private Session allowed;                    // the last session the owner pressed "Allow" for (under sessionLock)
    private final SecureRandom rnd = new SecureRandom();
    private final Map<String, long[]> failures = new ConcurrentHashMap<>();   // ip -> {count, last time}

    public PhoneHost(Screen screen, Input input, Callbacks cb, Storage storage, AuthProvider auth,
                     String name, int port) {
        this(screen, input, cb, storage, auth, name, port, "");
    }

    public PhoneHost(Screen screen, Input input, Callbacks cb, Storage storage, AuthProvider auth,
                     String name, int port, String relayId) {
        this.screen = screen;
        this.input = input;
        this.cb = cb;
        this.storage = storage;
        this.auth = auth;
        this.name = name;
        this.port = port;
        this.relayId = relayId == null ? "" : relayId;
    }

    // ------------------------------------------------------------ start / stop
    public void start() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress((InetAddress) null, port));
        server = s;
        running = true;
        Thread t = new Thread(this::acceptLoop, "phonehost-accept");
        t.setDaemon(true);
        t.start();
        if (!relayId.isEmpty()) {
            Thread r = new Thread(this::relayLoop, "phonehost-relay");
            r.setDaemon(true);
            r.start();
        }
    }

    public void stop() {
        synchronized (sessionLock) { running = false; }
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        closeRelay();                              // wake the relay thread
        kick(false);                               // 6.1: sharing stopped (e.g. lock) — let the PC reconnect by itself
        List<Socket> rest;
        synchronized (open) { rest = new ArrayList<>(open); }
        for (Socket s : rest) hangUp(s);           // visitors that are still logging in
    }

    private void closeRelay() {
        Socket rc = relayConn;
        relayConn = null;
        if (rc != null) hangUp(rc);
    }

    /** Closes the plain connection at once: also one that a thread is reading from, or whose line is dead. */
    private static void hangUp(Socket s) {
        try { s.shutdownInput(); } catch (Exception ignored) {}
        try { s.shutdownOutput(); } catch (Exception ignored) {}
        try { s.close(); } catch (Exception ignored) {}
    }

    /** The waiting registration may have died without a sign (this phone's own line changed or went silent): register again at once,
     *  otherwise nobody can reach this phone by its ID for minutes. */
    private void renewRelay() {
        synchronized (open) {
            relayRenew = true;
            closeRelay();
        }
    }

    /** This phone has another network now (Wi-Fi ↔ mobile data): what went over the old one is dead or soon will be. A device on the same
     *  Wi-Fi goes on undisturbed as long as that Wi-Fi is there. */
    void networkChanged() {
        Session s = session;
        if (s != null && (Relay.HOST.equals(s.ip) || !stillHere(s.ch.raw))) new Thread(s::close, "phonehost-net").start();
        renewRelay();
    }

    /** Does this phone still have the address the connection was made from? */
    static boolean stillHere(Socket s) {
        try {
            java.net.NetworkInterface n = java.net.NetworkInterface.getByInetAddress(s.getLocalAddress());
            return n != null && n.isUp();
        } catch (Exception e) {
            return true;                           // unknown: the usual time limits decide
        }
    }

    private void relayPause(long ms) throws InterruptedException {
        synchronized (open) {
            if (relayRenew) {
                relayRenew = false;
                return;
            }
        }
        if (running) Thread.sleep(ms);
    }

    private final java.util.concurrent.atomic.AtomicInteger relayVisitors = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean relayAsking = new java.util.concurrent.atomic.AtomicBoolean();

    // ------------------------------------------------------------ relay registration (internet, no port-forward)
    // Registers this device's 9-digit id on the relay server and waits. When a joiner pairs, the relay
    // socket carries the joiner's handshake, so it is handled exactly like an accepted local connection, on its own thread.
    // Meanwhile this phone registers again: a device whose line broke (Wi-Fi → mobile data) can come back at once and replaces its own
    // dead session (evictStale); everybody else is told "busy" by handleConn. There is never more than one registration waiting.
    private void relayLoop() {
        while (running) {
            Socket conn = null;
            boolean waiting = false;
            try {
                if (relayVisitors.get() >= MAX_RELAY_VISITORS || visitors.get() >= 32) {     // until one leaves the relay says "busy" by itself
                    Thread.sleep(250);
                    continue;
                }
                conn = new Socket();
                relayConn = conn;
                if (!running) { conn.close(); return; }      // sharing was stopped a moment ago
                conn.connect(new InetSocketAddress(Relay.HOST, Relay.PORT), 10_000);
                conn.setTcpNoDelay(true);
                try { conn.setKeepAlive(true); } catch (Exception ignored) {}
                Relay.sendLine(conn, "SBEAM1 HOST " + relayId);
                conn.setSoTimeout(10_000);
                String resp = Relay.readLine(conn.getInputStream());
                if (resp == null || !resp.startsWith("OK")) {
                    relayConn = null;
                    conn.close(); conn = null;
                    if (running) Thread.sleep(4000);
                    continue;
                }
                // Wait until a joiner pairs or the relay closes — but not for ever: mobile networks and routers silently
                // drop a connection that is quiet for long, and then this phone could no longer be reached by its ID
                // although sharing was on. Registering again every few minutes always gives a live connection.
                conn.setSoTimeout(RELAY_RENEW_MS);
                synchronized (open) { relayRenew = false; }      // this registration is new
                waiting = true;
                int b0;
                try {
                    b0 = conn.getInputStream().read();
                } catch (java.net.SocketTimeoutException quiet) {
                    relayConn = null;
                    conn.close(); conn = null;
                    continue;
                }
                relayConn = null;
                if (b0 < 0) {
                    conn.close(); conn = null;
                    relayPause(1000);
                    continue;
                }
                final Socket visitor = conn;
                Thread t = new Thread(() -> {
                    try {
                        handleConn(visitor, b0);                 // runs the session (owns and closes the socket)
                    } finally {
                        visitors.decrementAndGet();
                        relayVisitors.decrementAndGet();
                    }
                }, "phonehost-relay-conn");
                t.setDaemon(true);
                visitors.incrementAndGet();
                relayVisitors.incrementAndGet();
                try {
                    t.start();
                } catch (Throwable e) {
                    visitors.decrementAndGet();
                    relayVisitors.decrementAndGet();
                    throw e;
                }
                conn = null;
            } catch (Throwable e) {
                relayConn = null;
                try { if (conn != null) conn.close(); } catch (Exception ignored) {}
                conn = null;
                // it broke while waiting: the relay itself was fine a moment ago
                try { relayPause(waiting ? 1000 : 4000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    public void kick() {
        kick(true);
    }

    /** notify=true: the user pressed "Disconnect" — the client is told "ended on purpose" and doesn't come back automatically. */
    public void kick(boolean notify) {
        Session s = session;
        if (notify) forgetAllowed();
        if (s == null) return;
        if (!notify) {
            new Thread(s::close, "kick").start();
            return;
        }
        new Thread(() -> {                         // 5.6: first tell the client "disconnected" (so it doesn't auto-reconnect)
            try {
                s.ch.send('X', Json.str(Json.obj("code", "kicked", "msg", L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection.")))
                        .getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
            s.close();
        }, "kick").start();
    }

    public String activeName() {
        Session s = session;
        return s != null ? s.client : null;
    }

    /** Sends the phone's text to the computer. */
    public boolean sendClipboard(String text) {
        Session s = session;
        if (s == null || text == null) return false;
        try {
            s.ch.send('C', text.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Sends an audio packet (Adpcm) — only if the client asked for it. */
    public void sendAudio(byte[] pkt) {
        Session s = session;
        if (s == null || !s.audioOn) return;
        try {
            s.ch.send('O', pkt);
        } catch (IOException ignored) {
        }
    }

    /**
     * Evicts an old (dead) session so reconnecting is possible. When the phone locks,
     * Doze stops the network and TCP dies silently — the host blocks forever in recv() and the session
     * never becomes null. When the same client (same IP) reconnects, or the session has been silent for long,
     * we close the old socket; that unblocks recv() and run()'s finally nulls the session,
     * so a new connection is accepted instead of "busy".
     */
    private void evictStale(String newIp, String newDevId) {
        Session cur = session;
        if (cur == null) return;
        long idle = System.currentTimeMillis() - cur.lastAckAt;
        // Identify the client by device id (relay clients all share the relay server's IP, so an IP match
        // would wrongly treat two different controllers as the same device). A direct (non-relay) IP match
        // still counts as the same device reconnecting. Otherwise only a genuinely dead session is evicted.
        boolean sameDev = newDevId != null && newDevId.equals(cur.devId);
        // Two devices that both have an id are told apart by it, also behind one address (same home, same VPN).
        boolean sameAddr = (newDevId == null || cur.devId == null) && newIp != null && newIp.equals(cur.ip) && !newIp.equals(Relay.HOST);
        // …and through the relay not even then: only the same signed device may take a session over there.
        boolean dead = idle > 12000 && !Relay.HOST.equals(newIp);
        if (!sameDev && !sameAddr && !dead) return;            // a different, still-alive client — leave it (stays "busy")
        cur.close();                                           // close the socket → the blocked read returns
        for (int i = 0; i < 60 && session != null; i++) {
            try { Thread.sleep(25); } catch (InterruptedException e) { break; }
        }
    }

    private final java.util.concurrent.atomic.AtomicInteger visitors = new java.util.concurrent.atomic.AtomicInteger();

    private void acceptLoop() {
        while (running) {
            try {
                Socket c = server.accept();
                if (visitors.get() >= 32) {                 // a flood of half-open connections must not use up the memory
                    c.close();
                    continue;
                }
                visitors.incrementAndGet();
                Thread t = new Thread(() -> {
                    try {
                        handle(c);
                    } finally {
                        visitors.decrementAndGet();
                    }
                }, "phonehost-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                break;
            }
        }
    }

    // ------------------------------------------------------------ kanal
    private static final class Chan {
        final Socket sock;
        final DataInputStream in;
        final OutputStream out;
        final Object lock = new Object();
        volatile int maxMsg = 64 * 1024;            // before the login nobody needs more
        char kindRead;
        Socket raw;                                 // the plain connection under the encryption
        Runnable last;                              // see Tls.wrapServer

        Chan(Socket s) throws IOException { this(s, null); }

        Chan(Socket s, java.io.InputStream src) throws IOException {
            sock = raw = s;
            s.setTcpNoDelay(true);
            try { s.setKeepAlive(true); } catch (Exception ignored) {}
            in = new DataInputStream(new BufferedInputStream(src != null ? src : s.getInputStream(), 64 * 1024));
            out = s.getOutputStream();
        }

        void send(char kind, byte[] data) throws IOException {
            if (data == null) data = new byte[0];
            byte[] hdr = new byte[5];
            hdr[0] = (byte) kind;
            ByteBuffer.wrap(hdr, 1, 4).putInt(data.length);
            synchronized (lock) {
                try {
                    if (data.length < 65536) {
                        byte[] all = new byte[5 + data.length];
                        System.arraycopy(hdr, 0, all, 0, 5);
                        System.arraycopy(data, 0, all, 5, data.length);
                        out.write(all);
                    } else {
                        out.write(hdr);
                        out.write(data);
                    }
                    out.flush();
                } catch (OutOfMemoryError e) {          // half a message may be out: this connection can't go on
                    throw new IOException("out of memory");
                }
            }
        }

        void sendJson(char kind, Object o) throws IOException {
            send(kind, Json.bytes(o));
        }

        byte[] recv() throws IOException {
            synchronized (in) {
                kindRead = (char) in.readUnsignedByte();
                int len = in.readInt();
                if (len < 0 || len > maxMsg) throw new IOException("message too large");
                byte[] d = new byte[len];
                in.readFully(d);
                return d;
            }
        }

        /** Waits until the other side sends something (it stays unread: false) or hangs up (true). */
        boolean waitGone() {
            synchronized (in) {
                try {
                    in.mark(1);
                    if (in.read() < 0) return true;
                    in.reset();
                    return false;
                } catch (java.net.SocketTimeoutException quiet) {
                    return false;
                } catch (IOException e) {
                    return true;
                }
            }
        }

        /** First the plain connection: closing the encrypted one says goodbye to the other side, and on a dead line that takes long. */
        void close() {
            if (last != null) last.run();
            hangUp(raw);
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------ accept
    private Map<String, Object> probeInfo() {
        Map<String, Object> m = Json.obj("name", name, "busy", session != null, "phone", true);
        try {
            m.putAll(cb.deviceInfo());
        } catch (Exception ignored) {
        }
        return m;
    }

    private void handle(Socket sock) {
        int b0;
        try {
            sock.setSoTimeout(3000);                               // the TLS hello may arrive late
            b0 = sock.getInputStream().read();
        } catch (java.net.SocketTimeoutException te) {
            b0 = -2;
        } catch (Exception e) {
            try { sock.close(); } catch (Exception ignored) {}
            return;
        }
        handleConn(sock, b0);
    }

    // Handles a connection whose first byte (b0) is already read: an accepted socket or a relay-paired socket.
    private void handleConn(Socket sock, int b0) {
        synchronized (open) {
            if (running) open.add(sock);
            else {
                try { sock.close(); } catch (IOException ignored) {}
                return;
            }
        }
        try {
            serve(sock, b0);
        } finally {
            synchronized (open) { open.remove(sock); }
        }
    }

    private void serve(Socket sock, int b0) {
        String ip = sock.getInetAddress() != null ? sock.getInetAddress().getHostAddress() : "?";
        Chan ch = null;
        try {
            // --- opportunistic TLS: the first byte (0x16 => TLS ClientHello) was already read ---
            java.io.InputStream raw = sock.getInputStream();
            sock.setSoTimeout(120_000);
            if (b0 == -1) return;                                  // connection closed
            if (b0 == Tls.TLS_HELLO) {
                Runnable[] last = {null};
                javax.net.ssl.SSLSocket ss = Tls.wrapServer(sock, b0, last);
                ss.setSoTimeout(120_000);
                ch = new Chan(ss);
                ch.raw = sock;
                ch.last = last[0];
            } else if (cb.tlsRequired()) {
                try {
                    Chan tmp = (b0 >= 0)
                            ? new Chan(sock, new java.io.SequenceInputStream(
                                  new java.io.ByteArrayInputStream(new byte[]{(byte) b0}), raw))
                            : new Chan(sock);
                    // Answer the plain-text status check (P) so the device doesn't show as "offline" in the list;
                    // but reject the connection itself.
                    byte[] n0 = new byte[32];
                    rnd.nextBytes(n0);
                    tmp.sendJson('N', Json.obj("v", PROTO_VERSION, "nonce", Proto.hex(n0), "salt", "",
                            "need_pw", false, "ask", false, "name", name, "phone", true, "tls_required", true));
                    sock.setSoTimeout(10_000);
                    tmp.recv();
                    if (tmp.kindRead == 'P') {
                        tmp.sendJson('p', probeInfo());
                    } else {
                        tmp.sendJson('X', Json.obj("code", "tls_required",
                                "msg", L.t("Bu telefon yalnız şifrəli (TLS) qoşulma qəbul edir. Proqramını yenilə.", "This phone only accepts encrypted (TLS) connections. Update your app.")));
                    }
                } catch (Exception ignore) {}
                return;
            } else if (b0 >= 0) {
                ch = new Chan(sock, new java.io.SequenceInputStream(
                        new java.io.ByteArrayInputStream(new byte[]{(byte) b0}), raw));
            } else {
                ch = new Chan(sock);                               // plain text (the client hasn't sent anything yet)
            }
            Auth a = auth.get();
            boolean pw = a.password(), asks = a.asks();
            byte[] nonce = new byte[32];
            rnd.nextBytes(nonce);
            Trust.Store tstore = null;
            String hid = null;
            try {
                tstore = cb.trustStore();
                hid = cb.trustHid();
            } catch (Exception ignored) {
            }
            boolean trustOn = tstore != null && hid != null && !hid.isEmpty();
            Map<String, Object> hello = Json.obj("v", PROTO_VERSION, "nonce", Proto.hex(nonce),
                    "salt", pw ? Proto.hex(a.salt) : "", "need_pw", pw, "ask", asks,
                    "name", name, "phone", true);
            if (trustOn) {                                         // 10.2: trusted devices — old clients ignore it
                hello.put("trust", true);
                hello.put("hid", hid);
                hello.put("sig", 2);
            }
            hello.put("h264v", 2);                                 // 16.5: this phone's H.264 can be used (older ones have an unfinished one)
            ch.sendJson('N', hello);
            byte[] data = ch.recv();
            if (ch.kindRead == 'P') {                              // live status check
                ch.sendJson('p', probeInfo());
                return;
            }
            if (ch.kindRead != 'A') return;
            Map<String, Object> req = Json.parseObj(data);
            // the name is free text from the other side: no line breaks or direction marks that could fake the "Allow" window
            String client = Json.text(req.get("name"), ip).replaceAll("[\\p{Cc}\\u2028\\u2029\\u061c\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]", " ").trim();
            if (client.isEmpty()) client = ip;
            if (client.length() > 64) client = client.substring(0, 64);
            cb.log(L.t("Qoşulma cəhdi: ", "Connection attempt: ") + client + " (" + ip + ")");
            boolean wantH264 = false;
            Object decs = req.get("dec");
            if (decs instanceof List) for (Object o : (List<?>) decs) if ("h264".equals(o)) wantH264 = true;
            if (Json.num(req.get("v"), 2) < PROTO_VERSION) {
                ch.sendJson('X', Json.obj("code", "old_client",
                        "msg", L.t("Sənin port2port-un köhnədir. Öz proqramını yenilə.", "Your port2port is outdated. Update it.")));
                return;
            }
            Trust.Check trust = trustOn ? Trust.Check.evaluate(req, Proto.hex(nonce), hid, tstore, cb.trustDays()) : new Trust.Check();
            if (pw && !trust.trusted && trust.triedTrustOnly) {
                // "I'm trusted" without a password, but this phone doesn't trust it (removed / expired / off)
                cb.log(L.t("Etibarlı cihaz deyil (artıq): ", "Not a trusted device (any more): ") + client + " (" + ip + ")");
                ch.sendJson('X', Json.obj("code", "trust_revoked",
                        "msg", L.t("Bu cihaz artıq etibarlı deyil — şifrə ilə qoşul.", "This device is no longer trusted — connect with the password.")));
                return;
            }
            if (pw && !trust.trusted) {
                String mac = Json.text(req.get("mac"), "");
                String good = Proto.hex(Proto.hmac(a.key, nonce));
                boolean locked, right = false;
                synchronized (failures) {          // one attempt at a time: many connections at once don't get more guesses
                    locked = tooManyFailures(ip);
                    if (!locked) {
                        right = MessageDigest.isEqual(good.getBytes(StandardCharsets.US_ASCII), mac.getBytes(StandardCharsets.US_ASCII));
                        if (right) failures.remove(ip);
                        else failed(ip);
                    }
                }
                if (locked) {
                    ch.sendJson('X', Json.obj("code", "locked",
                            "msg", L.t("Çox səhv cəhd. 1 dəqiqə sonra yenidən yoxla.", "Too many wrong attempts. Try again in 1 minute.")));
                    return;
                }
                if (!right) {
                    Thread.sleep(1500);
                    cb.log(L.t("Səhv şifrə: ", "Wrong password: ") + client + " (" + ip + ")");
                    ch.sendJson('X', Json.obj("code", "bad_pw", "msg", L.t("Şifrə səhvdir.", "Wrong password.")));
                    return;
                }
            }
            if (!running) return;
            evictStale(ip, trust.devId);                           // clean up a dead session after a lock
            if (session != null) {
                cb.log(L.t("Məşğul (başqa bağlantı var): ", "Busy (another connection): ") + client);
                ch.sendJson('X', Json.obj("code", "busy", "msg", L.t("Bu telefon hazırda başqa bağlantıdadır.", "This phone is busy with another connection.")));
                return;
            }
            boolean trustNow = false;
            final boolean viaTrust = trust.trusted;              // came in as an already trusted device
            // "Allow" was pressed for it a moment ago and only its line broke: with the password it goes on, like in "password" mode
            final boolean goesOn = pw && Json.bool(req.get("again")) && allowedBefore(trust.devId);
            boolean yes = goesOn;
            asks |= auth.get().asks();                           // the password window may be open there for two minutes: the rule of now counts
            if (asks && !goesOn && !(trust.trusted && cb.trustSkipAsk())) {
                // strangers know nothing but the ID: through the relay only one of them at a time may put a question on the screen
                boolean relayed = Relay.HOST.equals(ip);
                if (relayed && !relayAsking.compareAndSet(false, true)) {
                    ch.sendJson('X', Json.obj("code", "busy", "msg", L.t("Bu telefon hazırda başqa bağlantıdadır.", "This phone is busy with another connection.")));
                    return;
                }
                boolean[] trustOut = {false};
                try {
                    ch.send('Q', Json.bytes(Collections.emptyMap()));
                    yes = ask(ch, client, ip, trust.valid && !trust.trusted, trustOut);
                } finally {
                    if (relayed) relayAsking.set(false);
                }
                if (!yes) {
                    cb.log(L.t("Rədd edildi: ", "Rejected: ") + client + " (" + ip + ")");
                    ch.sendJson('X', Json.obj("code", "rejected", "msg", L.t("Telefonda qoşulma rədd edildi.", "The connection was declined on the phone.")));
                    return;
                }
                trustNow = trustOut[0];
            }
            // 16.8: only the person holding THIS phone can trust a device (the box in the "Allow" window). Up to 16.7 the visitor
            // could ask for it with the password ("trust_req") and trusted itself — that wish is ignored now
            if (trust.valid && !trust.trusted && trustNow) {
                tstore.add(trust.devId, trust.pubHex, client, trust.kind, ip);
                trust.trusted = true;
                cb.log(L.t("Etibarlı cihaz əlavə edildi: ", "Trusted device added: ") + client + " (" + ip + ")");
            } else if (trust.trusted) {
                tstore.touch(trust.devId, client, ip);
            }
            Session s = null;
            synchronized (sessionLock) {
                if (!running) return;                            // sharing was stopped while this visitor was logging in
                if (goesOn && !allowedBefore(trust.devId)) return;      // "Disconnect" was pressed in this very moment
                if (session == null) {
                    s = new Session(ch, client, ip, wantH264);
                    s.trusted = trust.trusted;
                    s.viaTrust = viaTrust;
                    s.devId = trust.devId;                        // identify this controller by device id, not IP
                    session = s;
                    allowed = yes ? s : null;
                }
            }
            if (s == null) {
                ch.sendJson('X', Json.obj("code", "busy", "msg", L.t("Bu telefon hazırda başqa bağlantıdadır.", "This phone is busy with another connection.")));
                return;
            }
            ch.maxMsg = SERVER_MAX_MSG;
            // the client's first "I'm here" sets 20 s; until then a relay session must end by itself too (nobody else could
            // reach this phone by its ID meanwhile)
            ch.sock.setSoTimeout(Relay.HOST.equals(ip) ? 30_000 : 0);
            s.run();
        } catch (Throwable ignored) {
        } finally {
            if (ch != null) ch.close();
            else try { sock.close(); } catch (IOException ignored) {}
        }
    }

    /** "Allow / Deny". When the visitor hangs up meanwhile, the question ends at once (else this phone stayed unreachable for 30 s). */
    private boolean ask(Chan ch, String client, String ip, boolean canTrust, boolean[] trustOut) {
        final Thread me = Thread.currentThread();
        final boolean[] asking = {true};
        Thread w = new Thread(() -> {
            if (!ch.waitGone()) return;
            synchronized (asking) {
                if (asking[0]) me.interrupt();
            }
        }, "phonehost-ask");
        w.setDaemon(true);
        try { ch.sock.setSoTimeout(35_000); } catch (IOException ignored) {}      // the question lasts 30 s
        w.start();
        try {
            return cb.askApproval(client, ip, canTrust, trustOut);
        } finally {
            synchronized (asking) {
                asking[0] = false;
                Thread.interrupted();
            }
        }
    }

    /** Is this the device "Allow" was pressed for, back within a few minutes after its connection broke?
     *  By the clock of the day: System.nanoTime() stands still while the phone sleeps, and the few minutes became hours. */
    private boolean allowedBefore(String devId) {
        synchronized (sessionLock) {
            return allowed != null && devId != null && devId.equals(allowed.devId)
                    && (allowed.endedAt == 0 || Math.abs(System.currentTimeMillis() - allowed.endedAt) < AGAIN_MS);
        }
    }

    /** The owner ended it, took the trust away or changed the accept rule: the next time "Allow" is asked again. */
    void forgetAllowed() {
        synchronized (sessionLock) { allowed = null; }
    }

    /** Ends the running session of this device (null = of any trusted device): its trust was taken away. */
    void kickTrusted(String devId) {
        forgetAllowed();
        Session s = session;
        if (s != null && s.trusted && (devId == null || devId.equals(s.devId))) kick(true);
    }

    private boolean tooManyFailures(String ip) {
        long[] f = failures.get(ip);
        if (f == null) return false;
        if (System.currentTimeMillis() - f[1] > 60_000) {
            failures.remove(ip);
            return false;
        }
        return f[0] >= 5;
    }

    private void failed(String ip) {
        long[] f = failures.get(ip);
        long now = System.currentTimeMillis();
        if (f == null || now - f[1] > 60_000) f = new long[]{0, now};
        f[0]++;
        f[1] = now;
        failures.put(ip, f);
    }

    // ------------------------------------------------------------ session
    private final class Session {
        final Chan ch;
        final String client, ip;
        final boolean clientH264;
        volatile String codec = "jpeg";
        VideoSource vsrc;                           // belongs to the stream thread
        private Thread streaming;
        private VideoRate rate;                     // H.264 only (under flow)
        private volatile boolean noVideo;           // the viewer can't show H.264
        boolean overlayShown;                       // 6.4: panel screenshot sent during H.264
        volatile boolean alive = true;
        boolean trusted;                            // 10.2: the client is trusted now (told in "H")
        boolean viaTrust;                           // 10.2: it connected WITHOUT password because it was trusted
        volatile boolean audioOn;
        volatile Object[] preset = PRESETS[0];
        volatile int viewW, viewH;
        volatile boolean force = true;
        int seq;
        int inflight;
        long fileSent, fileAcked, fileAckAt, fileWin = 256 * 1024;   // file bytes sent / arrived / allowed on the way (under flow)
        volatile long lastAckAt;                    // last time ANY message arrived from the client (liveness)
        String devId;                               // the controller's device id (stable across transports)
        volatile long endedAt;                      // System.currentTimeMillis(), 0 = still running
        final Object flow = new Object();
        final List<long[]> sentTimes = new ArrayList<>();   // {seq, time, file bytes sent before, size}
        volatile long rttMs = -1;
        final PhoneFlow line = new PhoneFlow(AUTO_LEVELS.length, AUTO_START);   // how much may be on the way, automatic quality (under flow)
        int frames;
        long bytes;
        // fayllar
        final Map<Long, Upload> uploads = new HashMap<>();
        int batchCount, batchDirs;
        final List<String> batchErrors = new ArrayList<>();
        final List<String> batchPaths = new ArrayList<>();
        final Set<Object> cancelled = Collections.synchronizedSet(new HashSet<>());
        long fidCounter;

        Session(Chan ch, String client, String ip, boolean clientH264) {
            this.ch = ch;
            this.client = client;
            this.ip = ip;
            this.clientH264 = clientH264;
        }

        void close() {
            alive = false;
            ch.close();
        }

        void run() {
            lastAckAt = System.currentTimeMillis();     // start point for the "staleness" check
            cb.sessionStarted(client, ip);
            if (viaTrust) try { cb.trustedConnected(client); } catch (Exception ignored) {}
            cb.log(L.t("Qoşuldu: ", "Connected: ") + client + " (" + ip + ")");
            try {
                int[] sz = waitSize();
                if (clientH264) {
                    try {
                        VideoSource v = cb.createVideoSource();
                        if (v != null) {
                            vsrc = v;
                            codec = "h264";
                        }
                    } catch (Exception ignored) {
                    }
                }
                ch.sendJson('H', info(sz));
                Thread st = new Thread(this::pictures, "phonehost-stream");
                st.setDaemon(true);
                st.start();
                streaming = st;
                while (true) {
                    byte[] d = ch.recv();
                    lastAckAt = System.currentTimeMillis();   // any inbound traffic (ack, input, heartbeat) means the session is alive
                    try {
                        dispatch(ch.kindRead, d);
                    } catch (RuntimeException badMsg) {
                        // 7.1: one bad message (malformed JSON, input/gesture error) used to close the WHOLE session
                        if (++badMsgs <= 5) cb.log("Message error (" + ch.kindRead + "): " + badMsg);
                    }
                }
            } catch (java.net.SocketTimeoutException silent) {          // nothing for 20 s: maybe it was this phone's own line
                if (Relay.HOST.equals(ip)) renewRelay();
            } catch (Exception ignored) {
            } finally {
                alive = false;
                close();
                synchronized (flow) { flow.notifyAll(); }
                // the display must be free again before the next visitor comes in
                Thread st = streaming;
                if (st != null) try { st.join(3000); } catch (InterruptedException ignored) {}
                abortUploads();
                try { input.release(); } catch (Exception ignored) {}
                if (audioOn) cb.audioWanted(false);
                // first tell everybody that it is over, then let the next one in — the other way round a quick reconnect was
                // shown as "nobody is connected" (no "Disconnect" button, the screen could go dark while being controlled)
                try {
                    cb.log(L.t("Ayrıldı: ", "Disconnected: ") + client);
                    cb.sessionEnded(client);
                } finally {
                    endedAt = System.currentTimeMillis();
                    session = null;
                }
            }
        }

        int[] waitSize() throws InterruptedException {
            for (int i = 0; i < 50; i++) {
                int[] s = screen.size();
                if (s != null) return s;
                Thread.sleep(100);
            }
            return new int[]{1080, 1920};
        }

        Map<String, Object> info(int[] sz) {
            List<Object> mons = new ArrayList<>();
            mons.add(Json.obj("w", sz[0], "h", sz[1]));
            Map<String, Object> m = Json.obj("monitors", mons, "monitor", 0, "w", sz[0], "h", sz[1],
                    "name", name, "phone", true, "codec", codec);
            try {
                m.putAll(cb.deviceInfo());
            } catch (Exception ignored) {
            }
            m.put("trusted", trusted);                 // 10.2
            m.put("marks", true);                      // 16.1: answers file marks; empty folders arrive as folders
            m.put("dirs", true);
            return m;
        }

        void dispatch(char kind, byte[] d) throws IOException {
            switch (kind) {
                case 'a': {
                    int s = ByteBuffer.wrap(d).getInt();
                    long now = System.currentTimeMillis();
                    synchronized (flow) {
                        if (inflight > 0) inflight--;
                        lastAckAt = now;
                        for (int i = 0; i < sentTimes.size(); i++) {
                            if (sentTimes.get(i)[0] == s) {
                                rttMs = now - sentTimes.get(i)[1];
                                // everything sent before this picture has arrived too: how fast do the file parts go?
                                long done = sentTimes.get(i)[2] - fileAcked, dt = Math.max(1, now - fileAckAt);
                                if (done > 0) {                 // at most about 0.4 s of file may lie in front of the next picture
                                    long perSec = done * 1000 / dt;
                                    fileWin = Math.max(128 * 1024, Math.min(8 << 20, (fileWin + perSec * 2 / 5) / 2));
                                }
                                fileAcked = sentTimes.get(i)[2]; fileAckAt = now;
                                long[] x = sentTimes.get(i);
                                if (rate != null) rate.onAck(secs(), rttMs / 1000.0, (int) x[3], x.length > 4 && x[4] != 0, fileSent > fileAcked);
                                else line.onAck(now, s, (int) x[3], rttMs, seq, "auto".equals(preset[0]));
                                sentTimes.subList(0, i + 1).clear();
                                break;
                            }
                        }
                        flow.notifyAll();
                    }
                    break;
                }
                case 'E':
                    apply(Json.parseObj(d));
                    break;
                case 'C':
                    input.clipboard(new String(d, StandardCharsets.UTF_8));
                    break;
                case 'U':
                    uploadBegin(Json.parseObj(d));
                    break;
                case 'u':
                    uploadChunk(d);
                    break;
                case 'V':
                    uploadEnd(Json.parseObj(d));
                    break;
                case 'B':
                    batchDone(Json.parseObj(d));
                    break;
                case 'L': {                                 // own thread: a folder with thousands of files held up taps and keys
                    Map<String, Object> r = Json.parseObj(d);
                    Thread t = new Thread(() -> {
                        try {
                            list(r);
                        } catch (Throwable ignored) {
                        }
                    }, "phonehost-list");
                    t.setDaemon(true);
                    t.start();
                    break;
                }
                case 'G': {
                    Map<String, Object> r = Json.parseObj(d);
                    Thread t = new Thread(() -> download(r), "phonehost-download");
                    t.setDaemon(true);
                    t.start();
                    break;
                }
                case 'K':
                    cancelled.add(norm(Json.parseObj(d).get("req")));
                    break;
                default:
                    break;
            }
        }

        private boolean pingSeen;
        private int badMsgs;                           // 7.1
        private int frameErrors;                       // 7.1: non-fatal frame errors in this session

        void apply(Map<String, Object> e) {
            String t = Json.text(e.get("t"), "");
            switch (t) {
                case "mark":                               // travels with a file that is coming in: tell the viewer that it is here
                    try {
                        ch.sendJson('k', Json.obj("n", Json.num(e.get("n"), 0)));
                    } catch (IOException ignored) {        // the connection is gone: the reading loop ends the session
                    }
                    return;
                case "cfg": {
                    String p = Json.text(e.get("preset"), null);
                    if (p != null) {
                        for (Object[] pr : PRESETS) if (pr[0].equals(p)) preset = pr;
                        force = true;
                    }
                    Object v = e.get("view");
                    if (v instanceof List && ((List<?>) v).size() == 2) {
                        viewW = (int) Math.max(64, Math.min(8192, Json.num(((List<?>) v).get(0), 0)));
                        viewH = (int) Math.max(64, Math.min(8192, Json.num(((List<?>) v).get(1), 0)));
                        force = true;
                    }
                    if (e.containsKey("monitor")) force = true;
                    return;
                }
                case "video":                              // the viewer's decoder doesn't work → JPEG
                    if (e.containsKey("ok") && !Json.bool(e.get("ok"))) {
                        noVideo = true;
                        synchronized (flow) { flow.notifyAll(); }
                    }
                    return;
                case "move":
                case "down":
                case "up":
                    input.pointer(t, Json.text(e.get("b"), null), dbl(e.get("x")), dbl(e.get("y")));
                    break;
                case "scroll":
                    input.scroll((int) Json.num(e.get("dy"), 0));
                    break;
                case "kd":
                case "ku":
                    input.key("kd".equals(t), Json.text(e.get("special"), null), Json.text(e.get("ch"), null));
                    break;
                case "phone":
                    input.phoneAction(Json.text(e.get("a"), ""));
                    break;
                case "ping":                             // 5.4: the PC says "I'm here" (every 3 s)
                    if (!pingSeen) {
                        pingSeen = true;
                        // This client sends heartbeats — if nothing arrives for 20 s the connection is dead:
                        // the session closes and the screen returns to its normal timeout (so it doesn't stay on forever).
                        try { ch.sock.setSoTimeout(20_000); } catch (Exception ignored) {}
                    }
                    break;
                case "audio": {
                    if (e.containsKey("mute")) cb.audioMute(Json.bool(e.get("mute")));   // 6.4 (older PCs don't send it)
                    boolean on = Json.bool(e.get("on"));
                    if (on != audioOn) {
                        audioOn = on;
                        cb.audioWanted(on);
                    }
                    break;
                }
                default:
                    break;
            }
        }

        double dbl(Object o) {
            double d = o instanceof Number ? ((Number) o).doubleValue() : 0;
            return Math.max(0, Math.min(1, d));
        }

        // ------------------------------------------------ screen (changed regions only)
        void stream() {
            long lastVersion = -1, lastStats = System.currentTimeMillis(), statStart = lastStats, lastFull = 0;
            int[] lastSize = null;
            int[] prev = null;
            int prevW = 0, prevH = 0, fpsNow = AUTO_LEVELS[AUTO_START][2];
            try {
                while (alive) {
                    try {
                        long now = System.currentTimeMillis();
                        if (now - lastStats >= 1000) {
                            double sec = Math.max(0.001, (now - statStart) / 1000.0);
                            double fps = frames / sec, kbps = bytes / 1024.0 / sec;
                            frames = 0;
                            bytes = 0;
                            statStart = now;
                            lastStats = now;
                            Map<String, Object> st = Json.obj("rtt", rttMs >= 0 ? (Object) rttMs : null,
                                    "fps", Math.round(fps * 10) / 10.0, "kbps", (long) kbps,
                                    "lvl", "auto".equals(preset[0]) ? (Object) (line.level + 1) : null, "lvls", 5, "cap", 0, "enc", 0,
                                    "codec", "jpeg",
                                    "overlay_hidden", PhoneHost.this.cb.overlayHidden());
                            try {
                                st.putAll(cb.deviceInfo());
                            } catch (Exception ignored) {
                            }
                            ch.sendJson('S', st);
                        }
                        synchronized (flow) {
                            long onWay = 0;
                            for (long[] f : sentTimes) onWay += f[3];
                            if (!line.canSend(now, inflight, onWay, fpsNow, "auto".equals(preset[0]))) {
                                if (now - lastAckAt > 4000) {
                                    inflight = 0;
                                    sentTimes.clear();
                                } else {
                                    flow.wait(50);
                                    continue;
                                }
                            }
                        }
                        int[] sz = screen.size();
                        if (sz == null) {
                            Thread.sleep(50);
                            continue;
                        }
                        if (lastSize != null && (lastSize[0] != sz[0] || lastSize[1] != sz[1])) {
                            ch.sendJson('R', Json.obj("monitor", 0, "w", sz[0], "h", sz[1]));
                            force = true;
                        }
                        lastSize = sz;
                        long ver = screen.version();
                        Object[] pr = effectivePreset();
                        int fpsCap = fpsNow = (Integer) pr[3];
                        int[] t = targetSize(sz[0], sz[1], (Integer) pr[1]);
                        Img ov = PhoneHost.this.cb.overlayFrame(t[0], t[1]);    // 6.4: the panel is open — its screenshot
                        if (ov == null && ver == lastVersion && !force) {
                            Thread.sleep(15);
                            continue;
                        }
                        // Nothing gets lost on the way, so a whole picture now and then is only a safety net. It used to come every 10 s,
                        // on a slow line as a regular pause.
                        boolean full = force;
                        if (!full && now - lastFull > 60_000) synchronized (flow) { full = line.canRefresh(inflight); }
                        force = false;
                        lastVersion = ver;
                        long t0 = System.currentTimeMillis();
                        Img img = ov != null ? ov : screen.scaled(t[0], t[1]);
                        if (img == null) {
                            force = true;                    // still nothing to show: go on asking
                            Thread.sleep(30);
                            continue;
                        }
                        List<int[]> rects;
                        int[] px;
                        try {
                            px = img.pixels();
                            if (full || prev == null || prevW != t[0] || prevH != t[1]) {
                                rects = Collections.singletonList(new int[]{0, 0, t[0], t[1]});
                                lastFull = now;
                            } else {
                                rects = diff(prev, px, t[0], t[1]);
                            }
                            if (rects.isEmpty()) {
                                prev = px;
                                Thread.sleep(ov != null ? 200 : 10);     // nothing changed: don't compare in a tight loop
                                continue;
                            }
                            List<byte[]> jpgs = new ArrayList<>(rects.size());
                            int total = 0;
                            for (int[] r : rects) {
                                byte[] j = img.jpeg(r[0], r[1], r[2], r[3], (Integer) pr[2]);
                                jpgs.add(j);
                                total += j.length;
                            }
                            ByteBuffer b = ByteBuffer.allocate(10 + rects.size() * 8 + total);
                            seq++;
                            b.putInt(seq).putShort((short) t[0]).putShort((short) t[1]).putShort((short) rects.size());
                            for (int i = 0; i < rects.size(); i++) {
                                int[] r = rects.get(i);
                                b.putShort((short) r[0]).putShort((short) r[1]).putInt(jpgs.get(i).length).put(jpgs.get(i));
                            }
                            synchronized (flow) {
                                inflight++;
                                if (inflight == 1) lastAckAt = System.currentTimeMillis();
                                sentTimes.add(new long[]{seq, System.currentTimeMillis(), fileSent, b.capacity()});
                                if (sentTimes.size() > 20) sentTimes.remove(0);
                                line.onSent(b.capacity(), full || prev == null || prevW != t[0] || prevH != t[1]);
                            }
                            ch.send('F', b.array());
                            frames++;
                            bytes += total;
                        } finally {
                            img.release();
                        }
                        prev = px;
                        prevW = t[0];
                        prevH = t[1];
                        long spent = System.currentTimeMillis() - t0;
                        long wait = (ov != null ? 340 : 1000 / fpsCap) - spent;
                        if (wait > 0) Thread.sleep(wait);
                    } catch (IOException | InterruptedException fatal) {
                        throw fatal;                              // network / stop — the session ends
                    } catch (RuntimeException frameErr) {
                        // 7.1: one bad frame (image/encoder error, screen rotation race) must NOT drop the whole connection
                        if (++frameErrors > 40) throw frameErr;   // keeps failing — give up
                        force = true;
                        Thread.sleep(100);
                    } catch (OutOfMemoryError big) {
                        // no room for this one picture: that used to close the whole app (and sharing with it)
                        prev = null;
                        if (++frameErrors > 40) throw new IOException("out of memory");
                        synchronized (flow) { line.smaller(seq); }
                        force = true;
                        Thread.sleep(300);
                    }
                }
            } catch (Exception e) {
                close();
            }
        }

        /** If "auto" is selected, the level PhoneFlow found; otherwise the fixed preset chosen by the user. */
        Object[] effectivePreset() {
            Object[] pr = preset;
            if (!"auto".equals(pr[0])) return pr;
            int[] L;
            synchronized (flow) { L = AUTO_LEVELS[line.level]; }
            return new Object[]{"auto", L[0], L[1], L[2]};
        }

        int[] targetSize(int w, int h, int maxLong) {
            double k = 1.0;
            int lg = Math.max(w, h);
            if (maxLong > 0 && lg > maxLong) k = Math.min(k, maxLong / (double) lg);
            if (viewW > 0 && viewH > 0) k = Math.min(k, Math.min(viewW / (double) w, viewH / (double) h));
            int tw = Math.max(1, (int) (w * k)), th = Math.max(1, (int) (h * k));
            return new int[]{Math.min(tw, 65535), Math.min(th, 65535)};
        }

        // ------------------------------------------------ screen (H.264)
        private static final int[] WEAK = {0, 1080, 800};      // long side when the encoder doesn't keep up
        private static final int REPEATS = 8;          // the last picture again: it gets sharp, and nothing stays inside the encoder

        double secs() {
            return System.nanoTime() / 1e9;
        }

        /** The stream thread: H.264 if both sides can, and JPEG when that doesn't work — in the same connection, without a pause. */
        void pictures() {
            VideoSource v = vsrc;
            if (v != null) {
                String why = null;
                try {
                    why = streamVideo(v);
                } catch (IOException | InterruptedException over) {
                    close();
                } catch (Throwable t) {
                    why = String.valueOf(t);
                } finally {
                    try { v.stop(); } catch (Throwable ignored) {}
                }
                if (!alive) return;
                PhoneHost.this.cb.log("H.264 → JPEG: " + why);
                synchronized (flow) {
                    rate = null;
                    codec = "jpeg";
                }
                frames = 0;
                bytes = 0;
                force = true;
            }
            stream();
        }

        private void sendPicture(char kind, ByteBuffer b, int size, boolean big) throws IOException {
            synchronized (flow) {
                inflight++;
                if (inflight == 1) lastAckAt = System.currentTimeMillis();
                sentTimes.add(new long[]{seq, System.currentTimeMillis(), fileSent, b.capacity(), big ? 1 : 0});
                if (sentTimes.size() > 60) sentTimes.remove(0);
                rate.onSent(secs(), b.capacity());
            }
            ch.send(kind, b.array());
            frames++;
            bytes += size;
        }

        /** Runs until the session ends (IOException) or H.264 has to be given up: the reason. */
        private String streamVideo(VideoSource v) throws IOException, InterruptedException {
            v.wake(() -> { synchronized (flow) { flow.notifyAll(); } });
            long statsAt = System.currentTimeMillis();
            int[] lastSize = null;
            Object[] lastPreset = null;
            int w = 0, h = 0, room = 2, weak = 0, failures = 0, nudged = 0, still = REPEATS;
            boolean opened = false, worked = false, key = true, panel = false;
            double nextAt = 0, drawnAt = 0, outAt = 0, openedAt = 0, owedAt = -1, noneAt = -1, failedAt = -100, blockedAt = -1, fullAt = -1, cost = 0, slowAt = -1, easyAt = -1, easyFor = 20;
            boolean[] isKey = new boolean[1];
            byte[] panelShot = null, got = null;           // got = finished, goes out in the next round
            while (alive) {
                if (noVideo) return "the viewer can't show it";
                long now = System.currentTimeMillis();
                if (now - statsAt >= 1000) {
                    double sec = (now - statsAt) / 1000.0;
                    Map<String, Object> st;
                    synchronized (flow) {
                        st = Json.obj("rtt", rttMs >= 0 ? (Object) rttMs : null, "fps", Math.round(frames / sec * 10) / 10.0,
                                "kbps", (long) (bytes / 1024.0 / sec),
                                "lvl", rate != null && "auto".equals(preset[0]) ? (Object) rate.level() : null, "lvls", 5,
                                "cap", 0, "enc", 0, "codec", "h264", "overlay_hidden", PhoneHost.this.cb.overlayHidden());
                    }
                    frames = 0;
                    bytes = 0;
                    statsAt = now;
                    try {
                        st.putAll(cb.deviceInfo());
                    } catch (Exception ignored) {
                    }
                    ch.sendJson('S', st);
                }
                int[] sz = screen.size();
                if (sz == null) {
                    Thread.sleep(50);
                    continue;
                }
                if (lastSize != null && (lastSize[0] != sz[0] || lastSize[1] != sz[1]))
                    ch.sendJson('R', Json.obj("monitor", 0, "w", sz[0], "h", sz[1]));
                lastSize = sz;
                double t = secs();
                Object[] pr = preset;
                int longSide, fps, bits;
                synchronized (flow) {
                    if (rate == null || pr != lastPreset) {
                        lastPreset = pr;
                        int top = "auto".equals(pr[0]) ? 0 : (Integer) pr[1];
                        rate = new VideoRate((String) pr[0], top, "low".equals(pr[0]) ? 30 : v.maxFps(sz[0], sz[1]), Relay.HOST.equals(ip), t);
                    }
                    longSide = rate.longSide();
                    fps = rate.fps();
                    bits = rate.bitrate();
                }
                try {
                    // ---- the encoder: a new one for another size
                    if (weak > 0) longSide = longSide == 0 ? WEAK[weak] : Math.min(longSide, WEAK[weak]);
                    int[] want = targetSize(sz[0], sz[1], longSide);
                    want = v.fit(want[0], want[1]);
                    if (!opened || want[0] != w || want[1] != h) {
                        w = want[0];
                        h = want[1];
                        v.open(w, h, v.maxFps(sz[0], sz[1]), bits);
                        opened = key = true;
                        noneAt = -1;
                        openedAt = outAt = drawnAt = t = secs();
                        still = 0;
                        fullAt = owedAt = slowAt = easyAt = -1;
                        cost = 0;
                    }
                    v.setBitrate(bits);

                    // ---- 6.4: the system panel is open and sharing doesn't show it — its screenshot as JPEG
                    Img ov = PhoneHost.this.cb.overlayFrame(w, h);
                    if (ov != null) {
                        byte[] j;
                        try {
                            synchronized (flow) {
                                if (inflight >= 2 && now - lastAckAt <= 4000) {
                                    flow.wait(40);
                                    continue;
                                }
                            }
                            j = ov.jpeg(0, 0, w, h, 70);
                        } finally {
                            ov.release();
                        }
                        while (v.poll(isKey, 0) != null) { }          // what is still inside belongs to the time before
                        got = null;
                        owedAt = -1;
                        if (panel && java.util.Arrays.equals(j, panelShot)) {
                            Thread.sleep(100);
                            continue;
                        }
                        panelShot = j;
                        seq++;
                        ByteBuffer b = ByteBuffer.allocate(18 + j.length);
                        b.putInt(seq).putShort((short) w).putShort((short) h).putShort((short) 1).putShort((short) 0).putShort((short) 0)
                                .putInt(j.length).put(j);
                        sendPicture('F', b, j.length, true);
                        panel = true;
                        Thread.sleep(300);
                        continue;
                    }
                    if (panel) {                                      // closed again: H.264 goes on with a whole picture
                        panel = false;
                        key = true;
                    }

                    // ---- finished pictures go out
                    byte[] au;
                    while ((au = got != null ? got : v.poll(isKey, 0)) != null) {
                        got = null;
                        send(au, isKey[0], w, h);
                        outAt = secs();
                        owedAt = -1;
                        worked = true;
                        double c = v.lag() / (v.pending() + 1);       // some encoders always keep a few pictures: that isn't slowness
                        cost = cost == 0 ? c : 0.9 * cost + 0.1 * c;
                    }
                    // ---- a weak phone: smaller pictures first, then JPEG (which sends only the changed parts)
                    if (cost < (weak == 2 ? 0.09 : 0.055)) slowAt = -1;
                    else if (slowAt < 0) slowAt = t;
                    else if (t - slowAt > 3) {
                        if (weak == 2) return "this phone is too slow for it (" + (int) (cost * 1000) + " ms per picture)";
                        weak++;
                        easyFor = Math.min(160, easyFor * 2);         // the way back is tried later and later
                        slowAt = easyAt = -1;
                        cost = 0;
                        continue;
                    }
                    // it was only busy for a while: the next size has about twice as many pixels
                    if (weak == 0 || cost == 0 || cost > 0.02) easyAt = -1;
                    else if (easyAt < 0) easyAt = t;
                    else if (t - easyAt > easyFor) {
                        weak--;
                        easyAt = -1;
                        cost = 0;
                        continue;
                    }

                    // ---- the next one goes in, if the line has room for it
                    t = secs();
                    if (force) {
                        force = false;
                        key = true;
                    }
                    boolean fresh = v.fresh();
                    boolean again = still < REPEATS && t - drawnAt > 0.06;
                    boolean free;
                    synchronized (flow) {
                        if (inflight > 0 && now - lastAckAt > 4000) {
                            inflight = 0;
                            sentTimes.clear();
                        }
                        long way = 0;
                        for (long[] f : sentTimes) way += f[3];
                        free = rate.canSend(t, inflight, way, sentTimes.isEmpty() ? t : t - (now - sentTimes.get(0)[1]) / 1000.0);
                        if (free) blockedAt = -1;
                        else {
                            if (blockedAt < 0) blockedAt = t;
                            rate.onBlocked(t, t - blockedAt);
                        }
                    }
                    int inside = v.pending();
                    if (inside < room) fullAt = -1;
                    else if (fullAt < 0) fullAt = t;
                    else if (free && t - fullAt > 0.4 && t - outAt > 0.4 && room < 6) {       // this encoder gives nothing back before it has more
                        room++;
                        fullAt = -1;
                    }
                    if ((fresh || key || again) && free && inside < room && t >= nextAt) {
                        if (v.draw(key)) {
                            if (fresh || key) {
                                still = 0;
                                if (owedAt < 0) owedAt = t;           // something new went in: something has to come out
                            } else still++;
                            key = false;
                            drawnAt = t;
                            double step = 1.0 / fps;
                            nextAt = Math.max(nextAt + step, t + step / 2);
                            inside++;
                            noneAt = -1;
                        } else {
                            key = true;                                   // what was left out (the screen is turning) isn't lost
                            if (noneAt < 0) noneAt = t;
                        }
                        if (noneAt >= 0 && t - noneAt > nudged + 1) {
                            if (++nudged > 2) return "no picture of the screen";       // not the encoder's fault: next time it is tried again
                            v.again();
                        }
                    }
                    if (owedAt >= 0 && t - owedAt > (worked ? 2.5 : 2)) throw new IllegalStateException("the encoder gives nothing");

                    // ---- wait for whatever comes first
                    t = secs();
                    if (inside > 0) {
                        got = v.poll(isKey, nextAt > t ? Math.max(1, Math.min(8, (long) ((nextAt - t) * 1000))) : 4);
                    } else synchronized (flow) {
                        if (!v.fresh() || !free) flow.wait(20);
                        else if (nextAt > t) flow.wait(Math.max(1, (long) ((nextAt - t) * 1000)));
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    PhoneHost.this.cb.log("H.264 encoder: " + e);
                    t = secs();
                    if (t - failedAt > 60) failures = 0;
                    failedAt = t;
                    opened = false;
                    got = null;
                    if (++failures >= (worked ? 4 : 2)) {
                        if (!worked) v.broken();
                        return String.valueOf(e);
                    }
                    Thread.sleep(200);
                }
            }
            return null;
        }

        private void send(byte[] au, boolean key, int w, int h) throws IOException {
            seq++;
            ByteBuffer b = ByteBuffer.allocate(au.length + 9);
            b.putInt(seq).put((byte) (key ? 1 : 0)).putShort((short) w).putShort((short) h).put(au);
            sendPicture('M', b, au.length, key);
            PhoneHost.this.cb.videoOut(au.length);
        }

        // ------------------------------------------------ file upload (client → phone)
        final class Upload {
            FileOutputStream fh;
            File part, fin;
            long size, got;
            String rel, err;
        }

        void uploadBegin(Map<String, Object> h) {
            long fid = Json.num(h.get("fid"), -1);
            Upload u = new Upload();
            u.rel = Json.text(h.get("rel"), "");
            try {
                String denied = storage.deniedReason();
                if (denied != null) throw new IOException(denied);
                u.size = Json.num(h.get("size"), 0);
                if (u.size < 0) throw new IOException(L.t("səhv ölçü", "invalid size"));
                File inbox = storage.inbox();
                if (!inbox.isDirectory() && !inbox.mkdirs()) throw new IOException(L.t("qovluq yaradıla bilmədi: ", "couldn't create folder: ") + inbox);
                if (Json.bool(h.get("dir"))) {             // 16.1: an empty folder — nothing follows
                    File dir = safeJoin(inbox, u.rel);
                    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(L.t("qovluq yaradıla bilmədi: ", "couldn't create folder: ") + dir);
                    batchDirs++;
                    return;
                }
                u.fin = safeJoin(inbox, u.rel);
                u.part = unique(new File(u.fin.getPath() + ".part"));
                u.fh = new FileOutputStream(u.part);
            } catch (Exception ex) {
                u.err = ex.getMessage();
                u.fh = null;
                if (Json.bool(h.get("dir"))) {
                    batchErrors.add(u.rel + ": " + u.err);
                    return;
                }
            }
            uploads.put(fid, u);
        }

        void uploadChunk(byte[] d) {
            if (d.length < 4) return;
            long fid = ByteBuffer.wrap(d, 0, 4).getInt() & 0xffffffffL;
            Upload u = uploads.get(fid);
            if (u == null || u.fh == null) return;
            try {
                u.got += d.length - 4;
                if (u.got > u.size) throw new IOException(L.t("fayl gözləniləndən böyükdür", "file is larger than expected"));
                u.fh.write(d, 4, d.length - 4);
            } catch (IOException ex) {
                uploadFail(u, ex.getMessage());
            }
        }

        void uploadFail(Upload u, String err) {
            u.err = err;
            if (u.fh != null) {
                try { u.fh.close(); } catch (IOException ignored) {}
                u.fh = null;
            }
            if (u.part != null) //noinspection ResultOfMethodCallIgnored
                u.part.delete();
        }

        void uploadEnd(Map<String, Object> h) {
            Upload u = uploads.remove(Json.num(h.get("fid"), -1));
            if (u == null) return;
            boolean cancel = Json.bool(h.get("cancel"));
            if (u.fh != null) {
                if (cancel) uploadFail(u, CANCELLED_ERR);
                else if (u.got != u.size) uploadFail(u, L.t("fayl tam gəlmədi", "file arrived incomplete"));
                else {
                    try {
                        u.fh.close();
                        u.fh = null;
                        File fin = unique(u.fin);
                        if (!u.part.renameTo(fin)) throw new IOException(L.t("adını dəyişmək olmadı", "couldn't rename"));
                        batchCount++;
                        batchPaths.add(fin.getAbsolutePath());
                        return;
                    } catch (IOException ex) {
                        uploadFail(u, ex.getMessage());
                    }
                }
            }
            if (!cancel) batchErrors.add(u.rel + ": " + u.err);
        }

        void batchDone(Map<String, Object> h) throws IOException {
            int count = batchCount;
            List<String> errors = new ArrayList<>(batchErrors);
            List<String> paths = new ArrayList<>(batchPaths);
            int dirs = batchDirs;
            batchCount = 0;
            batchDirs = 0;
            batchErrors.clear();
            batchPaths.clear();
            ch.sendJson('Y', Json.obj("batch", h.get("batch"), "ok", errors.isEmpty(), "count", count, "dirs", dirs,
                    "folder", storage.inbox().getAbsolutePath(),
                    "errors", errors.size() > 20 ? errors.subList(0, 20) : errors));
            if (count > 0 || !errors.isEmpty()) cb.filesReceived(paths, count, errors);
        }

        void abortUploads() {
            for (Upload u : uploads.values()) if (u.fh != null) uploadFail(u, L.t("bağlantı kəsildi", "connection lost"));
            uploads.clear();
        }

        // ------------------------------------------------ file list
        void list(Map<String, Object> req) throws IOException {
            String path = Json.text(req.get("path"), "");
            Map<String, Object> out = Json.obj("req", req.get("req"), "path", path,
                    "entries", new ArrayList<>(), "err", null, "parent", null);
            try {
                String denied = storage.deniedReason();
                if (denied != null) throw new IOException(denied);
                List<Object> entries = new ArrayList<>();
                if (path.isEmpty()) {
                    for (String[] r : storage.roots()) {
                        if (new File(r[1]).isDirectory())
                            entries.add(Json.obj("n", r[0], "p", r[1], "d", true, "s", 0, "m", 0));
                    }
                } else {
                    File dir = new File(path).getCanonicalFile();
                    out.put("path", dir.getPath());
                    if (!isUnderRoot(dir)) throw new IOException(L.t("icazə yoxdur: ", "no permission: ") + dir.getPath());
                    File parent = dir.getParentFile();
                    out.put("parent", parent != null && isUnderRoot(parent) ? parent.getPath() : "");
                    File[] files = dir.listFiles();
                    if (files == null) throw new IOException(L.t("qovluğu oxumaq olmadı", "couldn't read the folder"));
                    List<Object[]> sorted = new ArrayList<>(files.length);      // {file, is a folder}: asked once per file
                    for (File f : files) sorted.add(new Object[]{f, f.isDirectory()});
                    sorted.sort((x, y) -> {
                        if (!x[1].equals(y[1])) return (Boolean) x[1] ? -1 : 1;
                        return ((File) x[0]).getName().compareToIgnoreCase(((File) y[0]).getName());
                    });
                    for (Object[] it : sorted) {
                        if (entries.size() >= MAX_LIST) break;
                        File f = (File) it[0];
                        boolean d = (Boolean) it[1];
                        entries.add(Json.obj("n", f.getName(), "p", f.getPath(), "d", d,
                                "s", d ? 0 : f.length(), "m", f.lastModified() / 1000.0));
                    }
                }
                out.put("entries", entries);
            } catch (Exception ex) {
                out.put("err", ex.getMessage());
            }
            ch.sendJson('l', out);
        }

        boolean isUnderRoot(File f) {
            try {
                String p = f.getCanonicalPath();
                for (String[] r : storage.roots()) {
                    String root = new File(r[1]).getCanonicalPath();
                    if (p.equals(root) || p.startsWith(root + File.separator)) return true;
                }
            } catch (IOException ignored) {
            }
            return false;
        }

        // ------------------------------------------------ file download (phone → client)
        void download(Map<String, Object> req) {
            Object rid = req.get("req");
            Object key = norm(rid);
            int count = 0;
            String err = null;
            try {
                String denied = storage.deniedReason();
                if (denied != null) throw new IOException(denied);
                List<Object[]> items = new ArrayList<>();        // {File, rel}
                Object ps = req.get("paths");
                if (ps instanceof List) for (Object o : (List<?>) ps) if (o instanceof String) walk(new File((String) o), items, Json.bool(req.get("dirs")));
                if (items.isEmpty()) err = L.t("orada köçürüləcək heç nə tapılmadı (boşdur və ya oxunmur)", "nothing to copy was found there (empty or not readable)");
                long total = 0;
                for (Object[] it : items) if (((File) it[0]).isFile()) total += ((File) it[0]).length();
                ch.sendJson('T', Json.obj("req", rid, "total", total, "count", items.size()));
                boolean still = false;                    // the screen stands still: no pictures to protect
                for (Object[] it : items) {
                    if (!alive || cancelled.contains(key)) {
                        err = CANCELLED_ERR;
                        break;
                    }
                    File f = (File) it[0];
                    long fid = nextFid(), size = f.length();
                    if (f.isDirectory()) {                 // 16.1: an empty folder
                        ch.sendJson('D', Json.obj("req", rid, "fid", fid, "rel", it[1], "size", 0, "dir", true));
                        continue;
                    }
                    ch.sendJson('D', Json.obj("req", rid, "fid", fid, "rel", it[1], "size", size));
                    boolean ok = true;
                    String ferr = null;
                    long left = size;                      // exactly what was announced, also when the file grows meanwhile
                    try (InputStream in = new FileInputStream(f)) {
                        byte[] buf = new byte[CHUNK];
                        while (left > 0) {
                            if (cancelled.contains(key)) {
                                ok = false;
                                ferr = CANCELLED_ERR;
                                break;
                            }
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n <= 0) {
                                ok = false;
                                ferr = L.t("fayl tam gəlmədi", "file arrived incomplete");
                                break;
                            }
                            left -= n;
                            byte[] msg = new byte[4 + n];
                            ByteBuffer.wrap(msg).putInt((int) fid);
                            System.arraycopy(buf, 0, msg, 4, n);
                            // File and picture share one connection. Without this the file filled it with megabytes
                            // and the live picture came many seconds late until the download was finished.
                            synchronized (flow) {
                                long t0 = System.currentTimeMillis();
                                while (alive && !cancelled.contains(key) && fileSent - fileAcked >= fileWin
                                        && System.currentTimeMillis() - t0 < 4000) {
                                    if (sentTimes.isEmpty() && (still || System.currentTimeMillis() - t0 >= 300)) {
                                        still = true;                // no picture for 300 ms
                                        break;
                                    }
                                    flow.wait(50);
                                }
                                if (!sentTimes.isEmpty()) still = false;
                                fileSent += n;
                            }
                            ch.send('d', msg);
                        }
                    } catch (IOException ex) {
                        ok = false;
                        ferr = ex.getMessage();
                    }
                    ch.sendJson('W', Json.obj("req", rid, "fid", fid, "ok", ok, "err", ferr));
                    if (ok) count++;
                }
            } catch (Exception ex) {
                err = ex.getMessage() != null ? ex.getMessage() : ex.toString();
            }
            try {
                ch.sendJson('Z', Json.obj("req", rid, "ok", err == null, "count", count, "err", err));
            } catch (IOException ignored) {
            }
            cancelled.remove(key);
        }

        synchronized long nextFid() {
            return ++fidCounter;
        }

        void walk(File f, List<Object[]> out, boolean empty) throws IOException {
            if (!isUnderRoot(f)) throw new IOException(L.t("icazə yoxdur: ", "no permission: ") + f.getPath());
            if (f.isFile()) {
                out.add(new Object[]{f, f.getName()});
            } else if (f.isDirectory()) {
                String rootName = f.getName().isEmpty() ? "qovluq" : f.getName();
                walkDir(f, rootName, out, empty);
            }
        }

        void walkDir(File dir, String rel, List<Object[]> out, boolean empty) {
            File[] files = dir.listFiles();
            if (files == null) return;
            if (files.length == 0) {
                if (empty) out.add(new Object[]{dir, rel});
                return;
            }
            List<File> sorted = new ArrayList<>();
            Collections.addAll(sorted, files);
            sorted.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            for (File f : sorted) {
                if (f.isDirectory()) walkDir(f, rel + "/" + f.getName(), out, empty);
                else if (f.isFile()) out.add(new Object[]{f, rel + "/" + f.getName()});
            }
        }
    }

    private static Object norm(Object o) {
        return o instanceof Number ? (Object) ((Number) o).longValue() : o;
    }

    // ------------------------------------------------------------ changed regions
    /** Compares with the previous frame: merges changed 64×64 tiles along each row. */
    static List<int[]> diff(int[] a, int[] b, int w, int h) {
        int tx = (w + TILE - 1) / TILE, ty = (h + TILE - 1) / TILE;
        List<int[]> out = new ArrayList<>();
        long changedArea = 0;
        for (int r = 0; r < ty; r++) {
            int y0 = r * TILE, y1 = Math.min(h, y0 + TILE);
            int runStart = -1;
            for (int c = 0; c <= tx; c++) {
                boolean ch = false;
                if (c < tx) {
                    int x0 = c * TILE, x1 = Math.min(w, x0 + TILE);
                    outer:
                    for (int y = y0; y < y1; y++) {
                        int o = y * w;
                        for (int x = x0; x < x1; x++) {
                            if (a[o + x] != b[o + x]) {
                                ch = true;
                                break outer;
                            }
                        }
                    }
                }
                if (ch && runStart < 0) runStart = c;
                if (!ch && runStart >= 0) {
                    int x0 = runStart * TILE, x1 = Math.min(w, c * TILE);
                    out.add(new int[]{x0, y0, x1 - x0, y1 - y0});
                    changedArea += (long) (x1 - x0) * (y1 - y0);
                    runStart = -1;
                }
            }
        }
        // merge consecutive rows with the same width/x vertically
        List<int[]> merged = new ArrayList<>();
        for (int[] r : out) {
            int[] last = null;
            for (int i = merged.size() - 1; i >= 0; i--) {
                int[] m = merged.get(i);
                if (m[0] == r[0] && m[2] == r[2] && m[1] + m[3] == r[1]) {
                    last = m;
                    break;
                }
            }
            if (last != null) last[3] += r[3];
            else merged.add(r);
        }
        if (changedArea > (long) w * h * 6 / 10 || merged.size() > 200) {
            return Collections.singletonList(new int[]{0, 0, w, h});
        }
        return merged;
    }

    // ------------------------------------------------------------ yollar
    static File safeJoin(File base, String rel) throws IOException {
        if (rel == null || rel.isEmpty() || rel.length() > 1024) throw new IOException(L.t("səhv ad", "invalid name"));
        File cur = base;
        int n = 0;
        for (String raw : rel.replace('\\', '/').split("/")) {
            if (raw.isEmpty() || raw.equals(".")) continue;
            if (raw.equals("..")) throw new IOException(L.t("'..' qadağandır", "'..' is not allowed"));
            String name = raw.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_").replaceAll("[ .]+$", "");
            if (name.isEmpty()) throw new IOException(L.t("səhv ad", "invalid name"));
            if (name.length() > 200) name = name.substring(0, 200);
            cur = new File(cur, name);
            n++;
        }
        if (n == 0) throw new IOException(L.t("səhv ad", "invalid name"));
        String b = base.getCanonicalPath(), t = cur.getCanonicalPath();
        if (!t.startsWith(b + File.separator)) throw new IOException(L.t("qovluqdan kənara çıxmaq qadağandır", "leaving the folder is not allowed"));
        File parent = cur.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException(L.t("qovluq yaradıla bilmədi", "couldn't create folder"));
        return unique(cur);
    }

    static File unique(File f) {
        if (!f.exists()) return f;
        String p = f.getPath();
        int dot = p.lastIndexOf('.');
        int slash = p.lastIndexOf(File.separatorChar);
        String base = dot > slash ? p.substring(0, dot) : p, ext = dot > slash ? p.substring(dot) : "";
        for (int i = 2; ; i++) {
            File c = new File(base + " (" + i + ")" + ext);
            if (!c.exists()) return c;
        }
    }

    @SuppressWarnings("unused")
    private static Map<String, Object> map() {
        return new LinkedHashMap<>();
    }
}
