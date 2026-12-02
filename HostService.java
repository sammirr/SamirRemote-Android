package az.samir.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.os.PowerManager;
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
 * "Bu telefonu paylaş": ekranı tutur, 5900 portunda qoşulmaları gözləyir.
 * Hər qoşulmada bildirişdə "İcazə ver / Rədd et" soruşulur.
 * İşləyərkən bildiriş həmişə görünür (gizli işləmir).
 */
public class HostService extends Service implements PhoneHost.Callbacks {
    static final String ACT_START = "start", ACT_STOP = "stop", ACT_KICK = "kick",
            ACT_ALLOW = "allow", ACT_DENY = "deny";
    private static final String CH_RUN = "host_run", CH_ASK = "host_ask";
    private static final int NOTIF_RUN = 1, NOTIF_ASK = 2, NOTIF_FILES = 3;

    static volatile boolean running;
    static volatile String activeClient;
    static volatile String lastError;
    static volatile int pendingAskId = -1;
    static volatile HostService instance;
    static volatile boolean audioActive;
    static volatile boolean paused;          // 5.4: telefon kilidləndi → paylaşım dayandı, server gözləyir
    private static final int NOTIF_PAUSED = 4;
    static final String EXTRA_RESUME = "resume_share";

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScreenCapture capture;
    private final ScreenProxy screen = new ScreenProxy();
    private BroadcastReceiver unlockReceiver;
    private PhoneInput input;
    private PhoneHost host;
    private AudioCapture audio;
    private MediaProjection projection;
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;
    private String lastSentClip;

    private final Object askLock = new Object();
    private CountDownLatch askLatch;
    private volatile boolean askResult;
    private int askId;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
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
                answer(intent.getIntExtra("id", -1), ACT_ALLOW.equals(act));
                break;
            default:
                if (!running) stopSelf();
        }
        return START_NOT_STICKY;
    }

    // ------------------------------------------------------------ başlat / dayandır
    @SuppressWarnings("deprecation")
    private void startSharing(Intent intent) {
        if (running) {
            if (paused) resumeSharing(intent);           // 5.4: kiliddən sonra yeni icazə gəldi
            return;
        }
        channels();
        Notification n = runNotification(null);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_RUN, n);
        }
        try {
            attachProjection(intent);
            input = new PhoneInput(this);
            host = new PhoneHost(screen, input, this, HostPrefs.storage(this), () -> HostPrefs.auth(this),
                    deviceName(this), Proto.DEFAULT_PORT);
            input.setClipboardSink(this::sendText);
            host.start();
            watchClipboard();
            watchUnlock();
            instance = this;
            running = true;
            paused = false;
            lastError = null;
        } catch (Exception e) {
            lastError = "Başlatmaq olmadı: " + e.getMessage();
            stopSelf();
        }
    }

    /** Ekran icazəsindən MediaProjection, ekran tutma və səsi qurur (ilk başlanğıcda və kiliddən sonra). */
    private void attachProjection(Intent intent) {
        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        MediaProjection mp = mpm.getMediaProjection(code, data);
        if (mp == null) throw new IllegalStateException("ekran icazəsi alınmadı");
        projection = mp;
        ScreenCapture c = new ScreenCapture(this, mp);
        c.start(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(() -> onProjectionStopped(c));
            }
        });
        capture = c;
        screen.target = c;
        if (AudioCapture.supported()) audio = new AudioCapture(mp, pkt -> {
            PhoneHost hh = host;
            if (hh != null) hh.sendAudio(pkt);
        });
    }

    /** Sistem ekran paylaşımını dayandırdı. 5.1–5.3: bütün xidmət sönürdü → PC heç vaxt qoşula bilmirdi.
     *  5.4: telefon kilidlənibsə server işləyir, kilid açılanda paylaşım yenidən istənir. */
    private void onProjectionStopped(ScreenCapture which) {
        if (!running || which != capture) return;        // köhnə (artıq əvəzlənmiş) paylaşımın siqnalı
        if (!deviceLocked()) {                           // istifadəçi özü dayandırdı (status-bar düyməsi)
            stopSelf();
            return;
        }
        pauseSharing();
    }

    private boolean deviceLocked() {
        try {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            PowerManager pm = getSystemService(PowerManager.class);
            return (km != null && km.isKeyguardLocked()) || (pm != null && !pm.isInteractive());
        } catch (Exception e) {
            return true;
        }
    }

    private void pauseSharing() {
        paused = true;
        if (host != null) host.setPaused("Telefon kilidləndi — Android ekran paylaşımını dayandırdı. "
                + "Telefonun kilidini aç və çıxan pəncərədə \"Başla\" bas — avtomatik qoşulacaq.");
        releaseProjection();
        getSystemService(NotificationManager.class).notify(NOTIF_PAUSED, pausedNotification());
        updateRun(null);
    }

    private void releaseProjection() {
        screen.target = null;
        if (audio != null) {
            try {
                audio.stop();
            } catch (Exception ignored) {
            }
            audio = null;
        }
        if (capture != null) {
            try {
                capture.stop();
            } catch (Exception ignored) {
            }
            capture = null;
        }
        projection = null;
    }

    @SuppressWarnings("deprecation")
    private void resumeSharing(Intent intent) {
        try {
            // Android 14+: yeni icazədən əvvəl xidmət yenidən "mediaProjection" ön plan xidməti kimi elan olunur
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_RUN, runNotification(activeClient), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            }
            attachProjection(intent);
            paused = false;
            if (host != null) host.setPaused(null);
            getSystemService(NotificationManager.class).cancel(NOTIF_PAUSED);
            updateRun(activeClient);
            lastError = null;
        } catch (Exception e) {
            lastError = "Bərpa olmadı: " + e.getMessage();
        }
    }

    /** Kilid açılanda "Başla" pəncərəsini özü göstər (Android icazəni hər dəfə istifadəçidən istəyir). */
    private void watchUnlock() {
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (paused && running) main.postDelayed(HostService.this::openResume, 400);
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlockReceiver, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(unlockReceiver, f);
        } catch (Exception ignored) {
            unlockReceiver = null;
        }
    }

    private void openResume() {
        if (!paused) return;
        try {
            startActivity(resumeIntent());               // "digər tətbiqlərin üstündə" icazəsi varsa birbaşa açılır
        } catch (Exception ignored) {
        }
        getSystemService(NotificationManager.class).notify(NOTIF_PAUSED, pausedNotification());
    }

    private Intent resumeIntent() {
        return new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_RESUME, true);
    }

    private Notification pausedNotification() {
        PendingIntent pi = PendingIntent.getActivity(this, 77, resumeIntent(),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return builder(CH_ASK)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("SamirBeam — paylaşım dayandı (telefon kilidləndi)")
                .setContentText("Davam etmək üçün toxun və \"Başla\" bas")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
    }

    /** PhoneHost-a verilən ekran — kiliddən sonra yeni ScreenCapture ilə əvəzlənir. */
    static final class ScreenProxy implements PhoneHost.Screen {
        volatile ScreenCapture target;

        @Override
        public int[] size() {
            ScreenCapture c = target;
            return c == null ? null : c.size();
        }

        @Override
        public long version() {
            ScreenCapture c = target;
            return c == null ? 0 : c.version();
        }

        @Override
        public PhoneHost.Img scaled(int w, int h) {
            ScreenCapture c = target;
            return c == null ? null : c.scaled(w, h);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        activeClient = null;
        audioActive = false;
        answer(askId, false);
        if (audio != null) audio.stop();
        if (clipListener != null) {
            try {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).removePrimaryClipChangedListener(clipListener);
            } catch (Exception ignored) {
            }
        }
        paused = false;
        if (unlockReceiver != null) {
            try {
                unregisterReceiver(unlockReceiver);
            } catch (Exception ignored) {
            }
        }
        if (host != null) host.stop();
        if (capture != null) capture.stop();
        if (input != null) input.quit();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.cancel(NOTIF_ASK);
        nm.cancel(NOTIF_PAUSED);
        super.onDestroy();
    }

    static String deviceName(Context c) {
        String n = null;
        try {
            if (Build.VERSION.SDK_INT >= 25) n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        } catch (Exception ignored) {
        }
        if (n == null || n.trim().isEmpty()) n = Build.MANUFACTURER + " " + Build.MODEL;
        return n;
    }

    // ------------------------------------------------------------ bildirişlər
    private void channels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel run = new NotificationChannel(CH_RUN, "Paylaşım", NotificationManager.IMPORTANCE_LOW);
        run.setDescription("Telefon uzaqdan girişə açıq olanda görünür");
        nm.createNotificationChannel(run);
        NotificationChannel ask = new NotificationChannel(CH_ASK, "Qoşulma sorğuları", NotificationManager.IMPORTANCE_HIGH);
        ask.setDescription("Kimsə qoşulmaq istəyəndə \"İcazə ver\" soruşulur");
        ask.enableVibration(true);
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
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setContentIntent(openApp());
        if (client == null) {
            b.setContentTitle("SamirBeam — uzaqdan girişə açıqdır")
                    .setContentText("Qoşulmaq istəyən olsa, icazə soruşulacaq")
                    .addAction(new Notification.Action.Builder(null, "Dayandır", act(ACT_STOP, 0)).build());
        } else {
            b.setContentTitle("⚠ " + client + " bu telefonu idarə edir")
                    .setContentText("Dayandırmaq üçün \"Bağlantını kəs\" bas")
                    .addAction(new Notification.Action.Builder(null, "Bağlantını kəs", act(ACT_KICK, 0)).build())
                    .addAction(new Notification.Action.Builder(null, "Paylaşımı dayandır", act(ACT_STOP, 0)).build());
        }
        return b.build();
    }

    private void updateRun(String client) {
        if (!running) return;
        getSystemService(NotificationManager.class).notify(NOTIF_RUN, runNotification(client));
    }

    // ------------------------------------------------------------ PhoneHost.Callbacks
    @SuppressWarnings("deprecation")
    @Override
    public boolean askApproval(String name, String ip) {
        CountDownLatch latch;
        int id;
        synchronized (askLock) {
            id = ++askId;
            latch = askLatch = new CountDownLatch(1);
            askResult = false;
        }
        pendingAskId = id;
        String note = RemoteInputService.isEnabled(this) ? ""
                : "\n(Əlçatımlılıq bağlıdır — yalnız ekranı görə biləcək, idarə edə bilməyəcək)";
        // Ekran paylaşılarkən Samsung/Android bildirişin düymələrini gizlədir —
        // ona görə ekranın ortasında böyük "İcazə ver" pəncərəsi açırıq.
        Intent ask = new Intent(this, ApproveActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("id", id).putExtra("name", name).putExtra("ip", ip)
                .putExtra("until", System.currentTimeMillis() + 30_000);
        PendingIntent askPi = PendingIntent.getActivity(this, 100 + id, ask,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            startActivity(ask);          // Əlçatımlılıq açıqdırsa arxa fondan da açılır
        } catch (Exception ignored) {
        }

        Notification.Builder nb = builder(CH_ASK);
        if (Build.VERSION.SDK_INT >= 26) nb.setTimeoutAfter(30_000);
        Notification n = nb
                .setContentIntent(askPi)
                .setFullScreenIntent(askPi, true)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(name + " qoşulmaq istəyir")
                .setContentText(ip + " — icazə versən, bu telefonu görüb idarə edəcək")
                .setStyle(new Notification.BigTextStyle().bigText(
                        name + " (" + ip + ") bu telefonu görmək və idarə etmək istəyir. 30 saniyə ərzində cavab ver." + note))
                .setPriority(Notification.PRIORITY_MAX)
                .setCategory(Notification.CATEGORY_CALL)
                .setAutoCancel(false)
                .addAction(new Notification.Action.Builder(null, "✓ İcazə ver", act(ACT_ALLOW, id)).build())
                .addAction(new Notification.Action.Builder(null, "✕ Rədd et", act(ACT_DENY, id)).build())
                .setDeleteIntent(act(ACT_DENY, id))
                .build();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTIF_ASK, n);
        boolean ok;
        try {
            ok = latch.await(30, TimeUnit.SECONDS) && askResult;
        } catch (InterruptedException e) {
            ok = false;
        }
        nm.cancel(NOTIF_ASK);
        pendingAskId = -1;
        return ok;
    }

    private void answer(int id, boolean allow) {
        synchronized (askLock) {
            if (id != askId || askLatch == null) return;
            askResult = allow;
            askLatch.countDown();
            askLatch = null;
        }
    }

    @Override
    public void sessionStarted(String name, String ip) {
        activeClient = name;
        if (input != null) input.keepAwake();           // 5.4: idarə vaxtı ekran sönüb kilidlənməsin
        main.postDelayed(keepAwakeTick, 30 * 60 * 1000L);
        main.post(() -> updateRun(name));
    }

    private final Runnable keepAwakeTick = new Runnable() {
        @Override
        public void run() {
            if (activeClient != null && input != null) {
                input.keepAwake();
                main.postDelayed(this, 30 * 60 * 1000L);
            }
        }
    };

    @Override
    public void sessionEnded(String name) {
        main.removeCallbacks(keepAwakeTick);
        activeClient = null;
        main.post(() -> updateRun(null));
    }

    @Override
    public void log(String msg) {
    }

    @Override
    public void audioWanted(boolean on) {
        AudioCapture a = audio;
        if (a == null) return;
        boolean allowed = HostPrefs.audioEnabled(this)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (on && allowed) a.start();
        else a.stop();
        audioActive = on && allowed;
    }

    @Override
    public void filesReceived(List<String> paths, int count, List<String> errors) {
        try {
            MediaScannerConnection.scanFile(this, paths.toArray(new String[0]), null, null);
        } catch (Exception ignored) {
        }
        main.post(() -> {
            String text = count + " fayl qəbul edildi → Download/SamirRemote"
                    + (errors.isEmpty() ? "" : "  (" + errors.size() + " xəta)");
            Notification n = builder(CH_RUN)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Fayllar gəldi")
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

    @Override
    public boolean tlsRequired() {
        return HostPrefs.tlsRequired(this);
    }

    @Override
    public PhoneHost.VideoSource createVideoSource() {
        if (projection == null || !HostPrefs.h264Enabled(this) || Build.VERSION.SDK_INT < 21) return null;
        try {
            return new VideoEncoder(this, projection, capture);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ telefon → kompüter mətn
    /** Mətni idarə edən kompüterə göndərir (Ctrl+C, "Paylaş", tətbiqə qayıdanda). */
    boolean sendText(String text) {
        PhoneHost h = host;
        if (h == null || text == null || text.isEmpty()) return false;
        if (input != null && text.equals(input.lastRemoteClip())) return false;   // kompüterdən gələni geri göndərmə
        if (text.equals(lastSentClip)) return false;
        lastSentClip = text;
        return h.sendClipboard(text);
    }

    static boolean shareText(String text) {
        HostService s = instance;
        return s != null && s.host != null && s.host.activeName() != null && s.sendText(text);
    }

    /** Telefonda kopyalanan mətn (Android 10+ yalnız tətbiq önə çıxanda oxuya bilir). */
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
