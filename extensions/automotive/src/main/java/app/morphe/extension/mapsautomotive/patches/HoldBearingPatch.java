package app.morphe.extension.mapsautomotive.patches;

import android.location.Location;
import android.os.SystemClock;

/**
 * Hold heading when stopped, and steady heading at low speed (fork patch).
 * <p>
 * Head units with no magnetometer and no gyroscope have no compass, so the arrow's direction comes from the GPS:
 * the fix's own course, or the line from one position to the next. The Omoda's GPS often gives no course at all and
 * its position wanders a metre or two sideways; at 15 km/h (about 4 m between fixes) a 2 m wobble turns that line by
 * 25-30 degrees, and without navigation (which pulls the arrow onto the road) the map swings with it. Stopped, there
 * is no course at all and the map spins.
 * <p>
 * The patch injects a call to {@link #fix} at the start of Maps' live-fix to internal-location converter
 * (obfuscated {@code nmw.b(Location)} in 26.03.020003.E), so every fix is seen before Maps reads its bearing.
 * It keeps a short trail of recent positions; the <b>driven direction</b> is the line from the newest trail point at
 * least {@link #TRACK_METERS} back (more when the fix is imprecise) to this fix, which a 2 m wobble barely turns.
 * <ul>
 *   <li><b>Stopped or crawling</b> (under {@link #MOVING_MIN_MPS}, ~5 km/h): the fix gets the last good direction plus
 *       a modest bearing accuracy so Maps trusts it, until {@link #HOLD_MAX_MS}. While crawling the direction still
 *       follows the driven direction, so a slow bend in traffic turns the arrow.</li>
 *   <li><b>Slow</b> ({@link #MOVING_MIN_MPS} to {@link #STEADY_MAX_MPS}, ~5-25 km/h): the fix gets the driven direction,
 *       smoothed ({@link #STEADY_SMOOTHING}), instead of its own course. A real turn shows once about
 *       {@link #TRACK_METERS} of it are driven. With no driven direction yet, a course close to the last one is used.</li>
 *   <li><b>Faster</b>: a fix that carries a course is never changed. One without a course (or with exactly 0, which a
 *       receiver sends when it has none, against the driven direction) gets the driven direction over the last
 *       {@link #FAST_TRACK_S} seconds of road. Without a course Maps can't tell the two carriageways of a highway apart,
 *       and one sideways jump puts the car on the opposite one and turns the map round.</li>
 * </ul>
 * MyLauncher marks fixes that come from the phone; when the source changes the trail starts again, since the step from
 * one receiver's position to the other's is not a direction of travel.
 * Speed: the car's wheel speed ({@link CarSpeed}) while it is readable and believed; else the GPS speed (or, for fixes
 * without one, the speed between the last two fixes). When neither is known, the fix is left alone.
 * <p>
 * The car's reading is only believed while the GPS agrees: if the car says "stopped" (under {@link #CAR_STOPPED_MPS})
 * while the GPS speed says moving for {@link #DISAGREE_MS}, or the position moved more than {@link #DISAGREE_METERS}
 * since the car said "stopped", the car speed is not used again in this process (a head unit can give apps a speed
 * stuck at 0).
 */
@SuppressWarnings("unused")
public final class HoldBearingPatch {
    private static final String TAG = "MorpheHoldBearing";

    /** ~5 km/h. Below this, GPS course is mostly position noise: the arrow is held. */
    private static final float MOVING_MIN_MPS = 1.39f;
    /** ~25 km/h. Below this, a GPS course far from the driven direction is replaced by it. */
    private static final float STEADY_MAX_MPS = 6.94f;
    /** How far a GPS course may differ from the driven direction before it counts as a wobble. */
    private static final float STEADY_MAX_DIFF_DEG = 30f;
    /** How far the slow-speed arrow moves toward the driven direction per fix (1 = all the way). */
    private static final float STEADY_SMOOTHING = 0.5f;
    /** Bearing accuracy stamped on a steadied fix. */
    private static final float STEADY_ACC_DEG = 15f;
    /** Drop the held heading after this long stopped, so a cold start isn't shown a stale direction. */
    private static final long HOLD_MAX_MS = 15 * 60 * 1000L;
    /** Bearing accuracy stamped on a held fix so Maps treats the heading as reliable. */
    private static final float HELD_ACC_DEG = 8.0f;
    /** Distance driven before the direction between two positions counts as the direction of travel. */
    private static final float TRACK_METERS = 12f;
    /** ...or more when fixes are imprecise (twice the accuracy), up to this. */
    private static final float TRACK_MAX_METERS = 30f;
    /** A trail point this old is too old to give a direction (the car may have turned since). */
    private static final long TRACK_MAX_AGE_MS = 20_000;
    private static final int TRAIL_MAX = 40;
    /** At speed the driven direction is taken over this many seconds of road (50 m at 90 km/h), up to the maximum. */
    private static final float FAST_TRACK_S = 2f;
    private static final float FAST_TRACK_MAX_METERS = 80f;
    /** A change up to this is smoothed at speed (position noise); a bigger one is a real bend and is followed at once. */
    private static final float FAST_BEND_DEG = 15f;
    /** Bearing accuracy stamped on a fix that had no course at speed. */
    private static final float FAST_ACC_DEG = 15f;
    /** MyLauncher's mark on fixes from the phone. */
    private static final String EXTRA_PHONE = "mylauncher.phone";

    /** ~1 km/h of wheel speed: the car is standing still (used to check the car against the GPS). */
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
    /** Recent positions, oldest first, for the driven direction. */
    private static final java.util.ArrayDeque<Location> trail = new java.util.ArrayDeque<>();
    private static final java.util.ArrayDeque<Long> trailAt = new java.util.ArrayDeque<>();
    private static float lastBearing;
    private static boolean have;
    private static long lastSet;
    private static String loggedMode;
    private static int steadied;
    private static int filled;
    private static Boolean fromPhone;

    private HoldBearingPatch() {
    }

    /** Injection point: start of Maps' live-fix to internal-location converter. */
    public static Location fix(Location location) {
        try {
            if (location == null || !location.hasAccuracy()) return location;   // real GPS fixes only
            long now = SystemClock.elapsedRealtime();
            sourceCheck(location);
            float gps = gpsSpeed(location, now);
            CarSpeed.gps(gps);                      // lets the car speed learn Chery's unit and drop dead signals

            Float car = CarSpeed.mps();
            boolean carZero = car != null && car < CAR_STOPPED_MPS;
            if (carZero) {
                if (stoppedAt == null) stoppedAt = new Location(location);
                float moved = location.distanceTo(stoppedAt);
                if (gps >= MOVING_MIN_MPS || moved > DISAGREE_METERS) {
                    if (disagreeSince < 0) disagreeSince = now;
                    if (now - disagreeSince >= DISAGREE_MS || moved > DISAGREE_METERS) {
                        CarSpeed.distrust("car " + Math.round(car * 3.6f) + " km/h while the GPS says "
                                + Math.round(Math.max(gps, 0f) * 3.6f) + " km/h, moved " + Math.round(moved) + " m");
                        car = null;
                        carZero = false;
                        stoppedAt = null;
                    }
                } else {
                    disagreeSince = -1;
                }
            } else {
                stoppedAt = null;
                disagreeSince = -1;
            }

            // The car's speed when it gives a reading, else the GPS's; negative = unknown.
            float speed = car != null ? car : gps;
            logMode(car != null ? "car speed" : gps >= 0 ? "GPS speed" : "no speed");
            if (speed < 0) return location;

            boolean standing = carZero || (car == null && speed < MOVING_MIN_MPS && trailMoved(location) < TRACK_METERS);
            if (!standing) addTrail(location, now);
            Float driven = standing ? null : drivenBearing(location, now, speed >= STEADY_MAX_MPS
                    ? Math.min(FAST_TRACK_MAX_METERS, speed * FAST_TRACK_S) : 0f);

            if (speed < MOVING_MIN_MPS) {
                // Stopped or crawling: hold, following the driven direction while crawling.
                if (driven != null) set(driven, now);
                if (have && now - lastSet <= HOLD_MAX_MS) {
                    location.setBearing(lastBearing);
                    location.setBearingAccuracyDegrees(HELD_ACC_DEG);
                }
            } else if (speed < STEADY_MAX_MPS) {
                // Slow: the driven direction, smoothed, instead of the fix's course (a missing or wobbling one).
                Float target = driven;
                if (target == null && location.hasBearing() && have && now - lastSet <= TRACK_MAX_AGE_MS
                        && angle(location.getBearing(), lastBearing) <= STEADY_MAX_DIFF_DEG) target = location.getBearing();
                if (target == null && location.hasBearing() && !(have && now - lastSet <= TRACK_MAX_AGE_MS)) {
                    set(location.getBearing(), now);               // nothing to steady against yet: leave the fix
                } else if (have && now - lastSet <= TRACK_MAX_AGE_MS) {
                    float out = target == null ? lastBearing : blend(lastBearing, target, STEADY_SMOOTHING);
                    set(out, now);
                    if (!location.hasBearing() || angle(location.getBearing(), out) > 1f) {
                        location.setBearing(lastBearing);
                        location.setBearingAccuracyDegrees(STEADY_ACC_DEG);
                        if (steadied++ == 0) ReportLog.i(TAG, "Steady heading: the driven direction is used below 25 km/h");
                    }
                } else if (target != null) {
                    set(target, now);
                }
            } else {
                // Faster: a fix with a course is left alone; one without gets the driven direction.
                boolean course = location.hasBearing()
                        && !(location.getBearing() == 0f && driven != null && angle(0f, driven) > STEADY_MAX_DIFF_DEG);
                boolean fresh = have && now - lastSet <= TRACK_MAX_AGE_MS;
                if (course) {
                    set(location.getBearing(), now);
                } else if (driven != null || fresh) {
                    if (driven != null) {
                        set(fresh && angle(lastBearing, driven) <= FAST_BEND_DEG
                                ? blend(lastBearing, driven, STEADY_SMOOTHING) : driven, now);
                    }
                    location.setBearing(lastBearing);
                    location.setBearingAccuracyDegrees(FAST_ACC_DEG);
                    if (filled++ == 0) ReportLog.i(TAG, "No GPS course above 25 km/h: the driven direction is used");
                }
            }
        } catch (Throwable t) {
            ReportLog.w(TAG, "fix failed", t);
        }
        return location;
    }

    /** The car's GPS or the phone (MyLauncher's Car link): start the trail again when that changes. */
    private static void sourceCheck(Location location) {
        android.os.Bundle extras = location.getExtras();
        boolean phone = extras != null && extras.getBoolean(EXTRA_PHONE);
        if (fromPhone != null && fromPhone != phone) {
            trail.clear();
            trailAt.clear();
            previous = null;
            stoppedAt = null;
            disagreeSince = -1;
            ReportLog.i(TAG, "Position source: " + (phone ? "phone" : "car's GPS"));
        }
        fromPhone = phone;
    }

    private static void addTrail(Location location, long now) {
        trail.addLast(new Location(location));
        trailAt.addLast(now);
        while (trail.size() > TRAIL_MAX || (!trailAt.isEmpty() && now - trailAt.peekFirst() > TRACK_MAX_AGE_MS)) {
            trail.pollFirst();
            trailAt.pollFirst();
        }
    }

    /** Distance from the newest trail point, or 0 with no trail. */
    private static float trailMoved(Location location) {
        Location last = trail.peekLast();
        return last == null ? 0f : last.distanceTo(location);
    }

    /** The line from the newest recent trail point far enough back to this fix, else null. */
    private static Float drivenBearing(Location location, long now, float atLeast) {
        float need = Math.max(atLeast, Math.max(TRACK_METERS, Math.min(TRACK_MAX_METERS, 2 * location.getAccuracy())));
        java.util.Iterator<Location> points = trail.descendingIterator();
        java.util.Iterator<Long> times = trailAt.descendingIterator();
        while (points.hasNext()) {
            Location point = points.next();
            long at = times.next();
            if (now - at > TRACK_MAX_AGE_MS) break;
            if (point.distanceTo(location) >= need) return point.bearingTo(location);
        }
        return null;
    }

    /** From a toward b by the fraction k, the short way round. */
    private static float blend(float a, float b, float k) {
        float d = ((b - a) % 360f + 540f) % 360f - 180f;
        return a + d * k;
    }

    private static float angle(float a, float b) {
        float d = Math.abs(((a - b) % 360f + 360f) % 360f);
        return d > 180f ? 360f - d : d;
    }

    private static void set(float bearing, long now) {
        lastBearing = ((bearing % 360f) + 360f) % 360f;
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
