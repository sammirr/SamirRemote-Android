package nxy.io.port2port;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Google Play's "prominent disclosure": what the Accessibility service sees and does, before Settings is opened. Nothing else is on
 *  this screen, and only a tap on "I agree" counts as a yes ("Back" doesn't). */
final class Consent {
    private Consent() {}

    static boolean given(Context c) {
        return Prefs.app(c).getInt("acc_consent", 0) >= 1;
    }

    static void ask(Activity a, Runnable yes) {
        Dialog d = new Dialog(a, android.R.style.Theme_Material_NoActionBar);
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);
        page.setFitsSystemWindows(true);
        int p = Ui.dp(a, 24);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, p, p, p);
        TextView title = Ui.text(a, L.t("Əlçatımlılıq xidməti nə üçün lazımdır?", "Why does port2port need the Accessibility service?"), 22, Ui.TEXT, true);
        title.setPadding(0, 0, 0, Ui.dp(a, 16));
        box.addView(title);
        TextView t = Ui.text(a, L.t(
                "port2port Android-in Əlçatımlılıq xidmətindən (AccessibilityService API) istifadə edir ki, icazə verdiyin kompüter və ya telefon bu telefonu uzaqdan idarə edə bilsin.\n\n"
                + "Xidmət nə edir:\n• qarşı tərəfin toxunma, sürüşdürmə və yazılarını bu telefonda yerinə yetirir\n• Geri, Ana ekran və Son tətbiqlər düymələrini basır\n\n"
                + "Xidmət nəyi görür:\n• ekranda olanları: açıq pəncərələri, düymələri və mətnləri\n\n"
                + "Bu məlumat hara gedir:\n• ekranın görüntüsü yalnız icazə verdiyin cihaza, şifrələnmiş göndərilir\n• nə port2port, nə də başqa şirkət onu toplayır və ya saxlayır\n\n"
                + "İdarə yalnız \"Uzaqdan giriş\" açıq olanda və qarşı cihaz sənin təyin etdiyin qayda ilə qoşulanda işləyir. İcazəni istədiyin vaxt telefonun ayarlarında söndürə bilərsən.",
                "port2port uses Android's Accessibility service (AccessibilityService API) so that a computer or phone you allow can control this phone remotely.\n\n"
                + "What the service does:\n• carries out the other side's taps, swipes and typing on this phone\n• presses Back, Home and Recent apps\n\n"
                + "What the service sees:\n• what is on the screen: open windows, buttons and texts\n\n"
                + "Where this goes:\n• the picture of the screen is sent, encrypted, only to the device you allowed\n• neither port2port nor any other company collects or stores it\n\n"
                + "Control works only while \"Remote access\" is on and the other device connects by the rule you set. You can turn the permission off in the phone's settings at any time."), 15, Ui.TEXT, false);
        t.setLineSpacing(0, 1.15f);
        box.addView(t);
        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(p, Ui.dp(a, 10), p, Ui.dp(a, 16));
        Button ok = Ui.button(a, L.t("Razıyam", "I agree"), Ui.ACCENT);
        ok.setOnClickListener(v -> {
            Prefs.app(a).edit().putInt("acc_consent", 1).apply();
            d.dismiss();
            yes.run();
        });
        row.addView(ok, new LinearLayout.LayoutParams(-1, Ui.dp(a, 54)));
        Button no = Ui.button(a, L.t("İndi yox", "Not now"), Ui.CARD_HOVER);
        no.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, Ui.dp(a, 50));
        nl.topMargin = Ui.dp(a, 8);
        row.addView(no, nl);
        page.addView(row);
        d.setContentView(page);
        d.show();
    }
}
