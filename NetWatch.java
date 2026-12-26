package nxy.io.port2port;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;

/** Tells when this phone goes over to another network (Wi-Fi ↔ mobile data, another Wi-Fi): connections of the old one are dead then,
 *  often without any sign. The network that is there at the start doesn't count. */
final class NetWatch extends ConnectivityManager.NetworkCallback {
    private final Runnable changed;
    private ConnectivityManager cm;
    private Network now;

    private NetWatch(Runnable changed) {
        this.changed = changed;
    }

    /** null = not possible on this phone: then the usual time limits decide, as before. changed runs on a system thread. */
    static NetWatch start(Context c, Runnable changed) {
        try {
            NetWatch w = new NetWatch(changed);
            w.cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            w.cm.registerDefaultNetworkCallback(w);
            return w;
        } catch (Exception e) {
            return null;
        }
    }

    void stop() {
        try {
            cm.unregisterNetworkCallback(this);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onAvailable(Network n) {
        Network old;
        synchronized (this) {
            old = now;
            now = n;
        }
        if (old == null || old.equals(n)) return;
        try {
            changed.run();
        } catch (Exception ignored) {
        }
    }
}
