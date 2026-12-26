package nxy.io.port2port;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Point;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Turns remote mouse/keyboard input into phone actions:
 *   left button = finger (press and hold = long press, drag = live swipe),
 *   right click = Back, middle click = Home, wheel = scroll up/down,
 *   keyboard = text into the focused field, Ctrl+C/X = the selected text goes to the computer.
 */
final class PhoneInput implements PhoneHost.Input {
    private final Context ctx;
    private final Handler h;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Consumer<String> clipboardSink;    // phone → computer
    private volatile String lastClipFromRemote;

    // left button (live finger — Android 8+)
    private boolean leftDown, moved, liveStarted;
    // swipe from the top/bottom edge of the screen (notification shade, home) — system gestures
    private int edge;                       // 0 = none, 1 = top edge, 2 = bottom edge
    private long shadeOpenedAt;             // the notification shade was opened at this time (second swipe = quick settings)
    private long downTime;
    private float startX, startY, lastX, lastY;
    private float hoverX = -1, hoverY = -1;
    private Object stroke;                               // GestureDescription.StrokeDescription
    private long lastSeg;
    private Path oldPath;                                // for Android 7 (played back on release)

    // To send a short tap as a single complete gesture — the live finger only starts on a real
    // swipe/long press (otherwise down+up race and the tap gets lost).
    private static final long LIVE_DELAY_MS = 150;   // a tap shorter than this = one clean gesture (no race)
    private final Runnable beginLive = () -> {
        if (!leftDown || liveStarted) return;
        liveStarted = true;
        stroke = null;
        Path p = new Path();
        p.moveTo(lastX, lastY);
        segment(p, true, true);
    };

    // wheel
    private static final int SCROLL_STEPS = 4;           // wheel steps in one swipe (about half the screen)
    private static final int SCROLL_MS = 220;
    private int scrollAcc;                               // steps that are still to be done
    private boolean scrollBusy;                          // a swipe is planned or going on
    private final Runnable flushScroll = this::doScroll;
    private final Runnable scrollDone = () -> {
        scrollBusy = false;
        if (scrollAcc != 0) doScroll();
    };

    private final Set<String> mods = new HashSet<>();

    PhoneInput(Context ctx) {
        this.ctx = ctx;
        HandlerThread t = new HandlerThread("phone-input");
        t.start();
        h = new Handler(t.getLooper());
    }

    void setClipboardSink(Consumer<String> sink) {
        clipboardSink = sink;
    }

    private volatile Runnable remoteClipHook;

    void setRemoteClipHook(Runnable r) {
        remoteClipHook = r;
    }

    String lastRemoteClip() {
        return lastClipFromRemote;
    }

    private static RemoteInputService svc() {
        return RemoteInputService.instance;
    }

    private Point screen() {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        wm.getDefaultDisplay().getRealSize(p);
        return p;
    }

    private static boolean live() {
        return Build.VERSION.SDK_INT >= 26;
    }

    // ------------------------------------------------------------ wake the screen (for remote control)
    private PowerManager.WakeLock keepOn;      // lock that keeps the screen on during control

    private PowerManager pwr() {
        return (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
    }

    private boolean screenOn() {
        PowerManager pm = pwr();
        return pm == null || pm.isInteractive();
    }

    /** Turns the screen on if it's off (with a momentary wake lock). */
    @SuppressWarnings("deprecation")
    private void wakeOneShot() {
        try {
            PowerManager pm = pwr();
            if (pm == null || pm.isInteractive()) return;
            PowerManager.WakeLock w = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE, "port2port:wake");
            w.acquire(4000);                 // turns the screen on, released by itself after 4 s
        } catch (Exception ignored) {
        }
    }

    /** Keep the screen on during control (don't let it turn off). */
    @SuppressWarnings("deprecation")
    private void acquireKeepOn() {
        try {
            PowerManager pm = pwr();
            if (pm == null) return;
            if (keepOn == null) {
                keepOn = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                        "port2port:keep");
                keepOn.setReferenceCounted(false);
            }
            if (!keepOn.isHeld()) keepOn.acquire(60 * 60 * 1000L);   // at most 1 hour
        } catch (Exception ignored) {
        }
    }

    private void releaseKeepOn() {
        try {
            if (keepOn != null && keepOn.isHeld()) keepOn.release();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ 5.4: keep the screen on while connected
    // As soon as the PC connects the screen is kept on; once the connection ends the phone returns to its normal timeout.
    // Nothing is written to settings: the lock lasts 10 minutes and is renewed every 4 minutes — if the app hangs/dies
    // the screen returns to normal within 10 minutes at most (Android releases a dead process's lock immediately).
    private static final long KEEP_MS = 10 * 60 * 1000L, RENEW_MS = 4 * 60 * 1000L;
    private volatile boolean sessionKeep;        // PC is connected
    private volatile boolean keepPaused;         // "Lock" pressed from the PC — don't keep the screen on until it is touched
    private android.view.View keepView;          // vivo/OEM fallback: invisible 1px window (FLAG_KEEP_SCREEN_ON)

    private final Runnable keepRenew = new Runnable() {
        @Override
        public void run() {
            if (!sessionKeep || keepPaused) return;
            holdScreen(false);
            main.postDelayed(this, RENEW_MS);
        }
    };

    /** Called by HostService: on=true — connection started, on=false — ended. */
    void sessionAwake(boolean on) {
        main.post(() -> {
            sessionKeep = on;
            keepPaused = false;
            main.removeCallbacks(keepRenew);
            if (on) {
                holdScreen(true);
                addKeepView();
                main.postDelayed(keepRenew, RENEW_MS);
            } else {
                removeKeepView();
                releaseKeepOn();                         // ON_AFTER_RELEASE: the normal timeout is counted from here
            }
        });
    }

    /** "Lock" command: stop keeping the screen on (otherwise it won't turn off). */
    private void pauseKeep() {
        main.post(() -> {
            if (!sessionKeep) return;
            keepPaused = true;
            main.removeCallbacks(keepRenew);
            removeKeepView();
            releaseKeepOn();
        });
    }

    /** Touch on the screen or "Wake screen": start keeping it on again. */
    private void resumeKeep() {
        main.post(() -> {
            if (!sessionKeep || !keepPaused) return;
            keepPaused = false;
            holdScreen(true);
            addKeepView();
            main.removeCallbacks(keepRenew);
            main.postDelayed(keepRenew, RENEW_MS);
        });
    }

    @SuppressWarnings("deprecation")
    private void holdScreen(boolean wakeUp) {
        try {
            PowerManager pm = pwr();
            if (pm == null) return;
            if (keepOn == null) {
                keepOn = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                        "port2port:keep");
                keepOn.setReferenceCounted(false);
            }
            if (wakeUp && !pm.isInteractive()) wakeOneShot();
            keepOn.acquire(KEEP_MS);                     // calling again renews the timeout
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void addKeepView() {
        if (keepView != null) return;
        try {
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(ctx)) return;
            android.view.WindowManager wm = (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            android.view.View v = new android.view.View(ctx);
            int type = Build.VERSION.SDK_INT >= 26
                    ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : android.view.WindowManager.LayoutParams.TYPE_PHONE;
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    1, 1, type,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    android.graphics.PixelFormat.TRANSPARENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            wm.addView(v, lp);
            keepView = v;
        } catch (Exception ignored) {
            keepView = null;
        }
    }

    private void removeKeepView() {
        android.view.View v = keepView;
        keepView = null;
        if (v == null) return;
        try {
            ((android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE)).removeView(v);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ mouse
    @Override
    public void pointer(String type, String button, double nx, double ny) {
        final int asked = overtaken;
        h.post(() -> {
            Point s = screen();
            float x = clamp((float) (nx * (s.x - 1)), 0, s.x - 1);
            float y = clamp((float) (ny * (s.y - 1)), 0, s.y - 1);
            hoverX = x;
            hoverY = y;
            boolean left = button == null || "left".equals(button);
            switch (type) {
                case "down":
                    if (!left || asked != overtaken) break;     // older than the "Home" that overtook it
                    if (!screenOn()) wakeOneShot();             // wake the screen when an off screen is touched
                    if (keepPaused) resumeKeep();               // 5.4: touch — keep the screen on again
                    leftDown = true;
                    moved = false;
                    liveStarted = false;
                    stroke = null;
                    downTime = SystemClock.uptimeMillis();
                    startX = lastX = x;
                    startY = lastY = y;
                    // 6.4: top zone widened (4% → 8%): when pulling the status panel with a "live finger", on some phones
                    // (vivo/Xiaomi) the panel closed again on release — now it is opened with a system command and stays open
                    edge = y <= Math.max(s.y * 0.08f, 64) ? 1 : (y >= s.y - Math.max(s.y * 0.03f, 40) ? 2 : 0);
                    if (edge != 0) {
                        // System edge gestures don't open reliably with accessibility touches (especially Samsung) —
                        // on release we issue a system command based on the direction.
                        h.removeCallbacks(beginLive);
                    } else if (live()) {
                        h.removeCallbacks(beginLive);
                        h.postDelayed(beginLive, LIVE_DELAY_MS);   // if it's a short tap it never starts
                    } else {
                        oldPath = new Path();
                        oldPath.moveTo(x, y);
                    }
                    break;
                case "move":
                    if (!leftDown) break;
                    if (Math.hypot(x - startX, y - startY) > 12) moved = true;
                    if (edge != 0) { lastX = x; lastY = y; break; }
                    if (live()) {
                        if (!liveStarted) {
                            if (!moved) { lastX = x; lastY = y; break; }   // no real movement yet
                            // a real swipe started — start the live finger right away
                            h.removeCallbacks(beginLive);
                            liveStarted = true;
                            stroke = null;
                            Path sp = new Path();
                            sp.moveTo(startX, startY);
                            if (Math.hypot(x - startX, y - startY) >= 1) sp.lineTo(x, y);
                            segment(sp, true, true);
                            lastX = x; lastY = y;
                            break;
                        }
                        if (Math.hypot(x - lastX, y - lastY) < 2) break;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastSeg < 12) break;           // don't send too often
                        Path p = new Path();
                        p.moveTo(lastX, lastY);
                        p.lineTo(x, y);
                        segment(p, false, true);
                    } else {
                        if (Math.hypot(x - lastX, y - lastY) < 2) break;
                        oldPath.lineTo(x, y);
                    }
                    lastX = x;
                    lastY = y;
                    break;
                case "up":
                    if ("right".equals(button)) {
                        global(AccessibilityService.GLOBAL_ACTION_BACK);
                        break;
                    }
                    if ("middle".equals(button)) {
                        global(AccessibilityService.GLOBAL_ACTION_HOME);
                        break;
                    }
                    if (!leftDown) break;
                    leftDown = false;
                    if (edge != 0) {
                        int e = edge;
                        edge = 0;
                        if (edgeSwipe(e, x, y, s)) break;
                        tapAt(startX, startY, Math.max(80, Math.min(SystemClock.uptimeMillis() - downTime, 3000)), asked);
                        break;
                    }
                    if (live()) {
                        h.removeCallbacks(beginLive);
                        long held = SystemClock.uptimeMillis() - downTime;
                        if (liveStarted) {
                            // long press or swipe — finish the live gesture
                            Path p = new Path();
                            p.moveTo(lastX, lastY);
                            if (Math.hypot(x - lastX, y - lastY) >= 1) p.lineTo(x, y);
                            else p.lineTo(lastX, Math.min(s.y - 1, lastY + 1));   // 6.4: no empty path — the finger must lift
                            segment(p, false, false);
                            stroke = null;
                        } else {
                            // quick tap — one complete, reliable gesture (no race)
                            long dur = held >= 400 ? Math.min(held, 3000) : Math.max(80, held);
                            tapAt(startX, startY, dur, asked);
                        }
                    } else {
                        long dur = SystemClock.uptimeMillis() - downTime;
                        Path p = oldPath;
                        if (!moved) {
                            dur = dur >= 450 ? Math.min(dur, 3000) : 80;
                            tapAt(startX, startY, dur, asked);
                        } else {
                            p.lineTo(x, y);
                            dur = Math.max(120, Math.min(dur, 3000));
                            gesture(p, dur);
                        }
                        oldPath = null;
                    }
                    break;
                default:
                    break;
            }
        });
    }

    /** Android 8+: keeps the finger on the screen and moves it piece by piece. */
    private void segment(Path p, boolean first, boolean willContinue) {
        RemoteInputService s = svc();
        if (s == null) return;
        try {
            GestureDescription.StrokeDescription sd;
            long dur = first ? 1 : Math.max(1, Math.min(60, SystemClock.uptimeMillis() - lastSeg));
            if (first || stroke == null) {
                sd = new GestureDescription.StrokeDescription(p, 0, dur, willContinue);
            } else {
                sd = ((GestureDescription.StrokeDescription) stroke).continueStroke(p, 0, dur, willContinue);
            }
            stroke = willContinue ? sd : null;
            lastSeg = SystemClock.uptimeMillis();
            s.dispatchGesture(new GestureDescription.Builder().addStroke(sd).build(), null, null);
        } catch (Exception e) {
            stroke = null;
        }
    }

    @Override
    public void scroll(int dy) {
        if (dy == 0) return;
        h.post(() -> {
            // Fast turning used to do nothing at all until it stopped, and then most of the steps were lost. Now it moves at once; what comes
            // during a swipe waits for the next one — at most two of them, so that it doesn't go on scrolling long after.
            if (dy > 0 != scrollAcc > 0) scrollAcc = 0;   // the other way: what is left of the old one no longer counts
            scrollAcc = Math.max(-2 * SCROLL_STEPS, Math.min(2 * SCROLL_STEPS, scrollAcc + dy));
            if (scrollBusy || scrollAcc == 0) return;
            scrollBusy = true;
            h.postDelayed(flushScroll, 30);
        });
    }

    private void doScroll() {
        int n = Math.max(-SCROLL_STEPS, Math.min(SCROLL_STEPS, scrollAcc));
        if (n == 0 || leftDown) {
            scrollAcc = 0;
            scrollBusy = false;
            return;
        }
        scrollAcc -= n;
        scrollBusy = true;
        Point s = screen();
        float cx = hoverX >= 0 ? hoverX : s.x / 2f;
        float cy = hoverY >= 0 ? hoverY : s.y / 2f;
        float dist = Math.min(s.y * 0.6f, Math.abs(n) * s.y / 7f);
        // wheel up (dy > 0) → content should come down → finger moves down
        float y0 = clamp(n > 0 ? cy - dist / 2 : cy + dist / 2, 5, s.y - 5);
        float y1 = clamp(n > 0 ? cy + dist / 2 : cy - dist / 2, 5, s.y - 5);
        Path p = new Path();
        p.moveTo(clamp(cx, 5, s.x - 5), y0);
        p.lineTo(clamp(cx, 5, s.x - 5), y1);
        gesture(p, SCROLL_MS);
        h.postDelayed(scrollDone, SCROLL_MS + 20);     // a new swipe would cut this one off
    }

    private static float clamp(float v, float a, float b) {
        return Math.max(a, Math.min(b, v));
    }

    /** Edge swipe: top to bottom = notifications (long/second time = quick settings),
     *  bottom to top = home (hold at the top = recent apps). true = executed as a gesture. */
    private boolean edgeSwipe(int e, float x, float y, Point s) {
        float need = s.y * 0.06f;
        long now = SystemClock.uptimeMillis();
        if (e == 1 && y - startY > need) {
            // 6.4: pulling from the right half = control center / quick settings (Wi-Fi here), left half = notifications
            boolean quick = startX > s.x * 0.5f || (y - startY) > s.y * 0.45f || now - shadeOpenedAt < 20_000;
            global(quick ? AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                         : AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
            shadeOpenedAt = quick ? 0 : now;
            return true;
        }
        if (e == 2 && startY - y > need) {
            boolean held = now - downTime > 900;
            global(held ? AccessibilityService.GLOBAL_ACTION_RECENTS : AccessibilityService.GLOBAL_ACTION_HOME);
            shadeOpenedAt = 0;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------ protected system windows
    /** In these packages buttons are "sensitive" (installer, permissions, Play Protect) — clicked directly instead of touched. */
    private static final String[] SECURE_PKGS = {
            "packageinstaller", "permissioncontroller", "com.android.settings", "com.samsung.android.settings",
            "com.android.vending", "com.google.android.gms", "com.samsung.android.sm",
            "com.samsung.android.lool", "com.android.intentresolver"};

    private static boolean securePkg(CharSequence pkg) {
        if (pkg == null) return false;
        String p = pkg.toString();
        for (String s : SECURE_PKGS) if (p.contains(s)) return true;
        return false;
    }

    /** Goes up when a phone button had to overtake a tap that was still waiting: that tap is out of date then. */
    private volatile int overtaken;

    /** Short tap: in a protected window click the button directly (ACTION_CLICK), otherwise a normal touch.
     *  Finding out which window it is asks the app in front and waits for it, up to 5 s when that app hangs. The input after it waits as
     *  well, so that everything stays in order; only the phone's own buttons may overtake it (see phoneAction). */
    private void tapAt(float x, float y, long dur, int before) {
        if (dur < 400 && nodeClick(x, y, before)) return;
        if (overtaken != before) return;                   // "Home" was pressed meanwhile: another screen is there now
        Path p = new Path();
        p.moveTo(x, y);
        gesture(p, dur);
    }

    private boolean nodeClick(float x, float y, int before) {
        RemoteInputService s = svc();
        if (s == null) return false;
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = s.getWindows();
            android.view.accessibility.AccessibilityWindowInfo top = null;
            android.graphics.Rect r = new android.graphics.Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {   // sorted top to bottom
                w.getBoundsInScreen(r);
                if (!r.contains((int) x, (int) y)) continue;
                if (top == null || w.getLayer() > top.getLayer()) top = w;
            }
            if (top == null) return false;
            AccessibilityNodeInfo root = top.getRoot();
            if (root == null || !securePkg(root.getPackageName())) return false;
            AccessibilityNodeInfo hit = deepest(root, (int) x, (int) y, r);
            AccessibilityNodeInfo n = hit;
            while (n != null && !n.isClickable()) n = n.getParent();     // nearest clickable parent
            if (n == null || !n.isEnabled()) return false;
            if (overtaken != before) return true;
            return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Exception e) {
            return false;
        }
    }

    /** Deepest visible node containing the point. */
    private static AccessibilityNodeInfo deepest(AccessibilityNodeInfo n, int x, int y, android.graphics.Rect r) {
        AccessibilityNodeInfo best = n;
        for (int depth = 0; depth < 64; depth++) {
            AccessibilityNodeInfo next = null;
            for (int i = best.getChildCount() - 1; i >= 0; i--) {         // the topmost child comes last
                AccessibilityNodeInfo c = best.getChild(i);
                if (c == null || !c.isVisibleToUser()) continue;
                c.getBoundsInScreen(r);
                if (r.contains(x, y)) { next = c; break; }
            }
            if (next == null) break;
            best = next;
        }
        return best;
    }

    private void gesture(Path p, long dur) {
        RemoteInputService s = svc();
        if (s == null) return;
        try {
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, dur)))
                    .build();
            s.dispatchGesture(g, null, null);
        } catch (Exception ignored) {
        }
    }

    private void global(int action) {
        RemoteInputService s = svc();
        if (s != null) s.performGlobalAction(action);
    }

    // ------------------------------------------------------------ phone buttons
    /** In its turn like everything else; but when a tap waits for an app that hangs, "Home" and "Back" must still work. */
    @Override
    public void phoneAction(String a) {
        java.util.concurrent.atomic.AtomicBoolean once = new java.util.concurrent.atomic.AtomicBoolean();
        h.post(() -> {
            if (once.compareAndSet(false, true)) press(a);
        });
        main.postDelayed(() -> {
            if (!once.compareAndSet(false, true)) return;
            if (!a.startsWith("vol_") && !"mute".equals(a)) overtaken++;
            press(a);
        }, 500);
    }

    private void press(String a) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        switch (a) {
            case "back": global(AccessibilityService.GLOBAL_ACTION_BACK); break;
            case "home": global(AccessibilityService.GLOBAL_ACTION_HOME); break;
            case "recents": global(AccessibilityService.GLOBAL_ACTION_RECENTS); break;
            case "notifications": global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS); break;
            case "quick_settings": global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS); break;
            case "power": global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG); break;
            case "wake":                                    // wake the screen and keep it on
                wakeOneShot();
                if (sessionKeep) resumeKeep();
                else acquireKeepOn();
                break;
            case "lock":
                pauseKeep();                                // 5.4: also stop keeping it on during the connection
                releaseKeepOn();                            // release keep-on, then lock
                if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
                break;
            case "screenshot":
                if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                break;
            case "vol_up":
                if (HostService.mutedByApp()) break;        // the phone is silent on purpose; this would switch its speaker on again
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                break;
            case "vol_down":
                if (HostService.mutedByApp()) break;
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                break;
            case "mute":
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------ keyboard
    @Override
    public void key(boolean down, String special, String ch) {
        h.post(() -> {
            if (special != null && isMod(special)) {
                if (down) mods.add(special);
                else mods.remove(special);
                return;
            }
            if (!down) return;
            boolean ctrl = mods.contains("ctrl_l") || mods.contains("ctrl_r");
            if (ch != null) {
                if (ctrl) {
                    switch (ch.toLowerCase()) {
                        case "c": copySelection(false); return;
                        case "x": copySelection(true); return;
                        case "v":
                            // Before Ctrl+V the PC sends its clipboard ('C'), which is written on the main thread.
                            // Paste AFTER that — otherwise the old clipboard gets pasted.
                            main.post(() -> h.post(() -> {
                                if (ime() && Ime.menu(android.R.id.paste)) return;
                                nodeAction(AccessibilityNodeInfo.ACTION_PASTE);
                            }));
                            return;
                        case "a":
                            if (ime() && Ime.menu(android.R.id.selectAll)) return;
                            selectAll(); return;
                        case "z":
                            if (ime()) Ime.key(android.view.KeyEvent.KEYCODE_Z, android.view.KeyEvent.META_CTRL_ON);
                            return;
                        default: return;
                    }
                }
                insert(ch);
                return;
            }
            if (special == null) return;
            switch (special) {
                case "space": insert(" "); break;
                case "backspace": backspace(); break;
                case "enter": enter(); break;
                case "esc": global(AccessibilityService.GLOBAL_ACTION_BACK); break;
                case "tab":
                    if (!navKey(android.view.KeyEvent.KEYCODE_TAB)) insert("\t");
                    break;
                case "delete": navKey(android.view.KeyEvent.KEYCODE_FORWARD_DEL); break;
                case "left": navKey(android.view.KeyEvent.KEYCODE_DPAD_LEFT); break;
                case "right": navKey(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); break;
                case "up": navKey(android.view.KeyEvent.KEYCODE_DPAD_UP); break;
                case "down": navKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN); break;
                case "home": navKey(android.view.KeyEvent.KEYCODE_MOVE_HOME); break;
                case "end": navKey(android.view.KeyEvent.KEYCODE_MOVE_END); break;
                case "page_up": navKey(android.view.KeyEvent.KEYCODE_PAGE_UP); break;
                case "page_down": navKey(android.view.KeyEvent.KEYCODE_PAGE_DOWN); break;
                case "cmd":
                case "cmd_r": global(AccessibilityService.GLOBAL_ACTION_HOME); break;
                case "menu": global(AccessibilityService.GLOBAL_ACTION_RECENTS); break;
                case "print_screen":
                    if (Build.VERSION.SDK_INT >= 28) global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                    break;
                default: break;
            }
        });
    }

    private static boolean isMod(String s) {
        return s.startsWith("ctrl") || s.startsWith("alt") || s.startsWith("shift");
    }

    private AccessibilityNodeInfo focused() {
        RemoteInputService s = svc();
        if (s == null) return null;
        try {
            AccessibilityNodeInfo n = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n != null && n.isEditable()) return n;
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Android 13+: can we type like a keyboard (is a text field focused)? */
    private static boolean ime() {
        return Build.VERSION.SDK_INT >= 33 && Ime.available();
    }

    /** Arrows, Delete, Home/End, etc. — with selection if Shift is held. Android 13+ only (keyboard mode). */
    private boolean navKey(int code) {
        if (!ime()) return false;
        int meta = 0;
        if (mods.contains("shift") || mods.contains("shift_r")) meta |= android.view.KeyEvent.META_SHIFT_ON;
        if (mods.contains("ctrl_l") || mods.contains("ctrl_r")) meta |= android.view.KeyEvent.META_CTRL_ON;
        return Ime.key(code, meta);
    }

    /** The REAL text in the field — the hint shown in an empty field ("Send a message") doesn't count. */
    private static String currentText(AccessibilityNodeInfo n) {
        try { n.refresh(); } catch (Exception ignored) {}               // no stale copy
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) return "";
        String s = t.toString();
        if (Build.VERSION.SDK_INT >= 26) {
            if (n.isShowingHintText()) return "";
            CharSequence hint = n.getHintText();
            if (hint != null && hint.length() > 0 && s.contentEquals(hint)) return "";
        }
        CharSequence desc = n.getContentDescription();               // some apps keep the hint here
        if (desc != null && s.contentEquals(desc) && n.getTextSelectionStart() <= 0) return "";
        return s;
    }

    private void setText(AccessibilityNodeInfo n, String text, int cursor) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    private int[] selection(AccessibilityNodeInfo n, int len) {
        int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd();
        if (a < 0 || b < 0 || a > len || b > len) return new int[]{len, len};
        return new int[]{Math.min(a, b), Math.max(a, b)};
    }

    private void insert(String s) {
        if (ime() && Ime.commit(s)) return;                         // Android 13+: as a keyboard
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        setText(n, t.substring(0, sel[0]) + s + t.substring(sel[1]), sel[0] + s.length());
    }

    private void backspace() {
        if (navKey(android.view.KeyEvent.KEYCODE_DEL)) return;      // Ctrl+Backspace = delete word
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        if (sel[0] != sel[1]) {
            setText(n, t.substring(0, sel[0]) + t.substring(sel[1]), sel[0]);
        } else if (sel[0] > 0) {
            int st = t.offsetByCodePoints(sel[0], -1);
            setText(n, t.substring(0, st) + t.substring(sel[0]), st);
        }
    }

    private void enter() {
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            boolean ok = n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            if (ok) return;
        }
        if (n.isMultiLine()) insert("\n");
    }

    private void selectAll() {
        AccessibilityNodeInfo n = focused();
        if (n == null) return;
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentText(n).length());
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    /** Ctrl+C / Ctrl+X: copies the selected text on the phone and also sends it to the computer. */
    private void copySelection(boolean cut) {
        AccessibilityNodeInfo n = focused();
        if (n == null) {
            // not a text field — could be selected plain text
            RemoteInputService s = svc();
            if (s == null) return;
            try {
                AccessibilityNodeInfo f = s.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
                if (f != null) f.performAction(AccessibilityNodeInfo.ACTION_COPY);
            } catch (Exception ignored) {
            }
            return;
        }
        String t = currentText(n);
        int[] sel = selection(n, t.length());
        String picked = sel[0] != sel[1] ? t.substring(sel[0], sel[1]) : "";
        n.performAction(cut ? AccessibilityNodeInfo.ACTION_CUT : AccessibilityNodeInfo.ACTION_COPY);
        if (!picked.isEmpty()) {
            Consumer<String> sink = clipboardSink;
            if (sink != null) sink.accept(picked);
        }
    }

    private void nodeAction(int action) {
        AccessibilityNodeInfo n = focused();
        if (n != null) n.performAction(action);
    }

    // ------------------------------------------------------------ misc
    @Override
    public void clipboard(String text) {
        lastClipFromRemote = text;
        Runnable hook = remoteClipHook;
        if (hook != null) hook.run();
        main.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("port2port", text));
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void release() {
        h.post(() -> {
            h.removeCallbacks(beginLive);
            if (leftDown && live() && liveStarted && stroke != null) {   // don't leave a finger on the screen
                Path p = new Path();
                p.moveTo(lastX, lastY);
                segment(p, false, false);
            }
            leftDown = false;
            liveStarted = false;
            stroke = null;
            oldPath = null;
            mods.clear();
            releaseKeepOn();                 // session ended — stop keeping the screen on
        });
    }

    void quit() {
        h.getLooper().quitSafely();
    }
}
