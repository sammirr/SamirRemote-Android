package az.samir.remote;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/** Kompüter proqramı ilə eyni rənglər və kiçik köməkçilər. */
final class Ui {
    static final int BG = Color.parseColor("#17181d");
    static final int PANEL = Color.parseColor("#202229");
    static final int CARD = Color.parseColor("#292c34");
    static final int CARD_HOVER = Color.parseColor("#333743");
    static final int BORDER = Color.parseColor("#363a45");
    static final int ACCENT = Color.parseColor("#2BD67A");
    static final int GREEN = Color.parseColor("#43a047");
    static final int TILEICON = Color.parseColor("#20352A");   // D2 ikon dairəsi (tünd yaşıl)
    static final int ORANGE = Color.parseColor("#fb8c00");
    static final int GRAY = Color.parseColor("#6b7280");
    static final int TEXT = Color.parseColor("#eceff4");
    static final int MUTED = Color.parseColor("#9aa0ab");

    private Ui() {}

    static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static Button button(Context c, String s, int color) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), round(c, color, 8), null));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    static EditText input(Context c, String hint) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(GRAY);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setBackground(round(c, CARD, 8));
        e.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        return e;
    }
}
