package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Saxlanan kompüterlər (ad, ünvan, port, istəyə görə şifrə açarı). */
public final class Devices {
    public static final class Device {
        public String name = "";
        public String host = "";
        public int port = Proto.DEFAULT_PORT;
        public String salt = "";      // hex
        public String key = "";       // hex — şifrənin özü yox, ondan törəmə açar
        public long last;
        public boolean phone;         // 6.8: qarşı tərəf telefondur (son qoşulmada / yoxlamada bilinən)

        public String address() {
            return port == Proto.DEFAULT_PORT ? host : host + ":" + port;
        }

        public String title() {
            return name == null || name.isEmpty() ? host : name;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("samir_remote", Context.MODE_PRIVATE);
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
                    d.port = (int) Json.num(m.get("port"), Proto.DEFAULT_PORT);
                    d.salt = Json.text(m.get("salt"), "");
                    d.key = Json.text(m.get("key"), "");
                    d.last = Json.num(m.get("last"), 0);
                    d.phone = Json.bool(m.get("phone"));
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
                    "salt", d.salt, "key", d.key, "last", d.last, "phone", d.phone));
        }
        prefs(c).edit().putString("devices", Json.str(arr)).apply();
    }

    public static Device find(List<Device> list, String host, int port) {
        for (Device d : list) if (d.host.equalsIgnoreCase(host) && d.port == port) return d;
        return null;
    }

    /** Cihazı tapır və ya yenisini əlavə edir; dəyişikliyi saxlayır. */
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

    // ------------------------------------------------------------ bu telefonun adı
    public static String clientName(Context c) {
        String n = prefs(c).getString("client_name", "");
        if (n == null || n.trim().isEmpty()) n = "Telefon (" + Build.MODEL + ")";
        return n;
    }

    public static void setClientName(Context c, String name) {
        prefs(c).edit().putString("client_name", name.trim()).apply();
    }

    /** "100.1.2.3" və ya "100.1.2.3:5901" → {host, port}. Səhvdirsə IllegalArgumentException. */
    public static Object[] parseAddress(String text) {
        String t = text.trim();
        int port = Proto.DEFAULT_PORT;
        int colons = t.length() - t.replace(":", "").length();
        if (colons == 1) {
            int i = t.lastIndexOf(':');
            try {
                port = Integer.parseInt(t.substring(i + 1).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Port səhvdir");
            }
            if (port <= 0 || port >= 65536) throw new IllegalArgumentException("Port səhvdir");
            t = t.substring(0, i).trim();
        }
        if (t.isEmpty()) throw new IllegalArgumentException("Ünvan boşdur");
        return new Object[]{t, port};
    }
}
