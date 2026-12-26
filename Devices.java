package nxy.io.port2port;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Saved computers (name, address, port, optional password key). */
public final class Devices {
    public static final class Device {
        public String name = "";
        public String host = "";
        public int port = Proto.DEFAULT_PORT;
        public String salt = "";      // hex
        public String key = "";       // hex — not the password itself, a key derived from it
        public long last;
        public boolean phone;         // 6.8 (legacy): the remote is a phone — 6.8 saved false for "unknown" too
        public boolean trusted;       // 10.2: that computer/phone trusts THIS phone (connect without the password)
        public String kind = "";      // 6.9: "phone" / "pc" (learned or set by the user), "" = unknown         // 6.8: the remote is a phone (known from the last connection / probe)

        public String address() {
            return port == Proto.DEFAULT_PORT ? host : host + ":" + port;
        }

        public String title() {
            return name == null || name.isEmpty() ? host : name;
        }

        /** 6.9: is the remote a phone? Learned type first, otherwise a guess from the name
         *  (devices saved before 6.8 — or never seen online since — have no stored type). */
        public boolean isPhone() {
            if ("phone".equals(kind)) return true;
            if ("pc".equals(kind)) return false;
            return phone || looksLikePhone(name);
        }

        /** 9.2: 1 = phone, 0 = computer, -1 = unknown (never connected and the name says nothing).
         *  Unknown must NOT be shown as a computer — that was the "phone → shows a PC" bug. */
        public int type() {
            if ("phone".equals(kind)) return 1;
            if ("pc".equals(kind)) return 0;
            if (phone || looksLikePhone(name)) return 1;
            return -1;
        }

        public void setPhone(boolean p) {
            phone = p;
            kind = p ? "phone" : "pc";
        }
    }

    private static SharedPreferences prefs(Context c) {
        return Prefs.app(c);
    }

    @SuppressWarnings("unchecked")
    public static List<Device> load(Context c) {
        List<Device> out = new ArrayList<>();
        try {
            Object o = Json.parse(prefs(c).getString("devices", "[]"));
            if (o instanceof List) {
                for (Object it : (List<Object>) o) {
                    if (!(it instanceof Map)) continue;
                    Map<String, Object> m = (Map<String, Object>) it;
                    Device d = new Device();
                    d.name = Json.text(m.get("name"), "");
                    d.host = Json.text(m.get("host"), "");
                    if (RelayId.isId(d.host)) d.host = RelayId.normalize(d.host);   // saved with spaces by an older version
                    d.port = (int) Json.num(m.get("port"), Proto.DEFAULT_PORT);
                    d.salt = Json.text(m.get("salt"), "");
                    d.key = Json.text(m.get("key"), "");
                    d.last = Json.num(m.get("last"), 0);
                    d.phone = Json.bool(m.get("phone"));
                    d.kind = Json.text(m.get("kind"), "");
                    d.trusted = Json.bool(m.get("trusted"));
                    if (!d.host.isEmpty()) out.add(d);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void save(Context c, List<Device> list) {
        List<Object> arr = new ArrayList<>();
        for (Device d : list) {
            arr.add(Json.obj("name", d.name, "host", d.host, "port", d.port,
                    "salt", d.salt, "key", d.key, "last", d.last, "phone", d.phone, "kind", d.kind, "trusted", d.trusted));
        }
        prefs(c).edit().putString("devices", Json.str(arr)).apply();
    }

    public static Device find(List<Device> list, String host, int port) {
        for (Device d : list) if (d.host.equalsIgnoreCase(host) && d.port == port) return d;
        return null;
    }

    /** Finds the device or adds a new one; saves the change. */
    public interface Edit {
        void apply(Device d);
    }

    public static void update(Context c, String host, int port, Edit e) {
        List<Device> list = load(c);
        Device d = find(list, host, port);
        if (d == null) {
            d = new Device();
            d.host = host;
            d.port = port;
            list.add(0, d);
        }
        e.apply(d);
        save(c, list);
    }

    public static void remove(Context c, String host, int port) {
        List<Device> list = load(c);
        Device d = find(list, host, port);
        if (d != null) {
            list.remove(d);
            save(c, list);
        }
    }

    public static Device get(Context c, String host, int port) {
        return find(load(c), host, port);
    }

    // ------------------------------------------------------------ 18.3: who trusts this phone
    // By the other side's device id: the same device is reached by its ID and by its IP (two entries here), and an entry may be deleted.
    static java.util.Set<String> trustedBy(Context c) {
        return new java.util.HashSet<>(prefs(c).getStringSet("trusted_by", new java.util.HashSet<>()));
    }

    static synchronized void setTrustedBy(Context c, String hid, boolean on) {
        java.util.Set<String> s = trustedBy(c);
        if (hid.isEmpty() || hid.length() > 64 || !(on ? s.add(hid) : s.remove(hid))) return;
        prefs(c).edit().putStringSet("trusted_by", s).apply();
    }

    private static final java.util.regex.Pattern PHONE_NAME = java.util.regex.Pattern.compile(
            "(phone|telefon|galaxy|iphone|ipad|redmi|xiaomi|poco|vivo|oppo|realme|huawei|honor|pixel|oneplus|"
            + "samsung|nokia|motorola|moto |infinix|tecno|\\bitel\\b|\\bzte\\b|nothing phone|sm-[a-z]\\d|\\bv2\\d{3}|"
            + "\\b[asmz]\\d{2}\\b|\\bnote ?\\d+|\\bultra\\b|\\bpro max\\b|\\bfold|\\bflip)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /** 6.9: does a device name look like a phone? ("Vuqar-nin S24 Ultra", "samsung SM-S928B", "vivo V2352A") */
    public static boolean looksLikePhone(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.startsWith("desktop-") || n.startsWith("laptop-") || n.contains("kompüter") || n.contains("computer")) return false;
        return PHONE_NAME.matcher(n).find();
    }

    // ------------------------------------------------------------ this phone's name
    public static String clientName(Context c) {
        String n = prefs(c).getString("client_name", "");
        if (n == null || n.trim().isEmpty()) n = L.t("Telefon", "Phone") + " (" + Build.MODEL + ")";
        return n;
    }

    public static void setClientName(Context c, String name) {
        prefs(c).edit().putString("client_name", name.trim()).apply();
    }

    /** "100.1.2.3" or "100.1.2.3:5901" → {host, port}. IllegalArgumentException if invalid. */
    public static Object[] parseAddress(String text) {
        String t = text.trim();
        int port = Proto.DEFAULT_PORT;
        if (RelayId.isId(t)) return new Object[]{RelayId.normalize(t), port};      // "123 456 789" = "123456789"
        int colons = t.length() - t.replace(":", "").length();
        if (colons == 1) {
            int i = t.lastIndexOf(':');
            try {
                port = Integer.parseInt(t.substring(i + 1).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(L.t("Port səhvdir", "Invalid port"));
            }
            if (port <= 0 || port >= 65536) throw new IllegalArgumentException(L.t("Port səhvdir", "Invalid port"));
            t = t.substring(0, i).trim();
        }
        if (RelayId.isId(t)) t = RelayId.normalize(t);
        if (t.isEmpty()) throw new IllegalArgumentException(L.t("Ünvan boşdur", "Address is empty"));
        return new Object[]{t, port};
    }
}
