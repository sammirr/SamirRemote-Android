package nxy.io.port2port;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** "Share → port2port": sends text to the clipboard of the controlling computer. */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Ui.loadTheme(this);
        Intent i = getIntent();
        CharSequence t = i != null ? i.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        String msg;
        if (t == null || t.length() == 0) msg = L.t("Göndəriləcək mətn yoxdur", "No text to send");
        else if (HostService.shareText(t.toString(), true)) msg = L.t("Mətn qarşı cihaza göndərildi — orada yapışdır (Ctrl+V)", "Text sent to the other device — paste it there (Ctrl+V)");
        else msg = L.t("Kompüter bu telefona qoşulu deyil", "No computer is connected to this phone");
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
