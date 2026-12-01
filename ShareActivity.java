package az.samir.remote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** "Paylaş → SamirBeam": mətni idarə edən kompüterin panosuna göndərir. */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = getIntent();
        CharSequence t = i != null ? i.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        String msg;
        if (t == null || t.length() == 0) msg = "Göndəriləcək mətn yoxdur";
        else if (HostService.shareText(t.toString())) msg = "Mətn kompüterə göndərildi — orada Ctrl+V bas";
        else msg = "Kompüter bu telefona qoşulu deyil";
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
