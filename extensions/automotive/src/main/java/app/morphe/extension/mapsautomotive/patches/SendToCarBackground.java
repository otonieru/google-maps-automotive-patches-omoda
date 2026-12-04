package app.morphe.extension.mapsautomotive.patches;

import android.content.Context;
import android.provider.Settings;

import app.morphe.extension.shared.Utils;

/**
 * Send to car in the background: Maps opens a sent trip at once only when it is in front or holds
 * START_ACTIVITIES_FROM_BACKGROUND, a system-only permission a re-signed Maps never gets; otherwise it only posts a
 * notification, which head units whose launcher covers the notifications never show. Android 10 also lets an app
 * that may draw over other apps start a screen from the background, so that counts too.
 *
 * Allow it with "Display over other apps" for Maps, or once over ADB:
 * adb shell appops set app.morphe.android.apps.maps.automotive SYSTEM_ALERT_WINDOW allow
 */
@SuppressWarnings("unused")
public final class SendToCarBackground {
    private static final String TAG = "MorpheSendToCar";
    private static volatile Boolean lastLogged;

    private SendToCarBackground() {
    }

    /** Patch: the handler's START_ACTIVITIES_FROM_BACKGROUND answer. Returns it, or whether Maps may draw over apps. */
    public static boolean canStartFromBackground(boolean granted) {
        if (granted) return true;
        try {
            if (!SafeMode.on(SafeMode.SEND_TO_CAR)) return false;
            Context context = Utils.isContextSet() ? Utils.getContext() : null;
            boolean overlay = context != null && canDrawOverlays(context);
            if (lastLogged == null || lastLogged != overlay) {
                lastLogged = overlay;
                ReportLog.i(TAG, overlay
                        ? "Maps may draw over other apps: a sent trip opens now, even in the background"
                        : "Maps may not draw over other apps: a sent trip in the background only posts a notification."
                        + " Allow \"Display over other apps\" for Maps, or: adb shell appops set "
                        + (context == null ? "<package>" : context.getPackageName()) + " SYSTEM_ALERT_WINDOW allow");
            }
            return overlay;
        } catch (Throwable error) {
            ReportLog.w(TAG, "background start check failed", error);
            return false;
        }
    }

    static boolean canDrawOverlays(Context context) {
        try {
            return Settings.canDrawOverlays(context);
        } catch (Throwable error) {
            return false;
        }
    }
}
