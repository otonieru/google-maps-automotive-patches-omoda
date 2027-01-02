package app.morphe.extension.mapsautomotive.patches;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Arrays;

import app.morphe.extension.shared.Utils;

/**
 * Smooth arrow: the car arrow without the back-and-forth while driving.
 * <p>
 * Maps' navigation arrow renderer starts a new 1-second curve each time a location arrives, at the arrival
 * time, aimed at the fix position plus 1 s of travel at the fix speed. Locations arrive 0.3-4 s after their own
 * timestamp, so the target can lie behind the arrow already drawn and the curve bends backwards. The patch
 * passes the curve's end value through this class:
 * <ul>
 * <li>{@link #routeEnd}: on the route (along-route distance curve): the end gets speed times the fix's age
 * (now minus the fix's elapsed-realtime timestamp, clamped to 0..2.5 s), and while the speed is above 1 m/s
 * it does not go below the drawn position plus a third of the start and end velocities (the least end at which
 * the cubic curve's control points stay in order, so the arrow does not move backwards).</li>
 * <li>{@link #freeEnd}: off the route (latitude and longitude curves): the end gets the 1-second travel along the
 * bearing times the fix's age.</li>
 * </ul>
 * <p>
 * Off returns Maps' own values unchanged. On by default (patch "Smooth arrow", switch "smooth_arrow"); a switch in the
 * "Position and arrow" row ({@link PositionArrow}); the shell sets it with
 * {@code am broadcast -a app.morphe.mapsautomotive.SMOOTH_ARROW -n <pkg>/<this>$ShellReceiver --ez on true|false}
 * (without the extra it reports). The switch applies at once. A log line per minute while the arrow moves
 * gives the counts, the ages and the clamps.
 */
@SuppressWarnings("unused")
public final class SmoothArrow {
    static final String TAG = "MorpheSmoothArrow";
    public static final String ACTION = "app.morphe.mapsautomotive.SMOOTH_ARROW";
    private static final String PREFS = "morphe_smooth_arrow";
    private static final String KEY_ON = "on";
    private static final double MAX_AGE_S = 2.5;
    /** An older fix time is a bad or replayed timestamp, not a late fix: its age counts as unknown (0). */
    private static final long MAX_TRUSTED_AGE_MS = 10_000L;
    private static final double MIN_SPEED_MPS = 1.0;
    private static final long LOG_MS = 60_000L;
    private static final int MAX_SAMPLES = 512;

    private static volatile Boolean on, safeOn;

    // Guarded by SmoothArrow.class.
    private static Class<?> elapsedClass;
    private static Method toMillis;
    private static boolean toMillisFailed;
    private static final long[] ages = new long[MAX_SAMPLES];
    private static int ageCount, routeCalls, freeCalls, ageClamps, ageIgnored, ageFailures, backClamps, routeSkipped;
    private static long logAt;

    private SmoothArrow() {
    }

    // ---- Injection points ----

    /**
     * Injection point: the end of the along-route distance curve on the route ({@code end} is Maps' own:
     * the fix's along-route distance plus 1 s of travel). {@code unitsPerMeter} is Maps' world units per meter at
     * the fix, {@code elapsed} the fix's elapsed-realtime timestamp (a Duration), {@code drawn} the drawn
     * position projected on the route, {@code velocity} the drawn velocity, {@code speed} the fix speed (units/s).
     */
    public static double routeEnd(double unitsPerMeter, Object elapsed, double drawn, double velocity, double end,
                                  double speed) {
        try {
            if (!enabled()) return end;
            long ageMs = ageMs(elapsed);
            double result = end + speed * (ageMs / 1000.0);
            boolean back = false;
            if (unitsPerMeter > 0 && speed > MIN_SPEED_MPS * unitsPerMeter) {
                double least = drawn + (Math.max(velocity, 0) + speed) / 3.0;
                if (result < least) {
                    result = least;
                    back = true;
                }
            }
            if (Double.isNaN(result) || Double.isInfinite(result)) {
                count(true, ageMs, false, true);
                return end;
            }
            count(true, ageMs, back, false);
            return result;
        } catch (Throwable error) {
            return end;
        }
    }

    /**
     * Injection point: the end of the latitude or longitude curve off the route ({@code end} is Maps' own: the
     * fix position plus {@code delta}, 1 s of travel along the bearing).
     */
    public static double freeEnd(double end, double delta, Object elapsed) {
        try {
            if (!enabled()) return end;
            long ageMs = ageMs(elapsed);
            double result = end + delta * (ageMs / 1000.0);
            if (Double.isNaN(result) || Double.isInfinite(result)) return end;
            count(false, ageMs, false, false);
            return result;
        } catch (Throwable error) {
            return end;
        }
    }

    /** Injection points: the curves' end velocities, Maps' own here (upstream gives a BYD's wheel speed). */
    public static double routeEndVelocity(double maps) {
        return maps;
    }

    public static double freeVelocity(double maps) {
        return maps;
    }

    // ---- Age ----

    /**
     * The fix's age in ms, clamped to 0..2.5 s; 0 when the timestamp is unreadable, in the future or more than
     * {@link #MAX_TRUSTED_AGE_MS} old.
     */
    private static synchronized long ageMs(Object elapsed) {
        long fixMs = fixMs(elapsed);
        if (fixMs < 0) return 0;
        long age = SystemClock.elapsedRealtime() - fixMs;
        if (age < 0) return 0;
        if (age > MAX_TRUSTED_AGE_MS) {
            ageIgnored++;
            return 0;
        }
        long max = (long) (MAX_AGE_S * 1000);
        return Math.min(age, max);
    }

    /** The Duration's milliseconds through its toMillis(), looked up once; -1 on any failure. */
    private static synchronized long fixMs(Object elapsed) {
        if (elapsed == null || toMillisFailed) return failed();
        try {
            if (toMillis == null || elapsedClass != elapsed.getClass()) {
                elapsedClass = elapsed.getClass();
                toMillis = elapsedClass.getMethod("toMillis");
            }
            Object value = toMillis.invoke(elapsed);
            if (value instanceof Long) return (Long) value;
        } catch (Throwable error) {
            toMillisFailed = true;
            ReportLog.w(TAG, "No fix timestamp (" + elapsed.getClass().getName() + "), age 0 from now on", error);
        }
        return failed();
    }

    private static long failed() {
        ageFailures++;
        return -1;
    }

    // ---- Log ----

    private static synchronized void count(boolean route, long ageMs, boolean back, boolean skipped) {
        if (route) routeCalls++;
        else freeCalls++;
        if (skipped) routeSkipped++;
        if (back) backClamps++;
        if (ageMs >= (long) (MAX_AGE_S * 1000)) ageClamps++;
        if (ageCount < MAX_SAMPLES) ages[ageCount++] = ageMs;
        long now = SystemClock.elapsedRealtime();
        if (logAt == 0) logAt = now;
        if (now - logAt < LOG_MS) return;
        long[] sorted = Arrays.copyOf(ages, ageCount);
        Arrays.sort(sorted);
        long median = sorted.length == 0 ? 0 : sorted[sorted.length / 2];
        long max = sorted.length == 0 ? 0 : sorted[sorted.length - 1];
        ReportLog.i(TAG, "last " + (now - logAt) / 1000 + " s: route " + routeCalls + ", off route " + freeCalls
                + ", age median " + median + " ms max " + max + " ms, age clamped (2.5 s) " + ageClamps
                + ", age over 10 s ignored " + ageIgnored
                + ", backwards clamped " + backClamps + ", no timestamp " + ageFailures + ", invalid kept " + routeSkipped);
        logAt = now;
        ageCount = routeCalls = freeCalls = ageClamps = ageIgnored = ageFailures = backClamps = routeSkipped = 0;
    }

    // ---- Switch ----

    /** The safe-mode switch (fixed for the process, read once: this runs for every curve) and the owner's choice. */
    static boolean enabled() {
        Boolean safe = safeOn;
        if (safe == null) {
            safe = SafeMode.on(SafeMode.SMOOTH_ARROW);
            safeOn = safe;
        }
        if (!safe) return false;
        Boolean value = on;
        if (value != null) return value;
        Context context = Utils.isContextSet() ? Utils.getContext() : null;
        if (context == null) return true;
        value = chosen(context);
        on = value;
        ReportLog.i(TAG, "Smooth arrow " + (value ? "on" : "off"));
        return value;
    }

    /** The owner's choice in the "Position and arrow" row, on by default. */
    static boolean chosen(Context context) {
        return prefs(context).getBoolean(KEY_ON, true);
    }

    static void setChosen(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_ON, value).apply();
        on = value;
        ReportLog.i(TAG, "Smooth arrow set " + (value ? "on" : "off"));
    }

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        return (app != null ? app : context).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** For the problem report (main process). */
    static synchronized JSONObject report(Context context) throws JSONException {
        return new JSONObject()
                .put("on", SafeMode.on(SafeMode.SMOOTH_ARROW) && chosen(context))
                .put("chosen", chosen(context))
                .put("timestamp_failed", toMillisFailed);
    }

    /** For the shell (adb), which holds android.permission.DUMP: --ez on true|false sets the choice; without it, reports. */
    public static final class ShellReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            if (intent.hasExtra(KEY_ON)) setChosen(context, intent.getBooleanExtra(KEY_ON, true));
            on = null;
            String result = "on=" + enabled();
            ReportLog.i(TAG, "shell -> " + result);
            setResultData(result);
        }
    }
}
