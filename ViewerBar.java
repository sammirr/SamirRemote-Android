package az.samir.remote;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 16.9: the controls of the remote screen: one bar with five buttons that are always all in sight, everything else behind "More", the
 * computer keys as a small keyboard, the device's name with the delay and a red cross at the top. (Before: long rows of buttons that had
 * to be scrolled sideways.) Upright the bar lies at the bottom, sideways it is a column on the right, so the picture keeps its height.
 * What the buttons do is in ViewerActivity; nothing here takes the focus — that belongs to the picture (keyboard).
 */
final class ViewerBar {
    private static final String[] PC = {"tp", "kb", "keys", "text", "more"}, PHONE = {"back", "home", "recents", "kb", "more"};

    private final ViewerActivity a;
    private final LinearLayout root;                     // the picture and, for a computer, the bar beside it
    private final FrameLayout stage, outer;
    private final LinearLayout bars;                     // key panel + bar
    private final FrameLayout top;                       // upright: name and cross over the picture
    private final LinearLayout info;                     // details and warnings
    private final LinearLayout details;
    private final TextView warning;
    private final List<TextView> mods = new ArrayList<>();
    private LinearLayout items;                          // the five buttons
    private final List<LinearLayout> buttons = new ArrayList<>();
    private LinearLayout panel;                          // the keys, null = closed
    private View scrim, sheet;
    private View pill;
    private ImageView hider;                             // 17.0, phone: the round button beside the cross that closes and opens the bar
    private TextView pillName, pillMs, pillDot;

    private boolean phone, land, shown, hidden, keyboard, detailsOpen;
    private int tab, dotColor = Ui.GRAY;
    private String name = "", ms = "", warnText = "", warnClosed = "";
    private String[] values = {"—", "—", "—", "—", "—"};

    ViewerBar(ViewerActivity a, LinearLayout root, FrameLayout stage, FrameLayout outer) {
        this.a = a;
        this.root = root;
        this.stage = stage;
        this.outer = outer;
        bars = new LinearLayout(a);
        top = new FrameLayout(a);
        stage.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        details = new LinearLayout(a);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setBackground(box(18));
        details.setPadding(dp(16), dp(8), dp(16), dp(8));
        details.setVisibility(View.GONE);
        details.setOnClickListener(v -> toggleDetails());
        info.addView(details, new LinearLayout.LayoutParams(dp(210), -2));
        warning = label("", 12.5f, Ui.ORANGE_TEXT);
        warning.setSingleLine(false);
        warning.setBackground(box(14));
        warning.setPadding(dp(13), dp(9), dp(13), dp(9));
        warning.setVisibility(View.GONE);
        warning.setOnClickListener(v -> {                 // read → away, until something else is wrong
            warnClosed = warnText;
            showWarning();
        });
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
        wl.topMargin = dp(6);
        info.addView(warning, wl);
        stage.addView(info);

        hidden = prefs().getBoolean("dock_hidden", false);
        layout();
    }

    // ------------------------------------------------------------------------------------------------ small helpers
    private int dp(float v) { return Ui.dp(a, v); }

    private SharedPreferences prefs() { return a.getSharedPreferences("samir_remote", android.content.Context.MODE_PRIVATE); }

    private boolean moving() { return Fx.animOn(a); }

    /** Background of the bar, the panel and the small boxes: nearly solid, with a thin edge. */
    private Drawable box(float radius) {
        GradientDrawable g = Ui.round(a, (Ui.CARD & 0xFFFFFF) | 0xF5000000, radius);
        g.setStroke(Math.max(1, dp(1)), Ui.BORDER);
        return g;
    }

    private static int tint() { return Ui.blend(Ui.CARD, Ui.ACCENT, Ui.soft() ? 0.13f : 0.22f); }

    private Drawable touch(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf((Ui.ACCENT & 0xFFFFFF) | 0x66000000), Ui.round(a, color, radius), Ui.round(a, Color.WHITE, radius));
    }

    /** One line that keeps its place in the bar with big system letters too. */
    private TextView label(String s, float size, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * Math.max(0.9f, Math.min(1.15f, a.getResources().getConfiguration().fontScale)));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** Smaller letters until the whole word fits (small screen, big system letters). */
    private void fitText(TextView t, float width) {
        float px = t.getTextSize(), min = dp(7.5f), w = t.getPaint().measureText(t.getText().toString());
        if (w > width) t.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(min, px * width / w * 0.98f));
    }

    private ImageView icon(String n, float size, int color) {
        ImageView v = new ImageView(a);
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setImageDrawable(new SoftIcon(a, n, size, color));
        return v;
    }

    private static void detach(View v) {
        if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    // ------------------------------------------------------------------------------------------------ state from ViewerActivity
    /** The other side is a phone: the picture fills the screen, the bar lies over it and can be hidden. */
    void setPhone(boolean on) {
        phone = on;
        if (on && !prefs().getBoolean("dock_hint2", false)) {
            prefs().edit().putBoolean("dock_hint2", true).apply();
            Toast.makeText(a, L.t("X-in yanındakı düymə paneli bağlayır və açır", "The button beside the X closes and opens the bar"), Toast.LENGTH_LONG).show();
        }
        layout();
    }

    /** Connected = true; while connecting or on the red screen there is nothing to control. */
    void show(boolean on) {
        if (!on) {
            closeSheet();
            detailsOpen = false;
        }
        shown = on;
        apply();
    }

    void turned() {
        closeSheet();
        layout();
    }

    void keyboard(boolean open) {
        if (keyboard == open) return;
        keyboard = open;
        if (land) {                                        // hardly any height is left: only the buttons
            detailsOpen = false;
            dock();
            apply();
        }
        if (panel != null) openPanel();                    // the short form fits above the keyboard
        refresh();
    }

    void dot(int color) {
        dotColor = color;
        if (pillDot != null) pillDot.setTextColor(color);
    }

    void name(String n) {
        name = n;
        ms = "";
        values = new String[]{"—", "—", "—", "—", "—"};
        warnText = warnClosed = "";
        pillText();
        fillDetails();
        showWarning();
    }

    void stats(String n, long fps, long kb, long rtt, String level, String codec, String warn) {
        name = n;
        ms = rtt < 0 ? "" : rtt + " ms";
        String[] now = new String[]{fps + L.t(" / san", " / s"), kb + " KB/s", rtt < 0 ? "—" : rtt + " ms", level, codec};
        boolean changed = !Arrays.equals(now, values);
        values = now;
        // the picture of a screen where nothing moves has no frames: only the delay says how good the line is
        dot(rtt < 0 ? Ui.GRAY : rtt < 300 ? Ui.soft() ? 0xFF16A05C : 0xFF2BD67A : rtt < 600 ? Ui.ORANGE : Ui.DANGER_TEXT);
        pillText();
        if (detailsOpen && changed) fillDetails();
        if (!warn.equals(warnText)) {
            warnText = warn;
            if (warn.isEmpty()) warnClosed = "";
            showWarning();
        }
    }

    private void pillText() {
        if (pillName != null && !name.contentEquals(pillName.getText())) pillName.setText(name);
        if (pillMs != null && !ms.contentEquals(pillMs.getText())) {
            pillMs.setText(ms);
            pillMs.setVisibility(ms.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void showWarning() {
        warning.setText(warnText);
        warning.setVisibility(warnText.isEmpty() || warnText.equals(warnClosed) ? View.GONE : View.VISIBLE);
    }

    /** Back key: closes what is open here. false = nothing was open. */
    boolean back() {
        if (sheet != null) closeSheet();
        else if (detailsOpen) toggleDetails();
        else if (panel != null) closePanel();
        else return false;
        return true;
    }

    /** On / off marks of the buttons. */
    void refresh() {
        for (LinearLayout b : buttons) paint(b);
        for (TextView t : mods) {
            boolean on = a.sticky.contains((String) t.getTag());
            t.setBackground(touch(on ? Ui.ACCENT : tint(), 10));
            t.setTextColor(on ? Ui.ACCENT_DARK : Ui.ACCENT_TEXT);
        }
    }

    // ------------------------------------------------------------------------------------------------ where everything lies
    private void layout() {
        land = a.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        detach(bars);
        root.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        stage.setLayoutParams(land ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        bars.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        bars.setGravity(land ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL);
        if (phone) outer.addView(bars, outer.indexOfChild(root) + 1,
                land ? new FrameLayout.LayoutParams(-2, -1, Gravity.RIGHT) : new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        else root.addView(bars, land ? new LinearLayout.LayoutParams(-2, -1) : new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams il = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | (land ? Gravity.RIGHT : Gravity.LEFT));
        il.topMargin = land ? dp(8) : topEdge() + dp(40);
        il.leftMargin = dp(12);
        il.rightMargin = land && phone ? dp(84) : dp(12);
        info.setLayoutParams(il);

        top.removeAllViews();
        pill = null;
        hider = null;
        pillName = pillMs = pillDot = null;
        bars.animate().cancel();
        bars.setTranslationX(0);
        bars.setTranslationY(0);
        if (!land) top();
        dock();
        if (panel != null) openPanel();
        apply();
    }

    /** Below the clock of the other phone; a computer's picture has nothing there. */
    private int topEdge() { return dp(phone ? 38 : 8); }

    private void apply() {
        boolean out = phone && hidden;
        // sideways the cross and the button stand in the bar's own column, so what is left of it stays
        bars.setVisibility(shown && (land || !out) ? View.VISIBLE : View.GONE);
        top.setVisibility(shown && !land ? View.VISIBLE : View.GONE);
        if (pill != null) pill.setVisibility(out ? View.GONE : View.VISIBLE);
        info.setVisibility(shown && !out ? View.VISIBLE : View.GONE);
        paintHider();
        details.setVisibility(detailsOpen ? View.VISIBLE : View.GONE);
    }

    private void hide() {
        if (!phone || hidden) return;
        hidden = true;
        prefs().edit().putBoolean("dock_hidden", true).apply();
        detailsOpen = false;
        closePanel();
        if (land) {
            outer.post(this::redock);                      // it may come from a finger that still is on the column
            return;
        }
        if (!moving()) {
            apply();
            return;
        }
        pill.setVisibility(View.GONE);
        info.setVisibility(View.GONE);
        paintHider();
        bars.animate().translationY(bars.getHeight()).setDuration(170).withEndAction(() -> {
            bars.setTranslationY(0);
            apply();
        }).start();
    }

    private void redock() {
        if (land) dock();                                  // turned back in the meantime: layout() has done it
        apply();
    }

    private void unhide() {
        if (!hidden) return;
        hidden = false;
        prefs().edit().putBoolean("dock_hidden", false).apply();
        if (land) {
            outer.post(this::redock);
            return;
        }
        bars.animate().cancel();
        apply();
        if (!moving()) {
            bars.setTranslationY(0);
            return;
        }
        bars.setTranslationY(dp(84));
        bars.animate().translationY(0).setDuration(170).withEndAction(null).start();
    }

    /** Dark with an arrow down = the bar is there, in the theme's colour with an arrow up = it is closed. */
    private void paintHider() {
        if (hider == null) return;
        GradientDrawable g = Ui.round(a, hidden ? Ui.ACCENT : (Ui.CARD & 0xFFFFFF) | 0xF5000000, 17);
        g.setStroke(Math.max(1, dp(1)), hidden ? Ui.ACCENT : Ui.BORDER);
        hider.setBackground(new RippleDrawable(ColorStateList.valueOf((Ui.ACCENT & 0xFFFFFF) | 0x66000000), g, null));
        hider.setImageDrawable(new SoftIcon(a, hidden ? "panelup" : "paneldown", 20, hidden ? Ui.ACCENT_DARK : Ui.TEXT));
        hider.setContentDescription(hidden ? L.t("Paneli aç", "Open the bar") : L.t("Paneli bağla", "Close the bar"));
    }

    private View hider() {
        hider = icon("paneldown", 20, Ui.TEXT);
        hider.setOnClickListener(v -> {
            if (hidden) unhide();
            else hide();
        });
        paintHider();
        return hider;
    }

    // ------------------------------------------------------------------------------------------------ the top: name, delay, cross
    private void top() {
        LinearLayout pill = new LinearLayout(a);
        this.pill = pill;
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(box(17));
        pill.setPadding(dp(12), 0, dp(10), 0);
        pillDot = label("●", 10, dotColor);
        pill.addView(pillDot);
        pillName = label(name, 13, Ui.TEXT);
        pillName.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pillName.setPadding(dp(7), 0, 0, 0);
        pillName.setMaxWidth(Math.max(dp(phone ? 48 : 90), a.getResources().getDisplayMetrics().widthPixels - dp(phone ? 250 : 200)));
        pill.addView(pillName);
        pillMs = label("", 13, Ui.MUTED);
        pillMs.setVisibility(View.GONE);
        pillMs.setPadding(dp(8), 0, 0, 0);
        pill.addView(pillMs);
        View more = icon("expand", 14, Ui.MUTED);
        more.setPadding(dp(6), 0, 0, 0);
        pill.addView(more);
        pill.setOnClickListener(v -> toggleDetails());
        pill.setContentDescription(L.t("Bağlantı haqqında", "About the connection"));
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-2, dp(34), Gravity.LEFT);
        pl.leftMargin = dp(12);
        pl.topMargin = topEdge();
        top.addView(pill, pl);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.RIGHT);
        cl.rightMargin = dp(12);
        cl.topMargin = topEdge();
        top.addView(cross(), cl);
        if (phone) {
            FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.RIGHT);
            bl.rightMargin = dp(12 + 34 + 10);
            bl.topMargin = topEdge();
            top.addView(hider(), bl);
        }
        pillText();
    }

    private View cross() {
        ImageView x = icon("close", 19, Color.WHITE);
        x.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), Ui.round(a, 0xFFD23B34, 17), null));
        x.setContentDescription(L.t("Bağlantını kəs", "Disconnect"));
        x.setOnClickListener(v -> a.askClose());
        return x;
    }

    private void toggleDetails() {
        detailsOpen = !detailsOpen;
        if (detailsOpen) fillDetails();
        apply();
    }

    private void fillDetails() {
        details.removeAllViews();
        String[] names = {L.t("Kadr", "Frames"), L.t("Sürət", "Speed"), L.t("Gecikmə", "Delay"), L.t("Keyfiyyət", "Quality"), L.t("Video", "Video")};
        if (land) {                                        // the column has no room for the name
            TextView n = label(name, 13.5f, Ui.TEXT);
            n.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            n.setPadding(0, dp(5), 0, dp(5));
            details.addView(n);
        }
        for (int i = 0; i < names.length; i++) {
            LinearLayout r = new LinearLayout(a);
            r.setPadding(0, dp(5), 0, dp(5));
            r.addView(label(names[i], 13, Ui.MUTED), new LinearLayout.LayoutParams(0, -2, 1));
            TextView v = label(values[i], 13, Ui.TEXT);
            v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            r.addView(v);
            details.addView(r);
        }
    }

    // ------------------------------------------------------------------------------------------------ the bar
    private List<String> order() {
        List<String> all = Arrays.asList(phone ? PHONE : PC), out = new ArrayList<>();
        for (String k : prefs().getString(phone ? "dock_phone" : "dock_pc", "").split(","))
            if (all.contains(k) && !out.contains(k)) out.add(k);
        for (String k : all) if (!out.contains(k)) out.add(k);
        return out;
    }

    private View dockView;

    private int dockWidth() { return Math.min(a.getResources().getDisplayMetrics().widthPixels - dp(20), dp(480)); }

    /** The column takes the height it wants, or all there is: then its buttons get lower, none is cut off. */
    private static final class Column extends FrameLayout {
        private final int want;

        Column(android.content.Context c, int want) {
            super(c);
            this.want = want;
        }

        @Override
        protected void onMeasure(int w, int h) {
            int size = MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED ? want : Math.min(want, MeasureSpec.getSize(h));
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY));
        }
    }

    private void dock() {
        if (dockView != null) detach(dockView);
        items = new LinearLayout(a);
        buttons.clear();
        if (land && phone && hidden) {
            left();
            return;
        }
        if (land && keyboard) {
            small();
            return;
        }
        items.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (String k : order()) {
            LinearLayout b = button(k);
            buttons.add(b);
            items.addView(b, land ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(0, dp(58), 1));
        }
        if (!land) {
            items.setBackground(box(21));
            items.setPadding(dp(5), dp(4), dp(5), dp(4));
            items.setOnTouchListener(new Swipe());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dockWidth(), -2);
            lp.topMargin = dp(6);
            lp.bottomMargin = dp(phone ? 12 : 8);
            dockView = items;
            bars.addView(items, lp);
            return;
        }
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setBackground(box(19));
        col.setPadding(dp(4), dp(6), dp(4), dp(4));
        col.addView(cross(), new LinearLayout.LayoutParams(dp(34), dp(34)));
        if (phone) col.addView(hider(), under());
        LinearLayout p = new LinearLayout(a);
        p.setGravity(Gravity.CENTER);
        pillDot = label("●", 7, dotColor);
        pillDot.setPadding(0, 0, dp(3), 0);
        p.addView(pillDot);
        pillMs = label("", 10.5f, Ui.MUTED);
        p.addView(pillMs);
        p.setOnClickListener(v -> toggleDetails());
        p.setContentDescription(L.t("Bağlantı haqqında", "About the connection"));
        col.addView(p, new LinearLayout.LayoutParams(-1, dp(26)));
        pillText();
        col.addView(items, new LinearLayout.LayoutParams(-1, 0, 1));
        col.setOnTouchListener(new Swipe());
        Column sc = new Column(a, dp(34 + 26 + 10 + 5 * 53 + (phone ? 42 : 0)));
        sc.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(70), -2);
        lp.leftMargin = lp.rightMargin = dp(4);
        if (phone) edge(lp);
        dockView = sc;
        bars.addView(sc, lp);
    }

    private LinearLayout.LayoutParams under() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
        lp.topMargin = dp(8);
        return lp;
    }

    /** At the top, so that the cross and the button are at the same place whether the bar is open or closed. */
    private void edge(LinearLayout.LayoutParams lp) {
        lp.gravity = Gravity.TOP;
        lp.topMargin = lp.bottomMargin = dp(6);
    }

    /** Sideways, bar closed: only the cross and the button that opens it. */
    private void left() {
        pillName = pillMs = pillDot = null;
        items = null;
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(4), dp(6), dp(4), dp(4));
        col.addView(cross(), new LinearLayout.LayoutParams(dp(34), dp(34)));
        col.addView(hider(), under());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(70), -2);
        lp.leftMargin = lp.rightMargin = dp(4);
        edge(lp);
        dockView = col;
        bars.addView(col, lp);
    }

    /** Sideways with the keyboard open there is no height for a column: a small block, only the pictures. */
    private void small() {
        pillName = pillMs = pillDot = null;
        items.setOrientation(LinearLayout.VERTICAL);
        items.setBackground(box(17));
        items.setPadding(dp(3), dp(3), dp(3), dp(3));
        // a phone has the button of the bar too: two rows of four, the cross and that button at the right end
        int cols = phone ? 4 : 2, rows = phone ? 2 : 3, n = 0;
        List<String> o = order();
        for (int y = 0; y < rows; y++) {
            LinearLayout r = new LinearLayout(a);
            items.addView(r, new LinearLayout.LayoutParams(-1, 0, 1));
            for (int x = 0; x < cols; x++) {
                View v;
                if (x == cols - 1 && y == (phone ? 0 : rows - 1)) {
                    ImageView c = icon("close", 19, Ui.DANGER_TEXT);
                    c.setBackground(touch(0, 12));
                    c.setContentDescription(L.t("Bağlantını kəs", "Disconnect"));
                    c.setOnClickListener(w -> a.askClose());
                    v = c;
                } else if (phone && x == cols - 1) {
                    FrameLayout c = new FrameLayout(a);
                    c.addView(hider(), new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
                    v = c;
                } else if (n < o.size()) {
                    LinearLayout b = button(o.get(n++));
                    b.getChildAt(1).setVisibility(View.GONE);
                    b.setOnTouchListener(null);            // nothing to move or to swipe here
                    buttons.add(b);
                    v = b;
                } else v = new View(a);
                r.addView(v, new LinearLayout.LayoutParams(0, -1, 1));
            }
        }
        Column c = new Column(a, dp(phone ? 90 : 126));
        c.addView(items, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(phone ? 176 : 92), -2);
        lp.leftMargin = lp.rightMargin = dp(4);
        if (phone) edge(lp);
        dockView = c;
        bars.addView(c, lp);
    }

    private static String iconOf(String k) {
        switch (k) {
            case "tp": return "mouse";
            case "kb": return "keyboard";
            case "keys": return "keys";
            case "text": return "send";
            case "back": return "navback";
            case "home": return "navhome";
            case "recents": return "navrecents";
            default: return "more";
        }
    }

    private static String nameOf(String k) {
        switch (k) {
            case "tp": return "Touchpad";
            case "kb": return L.t("Klaviatura", "Keyboard");
            case "keys": return L.t("Düymələr", "Keys");
            case "text": return L.t("Mətn", "Text");
            case "back": return L.t("Geri", "Back");
            case "home": return L.t("Ana ekran", "Home");
            case "recents": return L.t("Tətbiqlər", "Apps");
            default: return L.t("Daha çox", "More");
        }
    }

    private boolean isOn(String k) {
        return "tp".equals(k) ? a.touchpadOn() : "kb".equals(k) ? keyboard : "keys".equals(k) && panel != null;
    }

    private LinearLayout button(String k) {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setTag(k);
        ImageView i = icon(iconOf(k), 23, Ui.TEXT);
        b.addView(i);
        TextView t = label(nameOf(k), land ? 10.3f : 11f, Ui.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(land ? 2 : 3), 0, 0);
        fitText(t, land ? dp(61) : dockWidth() / 5f - dp(4));
        b.addView(t, new LinearLayout.LayoutParams(-1, -2));
        b.setContentDescription(nameOf(k));
        b.setOnClickListener(v -> tap(k));
        b.setOnTouchListener(new Drag(b));
        paint(b);
        return b;
    }

    private void paint(LinearLayout b) {
        String k = (String) b.getTag();
        boolean on = isOn(k);
        int c = on ? Ui.ACCENT_TEXT : Ui.TEXT;
        b.setBackground(touch(on ? tint() : 0, 16));
        b.setSelected(on);
        ((ImageView) b.getChildAt(0)).setImageDrawable(new SoftIcon(a, iconOf(k), 23, c));
        ((TextView) b.getChildAt(1)).setTextColor(c);
    }

    private void tap(String k) {
        switch (k) {
            case "tp": a.toggleTouchpad(); break;
            case "kb": a.toggleKeyboard(); break;
            case "keys":
                if (panel != null) closePanel();
                else openPanel();
                break;
            case "text": a.pushClipboard(); break;
            case "more": openSheet(); break;
            default: a.phoneKey(k);
        }
        refresh();
    }

    /** Swipe towards the edge of the screen: closes the bar (phone). */
    private final class Swipe implements View.OnTouchListener {
        private float x, y;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                x = e.getRawX();
                y = e.getRawY();
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && (land ? e.getRawX() - x : e.getRawY() - y) > dp(22)) hide();
            return true;
        }
    }

    /** A button of the bar: tap; swipe away = hide the bar (phone); hold 2 s and drag = another place in the bar. */
    private final class Drag implements View.OnTouchListener {
        private final LinearLayout b;
        private final int slop = ViewConfiguration.get(a).getScaledTouchSlop();
        private float x, y;
        private boolean moved, dragging;
        private final Runnable hold = this::lift;

        Drag(LinearLayout b) { this.b = b; }

        private void lift() {
            dragging = true;
            b.setPressed(false);
            b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            b.getParent().requestDisallowInterceptTouchEvent(true);
            b.setScaleX(1.1f);
            b.setScaleY(1.1f);
            b.setTranslationZ(dp(4));
            if (!hinted) {
                hinted = true;
                Toast.makeText(a, L.t("Düyməni çəkib burax — yerini dəyişir", "Drag the button and drop — it moves"), Toast.LENGTH_SHORT).show();
            }
        }

        private void drop() {
            dragging = false;
            b.setScaleX(1);
            b.setScaleY(1);
            b.setTranslationX(0);
            b.setTranslationY(0);
            b.setTranslationZ(0);
            if (items == null || items.indexOfChild(b) < 0) return;      // the screen was turned meanwhile
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < items.getChildCount(); i++) s.append(i > 0 ? "," : "").append(items.getChildAt(i).getTag());
            prefs().edit().putString(phone ? "dock_phone" : "dock_pc", s.toString()).apply();
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            float dx = e.getRawX() - x, dy = e.getRawY() - y;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x = e.getRawX();
                    y = e.getRawY();
                    moved = dragging = false;
                    b.setPressed(true);
                    b.postDelayed(hold, 2000);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) {
                        if (items == null || items.indexOfChild(b) < 0) return true;
                        float d = land ? dy : dx;
                        int size = land ? b.getHeight() : b.getWidth(), at = items.indexOfChild(b), to = d > size * 0.6f ? at + 1 : d < -size * 0.6f ? at - 1 : at;
                        if (to != at && to >= 0 && to < items.getChildCount()) {
                            // the neighbour changes its place, not this one: a view that is taken out loses the finger
                            View n = items.getChildAt(to);
                            items.removeView(n);
                            items.addView(n, at);
                            if (land) y += to > at ? size : -size;
                            else x += to > at ? size : -size;
                            d = land ? e.getRawY() - y : e.getRawX() - x;
                        }
                        if (land) b.setTranslationY(d);
                        else b.setTranslationX(d);
                        return true;
                    }
                    if (!moved && Math.hypot(dx, dy) > slop * 1.5f) {
                        moved = true;
                        b.setPressed(false);
                        b.removeCallbacks(hold);
                    }
                    float away = land ? dx : dy, along = land ? dy : dx;
                    if (moved && phone && !hidden && away > dp(22) && away > Math.abs(along)) hide();
                    return true;
                case MotionEvent.ACTION_UP:
                    b.removeCallbacks(hold);
                    b.setPressed(false);
                    if (dragging) drop();
                    else if (!moved) b.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    b.removeCallbacks(hold);
                    b.setPressed(false);
                    if (dragging) drop();
                    return true;
                default:
                    return true;
            }
        }
    }

    private boolean hinted;

    // ------------------------------------------------------------------------------------------------ computer keys
    private static final String[][] MAIN = {{"Ctrl", "+ctrl_l"}, {"Alt", "+alt_l"}, {"Shift", "+shift"}, {"Win", "+cmd"},
            {"Esc", "esc"}, {"Tab", "tab"}, {"Enter", "enter"}, {"⌫", "backspace"}, {"Home", "home"}, {"End", "end"}, {"PgUp", "page_up"}, {"PgDn", "page_down"},
            {"Del", "delete"}, {"PrtSc", "print_screen"}, {"↑", "up"}, null, null, {"←", "left"}, {"↓", "down"}, {"→", "right"}};
    private static final String[][] SHORT = {{"Esc", "esc"}, {"Tab", "tab"}, {"←", "left"}, {"↑", "up"}, {"↓", "down"}, {"→", "right"}};
    private static final String[][] COMBOS = {{"Ctrl + C", "ctrl_l", "c"}, {"Ctrl + V", "ctrl_l", "v"}, {"Ctrl + Z", "ctrl_l", "z"}, {"Alt + Tab", "alt_l", "tab"},
            {"Win + D", "cmd", "d"}, null};

    void openPanel() {
        if (panel != null) detach(panel);
        mods.clear();
        panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(box(21));
        panel.setPadding(dp(8), dp(8), dp(8), dp(8));
        panel.setClickable(true);                         // a touch between two keys isn't one for the picture below
        int w = a.getResources().getDisplayMetrics().widthPixels;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(land ? dp(292) : Math.min(w - dp(20), dp(480)), -2);
        lp.topMargin = dp(land ? 0 : 6);
        bars.addView(panel, 0, lp);
        if (keyboard) {                                   // beside the keyboard: only what it doesn't have
            LinearLayout r = row(), r2 = row();
            for (int i = 0; i < 4; i++) r.addView(key(MAIN[i]), cell(34));
            r.addView(closeKey(), cell(34));
            for (String[] k : SHORT) r2.addView(key(k), cell(34));
            panel.addView(r);
            panel.addView(r2);
            refresh();
            return;
        }
        LinearLayout tabs = new LinearLayout(a);
        tabs.setBackground(Ui.round(a, Ui.CARD_HOVER, 13));
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] names = {L.t("Əsas", "Main"), "F1–F12", L.t("Qısayollar", "Shortcuts")};
        for (int i = 0; i < 3; i++) {
            final int n = i;
            TextView t = label(names[i], 12.5f, i == tab ? Ui.TEXT : Ui.MUTED);
            t.setGravity(Gravity.CENTER);
            if (i == tab) {
                t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                t.setBackground(Ui.round(a, Ui.soft() ? Ui.CARD : Ui.BORDER, 10));
            }
            t.setSelected(i == tab);
            t.setOnClickListener(v -> {
                tab = n;
                openPanel();
            });
            tabs.addView(t, new LinearLayout.LayoutParams(0, dp(30), 1));
        }
        ImageView x = icon("close", 15, Ui.MUTED);
        x.setContentDescription(L.t("Bağla", "Close"));
        x.setOnClickListener(v -> closePanel());
        tabs.addView(x, new LinearLayout.LayoutParams(dp(36), dp(30)));
        panel.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        int h = land ? 34 : 37;
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r = null;
        if (tab == 2) {
            for (int i = 0; i < COMBOS.length; i++) {
                if (i % 2 == 0) grid.addView(r = row());
                r.addView(COMBOS[i] == null ? new View(a) : key(COMBOS[i]), cell(h + 8));
            }
        } else {
            int count = tab == 0 ? MAIN.length : 12;
            for (int i = 0; i < count; i++) {
                if (i % 4 == 0) grid.addView(r = row());
                String[] k = tab == 0 ? MAIN[i] : new String[]{"F" + (i + 1), "f" + (i + 1)};
                r.addView(k == null ? new View(a) : key(k), cell(h));
            }
        }
        grid.setMinimumHeight(5 * dp(h + 5));                 // the same height on every page
        panel.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        refresh();
    }

    void closePanel() {
        if (panel == null) return;
        detach(panel);
        panel = null;
        mods.clear();
        a.dropSticky();                                       // a Ctrl that can't be seen any more must not wait for the next click
        refresh();
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(a);
        r.setPadding(0, dp(5), 0, 0);
        return r;
    }

    private LinearLayout.LayoutParams cell(int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(h), 1);
        lp.leftMargin = lp.rightMargin = dp(2.5f);
        return lp;
    }

    private TextView key(String[] k) {
        TextView t = label(k[0], 14, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(touch(Ui.CARD_HOVER, 10));
        if (k.length == 3) t.setOnClickListener(v -> {
            if (k[2].length() > 1) a.combo(k[1], k[2]);
            else a.comboCh(k[1], k[2]);
        });
        else if (k[1].startsWith("+")) {
            t.setTag(k[1].substring(1));
            mods.add(t);
            t.setOnClickListener(v -> a.toggleSticky((String) v.getTag()));
        } else t.setOnClickListener(v -> a.key(k[1], null));
        return t;
    }

    private View closeKey() {
        ImageView x = icon("close", 16, Ui.MUTED);
        x.setContentDescription(L.t("Bağla", "Close"));
        x.setOnClickListener(v -> closePanel());
        return x;
    }

    // ------------------------------------------------------------------------------------------------ "More"
    private void openSheet() {
        if (sheet != null) return;
        a.hideKeyboard();
        detailsOpen = false;
        apply();
        scrim = new View(a);
        scrim.setBackgroundColor(0x8C000000);
        scrim.setOnClickListener(v -> closeSheet());
        scrim.setContentDescription(L.t("Bağla", "Close"));
        outer.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD);
        float r = dp(24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);
        box.setPadding(dp(14), 0, dp(14), dp(20));
        box.setClickable(true);

        FrameLayout grab = new FrameLayout(a);
        View line = new View(a);
        line.setBackground(Ui.round(a, Ui.GRAY, 3));
        grab.addView(line, new FrameLayout.LayoutParams(dp(42), dp(4), Gravity.CENTER));
        final float[] at = {0};
        grab.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) at[0] = e.getRawY();
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getRawY() - at[0] > dp(20)) closeSheet();
            return true;
        });
        box.addView(grab, new LinearLayout.LayoutParams(-1, dp(28)));

        String[][] t = phone
                ? new String[][]{{"sun", L.t("Ekranı yandır", "Wake screen"), "wake"}, {"bell", L.t("Bildirişlər", "Notifications"), "notifications"},
                    {"lock", L.t("Kilidlə", "Lock"), "lock"}, {"shot", L.t("Ekran şəkli", "Screenshot"), "screenshot"},
                    {"power", L.t("Söndürmə", "Power menu"), "power"}, {"send", L.t("Mətni göndər", "Send text"), "text"},
                    {"fit", L.t("Sığdır", "Fit"), "fit"}, {"keys", L.t("Düymələr", "Keys"), "keys"}}
                : new String[][]{{"tasks", L.t("Tapşırıqlar", "Task Manager"), "task"}, {"pc", L.t("Monitor", "Monitor"), "monitor"}, {"fit", L.t("Sığdır", "Fit"), "fit"}};
        int per = phone ? land ? 8 : 4 : 3;
        LinearLayout line2 = null;
        for (int i = 0; i < t.length; i++) {
            if (i % per == 0) box.addView(line2 = new LinearLayout(a), new LinearLayout.LayoutParams(-1, -2));
            line2.addView(tile(t[i]), new LinearLayout.LayoutParams(0, -2, 1));
        }
        if (phone) {
            FrameLayout sw = new FrameLayout(a);
            LinearLayout sound = line("sound", L.t("Telefonun səsi", "Phone's sound"), sw, null);
            paintSwitch(sw);
            sound.setOnClickListener(v -> {
                a.toggleSound();
                paintSwitch(sw);
            });
            box.addView(sound);
            LinearLayout vol = new LinearLayout(a);
            for (String[] k : new String[][]{{"minus", "vol_down", L.t("Səsi azalt", "Volume down")}, {"plus", "vol_up", L.t("Səsi artır", "Volume up")}}) {
                ImageView b = icon(k[0], 18, Ui.TEXT);
                b.setBackground(touch(Ui.soft() ? Ui.CARD : Ui.BORDER, 11));
                b.setContentDescription(k[2]);
                b.setOnClickListener(v -> a.phoneKey(k[1]));
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(46), dp(34));
                bl.leftMargin = dp(8);
                vol.addView(b, bl);
            }
            box.addView(line("sound", L.t("Səs səviyyəsi", "Volume"), vol, null));
        }
        LinearLayout q = new LinearLayout(a);
        q.setGravity(Gravity.CENTER_VERTICAL);
        q.addView(label(a.qualityName(), 13.5f, Ui.MUTED));
        q.addView(icon("next", 17, Ui.MUTED));
        box.addView(line("gauge", L.t("Keyfiyyət", "Quality"), q, a::chooseQuality));

        ScrollView sc = new ScrollView(a);
        sc.setVerticalScrollBarEnabled(false);
        sc.setFocusable(false);
        sc.addView(box, new FrameLayout.LayoutParams(-1, -2));
        int w = a.getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(land || w > dp(560) ? Math.min(w - dp(90), dp(phone ? 620 : 460)) : -1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(20);
        sheet = sc;
        outer.addView(sc, lp);
        if (!moving()) return;
        scrim.setAlpha(0);
        scrim.animate().alpha(1).setDuration(180).start();
        sc.setTranslationY(dp(380));
        sc.animate().translationY(0).setDuration(210).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    void closeSheet() {
        if (sheet == null) return;
        final View s = sheet, d = scrim;
        sheet = scrim = null;
        d.setOnClickListener(null);
        d.setClickable(false);
        if (!moving() || s.getHeight() == 0) {
            outer.removeView(s);
            outer.removeView(d);
            return;
        }
        d.animate().alpha(0).setDuration(150).start();
        s.animate().translationY(s.getHeight()).setDuration(150).withEndAction(() -> {
            outer.removeView(s);
            outer.removeView(d);
        }).start();
    }

    private View tile(String[] t) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setPadding(0, dp(4), 0, dp(9));
        ImageView i = icon(t[0], 25, Ui.TEXT);
        i.setBackground(touch(Ui.CARD_HOVER, 17));
        i.setDuplicateParentStateEnabled(true);
        v.addView(i, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView n = label(t[1], 11.3f, Ui.TEXT);
        n.setSingleLine(false);
        n.setMaxLines(2);
        n.setGravity(Gravity.CENTER);
        n.setPadding(dp(1), dp(6), dp(1), 0);
        v.addView(n, new LinearLayout.LayoutParams(-1, -2));
        v.setContentDescription(t[1]);
        v.setOnClickListener(x -> {
            closeSheet();
            switch (t[2]) {
                case "text": a.pushClipboard(); break;
                case "fit": a.fitPicture(); break;
                case "keys":
                    if (panel == null) openPanel();
                    break;
                case "task": a.taskManager(); break;
                case "monitor": a.chooseMonitor(); break;
                default: a.phoneKey(t[2]);
            }
        });
        return v;
    }

    private LinearLayout line(String ic, String title, View right, Runnable act) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(touch(Ui.CARD_HOVER, 15));
        r.setPadding(dp(13), dp(6), dp(13), dp(6));
        r.setMinimumHeight(dp(49));
        r.addView(icon(ic, 21, Ui.TEXT));
        TextView t = label(title, 14, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(dp(12), 0, dp(8), 0);
        t.setSingleLine(false);
        t.setMaxLines(2);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(right);
        if (act != null) r.setOnClickListener(v -> {
            closeSheet();
            act.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    private void paintSwitch(FrameLayout s) {
        boolean on = a.soundOn;
        s.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(28)));
        s.setBackground(Ui.round(a, on ? Ui.ACCENT : Ui.soft() ? 0xFF8A97AA : Ui.GRAY, 14));
        s.removeAllViews();
        View k = new View(a);
        k.setBackground(Ui.round(a, Color.WHITE, 11));
        FrameLayout.LayoutParams kl = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL | (on ? Gravity.RIGHT : Gravity.LEFT));
        kl.leftMargin = kl.rightMargin = dp(3);
        s.addView(k, kl);
    }
}
