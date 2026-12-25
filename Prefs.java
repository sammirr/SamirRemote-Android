package az.samir.remote;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * 18.1: the app's own settings files: p2p_app, p2p_host, p2p_trust, p2p_fx, p2p_wizard, p2p_devkey.
 *
 * Up to 18.0 they had other names. An update renames each file once, before it is opened for the first time: nothing is
 * read or written again, so the ID, the password and the devices can't get lost on the way. If a file can't be renamed,
 * it is used under its old name, and the next start tries again.
 */
final class Prefs {
    private Prefs() {}

    private static final String[][] FILES = {
            {"p2p_app", "samir_remote"}, {"p2p_host", "samir_host"}, {"p2p_trust", "samir_trust"},
            {"p2p_fx", "samir_fx"}, {"p2p_wizard", "samir_wizard"}, {"p2p_devkey", "samirbeam_devkey"}};
    private static String[] names;                  // the name each file really has, in the order of FILES

    static SharedPreferences app(Context c) { return open(c, 0); }
    static SharedPreferences host(Context c) { return open(c, 1); }
    static SharedPreferences trust(Context c) { return open(c, 2); }
    static SharedPreferences fx(Context c) { return open(c, 3); }
    static SharedPreferences wizard(Context c) { return open(c, 4); }
    static SharedPreferences devkey(Context c) { return open(c, 5); }

    private static SharedPreferences open(Context c, int i) {
        return c.getSharedPreferences(names(c)[i], Context.MODE_PRIVATE);
    }

    private static synchronized String[] names(Context c) {
        if (names == null) names = rename(new File(c.getApplicationInfo().dataDir, "shared_prefs"));
        return names;
    }

    /** Android keeps "x.xml" and, only while it writes, the last good state in "x.xml.bak": the copy goes first, so that
     *  a break in between leaves nothing behind that could be read wrongly. */
    static String[] rename(File dir) {
        String[] out = new String[FILES.length];
        for (int i = 0; i < FILES.length; i++) {
            String now = FILES[i][0], old = FILES[i][1];
            File a = new File(dir, old + ".xml"), ab = new File(dir, old + ".xml.bak");
            File b = new File(dir, now + ".xml"), bb = new File(dir, now + ".xml.bak");
            boolean fine = true;
            if (!b.exists()) {
                if (ab.exists() && !bb.exists()) fine = ab.renameTo(bb);
                if (fine && a.exists()) fine = a.renameTo(b);
            }
            out[i] = fine || b.exists() || bb.exists() ? now : old;
        }
        return out;
    }
}
