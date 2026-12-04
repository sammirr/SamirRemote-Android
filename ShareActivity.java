package az.samir.remote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** "Share → SamirBeam": sends text to the clipboard of the controlling computer. */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.load(this);
        Intent i = getIntent();
        CharSequence t = i != null ? i.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        String msg;
        if (t == null || t.length() == 0) msg = L.t("Göndəriləcək mətn yoxdur", "No text to send");
        else if (HostService.shareText(t.toString())) msg = L.t("Mətn kompüterə göndərildi — orada Ctrl+V bas", "Text sent to the computer — press Ctrl+V there");
        else msg = L.t("Kompüter bu telefona qoşulu deyil", "No computer is connected to this phone");
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
