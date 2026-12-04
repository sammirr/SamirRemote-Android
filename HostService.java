package az.samir.remote;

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

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScreenCapture capture;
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
        if (running) return;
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
            if (mp == null) throw new IllegalStateException("ekran icazəsi alınmadı");
            projection = mp;
            capture = new ScreenCapture(this, mp);
            capture.start(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    main.post(() -> stopSelf());      // istifadəçi sistemdən dayandırdı
                }
            });
            input = new PhoneInput(this);
            host = new PhoneHost(capture, input, this, HostPrefs.storage(this), () -> HostPrefs.auth(this),
                    deviceName(this), Proto.DEFAULT_PORT);
            input.setClipboardSink(this::sendText);
            host.start();
            if (AudioCapture.supported()) audio = new AudioCapture(mp, pkt -> {
                PhoneHost hh = host;
                if (hh != null) hh.sendAudio(pkt);
            });
            watchClipboard();
            instance = this;
            running = true;
            lastError = null;
        } catch (Exception e) {
            lastError = "Başlatmaq olmadı: " + e.getMessage();
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        activeClient = null;
        audioActive = false;
        applyLocalMute();                                  // 6.4: səsi geri qaytar
        answer(askId, false);
        if (audio != null) audio.stop();
        if (clipListener != null) {
            try {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).removePrimaryClipChangedListener(clipListener);
            } catch (Exception ignored) {
            }
        }
        if (host != null) host.stop();
        if (capture != null) capture.stop();
        if (input != null) {
            input.sessionAwake(false);                  // xidmət dayananda ekranı mütləq normala qaytar
            input.quit();
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.cancel(NOTIF_ASK);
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
        PhoneInput in = input;
        if (in != null) in.sessionAwake(true);          // 5.4: qoşulan kimi ekran sönməsin
        Fx.play(this, Fx.INCOMING);                     // 5.6: kimsə bu telefona qoşuldu — səs
        main.post(() -> updateRun(name));
    }

    @Override
    public void sessionEnded(String name) {
        activeClient = null;
        PhoneInput in = input;
        if (in != null) in.sessionAwake(false);         // 5.4: bağlantı kəsildi — normal sönmə vaxtına qayıt
        audioActive = false;
        main.post(this::applyLocalMute);                // 6.4: telefonun səsini geri qaytar
        Fx.play(this, Fx.BYE);                          // 5.6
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
        applyLocalMute();                                  // 6.4
    }

    // ------------------------------------------------------------ 6.4: səs yalnız kompüterdə
    // Android "səs ötürmə" (AudioPlaybackCapture) telefonun dinamikini özü söndürmür — TikTok və s. həm telefonda,
    // həm kompüterdə səslənirdi. Ötürmə gedəndə media səsini telefonda "mute" edirik (ötürülən səsə təsir etmir),
    // ötürmə dayananda / bağlantı bitəndə əvvəlki vəziyyətə qaytarırıq.
    private boolean mutedByUs;

    @Override
    public void audioMute(boolean mute) {
        HostPrefs.setMuteLocal(this, mute);
        main.post(this::applyLocalMute);
    }

    private void applyLocalMute() {
        boolean want = audioActive && activeClient != null && HostPrefs.muteLocal(this);
        if (want == mutedByUs) return;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null || Build.VERSION.SDK_INT < 23) return;
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    want ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE, 0);
            mutedByUs = want;
        } catch (Exception ignored) {
        }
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

    // ------------------------------------------------------------ 6.4: sistem paneli kompüterdə görünsün
    private volatile boolean overlayHiddenNow;

    // 6.7: panel paylaşımda görünürmü? Görünürsə adi sürətli axın (30 kadr/san) qalır,
    // yalnız gizlədən telefonlarda (vivo, Xiaomi…) ekran şəklinə (~3 kadr/san) keçilir.
    private static final int PANEL_UNKNOWN = 0, PANEL_PROJ = 1, PANEL_SHOT = 2;
    private int panelDecision = PANEL_UNKNOWN;
    private boolean panelWasOpen;
    private long panelOpenedAt;
    private int panelOpens;
    private final long[] vbT = new long[64];            // son H.264 çıxışları: vaxt / bayt (halqa)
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

    /** [from, to) aralığında saniyəyə düşən H.264 baytı. */
    private double videoRate(long from, long to) {
        long sum = 0;
        synchronized (vbT) {
            for (int i = 0; i < vbT.length; i++) if (vbT[i] >= from && vbT[i] < to) sum += vbN[i];
        }
        return sum * 1000.0 / Math.max(1, to - from);
    }

    /** Ekran şəkli ilə paylaşım kadrını müqayisə et (48×96 boz). Çox fərqlidirsə — paylaşım paneli gizlədir. */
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
            if (n >= 2) HostPrefs.setPanelMode(this, 1);   // iki dəfə görünübsə — bu telefon göstərir
        }
    }

    @Override
    public PhoneHost.Img overlayFrame(int tw, int th) {
        RemoteInputService s = RemoteInputService.instance;
        if (Build.VERSION.SDK_INT < 30) {                  // ekran şəkli yoxdur — paylaşım nə göstərirsə o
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
        if (!panelWasOpen) {                               // panel indicə açıldı
            panelWasOpen = true;
            panelOpenedAt = now;
            int mode = HostPrefs.panelMode(this);
            panelOpens++;
            if (mode == 1 && panelOpens % 5 == 0) mode = 0;    // arabir yenidən yoxla (yanlış yadda qalmasın)
            panelDecision = mode == 1 ? PANEL_PROJ : mode == 2 ? PANEL_SHOT : PANEL_UNKNOWN;
        }
        if (panelDecision == PANEL_PROJ) {                 // paylaşım paneli göstərir — sürətli axın
            overlayHiddenNow = false;
            return null;
        }
        if (panelDecision == PANEL_UNKNOWN) {
            if (now - panelOpenedAt < 450) return null;  // panel açılma animasiyası bitsin
            boolean h264 = now - lastVideoOut < 2000;
            if (h264) {
                // H.264: panel açılanda paylaşım dəyişdimi? (əvvəlki 1 san ilə müqayisə)
                double before = videoRate(panelOpenedAt - 1200, panelOpenedAt - 100);
                double after = videoRate(panelOpenedAt + 50, panelOpenedAt + 450);
                boolean visible = after > 60_000 && after > before * 3 + 20_000;
                panelDecision = visible ? PANEL_PROJ : PANEL_SHOT;   // şübhədə — ekran şəkli (təhlükəsiz)
                if (visible) rememberPanel(false);
            } else {
                android.graphics.Bitmap shot = s.freshShot();
                if (shot != null && s.shotAt < panelOpenedAt + 400) shot = null;   // animasiya zamanı çəkilib — gözlə
                if (shot == null) {
                    if (now - panelOpenedAt > 2500) panelDecision = PANEL_SHOT;   // şəkil gəlmir — sonra baxarıq
                    else return null;
                } else {
                    PhoneHost.Img proj = capture != null ? capture.scaled(48, 96) : null;
                    if (proj == null) {
                        panelDecision = PANEL_SHOT;
                    } else {
                        int d;
                        try {
                            d = lumaDiff(shot, proj);
                        } finally {
                            proj.release();
                        }
                        boolean hidden = d > 28;
                        panelDecision = hidden ? PANEL_SHOT : PANEL_PROJ;
                        rememberPanel(hidden);
                    }
                }
            }
            if (panelDecision == PANEL_PROJ) {
                overlayHiddenNow = false;
                return null;
            }
        }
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
