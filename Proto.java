package az.samir.remote;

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
 * SamirBeam protokolu (v3) — kompüter proqramı ilə eyni.
 * Mesaj: 1 bayt növ + 4 bayt uzunluq (big-endian) + məlumat.
 * Android-dən asılı deyil.
 */
public final class Proto {
    public static final int PROTO_VERSION = 3;
    public static final int DEFAULT_PORT = 5900;
    public static final int PBKDF2_ROUNDS = 200_000;
    private static final int MAX_MSG = 64 * 1024 * 1024;

    // ------------------------------------------------------------ tiplər
    public static final class ConnectError extends Exception {
        public final String code;

        public ConnectError(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    public static final class Cancelled extends Exception {}

    /** Şifrə lazım olanda çağırılır (şəbəkə thread-indən). Açar qaytarır və ya null (ləğv). */
    public interface KeyProvider {
        byte[] getKey(byte[] salt, String hostName) throws Exception;
    }

    public interface Listener {
        /** Şəbəkə thread-indən. Qayıdandan sonra növbəti kadr istənir. */
        void onFrame(int fw, int fh, List<Patch> patches);
        void onStats(Map<String, Object> stats);
        void onResized(Map<String, Object> info);
        void onClipboard(String text);
        void onClosed();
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

    // ------------------------------------------------------------ vəziyyət
    private final Socket sock;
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

    private Msg recv() throws IOException {
        int kind = in.readUnsignedByte();
        int len = in.readInt();
        if (len < 0 || len > MAX_MSG) throw new IOException("çox böyük mesaj");
        byte[] d = new byte[len];
        in.readFully(d);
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

    /** Xəta olsa bağlantını ölü sayır, istisna atmır. */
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

    /** 5.4: hər 3 san "buradayam" — qarşı tərəf (PC 5.0+/telefon 5.4+) ölü bağlantını 20 san-yə tutur.
     *  Köhnə versiyalar bilinməyən hadisəni sadəcə nəzərə almır. */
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
        try { sock.shutdownInput(); } catch (Exception ignored) {}
        try { sock.shutdownOutput(); } catch (Exception ignored) {}
        try { sock.close(); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------ qoşulma
    public static Proto connect(String host, int port, KeyProvider keys, String clientName,
                                Runnable onWaiting, int timeoutMs) throws Exception {
        return connect(host, port, keys, clientName, onWaiting, timeoutMs, true);
    }

    public static Proto connect(String host, int port, KeyProvider keys, String clientName,
                                Runnable onWaiting, int timeoutMs, boolean useTls) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), timeoutMs);
        s.setTcpNoDelay(true);
        if (useTls) {
            for (int attempt = 0; attempt < 2; attempt++) {  // iki dəfə TLS — keçici xəta şifrəsizə salmasın
                try {
                    s = Tls.wrapClient(s, host, port);      // handshake + barmaq izi pin
                    break;
                } catch (Exception tlsEx) {
                    try { s.close(); } catch (Exception ignore) {}
                    s = new Socket();                        // yenidən (sonda: düz mətn — köhnə/şifrəsiz host)
                    s.connect(new InetSocketAddress(host, port), timeoutMs);
                    s.setTcpNoDelay(true);
                }
            }
        }
        s.setSoTimeout(timeoutMs);
        Proto p = new Proto(s);
        try {
            Msg m = p.recv();
            if (m.kind == 'X') {                       // dərhal rədd (məs. yalnız TLS qəbul edir)
                Map<String, Object> d = Json.parseObj(m.data);
                throw rejected(d);
            }
            if (m.kind != 'N') throw new ConnectError("proto", L.t("Bu SamirBeam serveri deyil.", "This is not a SamirBeam server."));
            Map<String, Object> hello;
            try {
                hello = Json.parseObj(m.data);
            } catch (RuntimeException ex) {
                throw new ConnectError("proto", L.t("Qarşı kompüterdə köhnə versiya var. Onu da yenilə.", "The other computer has an old version. Update it too."));
            }
            p.hello = hello;
            remotePhone = Json.bool(hello.get("phone"));     // 6.8: salamdan tip bilinir (PC göndərmir → kompüter)
            if (Json.num(hello.get("v"), 1) < PROTO_VERSION)
                throw new ConnectError("proto", L.t("Qarşı kompüterdə köhnə versiya var. Onu da yenilə.", "The other computer has an old version. Update it too."));
            String mac = "";
            if (Json.bool(hello.get("need_pw"))) {
                s.setSoTimeout(0);
                byte[] key = keys.getKey(unhex(Json.text(hello.get("salt"), "")),
                        Json.text(hello.get("name"), host));
                if (key == null) throw new Cancelled();
                mac = hex(hmac(key, unhex(Json.text(hello.get("nonce"), ""))));
            }
            s.setSoTimeout(timeoutMs);
            p.send('A', Json.bytes(Json.obj("mac", mac, "name", clientName, "v", PROTO_VERSION)));
            m = p.recv();
            if (m.kind == 'Q') {                       // qarşı tərəfin təsdiqi gözlənilir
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
            s.setSoTimeout(12_000);   // 5.2: bağlantı səssizcə ölərsə 12 san-yə bil və yenidən qoşul (PC hər saniyə "S" göndərir)
            p.alive = true;
            p.startPing();
            return p;
        } catch (Exception ex) {
            p.close();
            throw ex;
        }
    }

    /** Kompüterin vəziyyəti: {"online"|"busy"|"offline", ad və ya səbəb, telefon?"1":"", batareya}. */
    /** 6.8: qarşı tərəf telefondursa mətnlər "kompüter" yox "telefon" desin (ViewerActivity təyin edir). */
    public static volatile boolean remotePhone;

    public static String[] probe(String host, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            Proto p = new Proto(s);
            p.send('P', null);                         // dərhal göndər: host TLS salamını gözləməsin
            Msg m = p.recv();
            if (m.kind != 'N') return new String[]{"offline", "other"};
            Map<String, Object> hello = Json.parseObj(m.data);
            if (Json.num(hello.get("v"), 1) < PROTO_VERSION) return new String[]{"offline", "old"};
            m = p.recv();
            if (m.kind != 'p') return new String[]{"offline", "other"};
            Map<String, Object> inf = Json.parseObj(m.data);
            return new String[]{Json.bool(inf.get("busy")) ? "busy" : "online", Json.text(inf.get("name"), ""),
                    Json.bool(inf.get("phone")) ? "1" : "", String.valueOf(Json.num(inf.get("battery"), -1))};
        } catch (ConnectException e) {
            return new String[]{"offline", "refused"};
        } catch (SocketTimeoutException e) {
            return new String[]{"offline", "timeout"};
        } catch (NoRouteToHostException | UnknownHostException e) {
            return new String[]{"offline", "unreachable"};
        } catch (Exception e) {
            return new String[]{"offline", "timeout"};
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 5.8: rədd mesajını kodla bu telefonun dilində göstər (qarşı tərəfin dilində yox). */
    static ConnectError rejected(Map<String, Object> d) {
        String code = Json.text(d.get("code"), "error");
        String srv = Json.text(d.get("msg"), L.t("Qoşulma rədd edildi.", "Connection refused."));
        String msg;
        switch (code) {
            case "busy": msg = remotePhone
                    ? L.t("Bu telefon hazırda başqa bağlantıdadır.", "This phone is busy with another connection.")
                    : L.t("Bu kompüter hazırda başqa bağlantıdadır.", "This computer is busy with another connection."); break;
            case "rejected": msg = L.t("Qarşı tərəf qoşulmanı rədd etdi.", "The other side declined the connection."); break;
            case "bad_pw": msg = L.t("Şifrə səhvdir.", "Wrong password."); break;
            case "no_pw": msg = remotePhone
                    ? L.t("Qarşı telefonda hələ şifrə təyin edilməyib.", "No password has been set on the other phone yet.")
                    : L.t("Qarşı kompüterdə hələ şifrə təyin edilməyib.", "No password has been set on the other computer yet."); break;
            case "blocked": msg = L.t("Çox səhv cəhd edildi. 5 dəqiqə sonra yenidən yoxla.", "Too many wrong attempts. Try again in 5 minutes."); break;
            case "tls_required": msg = remotePhone
                    ? L.t("Qarşı telefon yalnız şifrəli (TLS) bağlantı qəbul edir.", "The other phone only accepts encrypted (TLS) connections.")
                    : L.t("Qarşı kompüter yalnız şifrəli (TLS) bağlantı qəbul edir.", "The other computer only accepts encrypted (TLS) connections."); break;
            case "old_client": msg = L.t("Bu tətbiq köhnədir — yenilə.", "This app is outdated — update it."); break;
            default: msg = srv;
        }
        return new ConnectError(code, msg);
    }

    /** 6.1: işləyən bağlantı qopandan sonrakı təkrar cəhdlərin səbəbi — ən ehtimallı səbəblər əvvəldə. */
    public static String explainRetry(Exception ex) {
        if (ex instanceof ConnectError) return ex.getMessage();
        if (remotePhone) {                              // 6.8: qarşı tərəf telefondur
            if (ex instanceof ConnectException)
                return L.t("Port bağlıdır.\n\n• Qarşı telefonda SamirBeam bağlanıb və ya ekran paylaşımı dayandırılıb.",
                        "Port closed.\n\n• SamirBeam was closed or screen sharing was stopped on the other phone.");
            if (ex instanceof SocketTimeoutException)
                return L.t("Cavab yoxdur.\n\n• Qarşı telefonun ekranı kilidlənib, interneti kəsilib və ya SamirBeam bağlanıb.\n"
                        + "• Telefonda Tailscale qoşulmayıb.",
                        "No reply.\n\n• The other phone's screen is locked, it lost internet, or SamirBeam was closed.\n"
                        + "• Tailscale isn't connected on a phone.");
        }
        if (ex instanceof ConnectException)
            return L.t("Port bağlıdır.\n\n• Kompüterdə SamirBeam bağlanıb və ya yenidən başlayır.\n"
                    + "• \"Uzaqdan girişə icazə\" söndürülüb.",
                    "Port closed.\n\n• SamirBeam was closed or is restarting on the computer.\n"
                    + "• \"Allow remote access\" was turned off.");
        if (ex instanceof SocketTimeoutException)
            return L.t("Cavab yoxdur.\n\n• Kompüter sönüb, yuxuya gedib və ya interneti kəsilib.\n"
                    + "• Kompüterdə və ya bu telefonda Tailscale qoşulmayıb.\n"
                    + "• Telefonun interneti dəyişdi (Wi-Fi ↔ mobil) — bir neçə saniyə gözlə.",
                    "No reply.\n\n• The computer is off, asleep, or lost its internet.\n"
                    + "• Tailscale isn't connected on the computer or this phone.\n"
                    + "• The phone switched networks (Wi-Fi ↔ mobile) — wait a few seconds.");
        if (ex instanceof NoRouteToHostException || ex instanceof UnknownHostException)
            return L.t("Şəbəkə tapılmır.\n\n• Bu telefonda internet və ya Tailscale yoxdur.",
                    "Network not found.\n\n• This phone has no internet or Tailscale.");
        return explain(ex);
    }

    /** Qoşulma xətasını insan dilinə çevirir. */
    public static String explain(Exception ex) {
        if (ex instanceof ConnectError) return ex.getMessage();
        if (ex instanceof ConnectException)
            return L.t("Port bağlıdır.\n\nQarşıda SamirBeam açıq deyil, \"Uzaqdan girişə icazə\" bağlıdır "
                    + "və ya port fərqlidir (5900 olmalıdır).",
                    "Port closed.\n\nSamirBeam isn't running on the other side, \"Allow remote access\" is off, "
                    + "or the port is different (should be 5900).");
        if (remotePhone && ex instanceof SocketTimeoutException)       // 6.8
            return L.t("Cavab yoxdur.\n\n• Qarşı telefonun ekranı kilidlənib, interneti kəsilib və ya SamirBeam bağlanıb.\n"
                    + "• Qarşıda və ya bu telefonda Tailscale qoşulmayıb.",
                    "No reply.\n\n• The other phone's screen is locked, it lost internet, or SamirBeam was closed.\n"
                    + "• Tailscale isn't connected there or on this phone.");
        if (ex instanceof SocketTimeoutException)
            return L.t("Cavab yoxdur.\n\n• Kompüter sönülü və ya yuxudadır, ya da interneti kəsilib.\n"
                    + "• Kompüterdə SamirBeam bağlanıb.\n• Qarşıda və ya bu telefonda Tailscale qoşulmayıb.",
                    "No reply.\n\n• The computer is off or asleep, or lost its internet.\n"
                    + "• SamirBeam was closed on the computer.\n• Tailscale isn't connected there or on this phone.");
        if (ex instanceof NoRouteToHostException || ex instanceof UnknownHostException)
            return L.t("Şəbəkə tapılmır.\n\n• Bu telefonda Tailscale açıq deyil və ya başqa hesabdadır.\n"
                    + "• IP səhv yazılıb (Tailscale IP-si 100. ilə başlayır).",
                    "Network not found.\n\n• Tailscale is off on this phone or on another account.\n"
                    + "• The IP is wrong (Tailscale IPs start with 100.).");
        String m = ex.getMessage();
        return L.t("Qoşulmaq olmadı: ", "Couldn't connect: ") + (m != null ? m : ex.getClass().getSimpleName());
    }

    // ------------------------------------------------------------ qəbul dövrü
    public void loop(Listener l) {
        try {
            while (true) {
                Msg m = recv();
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
                        } finally {                    // növbəti kadrı göndərə bilərsən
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
                    case 'X': {                        // 5.6: qarşı tərəf qəsdən kəsdi — avtomatik qayıtma
                        Map<String, Object> d = Json.parseObj(m.data);
                        kicked = true;
                        closeReason = L.t("Qarşı tərəf bağlantını kəsdi.", "The other side ended the connection.");
                        throw new IOException("kicked");
                    }
                    default:
                        break;                         // fayl mesajları və s. — telefonda istifadə olunmur
                }
            }
        } catch (Exception e) {
            if (closeReason == null) closeReason = shortReason(e);   // 5.5: niyə qopdu — ekranda göstərilir
        }
        alive = false;
        close();
        l.onClosed();
    }

    /** 5.5: bağlantı niyə bağlandı (null = məlum deyil). */
    public volatile String closeReason;
    public volatile boolean kicked;                 // 5.6: qarşı tərəf "Bağlantını kəs" basdı

    static String shortReason(Exception e) {
        if (e instanceof java.io.EOFException) return L.t("qarşı tərəf bağlantını bağladı", "the other side closed the connection");
        if (e instanceof SocketTimeoutException) return L.t("cavab gəlmədi (şəbəkə donub)", "no reply (network froze)");
        String m = e.getMessage();
        if (m != null && m.toLowerCase().contains("reset")) return L.t("bağlantı qırıldı (şəbəkə dəyişdi)", "connection reset (network changed)");
        return e.getClass().getSimpleName() + (m != null ? ": " + m : "");
    }

    // ------------------------------------------------------------ şifrə
    public static byte[] deriveKey(String password, byte[] salt) throws Exception {
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        if (pw.length == 0) pw = new byte[1];         // boş şifrə onsuz da serverdə qəbul olunmur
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
