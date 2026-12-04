package app.foxtv.home;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * The HOME button on Fire OS 7 and 8. Ported from dumbtv home's Guard (MIT, humblemuzzu/dumbtv),
 * which measured all of this on real TVs:
 *
 * Fire OS keeps HOME bound to Amazon's protected launcher and handles the key before any
 * accessibility filter sees it, so this service waits for Amazon's home window and replaces it.
 * A plain startActivity right after HOME is held back 5 s by Android's app-switch delay; a launch
 * from an alarm comes from system_server and is exempt, and fires at once with min_futurity=0
 * (set by foxtv.sh). Amazon's home is covered with a black overlay until ours has drawn, and
 * Android 11 only lets an app with a visible window start an activity, which the cover is.
 *
 * It only listens to window-state changes, and never reads what is on the screen.
 */
public final class Guard extends AccessibilityService {
    static final String AMAZON = "com.amazon.tv.launcher";
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final long COVER_MAX_MS = 1500;
    private static final long LAUNCH_FALLBACK_MS = 150;
    private static final long REPEAT_MS = 1000;
    private static final long SHOWN_DELAY_MS = Build.VERSION.SDK_INT >= 34 ? 300 : 0;

    private static volatile boolean paused;
    private static Guard running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable uncover = this::uncover;
    private final Runnable launch = () -> home(this, 0);
    private final Runnable retry = this::retryHome;
    private final Runnable watchStream = this::watchStream;
    /** The AirPlay receiver showed a stream (no tab bar) since it came to the front. */
    private boolean streamSeen;
    /** The receiver is in front; since when; and whether the user opened it from FoxTV. */
    private boolean receiverFront, userSession;
    private int noMenu;
    private long receiverSince;
    private static volatile long userOpened, warmUp;
    /** How long a covered receiver may wait for a picture (longer while FoxTV starts it itself). */
    private long noStreamLimit = NO_STREAM_MS;
    /** Wait this long for a picture before an unasked receiver is sent back. */
    private static final long NO_STREAM_MS = 3000;

    /** FoxTV opens the receiver on purpose (its settings, or back to full screen). */
    static void openedByUser() {
        userOpened = SystemClock.uptimeMillis();
    }

    /** True once the service runs and its black cover exists. */
    static boolean ready() {
        return running != null && running.cover != null;
    }

    /** FoxTV starts the receiver under the cover to bring its server up; Home calls bringHome(). */
    static void warmUp() {
        warmUp = SystemClock.uptimeMillis();
    }

    /** Back to FoxTV from a covered receiver (a bound accessibility service may start activities). */
    static void bringHome() {
        Guard g = running;
        if (g == null || !g.receiverFront) return;          // FoxTV (or another app) is already back
        try {
            g.startActivity(new Intent(g, Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException ignored) {
        }
        home(g, 300);
    }
    private View cover;
    private boolean onAmazonHome, pending;
    private long lastLaunch;

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!Home.inFront && !paused && onAmazonHome) launchWhenCovered();
        }
    };

    /** Called by Home when it is in front: a queued launch must not pull the user back later. */
    static void arrived(Context c) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        alarms.cancel(launchIntent(c));
    }

    /** Called once Home has drawn. */
    static void shown() {
        if (running != null) running.uncover();
    }

    /**
     * True while a picture-in-picture window of this package is on screen. Only the window list
     * is used: whether a window is PiP and which app it belongs to, never what it shows.
     */
    static boolean pipOf(String pkg) {
        Guard g = running;
        if (g == null) return false;
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows;
        try {
            windows = g.getWindows();
        } catch (RuntimeException e) {
            return false;
        }
        boolean found = false;
        for (android.view.accessibility.AccessibilityWindowInfo w : windows) {
            if (!found && inPip(w)) {
                android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                if (root != null) {
                    found = pkg.contentEquals(root.getPackageName() == null ? "" : root.getPackageName());
                    root.recycle();
                }
            }
            w.recycle();
        }
        return found;
    }

    /** AccessibilityWindowInfo.isInPictureInPictureMode (Android 8+), which this build cannot name. */
    private static boolean inPip(android.view.accessibility.AccessibilityWindowInfo w) {
        try {
            Object r = w.getClass().getMethod("isInPictureInPictureMode").invoke(w);
            return Boolean.TRUE.equals(r);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Opens Amazon's home and leaves it there until the user opens another app. */
    static void amazon(Context c) {
        paused = true;
        if (running != null) running.cancelRetry();
        try {
            c.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setPackage(AMAZON).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            paused = false;
        }
    }

    private static void home(Context c, long delayMs) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs,
                launchIntent(c));
    }

    private static PendingIntent launchIntent(Context c) {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setClass(c, Home.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT,
                ActivityOptions.makeCustomAnimation(c, 0, 0).toBundle());
    }

    @Override
    protected void onServiceConnected() {
        running = this;
        View view = new View(this);
        view.setVisibility(View.GONE);
        view.setBackgroundColor(Color.BLACK);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        lp.windowAnimations = 0;
        ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(view, lp);
        cover = view;
        registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
        handler.postDelayed(this::checkFront, 500);
        handler.postDelayed(this::checkFront, 3000);       // the receiver may open just after
    }

    @Override
    public void onDestroy() {
        cancelRetry();
        handler.removeCallbacks(uncover);
        handler.removeCallbacks(launch);
        handler.removeCallbacks(watchStream);
        try {
            unregisterReceiver(screenOn);
        } catch (IllegalArgumentException ignored) {
        }
        if (cover != null) ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(cover);
        if (running == this) running = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = e.getPackageName(), cls = e.getClassName();
        if (pkg == null) return;
        // The AirPlay receiver only counts as watching once it shows a picture (watchStream);
        // FoxTV's hidden start of it, or an iPhone knocking, must not switch the light.
        if (!Home.AIRPLAY.contentEquals(pkg)) Hue.onForeground(this, pkg.toString());
        if (Home.AIRPLAY.contentEquals(pkg)) {
            receiverInFront();
        } else if (!"com.android.systemui".contentEquals(pkg) && !"android".contentEquals(pkg)
                && !(getPackageName().contentEquals(pkg) && cls != null && View.class.getName().contentEquals(cls))) {
            // (our own black cover appearing is no change of app)
            // Another app took over from a covered receiver: lift the cover (Amazon's home keeps
            // it, as it is replaced by FoxTV under the same cover).
            if (receiverFront && !userSession && !streamSeen && !AMAZON.contentEquals(pkg)
                    && !getPackageName().contentEquals(pkg)) uncover();
            receiverFront = false;
            handler.removeCallbacks(watchStream);
        }
        if (!AMAZON.contentEquals(pkg)) {
            if ("com.android.systemui".contentEquals(pkg) || "android".contentEquals(pkg)) return;
            boolean own = getPackageName().contentEquals(pkg);
            // Our cover, or a Home event that arrives after Home already lost the screen, says
            // nothing about what is in front.
            if (own && cls != null && (View.class.getName().contentEquals(cls)
                    || (!Home.inFront && Home.class.getName().contentEquals(cls)))) return;
            cancelRetry();
            onAmazonHome = false;
            paused = false;
            if (!own) arrived(this);
            return;
        }
        onAmazonHome = cls != null && AMAZON_HOME.contentEquals(cls);
        if (paused || !onAmazonHome) {
            cancelRetry();
            return;
        }
        Log.i("foxtv", "Amazon home in front, bringing FoxTV up");
        pending = true;
        retryHome();
    }

    /** Fire OS can leave Amazon's home on top after a burst of presses: retry once a second. */
    private void retryHome() {
        handler.removeCallbacks(retry);
        if (running != this || paused || !onAmazonHome || Home.inFront) {
            pending = false;
            return;
        }
        if (!pending) return;
        long now = SystemClock.uptimeMillis();
        long wait = Math.max(0, lastLaunch + REPEAT_MS - now);
        if (wait == 0) {
            lastLaunch = now;
            launchWhenCovered();
            wait = REPEAT_MS;
        }
        handler.postAtTime(retry, now + wait);
    }

    /**
     * While the AirPlay receiver is in front: when its stream ends it falls back to its own menu,
     * and FoxTV comes back instead. Only the window's structure is checked (the menu has a tab
     * bar with a selected tab, the stream has none), never any text. If the receiver opened by
     * itself, it stays under the black cover until a picture shows; with none within 3 s FoxTV
     * comes back, so its menu is never seen. Opened from FoxTV on purpose (its settings), it stays.
     */
    private void watchStream() {
        if (!receiverFront) return;
        // The receiver's full-screen window, from the window list: a window that opened by itself
        // is often not the "active" one on Fire OS, so asking for the active window misses it.
        android.view.accessibility.AccessibilityNodeInfo root = receiverRoot();
        if (root == null) {
            if (SystemClock.uptimeMillis() - receiverSince < 15000) handler.postDelayed(watchStream, 500);
            else Log.i("foxtv", "AirPlay receiver window not readable");
            return;
        }
        boolean menu = hasSelected(root, new int[] {400});
        root.recycle();
        long since = SystemClock.uptimeMillis() - receiverSince;
        boolean unasked = !streamSeen && !userSession && since >= noStreamLimit;
        // A picture only counts when seen twice in a row and not in the very first moment: the
        // receiver's first frames (before its tab bar is laid out) have no selected tab either.
        noMenu = menu ? 0 : noMenu + 1;
        if (!menu && !streamSeen && noMenu >= 2 && since >= 600) {
            if (!userSession) uncover();                      // a real picture: show it at once
            streamSeen = true;
            Hue.onForeground(this, Home.AIRPLAY);             // now it is watching
        } else if (menu && (streamSeen || unasked)) {
            // Ended, or opened by itself without a picture: an iPhone that only knocked briefly
            // (it does so when the receiver appears on the network, e.g. after a reboot).
            Log.i("foxtv", streamSeen ? "AirPlay stream ended, back to FoxTV" : "AirPlay opened without a stream, back to FoxTV");
            streamSeen = false;
            receiverFront = false;
            try {
                startActivity(new Intent(this, Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            } catch (RuntimeException ignored) {
            }
            home(this, 300);                                // fallback, cancelled once Home is in front
            return;
        }
        handler.postDelayed(watchStream, streamSeen || userSession ? 1000 : 300);
    }

    /** The AirPlay receiver is (or was already) in front: start watching it. */
    private void receiverInFront() {
        if (!receiverFront) {
            long now = SystemClock.uptimeMillis();
            Log.i("foxtv", "AirPlay receiver in front" + (now - userOpened < 5000 ? " (opened from FoxTV)" : ", opened by itself"));
            receiverFront = true;
            streamSeen = false;
            noMenu = 0;
            receiverSince = now;
            userSession = now - userOpened < 5000;
            noStreamLimit = now - warmUp < 5000 ? 8000 : NO_STREAM_MS;
            // Opened by itself (an iPhone knocking): hide it under the black cover until a
            // picture shows; its menu is never seen.
            if (!userSession && cover != null) {
                cover.setVisibility(View.VISIBLE);
                handler.removeCallbacks(uncover);
                handler.postDelayed(uncover, noStreamLimit + 2500);
            }
        }
        handler.removeCallbacks(watchStream);
        handler.postDelayed(watchStream, userSession ? 1000 : 300);
    }

    /** The root of the receiver's full-screen window (not a picture-in-picture one), or null. */
    private android.view.accessibility.AccessibilityNodeInfo receiverRoot() {
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows;
        try {
            windows = getWindows();
        } catch (RuntimeException e) {
            return null;
        }
        android.view.accessibility.AccessibilityNodeInfo found = null;
        for (android.view.accessibility.AccessibilityWindowInfo w : windows) {
            if (found == null && w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                    && !inPip(w)) {
                android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                if (root != null) {
                    if (Home.AIRPLAY.contentEquals(root.getPackageName() == null ? "" : root.getPackageName())) found = root;
                    else root.recycle();
                }
            }
            w.recycle();
        }
        return found;
    }

    /**
     * Android binds this service a little after boot. Whatever came up before that sent no window
     * event, so look once at what is in front: the receiver may already be open on its own.
     */
    private void checkFront() {
        if (receiverFront) return;
        android.view.accessibility.AccessibilityNodeInfo root = receiverRoot();
        if (root == null) return;
        root.recycle();
        Log.i("foxtv", "AirPlay receiver was already open when FoxTV's service started");
        receiverInFront();
    }

    /** Any selected node (the receiver's current tab); budget caps the walk. */
    private static boolean hasSelected(android.view.accessibility.AccessibilityNodeInfo n, int[] budget) {
        if (n.isSelected()) return true;
        for (int i = 0; i < n.getChildCount() && budget[0]-- > 0; i++) {
            android.view.accessibility.AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            boolean hit = hasSelected(c, budget);
            c.recycle();
            if (hit) return true;
        }
        return false;
    }

    private void cancelRetry() {
        handler.removeCallbacks(retry);
        pending = false;
    }

    private void launchWhenCovered() {
        handler.removeCallbacks(launch);
        if (cover == null) {
            home(this, 0);
            return;
        }
        boolean shown = cover.getVisibility() == View.VISIBLE;
        showCover();
        if (shown) {
            home(this, 0);
            return;
        }
        cover.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                cover.getViewTreeObserver().removeOnPreDrawListener(this);
                handler.removeCallbacks(launch);
                home(Guard.this, SHOWN_DELAY_MS);
                return true;
            }
        });
        handler.postDelayed(launch, LAUNCH_FALLBACK_MS);
    }

    private void showCover() {
        if (cover == null) return;
        cover.setVisibility(View.VISIBLE);
        handler.removeCallbacks(uncover);
        handler.postDelayed(uncover, COVER_MAX_MS);
    }

    private void uncover() {
        handler.removeCallbacks(uncover);
        if (cover != null) cover.setVisibility(View.GONE);
        if (Home.inFront) cancelRetry();
    }

    @Override
    public void onInterrupt() {}
}
