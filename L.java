package az.samir.remote;

import android.content.Context;

/**
 * Language helper (Azerbaijani / English). No central key table — every text
 * is written in place as L.t("az text", "en text"). The current language is read from prefs.
 */
public final class L {
    private static boolean en = false;

    private L() {}

    /** Called in every Activity's onCreate so the current language is loaded. */
    static void load(Context c) {
        en = "en".equals(HostPrefs.lang(c));
    }

    static boolean isEn() { return en; }

    static void setEn(Context c, boolean e) {
        en = e;
        HostPrefs.setLang(c, e ? "en" : "az");
    }

    /** Returns the text for the current language. */
    static String t(String az, String enStr) {
        return en ? enStr : az;
    }
}
