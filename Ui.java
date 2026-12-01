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
    // Tünd + neon yaşıl tema (PC proqramı ilə eyni)
    static final int BG = Color.parseColor("#0d1110");
    static final int PANEL = Color.parseColor("#111816");
    static final int CARD = Color.parseColor("#141b18");
    static final int CARD_HOVER = Color.parseColor("#1a2420");
    static final int BORDER = Color.parseColor("#21302a");
    static final int ACCENT = Color.parseColor("#2BD67A");
    static final int ACCENT_DARK = Color.parseColor("#06261a");     // yaşıl düymə üstündə yazı
    static final int ACCENT_LINE = Color.parseColor("#552BD67A");   // yarımşəffaf yaşıl çərçivə
    static final int GREEN = Color.parseColor("#1f9d5c");
    static final int TILEICON = Color.parseColor("#10201a");
    static final int ORANGE = Color.parseColor("#fb8c00");
    static final int GRAY = Color.parseColor("#5f7469");
    static final int TEXT = Color.parseColor("#e8f2ec");
    static final int MUTED = Color.parseColor("#8da397");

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

    /** Çərçivəli kart: fon + 1dp xətt. */
    static GradientDrawable card(Context c, int color, float radiusDp, int stroke) {
        GradientDrawable g = round(c, color, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    /** "Samir" ağ + "Beam" yaşıl başlıq. */
    static CharSequence brand() {
        android.text.SpannableString s = new android.text.SpannableString("SamirBeam");
        s.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 5, 9, 0);
        return s;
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
        b.setTextColor(color == ACCENT ? ACCENT_DARK : TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                color == ACCENT ? round(c, color, 12) : card(c, color, 12, BORDER), null));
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
        e.setBackground(card(c, CARD, 12, BORDER));
        e.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        return e;
    }
}
