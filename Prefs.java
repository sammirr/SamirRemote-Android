package nxy.io.port2port;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's own settings files. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences app(Context c) { return c.getSharedPreferences("p2p_app", Context.MODE_PRIVATE); }
    static SharedPreferences host(Context c) { return c.getSharedPreferences("p2p_host", Context.MODE_PRIVATE); }
    static SharedPreferences trust(Context c) { return c.getSharedPreferences("p2p_trust", Context.MODE_PRIVATE); }
    static SharedPreferences fx(Context c) { return c.getSharedPreferences("p2p_fx", Context.MODE_PRIVATE); }
    static SharedPreferences wizard(Context c) { return c.getSharedPreferences("p2p_wizard", Context.MODE_PRIVATE); }
    static SharedPreferences devkey(Context c) { return c.getSharedPreferences("p2p_devkey", Context.MODE_PRIVATE); }
}
