package az.samir.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.os.SystemClock;
import android.view.KeyEvent;

/**
 * Android 13+ (API 33): Əlçatımlılıq xidməti klaviatura kimi yaza bilir (AccessibilityInputConnection).
 * Mətni oxuyub yenidən yazmır — boş sahədəki ipucu ("Mesaj göndərin") mətnə qarışmır,
 * sürətli yazanda hərf itmir, ox/Delete/Tab/Home/End işləyir.
 * Yalnız SDK_INT >= 33 olanda çağırılır.
 */
final class Ime {
    private Ime() {}

    static InputMethod.AccessibilityInputConnection conn() {
        AccessibilityService s = RemoteInputService.instance;
        if (s == null) return null;
        try {
            InputMethod im = s.getInputMethod();
            if (im == null || !im.getCurrentInputStarted()) return null;
            return im.getCurrentInputConnection();
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean available() {
        return conn() != null;
    }

    static boolean commit(String text) {
        InputMethod.AccessibilityInputConnection c = conn();
        if (c == null) return false;
        try {
            c.commitText(text, 1, null);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Həqiqi klaviatura düyməsi (aşağı + yuxarı). meta: KeyEvent.META_* (Shift/Ctrl). */
    static boolean key(int code, int meta) {
        InputMethod.AccessibilityInputConnection c = conn();
        if (c == null) return false;
        try {
            long t = SystemClock.uptimeMillis();
            c.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta));
            c.sendKeyEvent(new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, meta));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** android.R.id.selectAll / copy / cut / paste */
    static boolean menu(int id) {
        InputMethod.AccessibilityInputConnection c = conn();
        if (c == null) return false;
        try {
            c.performContextMenuAction(id);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
