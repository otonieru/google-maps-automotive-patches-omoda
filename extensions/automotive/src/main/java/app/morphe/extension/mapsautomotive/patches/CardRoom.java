package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;

import java.lang.ref.WeakReference;

/**
 * Room for MyLauncher's music card (fork patch, Chery Omoda).
 * <p>
 * MyLauncher 3.36's "Music player and Dock over Maps" lets Maps fill the screen and floats its dock and a music card
 * over the map. Maps does not know they are there, so its search bar, buttons and turn cards could sit under them.
 * <p>
 * MyLauncher answers, through its provider {@code content://com.mylauncher.uidensity} (method "overlay"), how far
 * the dock and the card cover the screen from its left and right edges, in screen pixels, while the mode is in
 * effect (zeros otherwise), and announces changes on {@code .../overlay}. This class adds that width, less the part
 * outside Maps' window, to the window insets Maps' screen gets on that side. Maps lays out its controls inside its
 * insets (its car "safe area") while the map itself still draws across the whole window, so the controls move into
 * the free area and the map keeps running under the dock and the card.
 * <p>
 * Main process only. Without MyLauncher, or with the mode off, nothing changes. The patch's switch in the report
 * screen's Extra features turns it off.
 */
public final class CardRoom {
    private static final String TAG = "MorpheCardRoom";
    private static final Uri PROVIDER = Uri.parse("content://com.mylauncher.uidensity");
    private static final Uri CHANGES = Uri.parse("content://com.mylauncher.uidensity/overlay");

    private static volatile Context appContext;
    private static volatile Handler worker;
    private static final Handler main = new Handler(Looper.getMainLooper());
    /** Covered from the screen's left and right edges, screen px. */
    private static volatile int coveredLeft, coveredRight;
    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static boolean started;
    private static String logged;

    private CardRoom() {
    }

    /** Injection point: the first instruction of Maps' Application.onCreate. */
    public static void onApplicationCreate(Context context) {
        try {
            if (started) return;
            String process = Application.getProcessName();
            if (process == null || !process.equals(context.getPackageName())) return;
            if (!SafeMode.on(context, SafeMode.CARD_ROOM)) return;
            Context app = context.getApplicationContext();
            if (!(app instanceof Application)) return;
            started = true;
            appContext = app;
            HandlerThread thread = new HandlerThread(TAG);
            thread.start();
            worker = new Handler(thread.getLooper());
            ((Application) app).registerActivityLifecycleCallbacks(new Callbacks());
            try {
                app.getContentResolver().registerContentObserver(CHANGES, false, new ContentObserver(worker) {
                    @Override
                    public void onChange(boolean selfChange) {
                        query();
                    }
                });
            } catch (Throwable error) {
                ReportLog.i(TAG, "MyLauncher not found: no music card room");
            }
            worker.post(CardRoom::query);
        } catch (Throwable error) {
            ReportLog.w(TAG, "not started", error);
        }
    }

    // Worker thread: ask MyLauncher, then re-apply the insets if anything changed.
    private static void query() {
        int left = 0, right = 0;
        try {
            Bundle out = appContext.getContentResolver().call(PROVIDER, "overlay", null, null);
            if (out != null && out.getBoolean("active", false)) {
                left = Math.max(0, out.getInt("left", 0));
                right = Math.max(0, out.getInt("right", 0));
            }
        } catch (Throwable error) {
            // MyLauncher not installed, or an older one without "overlay".
        }
        if (left == coveredLeft && right == coveredRight) return;
        coveredLeft = left;
        coveredRight = right;
        String line = "Covered by MyLauncher: left " + left + " px, right " + right + " px";
        if (!line.equals(logged)) {
            logged = line;
            ReportLog.i(TAG, line);
        }
        main.post(CardRoom::reapply);
    }

    private static void reapply() {
        Activity activity = current.get();
        if (activity == null) return;
        View content = activity.findViewById(android.R.id.content);
        if (content != null) content.requestApplyInsets();
    }

    private static void attach(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        content.setOnApplyWindowInsetsListener((view, insets) -> view.onApplyWindowInsets(withRoom(view, insets)));
        content.requestApplyInsets();
    }

    /** The insets plus the part of the dock and card that lies over this view, on each side. */
    static WindowInsets withRoom(View view, WindowInsets insets) {
        int left = coveredLeft, right = coveredRight;
        if (left == 0 && right == 0) return insets;
        try {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            int screenWidth = view.getResources().getDisplayMetrics().widthPixels;
            int width = view.getWidth();
            if (width <= 0) return insets;
            int extraLeft = clamp(left - at[0], width / 2);
            int extraRight = clamp(at[0] + width - (screenWidth - right), width / 2);
            if (extraLeft == 0 && extraRight == 0) return insets;
            return insets.replaceSystemWindowInsets(
                    Math.max(insets.getSystemWindowInsetLeft(), extraLeft),
                    insets.getSystemWindowInsetTop(),
                    Math.max(insets.getSystemWindowInsetRight(), extraRight),
                    insets.getSystemWindowInsetBottom());
        } catch (Throwable error) {
            ReportLog.w(TAG, "insets not changed", error);
            return insets;
        }
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }

    private static final class Callbacks implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityResumed(Activity activity) {
            current = new WeakReference<>(activity);
            try {
                attach(activity);
            } catch (Throwable error) {
                ReportLog.w(TAG, "not attached", error);
            }
            Handler handler = worker;
            if (handler != null) handler.post(CardRoom::query);
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle state) {
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle state) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
            if (current.get() == activity) current = new WeakReference<>(null);
        }
    }
}
