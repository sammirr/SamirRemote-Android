package nxy.io.port2port;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * port2port protocol (v3) — same as the computer app.
 * Message: 1 byte kind + 4 byte length (big-endian) + payload.
 * No Android dependency.
 */
public final class Proto {
    public static final int PROTO_VERSION = 3;
    public static final int DEFAULT_PORT = 5900;
    public static final int PBKDF2_ROUNDS = 200_000;
    private static final int MAX_MSG = 64 * 1024 * 1024;

    // ------------------------------------------------------------ types
    public static final class ConnectError extends Exception {
        public final String code;

        public ConnectError(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    public static final class Cancelled extends Exception {}

    /** 10.2: trusted devices for one connection (see Trust.java). */
    public static final class TrustOpts {
        Trust.Signer me;                     // this phone's key (null = none)
        boolean first;                       // trusted there → try without the password first
        java.util.Set<String> by = java.util.Collections.emptySet();     // ids of the devices that trust this phone (Devices.trustedBy)
        boolean again;                       // back after a broken connection: the owner there needn't press "Allow" once more
        String hid = "";                     // the other side's device id
        boolean noPassword;                  // it was tried without the password
        private Socket open;
        private boolean cancelled;

        /** The connection that is being set up now. */
        synchronized void opened(Socket s) throws IOException {
            open = s;
            if (cancelled) {
                s.close();
                throw new IOException("cancelled");
            }
        }

        /** The screen was left while connecting: hang up, so the other side stops asking "Allow" and is free again. */
        void cancel() {
            Socket s;
            synchronized (this) {
                cancelled = true;
                s = open;
            }
            try { if (s != null) s.close(); } catch (IOException ignored) {}
        }
    }

    /** Called when a password is needed (from the network thread). Returns the key or null (cancel). */
    public interface KeyProvider {
        byte[] getKey(byte[] salt, String hostName) throws Exception;
    }

    public interface Listener {
        /** From the network thread. The next frame is requested after it returns. */
        void onFrame(int fw, int fh, List<Patch> patches);
        void onStats(Map<String, Object> stats);
        void onResized(Map<String, Object> info);
        void onClipboard(String text);
        void onClosed();
        /** 15.9: one H.264 access unit of a computer's screen (network thread). */
        default void onVideo(int w, int h, boolean key, byte[] d, int off, int len) {}
        default void onAudio(byte[] pkt) {}
    }

    public static final class Patch {
        public final int x, y, off, len;
        public final byte[] data;

        Patch(int x, int y, byte[] data, int off, int len) {
            this.x = x; this.y = y; this.data = data; this.off = off; this.len = len;
        }
    }

    private static final class Msg {
        final char kind;
        final byte[] data;

        Msg(char kind, byte[] data) { this.kind = kind; this.data = data; }
    }

    // ------------------------------------------------------------ state
    private final Socket sock;
    private Socket raw;                                // the plain connection under the encryption
    private final DataInputStream in;
    private final OutputStream out;
    private final Object sendLock = new Object();
    public volatile boolean alive;
    public Map<String, Object> hello;
    public Map<String, Object> info;
    public volatile long rxBytes;

    private Proto(Socket s) throws IOException {
        sock = s;
        in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256 * 1024));
        out = s.getOutputStream();
    }

    /** System.nanoTime() of the last sign of life. */
    volatile long lastRx = System.nanoTime();

    Socket socket() {
        return raw != null ? raw : sock;
    }

    private Msg recv() throws IOException {
        int kind = in.readUnsignedByte();
        lastRx = System.nanoTime();
        int len = in.readInt();
        if (len < 0 || len > MAX_MSG) throw new IOException("message too large");
        byte[] d = new byte[len];
        in.readFully(d);
        lastRx = System.nanoTime();
        return new Msg((char) kind, d);
    }

    public void send(char kind, byte[] data) throws IOException {
        if (data == null) data = new byte[0];
        byte[] buf = new byte[5 + data.length];
        buf[0] = (byte) kind;
        ByteBuffer.wrap(buf, 1, 4).putInt(data.length);
        System.arraycopy(data, 0, buf, 5, data.length);
        synchronized (sendLock) {
            out.write(buf);
            out.flush();
        }
    }

    /** On error marks the connection dead, doesn't throw. */
    public boolean sendQuiet(char kind, byte[] data) {
        if (!alive) return false;
        try {
            send(kind, data);
            return true;
        } catch (IOException e) {
            if (closeReason == null) closeReason = L.t("göndərmə alınmadı (", "send failed (") + shortReason(e) + ")";
            alive = false;
            close();
            return false;
        }
    }

    /** 5.4: "I'm here" every 3 s — the remote (PC 5.0+/phone 5.4+) detects a dead connection within 20 s.
     *  Older versions simply ignore the unknown event. */
    private void startPing() {
        Thread t = new Thread(() -> {
            byte[] ping = Json.bytes(Json.obj("t", "ping"));
            while (alive) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    return;
                }
                if (alive) sendQuiet('E', ping);
            }
        }, "proto-ping");
        t.setDaemon(true);
        t.start();
    }

    public boolean event(Map<String, Object> ev) {
        return sendQuiet('E', Json.bytes(ev));
    }

    public boolean sendClipboard(String text) {
        return sendQuiet('C', text.getBytes(StandardCharsets.UTF_8));
    }

    public void close() {
        alive = false;
        Socket r = raw;                                // first: on a dead line the encrypted one waits long to say goodbye
        if (r != null) {
            try { r.shutdownInput(); } catch (Exception ignored) {}
            try { r.shutdownOutput(); } catch (Exception ignored) {}
            try { r.close(); } catch (Exception ignored) {}
        }
        try { sock.shutdownInput(); } catch (Exception ignored) {}
        try { sock.shutdownOutput(); } catch (Exception ignored) {}
        try { sock.close(); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------ connecting
    public static Proto connect(String host, int port, KeyProvider keys, String clientName,
                                Runnable onWaiting, int timeoutMs) throws Exception {
        return connect(host, port, keys, clientName, onWaiting, timeoutMs, true);
    }

    public static Proto connect(String host, int port, KeyProvider keys, String clientName,
                                Runnable onWaiting, int timeoutMs, boolean useTls) throws Exception {
        return connect(host, port, keys, clientName, onWaiting, timeoutMs, useTls, null);
    }

    public static Proto connect(String host, int port, KeyProvider keys, String clientName,
                                Runnable onWaiting, int timeoutMs, boolean useTls, TrustOpts trust) throws Exception {
        Socket s;
        try {
            s = Relay.openSocket(host, port, timeoutMs);   // direct IP, or relay by 9-digit id
        } catch (RelayBusyException be) {                  // relay: device online but already in a session
            throw new ConnectError("busy", L.t("Bu cihaz hazırda başqa bağlantıdadır.", "This device is busy with another connection."));
        }
        if (trust != null) trust.opened(s);
        Socket plain = s;
        if (useTls) {
            for (int attempt = 0; attempt < 2; attempt++) {  // TLS twice — a transient error shouldn't drop us to plain text
                try {
                    s = Tls.wrapClient(s, host, port, timeoutMs);      // handshake + fingerprint pin
                    break;
                } catch (SocketTimeoutException silent) {     // it doesn't answer at all — more attempts only take longer
                    try { s.close(); } catch (Exception ignore) {}
                    throw silent;
                } catch (Exception tlsEx) {
                    try { s.close(); } catch (Exception ignore) {}
                    if (attempt == 1 && RelayId.isId(host)) throw tlsEx;   // through the server only encrypted, never plain text
                    s = plain = Relay.openSocket(host, port, timeoutMs);   // again (last resort: plain text — old/unencrypted host)
                    if (trust != null) trust.opened(s);
                }
            }
        }
        s.setSoTimeout(timeoutMs);
        Proto p = new Proto(s);
        p.raw = plain;
        try {
            Msg m = p.recv();
            if (m.kind == 'X') {                       // immediate rejection (e.g. TLS-only)
                Map<String, Object> d = Json.parseObj(m.data);
                throw rejected(d);
            }
            if (m.kind != 'N') throw new ConnectError("proto", L.t("Bu port2port serveri deyil.", "This is not a port2port server."));
            Map<String, Object> hello;
            try {
                hello = Json.parseObj(m.data);
            } catch (RuntimeException ex) {
                throw new ConnectError("proto", L.t("Qarşı cihazda köhnə versiya var. Onu da yenilə.", "The other device has an old version. Update it too."));
            }
            p.hello = hello;
            remoteKnown = true;
            remotePhone = Json.bool(hello.get("phone"));     // 6.8: the type is known from the hello (the PC doesn't send it → computer)
            if (Json.num(hello.get("v"), 1) < PROTO_VERSION)
                throw new ConnectError("proto", remotePhone
                        ? L.t("Qarşı telefonda köhnə versiya var. Onu da yenilə.", "The other phone has an old version. Update it too.")
                        : L.t("Qarşı kompüterdə köhnə versiya var. Onu da yenilə.", "The other computer has an old version. Update it too."));
            String mac = "";
            boolean hostTrust = trust != null && trust.me != null && Json.bool(hello.get("trust"))
                    && !Json.text(hello.get("hid"), "").isEmpty();
            // 10.2: trusted there → no password window; 18.3: also when it is called by another address than last time (ID ↔ IP)
            boolean trustOnly = hostTrust && (trust.first || trust.by.contains(Json.text(hello.get("hid"), "")));
            if (hostTrust) {
                trust.hid = Json.text(hello.get("hid"), "");
                trust.noPassword = trustOnly;
            }
            if (Json.bool(hello.get("need_pw")) && !trustOnly) {
                s.setSoTimeout(0);
                byte[] key = keys.getKey(unhex(Json.text(hello.get("salt"), "")),
                        Json.text(hello.get("name"), host));
                if (key == null) throw new Cancelled();
                mac = hex(hmac(key, unhex(Json.text(hello.get("nonce"), ""))));
            }
            s.setSoTimeout(timeoutMs);
            Map<String, Object> auth = Json.obj("mac", mac, "name", clientName, "v", PROTO_VERSION);
            // 15.9: H.264 for a computer's screen; 16.5: for a phone's too (up to 16.4 phones had an unfinished encoder)
            if (canH264 && (!remotePhone || Json.num(hello.get("h264v"), 0) >= 2)) auth.put("dec", java.util.Arrays.asList("jpeg", "h264"));
            if (hostTrust && !Trust.addToAuth(auth, hello, trust.me) && trustOnly)
                throw new ConnectError("trust_revoked", L.t("Cihaz açarı oxunmadı — şifrə ilə qoşul.", "The device key couldn't be read — connect with the password."));
            if (hostTrust && trust.again) auth.put("again", true);
            p.send('A', Json.bytes(auth));
            m = p.recv();
            if (m.kind == 'Q') {                       // waiting for the remote's approval
                if (onWaiting != null) onWaiting.run();
                s.setSoTimeout(75_000);
                m = p.recv();
            }
            if (m.kind == 'X') {
                Map<String, Object> d = Json.parseObj(m.data);
                throw rejected(d);
            }
            if (m.kind != 'H') throw new ConnectError("proto", L.t("Gözlənilməz cavab.", "Unexpected reply."));
            p.info = Json.parseObj(m.data);
            s.setSoTimeout(12_000);   // 5.2: if the connection dies silently, notice within 12 s and reconnect (the PC sends "S" every second)
            p.alive = true;
            p.startPing();
            return p;
        } catch (Exception ex) {
            p.close();
            throw ex;
        }
    }

    /** Computer status: {"online"|"busy"|"offline", name or reason, phone?"1":"", battery}. */
    /** 6.8: if the remote is a phone, texts say "phone" instead of "computer" (set by ViewerActivity). */
    public static volatile boolean remotePhone;
    /** 15.9: this phone can show H.264 (set by ViewerActivity before connecting). */
    public static volatile boolean canH264;
    /** 9.2: false = the remote's type isn't known yet (no hello received) → neutral "the other device" texts. */
    public static volatile boolean remoteKnown = true;

    public static String[] probe(String host, int port, int timeoutMs) {
        Socket s = null;
        try {
            s = Relay.openSocket(host, port, timeoutMs, true);
            s.setSoTimeout(timeoutMs);
            Proto p = new Proto(s);
            p.send('P', null);                         // send right away: the host shouldn't wait for a TLS hello
            Msg m = p.recv();
            if (m.kind != 'N') return new String[]{"offline", "other"};
            Map<String, Object> hello = Json.parseObj(m.data);
            if (Json.num(hello.get("v"), 1) < PROTO_VERSION) return new String[]{"offline", "old"};
            m = p.recv();
            if (m.kind != 'p') return new String[]{"offline", "other"};
            Map<String, Object> inf = Json.parseObj(m.data);
            return new String[]{Json.bool(inf.get("busy")) ? "busy" : "online", Json.text(inf.get("name"), ""),
                    Json.bool(inf.get("phone")) ? "1" : "", String.valueOf(Json.num(inf.get("battery"), -1))};
        } catch (RelayBusyException e) {
            return new String[]{"busy", ""};                // relay: device online but in a session (len 2 → keep saved icon/type)
        } catch (ConnectException e) {
            return new String[]{"offline", "refused"};
        } catch (SocketTimeoutException e) {
            return new String[]{"offline", "timeout"};
        } catch (NoRouteToHostException | UnknownHostException e) {
            return new String[]{"offline", "unreachable"};
        } catch (Exception e) {
            return new String[]{"offline", "timeout"};
        } finally {
            try { if (s != null) s.close(); } catch (Exception ignored) {}
        }
    }

    /** 5.8: show the rejection by its code in this phone's language (not the remote's). */
    static ConnectError rejected(Map<String, Object> d) {
        String code = Json.text(d.get("code"), "error");
        String srv = Json.text(d.get("msg"), L.t("Qoşulma rədd edildi.", "Connection refused."));
        String msg;
        switch (code) {
            case "busy": msg = remotePhone
                    ? L.t("Bu telefon hazırda başqa bağlantıdadır.", "This phone is busy with another connection.")
                    : L.t("Bu kompüter hazırda başqa bağlantıdadır.", "This computer is busy with another connection."); break;
            case "rejected": msg = L.t("Qarşı tərəf icazə vermədi: rədd etdi və ya 30 saniyə ərzində cavab vermədi.",
                    "The other side didn't allow it: it declined or didn't answer within 30 seconds."); break;
            case "bad_pw": msg = L.t("Şifrə səhvdir.", "Wrong password."); break;
            case "no_pw": msg = remotePhone
                    ? L.t("Qarşı telefonda hələ şifrə təyin edilməyib.", "No password has been set on the other phone yet.")
                    : L.t("Qarşı kompüterdə hələ şifrə təyin edilməyib.", "No password has been set on the other computer yet."); break;
            case "locked": msg = L.t("Çox səhv cəhd. 1 dəqiqə sonra yenidən yoxla.", "Too many wrong attempts. Try again in 1 minute."); break;
            case "blocked": msg = L.t("Çox səhv cəhd edildi. 5 dəqiqə sonra yenidən yoxla.", "Too many wrong attempts. Try again in 5 minutes."); break;
            case "tls_required": msg = remotePhone
                    ? L.t("Qarşı telefon yalnız şifrəli (TLS) bağlantı qəbul edir.", "The other phone only accepts encrypted (TLS) connections.")
                    : L.t("Qarşı kompüter yalnız şifrəli (TLS) bağlantı qəbul edir.", "The other computer only accepts encrypted (TLS) connections."); break;
            case "old_client": msg = L.t("Bu tətbiq köhnədir — yenilə.", "This app is outdated — update it."); break;
            case "trust_revoked": msg = L.t("Bu cihaz qarşıda artıq etibarlı deyil — şifrə ilə qoşul.",
                    "This device is no longer trusted there — connect with the password."); break;
            default: msg = srv;
        }
        return new ConnectError(code, msg);
    }

    /** 6.1: reason for retries after a working connection dropped — most likely causes first. */
    public static String explainRetry(Exception ex) {
        if (ex instanceof ConnectError) return ex.getMessage();
        if (!remoteKnown && !(ex instanceof NoRouteToHostException || ex instanceof UnknownHostException)) return explain(ex);
        if (remotePhone) {                              // 6.8: the remote is a phone
            if (ex instanceof ConnectException)
                return L.t("Port bağlıdır.\n\n• Qarşı telefonda port2port bağlanıb və ya ekran paylaşımı dayandırılıb.",
                        "Port closed.\n\n• port2port was closed or screen sharing was stopped on the other phone.");
            if (ex instanceof SocketTimeoutException)
                return L.t("Cavab yoxdur.\n\n• Qarşı telefonun ekranı kilidlənib, interneti kəsilib və ya port2port bağlanıb.\n"
                        + "• Ünvan səhvdir və ya telefon başqa şəbəkədədir.",
                        "No reply.\n\n• The other phone's screen is locked, it lost internet, or port2port was closed.\n"
                        + "• The address is wrong or the phone is on another network.");
        }
        if (ex instanceof ConnectException)
            return L.t("Port bağlıdır.\n\n• Kompüterdə port2port bağlanıb və ya yenidən başlayır.\n"
                    + "• \"Uzaqdan girişə icazə\" söndürülüb.",
                    "Port closed.\n\n• port2port was closed or is restarting on the computer.\n"
                    + "• \"Allow remote access\" was turned off.");
        if (ex instanceof SocketTimeoutException)
            return L.t("Cavab yoxdur.\n\n• Kompüter sönüb, yuxuya gedib və ya interneti kəsilib.\n"
                    + "• Ünvan səhvdir və ya kompüter başqa şəbəkədədir.\n"
                    + "• Telefonun interneti dəyişdi (Wi-Fi ↔ mobil) — bir neçə saniyə gözlə.",
                    "No reply.\n\n• The computer is off, asleep, or lost its internet.\n"
                    + "• The address is wrong or the computer is on another network.\n"
                    + "• The phone switched networks (Wi-Fi ↔ mobile) — wait a few seconds.");
        if (ex instanceof NoRouteToHostException || ex instanceof UnknownHostException)
            return L.t("Şəbəkə tapılmır.\n\n• Bu telefonda internet yoxdur və ya ünvan səhvdir.",
                    "Network not found.\n\n• This phone has no internet or the address is wrong.");
        return explain(ex);
    }

    /** Turns a connection error into plain language. */
    public static String explain(Exception ex) {
        if (ex instanceof ConnectError) return ex.getMessage();
        if (!remoteKnown && ex instanceof ConnectException)            // 9.2: type unknown — don't claim "computer"
            return L.t("Port bağlıdır.\n\n• Qarşı cihazda port2port açıq deyil.\n"
                    + "• Telefondursa: orada \"Uzaqdan giriş\" açılmayıb, ekran kilidlənib və ya paylaşım dayanıb.\n"
                    + "• Kompüterdirsə: \"Uzaqdan girişə icazə\" söndürülüb.\n• Port fərqlidir (5900 olmalıdır).",
                    "Port closed.\n\n• port2port isn't running on the other device.\n"
                    + "• If it's a phone: \"Remote access\" isn't on there, the screen got locked, or sharing stopped.\n"
                    + "• If it's a computer: \"Allow remote access\" is off.\n• The port is different (should be 5900).");
        if (!remoteKnown && ex instanceof SocketTimeoutException)
            return L.t("Cavab yoxdur.\n\n• Ünvan səhvdir — qarşı cihazın ekranında görünən ünvanı yaz.\n"
                    + "• Cihazlar fərqli şəbəkədədir.\n"
                    + "• Qarşı cihaz sönülü, yuxuda və ya interneti kəsilib.",
                    "No reply.\n\n• Wrong address — type the address shown on the other device.\n"
                    + "• The devices are on different networks.\n"
                    + "• The other device is off, asleep, or offline.");
        if (remotePhone && ex instanceof ConnectException)             // 6.9: the remote is a phone
            return L.t("Port bağlıdır.\n\n• Qarşı telefonda paylaşım dayanıb (telefon kilidlənib və ya \"Paylaşımı dayandır\" basılıb).\n"
                    + "• Qarşı telefonda port2port bağlanıb və ya \"Uzaqdan girişə icazə ver\" söndürülüb.\n"
                    + "• Port fərqlidir (5900 olmalıdır).",
                    "Port closed.\n\n• Sharing stopped on the other phone (it was locked or \"Stop sharing\" was pressed).\n"
                    + "• port2port was closed on the other phone or \"Allow remote access\" was turned off.\n"
                    + "• The port is different (should be 5900).");
        if (ex instanceof ConnectException)
            return L.t("Port bağlıdır.\n\nQarşıda port2port açıq deyil, \"Uzaqdan girişə icazə\" bağlıdır "
                    + "və ya port fərqlidir (5900 olmalıdır).",
                    "Port closed.\n\nport2port isn't running on the other side, \"Allow remote access\" is off, "
                    + "or the port is different (should be 5900).");
        if (remotePhone && ex instanceof SocketTimeoutException)       // 6.8
            return L.t("Cavab yoxdur.\n\n• Qarşı telefonun ekranı kilidlənib, interneti kəsilib və ya port2port bağlanıb.\n"
                    + "• Ünvan səhvdir və ya cihazlar fərqli şəbəkədədir.",
                    "No reply.\n\n• The other phone's screen is locked, it lost internet, or port2port was closed.\n"
                    + "• The address is wrong or the devices are on different networks.");
        if (ex instanceof SocketTimeoutException)
            return L.t("Cavab yoxdur.\n\n• Kompüter sönülü və ya yuxudadır, ya da interneti kəsilib.\n"
                    + "• Kompüterdə port2port bağlanıb.\n• Ünvan səhvdir və ya cihazlar fərqli şəbəkədədir.",
                    "No reply.\n\n• The computer is off or asleep, or lost its internet.\n"
                    + "• port2port was closed on the computer.\n• The address is wrong or the devices are on different networks.");
        if (ex instanceof NoRouteToHostException || ex instanceof UnknownHostException)
            return L.t("Şəbəkə tapılmır.\n\n• Bu telefonda internet yoxdur.\n"
                    + "• Ünvan səhv yazılıb.",
                    "Network not found.\n\n• This phone has no internet.\n"
                    + "• The address is wrong.");
        String m = ex.getMessage();
        return L.t("Qoşulmaq olmadı: ", "Couldn't connect: ") + (m != null ? m : ex.getClass().getSimpleName());
    }

    // ------------------------------------------------------------ receive loop
    public void loop(Listener l) {
        try {
            while (true) {
                Msg m = recv();
                try {
                    switch (m.kind) {
                        case 'F': {
                            rxBytes += m.data.length;
                            ByteBuffer b = ByteBuffer.wrap(m.data);
                            int seq = b.getInt();
                            int fw = b.getShort() & 0xffff;
                            int fh = b.getShort() & 0xffff;
                            int n = b.getShort() & 0xffff;
                            List<Patch> patches = new ArrayList<>(n);
                            for (int i = 0; i < n; i++) {
                                int x = b.getShort() & 0xffff;
                                int y = b.getShort() & 0xffff;
                                int ln = b.getInt();
                                patches.add(new Patch(x, y, m.data, b.position(), ln));
                                b.position(b.position() + ln);
                            }
                            try {
                                l.onFrame(fw, fh, patches);
                            } finally {                    // you may send the next frame
                                sendQuiet('a', ByteBuffer.allocate(4).putInt(seq).array());
                            }
                            break;
                        }
                        case 'M': {                        // 15.9: seq, key, width, height, H.264
                            rxBytes += m.data.length;
                            ByteBuffer b = ByteBuffer.wrap(m.data);
                            int seq = b.getInt();
                            boolean key = b.get() != 0;
                            int vw = b.getShort() & 0xffff;
                            int vh = b.getShort() & 0xffff;
                            try {
                                l.onVideo(vw, vh, key, m.data, 9, m.data.length - 9);
                            } finally {
                                sendQuiet('a', ByteBuffer.allocate(4).putInt(seq).array());
                            }
                            break;
                        }
                        case 'S':
                            l.onStats(Json.parseObj(m.data));
                            break;
                        case 'R':
                            info.putAll(Json.parseObj(m.data));
                            l.onResized(info);
                            break;
                        case 'C':
                            l.onClipboard(new String(m.data, StandardCharsets.UTF_8));
                            break;
                        case 'O':
                            l.onAudio(m.data);
                            break;
                        case 'X': {                        // 5.6: the remote disconnected on purpose — don't auto-reconnect
                            Map<String, Object> d = Json.parseObj(m.data);
                            kicked = true;
                            closeReason = L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection.");
                            throw new IOException("kicked");
                        }
                        default:
                            break;                         // file messages etc. — not used on the phone
                    }
                } catch (RuntimeException badMsg) {
                    // 7.1: one bad message (decode error, unexpected field type) must NOT drop the whole connection
                    if (++badMsgs > 50) throw badMsg;
                } catch (OutOfMemoryError big) {         // no room for this one: that used to close the whole app
                    if (++badMsgs > 50) throw new IOException("out of memory");
                }
            }
        } catch (Exception e) {
            if (closeReason == null) closeReason = shortReason(e);   // 5.5: why it dropped — shown on screen
        } catch (OutOfMemoryError big) {                 // in the middle of a message: connect again
            if (closeReason == null) closeReason = "OutOfMemoryError";
        }
        alive = false;
        close();
        l.onClosed();
    }

    private int badMsgs;                               // 7.1

    /** 5.5: why the connection closed (null = unknown). */
    public volatile String closeReason;
    public volatile boolean kicked;                 // 5.6: the remote pressed "Disconnect"

    static String shortReason(Exception e) {
        if (e instanceof java.io.EOFException) return L.t("qarşı tərəf bağlantını bağladı", "the other side closed the connection");
        if (e instanceof SocketTimeoutException) return L.t("cavab gəlmədi (şəbəkə donub)", "no reply (network froze)");
        String m = e.getMessage();
        if (m != null && m.toLowerCase().contains("reset")) return L.t("bağlantı qırıldı (şəbəkə dəyişdi)", "connection reset (network changed)");
        return e.getClass().getSimpleName() + (m != null ? ": " + m : "");
    }

    // ------------------------------------------------------------ password
    public static byte[] deriveKey(String password, byte[] salt) throws Exception {
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        if (pw.length == 0) pw = new byte[1];         // an empty password isn't accepted by the server anyway
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(pw, "HmacSHA256"));
        mac.update(salt);
        mac.update(new byte[]{0, 0, 0, 1});
        byte[] u = mac.doFinal();
        byte[] t = u.clone();
        for (int i = 1; i < PBKDF2_ROUNDS; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < t.length; j++) t[j] ^= u[j];
        }
        return t;
    }

    static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    public static byte[] unhex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
