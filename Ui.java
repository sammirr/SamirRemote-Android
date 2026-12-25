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

/** Same colors and small helpers as the computer app. */
final class Ui {
    // Themeable palette (mutable): set by applyTheme(). Defaults = dark + green.
    static int BG = Color.parseColor("#0d1110");
    static int PANEL = Color.parseColor("#111816");
    static int CARD = Color.parseColor("#141b18");
    static int CARD_HOVER = Color.parseColor("#1a2420");
    static int BORDER = Color.parseColor("#21302a");
    static int ACCENT = Color.parseColor("#2BD67A");
    static int ACCENT_DARK = Color.parseColor("#06261a");     // text on an accent button
    static int ACCENT_LINE = Color.parseColor("#552BD67A");   // semi-transparent accent border
    static int GREEN = Color.parseColor("#2BD67A");
    static int ACCENT_TEXT = ACCENT;                          // accent as TEXT: darker in the light theme (1.9 : 1 couldn't be read)
    static int ORANGE_TEXT = Color.parseColor("#fb8c00");
    static int TILEICON = Color.parseColor("#10201a");
    static final int ORANGE = Color.parseColor("#fb8c00");    // stays fixed (auto-start marker)
    static final int DANGER = Color.parseColor("#c0392b");    // "no", errors: red in every theme and accent (white text on it)
    static final int DANGER_TEXT = Color.parseColor("#ff5a5a");
    static final int LIGHT = Color.parseColor("#e8f2ec");     // text on backgrounds that are dark in every theme
    static int GRAY = Color.parseColor("#5f7469");
    static int TEXT = Color.parseColor("#e8f2ec");
    static int MUTED = Color.parseColor("#8da397");

    // ---- Theme engine ----
    static int themeMode = 0;      // 0 Dark, 1 Dim, 2 Light
    static int accentIndex = 0;    // 0 green, 1 blue, 2 purple, 3 orange, 4 pink, 5 teal

    // per mode: BG, PANEL, CARD, CARD_HOVER, BORDER, TILEICON, TEXT, MUTED, GRAY
    private static final String[][] MODE_PAL = {
        {"#0d1110","#111816","#141b18","#1a2420","#21302a","#10201a","#e8f2ec","#8da397","#718a7d"},
        {"#171b21","#141a20","#20262f","#28303a","#333b45","#1b2a22","#eef2f6","#9aa7b4","#82909d"},
        {"#ecf1f9","#e6ecf5","#ffffff","#e6ecf5","#cfd9e7","#e3ecfd","#0f1b2d","#56657a","#5a687d"},
    };
    // per accent: ACCENT, ACCENT_DARK (text on accent)
    private static final String[][] ACC_PAL = {
        {"#2BD67A","#06261a"}, {"#3B9EFF","#04203b"}, {"#A878FF","#1e0f3b"},
        {"#FB8C00","#3b1e00"}, {"#FF5C8A","#3b0f1d"}, {"#28D3C7","#04302d"},
    };

    // 16.7: the light theme has deeper accents (the same as on the computer) with white text on them: accent, accent as text
    private static final String[][] ACC_LIGHT = {
        {"#157F4B","#0f6b3e"}, {"#1D63E0","#1850b8"}, {"#7345D6","#6036b5"},
        {"#B45309","#934406"}, {"#C72C64","#a8234f"}, {"#0E7A73","#0a645e"},
    };

    /** The light theme: white rounded cards with a soft shadow, line icons, coloured labels. */
    static boolean soft() { return themeMode == 2; }

    /** A soft bluish shadow under a card of the light theme. */
    static <T extends android.view.View> T lift(T v, float dp) {
        if (!soft()) return v;
        v.setElevation(dp(v.getContext(), dp));
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            v.setOutlineSpotShadowColor(0xFF1A2F50);
            v.setOutlineAmbientShadowColor(0xFF1A2F50);
        }
        return v;
    }

    /** An icon of the light theme on its soft tile. */
    static android.widget.ImageView iconTile(Context c, String icon, float dp, int back, int color) {
        android.widget.ImageView v = new android.widget.ImageView(c);
        v.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        v.setImageDrawable(new SoftIcon(c, icon, dp * 0.54f, color));
        v.setBackground(round(c, back, dp * 0.31f));
        v.setLayoutParams(new android.widget.LinearLayout.LayoutParams(dp(c, dp), dp(c, dp)));
        return v;
    }

    static int blend(int a, int b, float k) {
        return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * k), (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * k),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k));
    }

    static final String[] MODE_NAMES_AZ = {"Qaranlıq", "Tünd-boz", "Açıq"};
    static final String[] MODE_NAMES_EN = {"Dark", "Dim", "Light"};
    static int accentCount() { return ACC_PAL.length; }
    static int accentOf(int i) { return Color.parseColor((soft() ? ACC_LIGHT : ACC_PAL)[Math.max(0, Math.min(ACC_PAL.length - 1, i))][0]); }

    static void applyTheme(int mode, int accent) {
        themeMode = Math.max(0, Math.min(MODE_PAL.length - 1, mode));
        accentIndex = Math.max(0, Math.min(ACC_PAL.length - 1, accent));
        String[] m = MODE_PAL[themeMode];
        BG = Color.parseColor(m[0]); PANEL = Color.parseColor(m[1]); CARD = Color.parseColor(m[2]);
        CARD_HOVER = Color.parseColor(m[3]); BORDER = Color.parseColor(m[4]); TILEICON = Color.parseColor(m[5]);
        TEXT = Color.parseColor(m[6]); MUTED = Color.parseColor(m[7]); GRAY = Color.parseColor(m[8]);
        String[] a = ACC_PAL[accentIndex];
        ACCENT = Color.parseColor(a[0]); ACCENT_DARK = Color.parseColor(a[1]);
        ACCENT_TEXT = ACCENT;
        if (soft()) {
            ACCENT = Color.parseColor(ACC_LIGHT[accentIndex][0]); ACCENT_TEXT = Color.parseColor(ACC_LIGHT[accentIndex][1]);
            ACCENT_DARK = Color.WHITE;
            TILEICON = blend(ACCENT, Color.WHITE, 0.875f);
        }
        GREEN = ACCENT;
        ORANGE_TEXT = themeMode == 2 ? Color.parseColor("#8a4b00") : ORANGE;
        ACCENT_LINE = (0x55 << 24) | (ACCENT & 0xFFFFFF);   // accent at ~33% alpha
    }

    /** Load the saved theme and apply it. Call at the top of every Activity's onCreate. */
    static void loadTheme(Context c) {
        applyTheme(HostPrefs.themeMode(c), HostPrefs.themeAccent(c));
        if (c instanceof android.app.Activity) bars((android.app.Activity) c, themeMode == 2, BG);
    }

    /** Android 12+: the system's own start picture (before any code of the app runs) in the colour of the theme, from the next start on. */
    static void startWindow(android.app.Activity a) {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        try {
            a.getSplashScreen().setSplashScreenTheme(themeMode == 2 ? R.style.AppThemeLight : themeMode == 1 ? R.style.AppThemeGrey : R.style.AppTheme);
        } catch (Exception ignored) {
        }
    }

    /** Status bar and navigation bar in the colour of the page; dark icons on a light one (Android 6 / 8 and newer). */
    @SuppressWarnings("deprecation")
    static void bars(android.app.Activity a, boolean light, int color) {
        android.view.Window w = a.getWindow();
        int api = android.os.Build.VERSION.SDK_INT, dark = Color.parseColor("#0d1110");
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(color));
        w.setStatusBarColor(light && api < 23 ? dark : color);
        w.setNavigationBarColor(light && api < 26 ? dark : color);
        android.view.View d = w.getDecorView();
        int f = d.getSystemUiVisibility() & ~(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | (api >= 26 ? android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        if (light) f |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | (api >= 26 ? android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        d.setSystemUiVisibility(f);
    }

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

    /** Bordered card: background + 1dp line. */
    static GradientDrawable card(Context c, int color, float radiusDp, int stroke) {
        GradientDrawable g = round(c, color, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    /** "Samir" white + "Beam" green title. */
    static CharSequence brand() {
        android.text.SpannableString s = new android.text.SpannableString("SamirBeam");
        s.setSpan(new android.text.style.ForegroundColorSpan(ACCENT_TEXT), 5, 9, 0);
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
        b.setTextColor(color == DANGER ? Color.WHITE : color == ACCENT ? ACCENT_DARK : TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(soft() && color != ACCENT && color != DANGER ? 0x1A1A2F50 : 0x33ffffff),
                color == ACCENT || color == DANGER ? round(c, color, soft() ? 13 : 10) : card(c, color, soft() ? 13 : 10, BORDER), null));
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** Pop-up windows follow the theme too (in "Light" the text was dark on dark gray). */
    static int dialogTheme() {
        return themeMode == 2 ? R.style.DlgLight : themeMode == 1 ? R.style.DlgGrey : R.style.DlgBlack;
    }

    /** Check boxes and radio buttons: visible on light and dark windows. */
    static <T extends android.widget.CompoundButton> T tint(T b) {
        b.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACCENT_TEXT, MUTED}));
        return b;
    }

    static EditText input(Context c, String hint) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(GRAY);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setBackground(soft() ? card(c, CARD, 13, 0xFF9FB0C8) : card(c, CARD, 10, BORDER));
        e.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        return e;
    }
}
