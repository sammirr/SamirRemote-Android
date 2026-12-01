package az.samir.remote;

import android.content.Context;

/**
 * Dil köməkçisi (Azərbaycan / English). Mərkəzi açar cədvəli yox — hər mətn
 * yerində L.t("az mətni", "en text") kimi yazılır. Cari dil prefs-dən oxunur.
 */
public final class L {
    private static boolean en = false;

    private L() {}

    /** Hər Activity-nin onCreate-ində çağırılır ki, cari dil yüklənsin. */
    static void load(Context c) {
        en = "en".equals(HostPrefs.lang(c));
    }

    static boolean isEn() { return en; }

    static void setEn(Context c, boolean e) {
        en = e;
        HostPrefs.setLang(c, e ? "en" : "az");
    }

    /** Cari dilə görə mətn qaytarır. */
    static String t(String az, String enStr) {
        return en ? enStr : az;
    }
}
