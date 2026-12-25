package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * 10.2: this phone's own key for trusted devices (ECDSA P-256).
 * Normally in the Android Keystore (the private key can't be read out of the phone at all).
 * If a phone's Keystore is broken, a key kept in the app's private storage is used instead.
 */
final class DeviceKey implements Trust.Signer {
    private static final String ALIAS = "port2port_device_v1";
    /** Up to 18.0. A key can't be renamed, and another key would be another ID: a phone that has this one keeps it. */
    private static final String OLD_ALIAS = "samirbeam_device_v1";
    private static DeviceKey instance;

    private PrivateKey priv;
    private byte[] pub;

    private DeviceKey() {}

    static synchronized DeviceKey get(Context c) {
        if (instance == null) {
            DeviceKey k = new DeviceKey();
            k.load(c.getApplicationContext());
            instance = k;
        }
        return instance;
    }

    private void load(Context c) {
        // 1) Android Keystore. It can fail for a moment (busy right after a restart); another key would mean another ID and
        //    lost trust → ask a few times before the fallback, and never make a new key while there should be one.
        SharedPreferences mark = Prefs.devkey(c);
        for (int i = 0; i < 3; i++) {
            if (keystore(mark, i == 2)) return;
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                break;
            }
        }
        software(c);
    }

    private boolean keystore(SharedPreferences mark, boolean last) {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            String alias = ks.containsAlias(OLD_ALIAS) ? OLD_ALIAS : ALIAS;
            if (!ks.containsAlias(alias)) {
                if (!last && mark.getBoolean("ks", false)) return false;
                KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                g.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build());
                g.generateKeyPair();
            }
            KeyStore.Entry e = ks.getEntry(alias, null);
            if (e instanceof KeyStore.PrivateKeyEntry) {
                PrivateKey p = ((KeyStore.PrivateKeyEntry) e).getPrivateKey();
                byte[] pb = ((KeyStore.PrivateKeyEntry) e).getCertificate().getPublicKey().getEncoded();
                if (selfTest(p, pb)) {
                    priv = p;
                    pub = pb;
                    if (!mark.getBoolean("ks", false)) mark.edit().putBoolean("ks", true).apply();
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void software(Context c) {
        // 2) fallback: a software key in the app's private storage
        try {
            SharedPreferences sp = Prefs.devkey(c);
            String ps = sp.getString("priv", null), pbs = sp.getString("pub", null);
            if (ps != null && pbs != null) {
                KeyFactory kf = KeyFactory.getInstance("EC");
                PrivateKey p = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(ps, Base64.NO_WRAP)));
                byte[] pb = Base64.decode(pbs, Base64.NO_WRAP);
                kf.generatePublic(new X509EncodedKeySpec(pb));
                if (selfTest(p, pb)) {
                    priv = p;
                    pub = pb;
                    return;
                }
            }
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair kp = g.generateKeyPair();
            byte[] pb = kp.getPublic().getEncoded();
            if (selfTest(kp.getPrivate(), pb)) {
                sp.edit().putString("priv", Base64.encodeToString(kp.getPrivate().getEncoded(), Base64.NO_WRAP))
                        .putString("pub", Base64.encodeToString(pb, Base64.NO_WRAP)).apply();
                priv = kp.getPrivate();
                pub = pb;
            }
        } catch (Throwable ignored) {
        }
    }

    /** Signs and checks once — a key that can't produce a valid P-256 signature is not used. */
    private static boolean selfTest(PrivateKey p, byte[] pb) {
        try {
            byte[] msg = Trust.message("00", "selftest");
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(p);
            s.update(msg);
            return Trust.verify(pb, s.sign(), msg);
        } catch (Throwable t) {
            return false;
        }
    }

    boolean ok() {
        return priv != null && pub != null;
    }

    /** Device id (also shown nowhere secret — just an id). null = no key. */
    String id() {
        return ok() ? Trust.idOf(pub) : null;
    }

    @Override
    public byte[] pub() throws Exception {
        if (!ok()) throw new IllegalStateException("no device key");
        return pub;
    }

    @Override
    public synchronized byte[] sign(byte[] msg) throws Exception {
        if (!ok()) throw new IllegalStateException("no device key");
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(priv);
        s.update(msg);
        return s.sign();
    }
}
