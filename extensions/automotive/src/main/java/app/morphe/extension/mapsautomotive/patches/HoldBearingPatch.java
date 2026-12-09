package app.morphe.extension.mapsautomotive.patches;

import android.location.Location;
import android.os.SystemClock;

/**
 * Hold heading when stopped (fork patch).
 * <p>
 * Head units with no magnetometer and no gyroscope have no compass, and their GPS reports no
 * course-over-ground once the car is stationary (speed ~0). Google Maps then has nothing to orient
 * "heading up" by, so the map spins while you sit at a light.
 * <p>
 * This holds the last good heading across a stop. The patch injects a call to {@link #fix} at the
 * start of Maps' live-fix to internal-location converter (obfuscated {@code nmw.b(Location)} in
 * 26.03.020003.E), so every fix is corrected before Maps reads its bearing:
 * <ul>
 *   <li>While <b>moving</b> (speed &ge; {@link #MOVING_MIN_MPS}) with a real bearing, remember it.</li>
 *   <li>While <b>stopped/creeping</b> (slower, or the fix has no bearing), stamp the fix with that
 *       last heading plus a modest bearing accuracy so Maps trusts it.</li>
 *   <li>After a long stop ({@link #HOLD_MAX_MS}) stop stamping, so a cold start never shows a stale
 *       heading; the next real movement re-latches.</li>
 * </ul>
 * Driving is unaffected: above the threshold the real GPS bearing is used as before. The incoming
 * {@link Location} is mutated in place; only real GPS fixes (those with accuracy) are touched.
 * <p>
 * With the car's own speed ({@link CarSpeed}, which reacts faster than GPS speed): the car counts as stopped the moment its wheel speed is
 * under {@link #CAR_STOPPED_MPS}, even while the GPS still reports movement for a moment.
 * <p>
 * The car's reading is only believed while the GPS agrees within {@link #DISAGREE_MS}: if the car says "stopped" while
 * the GPS speed says moving, or the position moved more than {@link #DISAGREE_METERS} since the car said "stopped",
 * for that long, the car speed is not used again in this process (a head unit can give apps a speed stuck at 0).
 * A new heading is latched whenever the GPS says moving with a course. Without a car reading, GPS speed only.
 */
@SuppressWarnings("unused")
public final class HoldBearingPatch {
    private static final String TAG = "MorpheHoldBearing";

    /** ~5 km/h. Below this, GPS course is mostly position noise, so we hold instead of latching. */
    private static final float MOVING_MIN_MPS = 1.39f;
    /** Drop the held heading after this long stopped, so a cold start isn't shown a stale direction. */
    private static final long HOLD_MAX_MS = 15 * 60 * 1000L;
    /** Bearing accuracy stamped on a held fix so Maps treats the heading as reliable. */
    private static final float HELD_ACC_DEG = 8.0f;

    /** ~1 km/h of wheel speed: the car is standing still. */
    private static final float CAR_STOPPED_MPS = 0.3f;
    /** How long the GPS may say moving while the car says stopped: covers the GPS's own lag at a stop. */
    private static final long DISAGREE_MS = 3_000;
    /** Distance moved while the car says stopped that the car cannot be right against. */
    private static final float DISAGREE_METERS = 30f;

    private static long disagreeSince = -1;
    /** Where the car last started saying "stopped". */
    private static Location stoppedAt;
    private static float lastBearing;
    private static boolean have;
    private static long lastSet;

    private HoldBearingPatch() {
    }

    /** Injection point: start of Maps' live-fix to internal-location converter. */
    public static Location fix(Location location) {
        try {
            if (location == null || !location.hasAccuracy()) return location;   // real GPS fixes only
            float speed = location.hasSpeed() ? location.getSpeed() : -1f;
            long now = SystemClock.elapsedRealtime();
            Float car = CarSpeed.mps();
            boolean carStopped = car != null && car < CAR_STOPPED_MPS;
            if (carStopped) {
                if (stoppedAt == null) stoppedAt = new Location(location);
                boolean gpsMoving = speed >= MOVING_MIN_MPS;
                float moved = location.distanceTo(stoppedAt);
                if (gpsMoving || moved > DISAGREE_METERS) {
                    if (disagreeSince < 0) disagreeSince = now;
                    if (now - disagreeSince >= DISAGREE_MS || moved > DISAGREE_METERS) {
                        CarSpeed.distrust("car " + Math.round(car * 3.6f) + " km/h while the GPS says "
                                + Math.round(Math.max(speed, 0f) * 3.6f) + " km/h, moved " + Math.round(moved) + " m");
                        carStopped = false;
                        stoppedAt = null;
                    }
                } else {
                    disagreeSince = -1;
                }
            } else {
                stoppedAt = null;
                disagreeSince = -1;
            }
            boolean moving = speed >= MOVING_MIN_MPS;

            if (moving && !carStopped && location.hasBearing()) {
                lastBearing = location.getBearing();
                lastSet = now;
                have = true;
            } else if (have && (now - lastSet) <= HOLD_MAX_MS
                    && (carStopped || !location.hasBearing() || speed < MOVING_MIN_MPS)) {
                location.setBearing(lastBearing);
                location.setBearingAccuracyDegrees(HELD_ACC_DEG);
            }
        } catch (Throwable t) {
            ReportLog.w(TAG, "fix failed", t);
        }
        return location;
    }
}
