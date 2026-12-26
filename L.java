package nxy.io.port2port;

import android.content.Context;

/**
 * Language helper. Every UI text is written in place as L.t("az text", "en text").
 * Turkish and Russian are added on top via a translation table (Lx) keyed by the
 * English text; a text with no entry there falls back to English, so nothing breaks.
 * Languages: "az", "en", "tr", "ru". New installs start in English.
 */
public final class L {
    private static String lang = "en";

    private L() {}

    static String norm(String s) {
        return ("az".equals(s) || "en".equals(s) || "tr".equals(s) || "ru".equals(s)) ? s : "en";
    }

    /** Called in every Activity's onCreate so the current language is loaded. */
    static void load(Context c) {
        lang = norm(HostPrefs.lang(c));
    }

    static String lang() { return lang; }

    static boolean isEn() { return "en".equals(lang); }

    static void setLang(Context c, String l) {
        lang = norm(l);
        HostPrefs.setLang(c, lang);
    }

    /** Kept for older callers that still think in a two-language toggle. */
    static void setEn(Context c, boolean e) {
        setLang(c, e ? "en" : "az");
    }

    /** The display name of a language in its own script. */
    static String name(String l) {
        switch (norm(l)) {
            case "az": return "Azərbaycan";
            case "tr": return "Türkçe";
            case "ru": return "Русский";
            default:   return "English";
        }
    }

    /** Returns the text for the current language (tr/ru fall back to English when untranslated). */
    static String t(String az, String en) {
        switch (lang) {
            case "az": return az;
            case "tr": return Lx.tr(en);
            case "ru": return Lx.ru(en);
            default:   return en;
        }
    }
}
