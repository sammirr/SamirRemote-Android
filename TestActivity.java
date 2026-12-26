package az.samir.remote;
import android.app.Activity; import android.content.*; import android.os.Bundle; import java.util.*;
/** Only on the test branch. */
public class TestActivity extends Activity {
    static boolean broken, slow;
    protected void onCreate(Bundle b) { super.onCreate(b); run(getIntent()); }
    protected void onNewIntent(Intent i) { run(i); }
    void run(Intent i) {
        String open = i.getStringExtra("open"); if (open == null) open = "viewer";
        if (open.equals("stop")) { Pointer.stop(); OverlayGuide.stop(this); finish(); return; }
        if (open.equals("stophost")) { stopService(new Intent(this, HostService.class)); finish(); return; }
        VideoEncoder.allowSoftware = i.getBooleanExtra("soft", false); if (i.getBooleanExtra("soft", false)) { Context app = getApplicationContext(); Thread w = new Thread(() -> { int last = 0; android.graphics.Point p = new android.graphics.Point(); while (true) { ((android.view.WindowManager) app.getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealSize(p); if (p.x != last) { last = p.x; android.util.Log.i("SBTEST", "REAL " + System.currentTimeMillis() + " " + p.x); } try { Thread.sleep(10); } catch (InterruptedException e) { return; } } }); w.setDaemon(true); w.start(); } String l = i.getStringExtra("lang"); HostPrefs.setLang(this, l == null ? "az" : l); L.load(this); HostPrefs.setThemeMode(this, i.getIntExtra("mode", 0)); HostPrefs.setThemeAccent(this, i.getIntExtra("acc", 0)); Ui.loadTheme(this);
        SharedPreferences.Editor e = Prefs.app(this).edit().putBoolean("wizard_auto", false).putBoolean("tp_hint", true);
        if (i.getBooleanExtra("reset", false)) e.remove("dock_pc").remove("dock_phone").remove("dock_hidden").remove("dock_hint").remove("touchpad"); e.commit();
        Fx.save(this, !open.equals("viewer"), i.getBooleanExtra("anim", true), 70); broken = i.getBooleanExtra("broken", false); slow = i.getBooleanExtra("slow", false);
        switch (open) {
            case "none": finish(); return;
            case "main": startActivity(new Intent(this, MainActivity.class)); finish(); return;
            case "setup": startActivity(new Intent(this, SetupActivity.class)); finish(); return;
            case "guide": startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); OverlayGuide.start(this); finish(); return;
            case "pointer": {
                String p = i.getStringExtra("page"); List<String> w = new ArrayList<>(); Intent s; android.net.Uri me = android.net.Uri.parse("package:" + getPackageName());
                if (p.equals("acc")) s = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                else if (p.equals("apps")) s = new Intent(android.provider.Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS);
                else if (p.equals("info")) { s = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, me); w = PhoneSkin.overlayWords(this); }
                else { s = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()); w = PhoneSkin.notificationWords(this); }
                startActivity(s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)); boolean ok = Pointer.start(this, w, L.t("açarı aç", "turn on"), () -> false, null); android.util.Log.i("SBTEST", "pointer " + ok); finish(); return;
            }
        }
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("t", "Salam 123"));
        startActivity(new Intent(this, ViewerActivity.class).putExtra("host", i.getStringExtra("host") == null ? "10.0.2.2" : i.getStringExtra("host")).putExtra("port", i.getIntExtra("port", 56031)).putExtra("type", i.getIntExtra("port", 0) == 56032 ? 1 : 0)); finish();
    }
}
