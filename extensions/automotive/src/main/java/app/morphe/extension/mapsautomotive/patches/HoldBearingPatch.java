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
 * The patch injects a call to {@link #fix} at the start of Maps' live-fix to internal-location converter
 * (obfuscated {@code nmw.b(Location)} in 26.03.020003.E), so every fix is seen before Maps reads its bearing:
 * <ul>
 *   <li>While <b>moving</b>, a fix is never changed: Maps orients the map exactly as without the patch. The patch
 *       only remembers the direction of travel: the fix's own bearing when it has one at speed, else the direction
 *       from the last remembered position to this one once the car moved {@link #TRACK_METERS} (the Omoda's GPS
 *       often gives no bearing at all).</li>
 *   <li>While <b>stopped</b>, the fix gets that remembered direction plus a modest bearing accuracy so Maps trusts
 *       it, until {@link #HOLD_MAX_MS}, so a cold start never shows a stale heading.</li>
 * </ul>
 * Stopped: the car's wheel speed ({@link CarSpeed}) under {@link #CAR_STOPPED_MPS} while it is readable and
 * believed; else the GPS speed (or, for fixes without one, the speed between the last two fixes) under
 * {@link #MOVING_MIN_MPS}. When neither is known, the fix is left alone.
 * <p>
 * The car's reading is only believed while the GPS agrees: if the car says "stopped" while the GPS speed says
 * moving for {@link #DISAGREE_MS}, or the position moved more than {@link #DISAGREE_METERS} since the car said
 * "stopped", the car speed is not used again in this process (a head unit can give apps a speed stuck at 0).
 */
@SuppressWarnings("unused")
public final class HoldBearingPatch {
    private static final String TAG = "MorpheHoldBearing";

    /** ~5 km/h. Below this, GPS course is mostly position noise. */
    private static final float MOVING_MIN_MPS = 1.39f;
    /** Drop the held heading after this long stopped, so a cold start isn't shown a stale direction. */
    private static final long HOLD_MAX_MS = 15 * 60 * 1000L;
    /** Bearing accuracy stamped on a held fix so Maps treats the heading as reliable. */
    private static final float HELD_ACC_DEG = 8.0f;
    /** Distance driven before the direction between two positions counts as the direction of travel. */
    private static final float TRACK_METERS = 12f;
    /** A track point this old is too old to give a direction (the car may have turned since). */
    private static final long TRACK_MAX_AGE_MS = 20_000;

    /** ~1 km/h of wheel speed: the car is standing still. */
    private static final float CAR_STOPPED_MPS = 0.3f;
    /** How long the GPS may say moving while the car says stopped: covers the GPS's own lag at a stop. */
    private static final long DISAGREE_MS = 3_000;
    /** Distance moved while the car says stopped that the car cannot be right against. */
    private static final float DISAGREE_METERS = 30f;

    private static long disagreeSince = -1;
    /** Where the car last started saying "stopped". */
    private static Location stoppedAt;
    /** The last fix, for a speed when a fix has none. */
    private static Location previous;
    private static long previousAt;
    /** The start of the current track segment, for a direction when fixes have no bearing. */
    private static Location trackFrom;
    private static long trackFromAt;
    private static float lastBearing;
    private static boolean have;
    private static long lastSet;
    private static String loggedMode;

    private HoldBearingPatch() {
    }

    /** Injection point: start of Maps' live-fix to internal-location converter. */
    public static Location fix(Location location) {
        try {
            if (location == null || !location.hasAccuracy()) return location;   // real GPS fixes only
            long now = SystemClock.elapsedRealtime();
            float speed = gpsSpeed(location, now);
            CarSpeed.gps(speed);                    // lets the car speed learn Chery's unit and drop dead signals

            Float car = CarSpeed.mps();
            boolean carStopped = car != null && car < CAR_STOPPED_MPS;
            if (carStopped) {
                if (stoppedAt == null) stoppedAt = new Location(location);
                float moved = location.distanceTo(stoppedAt);
                if (speed >= MOVING_MIN_MPS || moved > DISAGREE_METERS) {
                    if (disagreeSince < 0) disagreeSince = now;
                    if (now - disagreeSince >= DISAGREE_MS || moved > DISAGREE_METERS) {
                        CarSpeed.distrust("car " + Math.round(car * 3.6f) + " km/h while the GPS says "
                                + Math.round(Math.max(speed, 0f) * 3.6f) + " km/h, moved " + Math.round(moved) + " m");
                        car = null;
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

            // Stopped, moving, or unknown (null): the car when it gives a reading, else the GPS.
            Boolean stopped = car != null ? Boolean.valueOf(carStopped)
                    : speed >= 0 ? Boolean.valueOf(speed < MOVING_MIN_MPS) : null;
            logMode(car != null ? "car speed" : speed >= 0 ? "GPS speed" : "no speed");

            if (Boolean.FALSE.equals(stopped)) {
                remember(location, speed, now);
            } else if (Boolean.TRUE.equals(stopped)) {
                trackFrom = null;
                if (have && now - lastSet <= HOLD_MAX_MS) {
                    location.setBearing(lastBearing);
                    location.setBearingAccuracyDegrees(HELD_ACC_DEG);
                }
            }
        } catch (Throwable t) {
            ReportLog.w(TAG, "fix failed", t);
        }
        return location;
    }

    // Moving: the fix's own bearing at speed, else the direction driven since the track point.
    private static void remember(Location location, float speed, long now) {
        if (location.hasBearing() && speed >= MOVING_MIN_MPS) {
            set(location.getBearing(), now);
            trackFrom = new Location(location);
            trackFromAt = now;
            return;
        }
        if (trackFrom == null || now - trackFromAt > TRACK_MAX_AGE_MS) {
            trackFrom = new Location(location);
            trackFromAt = now;
            return;
        }
        float distance = trackFrom.distanceTo(location);
        if (distance < TRACK_METERS || distance < 2 * location.getAccuracy()) return;
        set(trackFrom.bearingTo(location), now);
        trackFrom = new Location(location);
        trackFromAt = now;
    }

    private static void set(float bearing, long now) {
        lastBearing = bearing < 0 ? bearing + 360f : bearing;
        lastSet = now;
        have = true;
    }

    // The fix's speed, else the speed since the previous fix (a short gap only), else -1.
    private static float gpsSpeed(Location location, long now) {
        float speed = -1f;
        if (location.hasSpeed()) {
            speed = location.getSpeed();
        } else if (previous != null && now - previousAt > 0 && now - previousAt <= 5_000) {
            // Position noise can read as a little speed: that only leaves the fix alone, which is safe.
            speed = previous.distanceTo(location) / ((now - previousAt) / 1000f);
        }
        previous = new Location(location);
        previousAt = now;
        return speed;
    }

    private static void logMode(String mode) {
        if (mode.equals(loggedMode)) return;
        loggedMode = mode;
        ReportLog.i(TAG, "Stop detection: " + mode + " (car speed " + CarSpeed.state() + ")");
    }
}
