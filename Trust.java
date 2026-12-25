package az.samir.remote;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 10.2: Trusted devices ("Etibarlı cihazlar") — the same rules and wire format as Trust.cs on Windows.
 *
 * Every port2port has its own key pair (ECDSA P-256); the private key never leaves the device
 * (Android Keystore here, see DeviceKey.java). No Android dependency in this file (tested on a computer too).
 *
 *   N (host → client):  "trust": true, "hid": "&lt;host device id&gt;", "sig": 2
 *   A (client → host):  "dpub": hex(SPKI DER public key), "dsig": hex(DER signature), "dkind": "phone"|"pc"
 *                       (up to 16.7 also "trust_req": the visitor asked to be trusted. Never sent and never obeyed since 16.8:
 *                       only the owner of the controlled device decides, in its "Allow" window)
 *       signed text:    "port2port-trust-v2\n" + nonce hex + "\n" + hid
 *                       ("sig": 2 in N = the host knows this text; without it — a host up to 18.0 — the old first line)
 *   H (host → client):  "trusted": true
 *   X code "trust_revoked": "trusted, no password" tried, but the host doesn't trust it (any more).
 *
 * Device id = first 16 bytes (hex) of SHA-256(public key).
 */
final class Trust {
    private Trust() {}

    static final String PREFIX = "port2port-trust-v2", OLD_PREFIX = "SamirBeam-trust-v1";
    static final int MAX_ENTRIES = 200;

    /** This device's own key. */
    interface Signer {
        byte[] pub() throws Exception;              // SPKI DER
        byte[] sign(byte[] msg) throws Exception;   // DER (SHA256withECDSA)
    }

    /** Where the list is kept (SharedPreferences on the phone, a file/memory in tests). */
    interface Persist {
        String load();
        void save(String json);
    }

    static byte[] message(String nonceHex, String hid) { return message(PREFIX, nonceHex, hid); }

    static byte[] message(String prefix, String nonceHex, String hid) {
        return (prefix + "\n" + (nonceHex == null ? "" : nonceHex.toLowerCase(Locale.ROOT)) + "\n" + (hid == null ? "" : hid))
                .getBytes(StandardCharsets.UTF_8);
    }

    static String idOf(byte[] pub) {
        try {
            return Proto.hex(MessageDigest.getInstance("SHA-256").digest(pub)).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Valid signature by this P-256 key? Never throws. */
    static boolean verify(byte[] pub, byte[] sig, byte[] msg) {
        if (pub == null || sig == null || pub.length < 60 || pub.length > 200 || sig.length < 8 || sig.length > 80) return false;
        try {
            PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(pub));
            if (!(k instanceof ECPublicKey) || ((ECPublicKey) k).getParams().getCurve().getField().getFieldSize() != 256)
                return false;
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(msg);
            return s.verify(sig);
        } catch (Throwable t) {
            return false;
        }
    }

    static byte[] unhexOrNull(String s) {
        if (s == null || s.isEmpty() || (s.length() & 1) != 0) return null;
        try {
            return Proto.unhex(s);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ the list
    static final class Device {
        String id, pub, name, kind, ip;
        long added, last;            // ms
        boolean owner;               // 16.8: added by the owner; false = from an older version, where the visitor could add itself
    }

    static final class Store {
        private final Persist persist;
        private final List<Device> items = new ArrayList<>();
        /** Called after every change (from any thread). */
        volatile Runnable onChange;

        Store(Persist persist) {
            this.persist = persist;
            try {
                String js = persist.load();
                Object o = js == null || js.isEmpty() ? null : Json.parse(js);
                if (o instanceof List) {
                    for (Object e : (List<?>) o) {
                        if (!(e instanceof Map)) continue;
                        Map<?, ?> m = (Map<?, ?>) e;
                        Device d = new Device();
                        d.id = Json.text(m.get("id"), "");
                        d.pub = Json.text(m.get("pub"), "");
                        d.name = Json.text(m.get("name"), "?");
                        d.kind = "phone".equals(m.get("kind")) ? "phone" : "pc";
                        d.ip = Json.text(m.get("ip"), "");
                        d.added = Json.num(m.get("added"), 0);
                        d.last = Json.num(m.get("last"), 0);
                        d.owner = Json.bool(m.get("owner"));
                        byte[] pb = unhexOrNull(d.pub);
                        if (pb != null && idOf(pb).equals(d.id)) items.add(d);   // a broken entry is dropped
                    }
                }
            } catch (Exception ignored) {
            }
        }

        static boolean expired(Device d, int days) {
            return days > 0 && System.currentTimeMillis() - d.added > days * 86_400_000L;
        }

        private void save() {
            List<Object> arr = new ArrayList<>();
            for (Device d : items)
                arr.add(Json.obj("id", d.id, "pub", d.pub, "name", d.name, "kind", d.kind, "ip", d.ip, "added", d.added, "last", d.last, "owner", d.owner));
            try {
                persist.save(Json.str(arr));
            } catch (Exception ignored) {
            }
        }

        private void fire() {
            Runnable r = onChange;
            if (r != null) try { r.run(); } catch (Exception ignored) {}
        }

        synchronized List<Device> list() {
            List<Device> out = new ArrayList<>();
            for (Device d : items) {
                Device c = new Device();
                c.id = d.id; c.pub = d.pub; c.name = d.name; c.kind = d.kind; c.ip = d.ip; c.added = d.added; c.last = d.last; c.owner = d.owner;
                out.add(c);
            }
            return out;
        }

        synchronized int count() {
            return items.size();
        }

        /** Devices from older versions that the owner hasn't looked at yet. */
        synchronized int unchecked() {
            int n = 0;
            for (Device d : items) if (!d.owner) n++;
            return n;
        }

        /** The owner saw these devices in the list and kept them. */
        synchronized void keep(java.util.Collection<String> ids) {
            boolean any = false;
            for (Device d : items)
                if (!d.owner && ids.contains(d.id)) any = d.owner = true;
            if (any) save();
        }

        /** Same id AND same key, not expired. An expired entry is removed. */
        boolean isTrusted(String id, String pubHex, int days) {
            boolean removed = false, ok = false;
            synchronized (this) {
                for (Iterator<Device> it = items.iterator(); it.hasNext(); ) {
                    Device d = it.next();
                    if (!d.id.equals(id)) continue;
                    if (expired(d, days)) {
                        it.remove();
                        save();
                        removed = true;
                    } else {
                        ok = d.pub.equalsIgnoreCase(pubHex);
                    }
                    break;
                }
            }
            if (removed) fire();
            return ok;
        }

        void add(String id, String pubHex, String name, String kind, String ip) {
            synchronized (this) {
                long now = System.currentTimeMillis();
                removeId(id);
                Device d = new Device();
                d.id = id;
                d.pub = pubHex.toLowerCase(Locale.ROOT);
                d.name = clip(name);
                d.kind = "phone".equals(kind) ? "phone" : "pc";
                d.ip = ip == null ? "" : ip;
                d.added = now;
                d.last = now;
                d.owner = true;
                items.add(0, d);
                while (items.size() > MAX_ENTRIES) {           // drop the one used longest ago
                    Device oldest = items.get(0);
                    for (Device x : items) if (x.last < oldest.last) oldest = x;
                    items.remove(oldest);
                }
                save();
            }
            fire();
        }

        void touch(String id, String name, String ip) {
            synchronized (this) {
                Device d = find(id);
                if (d == null) return;
                d.last = System.currentTimeMillis();
                if (ip != null) d.ip = ip;
                if (name != null && !name.trim().isEmpty()) d.name = clip(name);
                save();
            }
            fire();
        }

        void remove(String id) {
            synchronized (this) {
                if (!removeId(id)) return;
                save();
            }
            fire();
        }

        void clear() {
            synchronized (this) {
                items.clear();
                save();
            }
            fire();
        }

        private Device find(String id) {
            for (Device d : items) if (d.id.equals(id)) return d;
            return null;
        }

        private boolean removeId(String id) {
            boolean any = false;
            for (Iterator<Device> it = items.iterator(); it.hasNext(); ) {
                if (it.next().id.equals(id)) {
                    it.remove();
                    any = true;
                }
            }
            return any;
        }

        private static String clip(String s) {
            s = s == null ? "" : s.trim();
            if (s.isEmpty()) s = "?";
            return s.length() > 64 ? s.substring(0, 64) : s;
        }
    }

    // ------------------------------------------------------------ the host's decision for one connection
    static final class Check {
        String devId, pubHex;
        boolean valid;            // the signature is right
        boolean trusted;          // valid AND on the list
        boolean triedTrustOnly;   // signed, no password
        String kind = "pc";

        static Check evaluate(Map<String, Object> req, String nonceHex, String hid, Store store, int days) {
            Check t = new Check();
            String pubHex = Json.text(req.get("dpub"), null), sigHex = Json.text(req.get("dsig"), null);
            if (pubHex == null || pubHex.isEmpty() || sigHex == null || sigHex.isEmpty()) return t;
            t.triedTrustOnly = Json.text(req.get("mac"), "").isEmpty();
            t.kind = "phone".equals(req.get("dkind")) ? "phone" : "pc";
            byte[] pub = unhexOrNull(pubHex), sig = unhexOrNull(sigHex);
            if (pub == null || sig == null || !(verify(pub, sig, message(nonceHex, hid))
                    || verify(pub, sig, message(OLD_PREFIX, nonceHex, hid)))) return t;       // a visitor with a version up to 18.0
            t.valid = true;
            t.pubHex = Proto.hex(pub);
            t.devId = idOf(pub);
            t.trusted = store != null && store.isTrusted(t.devId, t.pubHex, days);
            return t;
        }
    }

    /** The client's part of "A": adds dpub/dsig/dkind when the host supports trust. false = no key. */
    static boolean addToAuth(Map<String, Object> a, Map<String, Object> hello, Signer me) {
        if (me == null || !Json.bool(hello.get("trust"))) return false;
        String hid = Json.text(hello.get("hid"), "");
        if (hid.isEmpty()) return false;
        try {
            byte[] pub = me.pub();
            byte[] sig = me.sign(message(Json.num(hello.get("sig"), 1) >= 2 ? PREFIX : OLD_PREFIX, Json.text(hello.get("nonce"), ""), hid));
            a.put("dpub", Proto.hex(pub));
            a.put("dsig", Proto.hex(sig));
            a.put("dkind", "phone");
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
