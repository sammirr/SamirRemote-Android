package nxy.io.port2port;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.os.BatteryManager;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * "Share this phone": captures the screen and waits for connections on port 5900.
 * "Allow / Deny" is asked in a notification for every connection.
 * While running a notification is always visible (it never runs hidden).
 */
public class HostService extends Service implements PhoneHost.Callbacks {
    static final String ACT_START = "start", ACT_STOP = "stop", ACT_KICK = "kick",
            ACT_ALLOW = "allow", ACT_DENY = "deny";
    static final String CH_RUN = "host_run", CH_ASK = "host_ask";
    private static final int NOTIF_TEST = 7777;
    private static final int NOTIF_RUN = 1, NOTIF_ASK = 2, NOTIF_FILES = 3;

    static volatile boolean running;
    static volatile String activeClient;
    static volatile String lastError;
    static volatile int pendingAskId = -1;
    static volatile HostService instance;
    static volatile boolean audioActive;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScreenCapture capture;
    private PhoneInput input;
    private PhoneHost host;
    private NetWatch net;                            // Wi-Fi ↔ mobile data
    private WifiHold wifi;                           // held while somebody is connected
    private AudioCapture audio;
    private MediaProjection projection;
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;
    private volatile String lastSentClip;
    private final java.util.concurrent.ExecutorService clipSender = java.util.concurrent.Executors.newSingleThreadExecutor();

    private final Object askLock = new Object();
    private int askId;
    private Ask ask;                                 // the question on the screen now
    private volatile Notification.Builder askNote;   // …and its notification
    private volatile Intent askOpen;                 // …and its window

    /** One "Allow / Deny" question; every request has its own answer. */
    private static final class Ask {
        final int id;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean ok, trust;                  // trust: 10.2, "Trust this device" ticked with "Allow"

        Ask(int id) {
            this.id = id;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        L.load(this);                                    // language for notifications (also after a reboot)
        String act = intent != null ? intent.getAction() : null;
        if (act == null) act = "";
        switch (act) {
            case ACT_START:
                startSharing(intent);
                break;
            case ACT_STOP:
                stopSelf();
                break;
            case ACT_KICK:
                if (host != null) host.kick();
                break;
            case ACT_ALLOW:
            case ACT_DENY:
                answer(intent.getIntExtra("id", -1), ACT_ALLOW.equals(act), intent.getBooleanExtra("trust", false));
                break;
            default:
                if (!running) stopSelf();
        }
        return START_NOT_STICKY;
    }

    // ------------------------------------------------------------ start / stop
    @SuppressWarnings("deprecation")
    private void startSharing(Intent intent) {
        if (running) return;
        unmuteLeftover(this);
        channels();
        Notification n = runNotification(null);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_RUN, n);
        }
        try {
            int code = intent.getIntExtra("code", 0);
            Intent data = intent.getParcelableExtra("data");
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            MediaProjection mp = mpm.getMediaProjection(code, data);
            if (mp == null) throw new IllegalStateException(L.t("ekran icazəsi alınmadı", "screen capture permission not granted"));
            projection = mp;
            capture = new ScreenCapture(this, mp);
            capture.start(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    // the user stopped it from the system, or (Android 15+) the phone was locked: the system then ends
                    // screen sharing by itself. Nobody knew why the phone couldn't be reached any more → a notification.
                    Context app = getApplicationContext();
                    if (running) main.postDelayed(() -> {
                        if (locked(app)) BootReceiver.notifyStart(app, L.t("Telefon kilidləndi, Android paylaşımı dayandırdı. Yenidən başlatmaq üçün toxun",
                                "The phone was locked and Android stopped sharing. Tap to start it again"));
                    }, 600);
                    main.post(() -> stopSelf());
                }
            });
            wifi = new WifiHold(this, false);
            input = new PhoneInput(this);
            host = new PhoneHost(capture, input, this, HostPrefs.storage(this), () -> HostPrefs.auth(this),
                    deviceName(this), Proto.DEFAULT_PORT, Relay.myId(this));
            input.setClipboardSink(t -> sendText(t, true));
            input.setRemoteClipHook(() -> lastSentClip = null);       // the other side has a new text → an older one of ours may go again
            host.start();
            final PhoneHost started = host;
            net = NetWatch.start(this, started::networkChanged);
            if (AudioCapture.supported()) audio = new AudioCapture(mp, pkt -> {
                PhoneHost hh = host;
                if (hh != null) hh.sendAudio(pkt);
            }, () -> main.post(() -> {                   // recording ended by itself (an error): don't leave the phone muted
                audioActive = false;
                applyLocalMute();
            }));
            watchClipboard();
            instance = this;
            running = true;
            getSystemService(NotificationManager.class).cancel(BootReceiver.NOTIF_BOOT);      // "tap to start" is out of date now
            lastError = null;
        } catch (Exception e) {
            lastError = L.t("Başlatmaq olmadı: ", "Couldn't start: ") + e.getMessage();
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        activeClient = null;
        audioActive = false;
        applyLocalMute();                                  // 6.4: restore the sound
        synchronized (askLock) {
            if (ask != null) ask.latch.countDown();
            ask = null;
        }
        if (audio != null) audio.stop();
        if (clipListener != null) {
            try {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).removePrimaryClipChangedListener(clipListener);
            } catch (Exception ignored) {
            }
        }
        clipSender.shutdown();
        if (net != null) net.stop();
        if (host != null) host.stop();
        if (wifi != null) wifi.release();
        if (capture != null) capture.stop();
        if (input != null) {
            input.sessionAwake(false);                  // when the service stops, always restore the screen to normal
            input.quit();
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.cancel(NOTIF_ASK);
        super.onDestroy();
    }

    static String deviceName(Context c) {
        String n = Prefs.app(c).getString("client_name", "");     // the name typed in Settings
        if (n != null && !n.trim().isEmpty()) return n.trim();
        n = null;
        try {
            if (Build.VERSION.SDK_INT >= 25) n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        } catch (Exception ignored) {
        }
        if (n == null || n.trim().isEmpty()) n = Build.MANUFACTURER + " " + Build.MODEL;
        return n;
    }

    // ------------------------------------------------------------ notifications
    private void channels() {
        ensureChannels(this);
    }

    /** Also called by the wizard, so it can check the "Connection requests" channel before sharing starts. */
    static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel run = new NotificationChannel(CH_RUN, L.t("Paylaşım", "Sharing"), NotificationManager.IMPORTANCE_LOW);
        run.setDescription(L.t("Telefon uzaqdan girişə açıq olanda görünür", "Shown while the phone is open to remote access"));
        nm.createNotificationChannel(run);
        NotificationChannel ask = new NotificationChannel(CH_ASK, L.t("Qoşulma sorğuları", "Connection requests"), NotificationManager.IMPORTANCE_HIGH);
        ask.setDescription(L.t("Kimsə qoşulmaq istəyəndə \"İcazə ver\" soruşulur", "Asks \"Allow\" when someone wants to connect"));
        ask.enableVibration(true);
        ask.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);   // visible on the lock screen too
        nm.createNotificationChannel(ask);
    }

    private PendingIntent act(String action, int id) {
        Intent i = new Intent(this, HostService.class).setAction(action).putExtra("id", id);
        return PendingIntent.getService(this, action.hashCode() + id * 31, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder builder(String channel) {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this);
    }

    private Notification runNotification(String client) {
        Notification.Builder b = builder(CH_RUN)
                .setSmallIcon(R.drawable.ic_stat)
                .setOngoing(true)
                .setContentIntent(openApp());
        if (client == null) {
            b.setContentTitle(L.t("port2port — uzaqdan girişə açıqdır", "port2port — open to remote access"))
                    .setContentText(HostPrefs.MODE_PASSWORD.equals(HostPrefs.mode(this))
                            ? L.t("Şifrəni bilən cihaz soruşulmadan qoşulur", "A device that knows the password connects without asking")
                            : L.t("Qoşulmaq istəyən olsa, icazə soruşulacaq", "You'll be asked for permission if someone wants to connect"))
                    .addAction(new Notification.Action.Builder(null, L.t("Dayandır", "Stop"), act(ACT_STOP, 0)).build());
        } else {
            b.setContentTitle("⚠ " + client + L.t(" bu telefonu idarə edir", " is controlling this phone"))
                    .setContentText(L.t("Dayandırmaq üçün \"Bağlantını kəs\" bas", "Tap \"Disconnect\" to stop"))
                    .addAction(new Notification.Action.Builder(null, L.t("Bağlantını kəs", "Disconnect"), act(ACT_KICK, 0)).build())
                    .addAction(new Notification.Action.Builder(null, L.t("Paylaşımı dayandır", "Stop sharing"), act(ACT_STOP, 0)).build());
        }
        return b.build();
    }

    private void updateRun(String client) {
        if (!running) return;
        getSystemService(NotificationManager.class).notify(NOTIF_RUN, runNotification(client));
    }

    // ------------------------------------------------------------ PhoneHost.Callbacks
    @Override
    public boolean askApproval(String name, String ip) {
        return askApproval(name, ip, false, new boolean[1]);
    }

    @SuppressWarnings("deprecation")
    @Override
    public boolean askApproval(String name, String ip, boolean canTrust, boolean[] trustOut) {
        final Ask a;
        final int id;
        synchronized (askLock) {
            if (this.ask != null) this.ask.latch.countDown();       // a newer request takes the screen → the older one gets "no" at once
            id = ++askId;
            a = this.ask = new Ask(id);
            pendingAskId = id;
        }
        String note = (HostPrefs.storageGranted(this) && !HostPrefs.ownFolderOnly() ? "\n" + filesNote() : "") + (RemoteInputService.isEnabled(this) ? ""
                : L.t("\n(Əlçatımlılıq bağlıdır — yalnız ekranı görə biləcək, idarə edə bilməyəcək)",
                "\n(Accessibility is off — they'll only see the screen, not control it)"));
        // While the screen is shared Samsung/Android hide the notification's buttons —
        // so we open a big "Allow" dialog in the middle of the screen.
        Intent ask = new Intent(this, ApproveActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("id", id).putExtra("name", name).putExtra("ip", ip)
                .putExtra("trust_ok", canTrust)
                .putExtra("until", System.currentTimeMillis() + 30_000);
        askOpen = ask;
        PendingIntent askPi = PendingIntent.getActivity(this, 100 + id, ask,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        diag(this, L.t("Sorğu: ", "Request: ") + name + " (" + ip + ")");
        try {
            startActivity(ask);          // if Accessibility is on it can also open from the background
        } catch (Exception ignored) {
        }
        // vivo / Xiaomi block that window without their "background pop-ups" permission → if it didn't
        // open, the control service draws the same Allow/Deny panel itself (no extra permission needed)
        final int fid = id;
        final long until = System.currentTimeMillis() + 30_000;
        main.postDelayed(() -> {
            if (pendingAskId != fid || ApproveActivity.visible) {
                if (ApproveActivity.visible) diag(this, L.t("  pəncərə açıldı", "  window opened"));
                return;
            }
            boolean panel = AskPanel.show(fid, name, ip, until, canTrust);
            diag(this, panel ? L.t("  pəncərə bloklandı → panel göstərildi", "  window blocked → panel shown")
                    : L.t("  pəncərə bloklandı, idarə icazəsi bağlıdır → yalnız bildiriş", "  window blocked, control is off → notification only"));
        }, 1500);

        Notification.Builder nb = builder(CH_ASK);
        if (Build.VERSION.SDK_INT >= 26) nb.setTimeoutAfter(30_000);
        Notification n = nb
                .setContentIntent(askPi)
                .setFullScreenIntent(askPi, true)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(name + L.t(" qoşulmaq istəyir", " wants to connect"))
                .setContentText(ip + L.t(" — icazə versən, bu telefonu görüb idarə edəcək", " — if you allow, they'll see and control this phone"))
                .setStyle(new Notification.BigTextStyle().bigText(
                        name + " (" + ip + ")" + L.t(" bu telefonu görmək və idarə etmək istəyir. 30 saniyə ərzində cavab ver.", " wants to see and control this phone. Answer within 30 seconds.")
                                + (canTrust ? L.t("\nBu cihaza etibar etmək üçün bildirişin özünə toxun.", "\nTo trust this device, tap the notification itself.") : "") + note))
                .setPriority(Notification.PRIORITY_MAX)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(false)
                .addAction(new Notification.Action.Builder(null, L.t("✓ İcazə ver", "✓ Allow"), act(ACT_ALLOW, id)).build())
                .addAction(new Notification.Action.Builder(null, L.t("✕ Rədd et", "✕ Deny"), act(ACT_DENY, id)).build())
                .setDeleteIntent(act(ACT_DENY, id))
                .build();
        NotificationManager nm = getSystemService(NotificationManager.class);
        askNote = nb;
        nm.notify(NOTIF_ASK, n);
        try {                                            // did the system really accept the notification?
            boolean posted = false;
            if (Build.VERSION.SDK_INT >= 23)
                for (android.service.notification.StatusBarNotification sb : nm.getActiveNotifications())
                    if (sb.getId() == NOTIF_ASK) posted = true;
            if (!nm.areNotificationsEnabled()) diag(this, L.t("  bildiriş: port2port bildirişləri bağlıdır!", "  notification: port2port notifications are OFF!"));
            else diag(this, posted ? L.t("  bildiriş göndərildi", "  notification posted")
                    : L.t("  bildiriş göstərilmədi", "  notification not shown"));
        } catch (Throwable ignored) {
        }
        boolean ok;
        try {
            ok = a.latch.await(30, TimeUnit.SECONDS) && a.ok;
        } catch (InterruptedException e) {
            ok = false;
        }
        if (trustOut != null && trustOut.length > 0) trustOut[0] = ok && canTrust && a.trust;
        synchronized (askLock) {
            if (this.ask == a) this.ask = null;
            if (askId == id) {                               // a newer request may already be on the screen — leave it alone
                nm.cancel(NOTIF_ASK);
                pendingAskId = -1;
            }
        }
        main.post(() -> {
            if (pendingAskId == -1) AskPanel.hide();
        });
        diag(this, ok ? L.t("  ✓ icazə verildi", "  ✓ allowed") : L.t("  ✕ rədd edildi / cavab yoxdur", "  ✕ denied / no answer"));
        return ok;
    }

    /** Wizard's "Test the request": shows exactly how a connection request will look on this phone. */
    @SuppressWarnings("deprecation")
    static void testRequest(Context c) {
        ensureChannels(c);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_ASK) : new Notification.Builder(c);
        if (Build.VERSION.SDK_INT >= 26) nb.setTimeoutAfter(20_000);
        Notification n = nb.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(L.t("port2port — sınaq sorğusu", "port2port — test request"))
                .setContentText(L.t("Kimsə qoşulanda “İcazə ver” sorğusu belə görünəcək.",
                        "This is how the \"Allow\" request will look when someone connects."))
                .setPriority(Notification.PRIORITY_MAX)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .build();
        c.getSystemService(NotificationManager.class).notify(NOTIF_TEST, n);
    }

    private void answer(int id, boolean allow) {
        answer(id, allow, false);
    }

    private void answer(int id, boolean allow, boolean trust) {
        synchronized (askLock) {
            if (ask == null || ask.id != id) return;
            ask.ok = allow;
            ask.trust = allow && trust && !deviceLocked(this);     // whoever holds the locked phone can't add a permanent device
            ask.latch.countDown();
            ask = null;
        }
    }

    /** Said in the "Allow" windows when the file permission is granted. */
    static String filesNote() {
        return L.t("Bu telefondakı fayllara da baxa və onları götürə biləcək.", "They can also open and copy the files on this phone.");
    }

    /** Locked with a PIN, pattern or fingerprint. */
    static boolean deviceLocked(Context c) {
        android.app.KeyguardManager k = (android.app.KeyguardManager) c.getSystemService(KEYGUARD_SERVICE);
        return k != null && k.isDeviceLocked();
    }

    private static boolean locked(Context c) {
        android.app.KeyguardManager k = (android.app.KeyguardManager) c.getSystemService(KEYGUARD_SERVICE);
        android.os.PowerManager p = (android.os.PowerManager) c.getSystemService(POWER_SERVICE);
        return k != null && k.isKeyguardLocked() || p != null && !p.isInteractive();
    }

    /** Trust was taken away from this device (null = from all): end its connection too. */
    static void trustRemoved(String devId) {
        HostService s = instance;
        PhoneHost h = s != null ? s.host : null;
        if (h != null) h.kickTrusted(devId);
    }

    @Override
    public void sessionStarted(String name, String ip) {
        activeClient = name;
        ScreenCapture cap = capture;
        if (cap != null) cap.setActive(true);
        PhoneInput in = input;
        if (in != null) in.sessionAwake(true);          // 5.4: don't let the screen turn off once connected
        WifiHold w = wifi;
        if (w != null) w.acquire();
        Fx.play(this, Fx.INCOMING);                     // 5.6: someone connected to this phone — sound
        main.post(() -> updateRun(name));
    }

    @Override
    public void sessionEnded(String name) {
        activeClient = null;
        audioAsked = false;
        ScreenCapture cap = capture;
        if (cap != null) cap.setActive(false);          // nobody watches → the pictures aren't copied (battery)
        PhoneInput in = input;
        if (in != null) in.sessionAwake(false);         // 5.4: disconnected — return to the normal screen timeout
        WifiHold w = wifi;
        if (w != null) w.release();
        audioActive = false;
        main.post(this::applyLocalMute);                // 6.4: restore the phone's sound
        Fx.play(this, Fx.BYE);                          // 5.6
        main.post(() -> updateRun(null));
    }

    @Override
    public void log(String msg) {
        diag(this, msg);
    }

    /** Last connection events, kept for the wizard's "Recent connection attempts" (what really happened). */
    static void diag(Context c, String msg) {
        try {
            android.content.SharedPreferences p = Prefs.app(c);
            String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date());
            String old = p.getString("diag_log", "");
            String all = time + "  " + msg + (old.isEmpty() ? "" : "\n" + old);
            String[] lines = all.split("\n");
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < Math.min(14, lines.length); i++) b.append(i == 0 ? "" : "\n").append(lines[i]);
            p.edit().putString("diag_log", b.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 18.3: the notification lay over the "Allow" window, and its "Allow" knows nothing of the box "Trust this device" there. It goes
     *  a moment after the window has opened (its sound is heard) and comes back when the window is left without an answer. Only when the window has the focus:
     *  some phones keep it behind their lock screen, and then the notification is the only way to answer. */
    static void askWindow(int id, boolean open) {
        HostService s = instance;
        if (s == null) return;
        s.main.postDelayed(() -> {
            Notification.Builder nb = s.askNote;
            if (pendingAskId != id || nb == null || ApproveActivity.visible != open || open && !ApproveActivity.focused) return;
            NotificationManager nm = s.getSystemService(NotificationManager.class);
            if (open) nm.cancel(NOTIF_ASK);
            else nm.notify(NOTIF_ASK, nb.setFullScreenIntent(null, false).build());       // not once more over everything by itself
        }, open ? 1500 : 300);
    }

    /** The main screen came to the front (also after the opening) and may lie over a question that isn't answered yet → that goes on top. */
    static void askAgain(android.app.Activity main) {
        HostService s = instance;
        Intent i = s == null ? null : s.askOpen;
        if (i == null || ApproveActivity.visible || i.getIntExtra("id", -2) != pendingAskId || pendingAskId == ApproveActivity.answeredId) return;
        try {
            main.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    /** "Allow / Deny" from the accessibility panel. */
    void answerFromPanel(int id, boolean allow, boolean trust) {
        answer(id, allow, trust);
    }

    // ------------------------------------------------------------ 10.2: trusted devices
    @Override
    public Trust.Store trustStore() {
        return HostPrefs.trustEnabled(this) ? HostPrefs.trustStore(this) : null;
    }

    @Override
    public String trustHid() {
        try {
            return DeviceKey.get(this).id();          // null when the phone has no usable key → feature off
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean trustSkipAsk() {
        return HostPrefs.trustSkipAsk(this);
    }

    @Override
    public int trustDays() {
        return HostPrefs.trustDays(this);
    }

    @Override
    public void trustedConnected(String name) {
        diag(this, L.t("Etibarlı cihaz qoşuldu (şifrəsiz): ", "Trusted device connected (no password): ") + name);
    }

    private volatile boolean audioAsked;              // the connected device wants sound

    /** The language was changed while sharing: the notification and the channel names follow at once. */
    static void languageChanged(Context c) {
        ensureChannels(c);
        HostService s = instance;
        if (s != null) s.updateRun(activeClient);
    }

    /** Settings → Accept mode or the password was changed: an earlier "Allow" no longer counts, and the notification says what happens now. */
    static void modeChanged() {
        HostService s = instance;
        if (s == null) return;
        PhoneHost h = s.host;
        if (h != null) h.forgetAllowed();
        s.updateRun(activeClient);
    }

    /** Settings → Sound was changed: it counts for the running connection too. */
    static void audioSettingChanged() {
        HostService s = instance;
        if (s != null && s.audioAsked) s.audioWanted(true);
    }

    @Override
    public void audioWanted(boolean on) {
        audioAsked = on;
        AudioCapture a = audio;
        if (a == null) return;
        boolean allowed = HostPrefs.audioEnabled(this)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        audioActive = on && allowed;
        if (on && allowed) a.start();
        else a.stop();
        applyLocalMute();                                  // 6.4
    }

    // ------------------------------------------------------------ 6.4: sound only on the computer
    // Android audio forwarding (AudioPlaybackCapture) doesn't mute the phone's speaker itself — TikTok etc. played both on the phone
    // and on the computer. While forwarding we "mute" media volume on the phone (doesn't affect the forwarded audio),
    // and restore the previous state when forwarding stops / the connection ends.
    private static final Object MUTE = new Object();
    private static volatile boolean mutedByUs;
    private static boolean wasMuted;                 // it was off before we came → it stays off when we go

    /** The media sound of this phone is off now because port2port switched it off (it is heard on the other side). */
    static boolean mutedByApp() {
        return mutedByUs;
    }

    /** The app was killed while the phone was muted by it: the sound stayed off until somebody pressed volume-up. */
    static void unmuteLeftover(Context c) {
        android.content.SharedPreferences p = Prefs.app(c);
        synchronized (MUTE) {
            if (mutedByUs || !p.getBoolean("muted_by_app", false)) return;
            p.edit().remove("muted_by_app").apply();
            try {
                android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(AUDIO_SERVICE);
                if (am != null && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC))
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void audioMute(boolean mute) {
        HostPrefs.setMuteLocal(this, mute);
        main.post(this::applyLocalMute);
    }

    private void applyLocalMute() {
        synchronized (MUTE) {
            boolean want = audioActive && activeClient != null && HostPrefs.muteLocal(this);
            if (want == mutedByUs) return;
            try {
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                if (am == null || Build.VERSION.SDK_INT < 23) return;
                android.content.SharedPreferences p = Prefs.app(this);
                if (want) wasMuted = am.isStreamMute(android.media.AudioManager.STREAM_MUSIC);
                if (want && !wasMuted) p.edit().putBoolean("muted_by_app", true).apply();      // for a start after a kill (unmuteLeftover)
                if (!wasMuted) am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                        want ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE, 0);
                mutedByUs = want;
                if (!want) p.edit().remove("muted_by_app").apply();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void filesReceived(List<String> paths, int count, List<String> errors) {
        try {
            MediaScannerConnection.scanFile(this, paths.toArray(new String[0]), null, null);
        } catch (Exception ignored) {
        }
        main.post(() -> {
            String text = count + L.t(" fayl qəbul edildi → Download/port2port", " files received → Download/port2port")
                    + (errors.isEmpty() ? "" : "  (" + errors.size() + L.t(" xəta)", " errors)"));
            Notification n = builder(CH_RUN)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(L.t("Fayllar gəldi", "Files received"))
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build();
            getSystemService(NotificationManager.class).notify(NOTIF_FILES, n);
        });
    }

    @Override
    public Map<String, Object> deviceInfo() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            boolean charging = Build.VERSION.SDK_INT >= 23 && bm.isCharging();
            return Json.obj("battery", level, "charging", charging);
        } catch (Exception e) {
            return Json.obj();
        }
    }

    // ------------------------------------------------------------ 6.4: show the system panel on the computer
    private volatile boolean overlayHiddenNow;

    // 6.7: is the panel visible in screen sharing? If so the normal fast stream (30 fps) stays,
    // only on phones that hide it (vivo, Xiaomi…) do we switch to screenshots (~3 fps).
    private static final int PANEL_UNKNOWN = 0, PANEL_PROJ = 1, PANEL_SHOT = 2;
    private int panelDecision = PANEL_UNKNOWN;
    private boolean panelWasOpen;
    private long panelOpenedAt;
    private int panelOpens;
    private final long[] vbT = new long[64];            // recent H.264 outputs: time / bytes (ring)
    private final int[] vbN = new int[64];
    private int vbI;
    private volatile long lastVideoOut;

    @Override
    public void videoOut(int bytes) {
        synchronized (vbT) {
            vbT[vbI] = android.os.SystemClock.uptimeMillis();
            vbN[vbI] = bytes;
            vbI = (vbI + 1) % vbT.length;
        }
        lastVideoOut = android.os.SystemClock.uptimeMillis();
    }

    /** H.264 bytes per second in the range [from, to). */
    private double videoRate(long from, long to) {
        long sum = 0;
        synchronized (vbT) {
            for (int i = 0; i < vbT.length; i++) if (vbT[i] >= from && vbT[i] < to) sum += vbN[i];
        }
        return sum * 1000.0 / Math.max(1, to - from);
    }

    /** Compare the screenshot with the shared frame (48×96 gray). If very different — sharing hides the panel. */
    private static int lumaDiff(android.graphics.Bitmap shot, PhoneHost.Img proj) {
        final int w = 48, h = 96;
        android.graphics.Bitmap a = android.graphics.Bitmap.createScaledBitmap(shot, w, h, true);
        int[] pa = new int[w * h];
        a.getPixels(pa, 0, w, 0, 0, w, h);
        if (a != shot) a.recycle();
        int[] pb = proj.pixels();
        long sum = 0;
        for (int i = 0; i < pa.length && i < pb.length; i++) {
            int x = pa[i], y = pb[i];
            int la = ((x >> 16 & 255) * 3 + (x >> 8 & 255) * 6 + (x & 255)) / 10;
            int lb = ((y >> 16 & 255) * 3 + (y >> 8 & 255) * 6 + (y & 255)) / 10;
            sum += Math.abs(la - lb);
        }
        return (int) (sum / Math.max(1, Math.min(pa.length, pb.length)));
    }

    private void rememberPanel(boolean hidden) {
        if (hidden) {
            HostPrefs.setPanelMode(this, 2);
            HostPrefs.setPanelVisibleCount(this, 0);
        } else {
            int n = HostPrefs.panelVisibleCount(this) + 1;
            HostPrefs.setPanelVisibleCount(this, n);
            if (n >= 2) HostPrefs.setPanelMode(this, 1);   // seen twice — this phone shows it
        }
    }

    @Override
    public PhoneHost.Img overlayFrame(int tw, int th) {
        RemoteInputService s = RemoteInputService.instance;
        if (Build.VERSION.SDK_INT < 30) {                  // no screenshot — whatever sharing shows
            overlayHiddenNow = false;
            return null;
        }
        boolean open = s != null && s.systemOverlayOpen();
        long now = android.os.SystemClock.uptimeMillis();
        if (!open) {
            panelWasOpen = false;
            overlayHiddenNow = false;
            return null;
        }
        if (!panelWasOpen) {                               // the panel just opened
            panelWasOpen = true;
            panelOpenedAt = now;
        }
        // 8.9: ALWAYS send the screenshot while the panel is open. The old guess ("did the video change
        // when the panel opened?") was fooled by vivo/Xiaomi: they hide the panel from screen sharing but
        // BLUR the picture behind it — the video changed a lot, it decided "visible", remembered that, and
        // the computer kept seeing only a blurred home screen without Wi-Fi / flashlight buttons.
        // A screenshot always shows what is really on the phone (~3 fps while the panel is open).
        if (now - panelOpenedAt < 300) return null;      // let the panel's opening animation start
        android.graphics.Bitmap b = s.freshShot();
        if (b == null) {
            overlayHiddenNow = s.shotError != 0 || Build.VERSION.SDK_INT < 30;
            return null;
        }
        overlayHiddenNow = false;
        final android.graphics.Bitmap bmp;
        try {
            bmp = android.graphics.Bitmap.createScaledBitmap(b, Math.max(1, tw), Math.max(1, th), true);
        } catch (Exception e) {
            return null;
        }
        return new PhoneHost.Img() {
            @Override
            public int[] pixels() {
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                return px;
            }

            @Override
            public byte[] jpeg(int x, int y, int w, int h, int quality) {
                android.graphics.Bitmap part = (x == 0 && y == 0 && w == bmp.getWidth() && h == bmp.getHeight())
                        ? bmp : android.graphics.Bitmap.createBitmap(bmp, x, y, w, h);
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(65536);
                part.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, bo);
                if (part != bmp) part.recycle();
                return bo.toByteArray();
            }

            @Override
            public void release() {
                if (bmp != b) bmp.recycle();
            }
        };
    }

    @Override
    public boolean overlayHidden() {
        return overlayHiddenNow;
    }

    @Override
    public boolean tlsRequired() {
        return HostPrefs.tlsRequired(this);
    }

    @Override
    public PhoneHost.VideoSource createVideoSource() {
        if (projection == null || !HostPrefs.h264Enabled(this) || Build.VERSION.SDK_INT < 21) return null;
        try {
            return VideoEncoder.create(this, capture);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ phone → computer text
    /** Sends text to the controlling computer (Ctrl+C, "Share", when returning to the app). */
    boolean sendText(String text) {
        return sendText(text, false);
    }

    /** explicit = the person did it on purpose (Ctrl+C, Share): then also a text that was sent before. */
    boolean sendText(String text, boolean explicit) {
        PhoneHost h = host;
        if (h == null || text == null || text.isEmpty() || h.activeName() == null) return false;
        if (!explicit && input != null && text.equals(input.lastRemoteClip())) return false;   // don't send back what came from the computer
        if (!explicit && text.equals(lastSentClip)) return false;
        lastSentClip = text;
        // never on the main thread: Android refuses network there — "Share → port2port" crashed and copied text never arrived
        try {
            clipSender.execute(() -> {
                if (!h.sendClipboard(text)) lastSentClip = null;   // not sent → the same text may be tried again
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException stopped) {      // sharing has just been stopped
            return false;
        }
    }

    static boolean shareText(String text, boolean explicit) {
        HostService s = instance;
        return s != null && s.sendText(text, explicit);
    }

    /** Text copied on the phone (Android 10+ can read it only when the app is in the foreground). */
    private void watchClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            clipListener = new ClipboardManager.OnPrimaryClipChangedListener() {
                @Override
                public void onPrimaryClipChanged() {
                    try {
                        ClipData c = cm.getPrimaryClip();
                        if (c != null && c.getItemCount() > 0) {
                            CharSequence t = c.getItemAt(0).coerceToText(HostService.this);
                            if (t != null) sendText(t.toString());
                        }
                    } catch (Exception ignored) {
                    }
                }
            };
            cm.addPrimaryClipChangedListener(clipListener);
        } catch (Exception ignored) {
        }
    }
}
