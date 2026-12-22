package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import app.morphe.extension.shared.Utils;

/**
 * The car's own speed for Hold heading when stopped (fork patch, Chery Omoda).
 * <p>
 * GPS speed is worked out from position fixes, so it trails the car by about a second and is noisy near 0: as the car
 * stops, the GPS still says "moving" for a moment, and the course of those last fixes turned the map. The car
 * service's wheel speed reacts at once.
 * <p>
 * Which speed: first MyLauncher's (4.61+, provider content://com.mylauncher.uidensity, method "speed"): the
 * launcher is a system app, reads Chery's speed whatever permission it needs and already knows its unit; it
 * answers only with a speed that comes from the car (not GPS). Without it, Maps reads the car itself:
 * on the Omoda the standard PERF_VEHICLE_SPEED always reads 0 (a sample value; MyLauncher 4.56 found
 * the same), so the reader tries, in order, Chery's own VEHICLE_SPEED (0x21602003), Chery's VEHICLE_SPEED_VSOSIG
 * (0x21602023), then the standard one, and uses the first that gives a real value. A signal that can't be read
 * (missing, or needs a permission Maps can't have) is skipped; one that stays at 0 while the GPS says 15+ km/h
 * is dropped for this process. Chery's unit (km/h or m/s) is learned once from the GPS above 20 km/h and kept;
 * until then km/h is assumed.
 * <p>
 * A background thread reads it twice a second while Maps gets location fixes, and sleeps when they stop.
 * {@link #mps} gives the last reading while it is fresh, else null: Hold heading then uses the GPS speed as before.
 * The read needs android.car.permission.CAR_SPEED, which Maps declares; it is a runtime permission, so when it is
 * missing the next Maps screen asks for it once per install (Android's own dialog). Denied, or no car service:
 * GPS speed only. A car speed that stays at 0 while the GPS says the car is clearly moving is not trusted again in
 * this process.
 */
final class CarSpeed {
    private static final String TAG = "MorpheHoldBearing";
    static final String PERMISSION = "android.car.permission.CAR_SPEED";
    private static final int PERF_VEHICLE_SPEED = 0x11600207;          // m/s, the standard signal
    private static final int CHERY_SPEED = 0x21602003, CHERY_SPEED_VSO = 0x21602023;
    private static final int[] IDS = {CHERY_SPEED, CHERY_SPEED_VSO, PERF_VEHICLE_SPEED};
    private static final String[] NAMES = {"Chery speed", "Chery speed (VSO)", "standard speed"};
    private static final String KEY_FACTOR = "chery_factor";             // 0 = not learned, 1 = km/h, 3.6 = m/s
    /** Per signal: usable, last raw value, zero-while-moving count. */
    private static final boolean[] dead = new boolean[IDS.length];
    private static final float[] raw = new float[IDS.length];
    private static final boolean[] haveRaw = new boolean[IDS.length];
    private static final int[] zeroWhileMoving = new int[IDS.length];
    private static volatile int using = -1;                            // index in IDS, or LAUNCHER
    private static final int LAUNCHER = 99;
    private static final android.net.Uri LAUNCHER_PROVIDER = android.net.Uri.parse("content://com.mylauncher.uidensity");
    private static boolean launcherOff;                                  // no launcher / too old: stop asking for 60 s
    private static long launcherRetryAt;
    /** The direct read is off for this process (no car service, failures, or no signal works); the launcher may still answer. */
    private static volatile boolean directOff;
    private static float cheryFactor = -1f;
    private static final long POLL_MS = 500, FRESH_MS = 2000, IDLE_AFTER_MS = 10_000;
    private static final long RETRY_MS = 30_000, MAX_FAILURES = 5;
    private static final String PREFERENCES = "morphe_car_speed", KEY_ASKED = "asked";
    private static final int REQUEST_CODE = 0x4D53;

    private static volatile float speed;
    private static volatile long speedAt;
    private static volatile long lastFixAt;
    /** Off for this process: no car service, too many failures, or a reading that disagreed with the GPS. */
    private static volatile boolean givenUp;
    private static volatile String state = "not_started";
    private static Handler worker;
    private static Object manager;
    private static Method getFloat;
    private static int failures;
    private static boolean polling, askWatch;

    private CarSpeed() {
    }

    /** The car's speed in m/s while a reading is fresh, else null. Any thread; starts the reader on first use. */
    static Float mps() {
        lastFixAt = SystemClock.elapsedRealtime();
        if (givenUp) return null;
        wake();
        long at = speedAt;
        return at != 0 && SystemClock.elapsedRealtime() - at <= FRESH_MS ? speed : null;
    }

    /**
     * Hold heading's GPS speed (m/s, or negative when unknown), for learning Chery's unit and dropping signals that
     * stay at 0 while the car clearly moves. Any thread.
     */
    static void gps(float mps) {
        if (mps < 0 || givenUp) return;
        Context context = Utils.isContextSet() ? Utils.getContext() : null;
        synchronized (raw) {
            for (int i = 0; i < IDS.length; i++) {
                if (dead[i] || !haveRaw[i]) continue;
                if (mps * 3.6f > 15f && raw[i] < 0.5f) {
                    if (++zeroWhileMoving[i] >= 5) {
                        dead[i] = true;
                        ReportLog.i(TAG, NAMES[i] + " stays at 0 while moving: not used");
                    }
                } else if (raw[i] >= 0.5f) zeroWhileMoving[i] = 0;
                // learn Chery's unit once
                if (i < 2 && context != null && factor(context) == 0f && mps * 3.6f > 20f && raw[i] > 0.5f) {
                    float r = raw[i] / (mps * 3.6f);
                    float f = r > 0.8f && r < 1.25f ? 1f : (r > 0.22f && r < 0.35f ? 3.6f : 0f);
                    if (f > 0f) {
                        cheryFactor = f;
                        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putFloat(KEY_FACTOR, f).apply();
                        ReportLog.i(TAG, "Chery speed is in " + (f == 1f ? "km/h" : "m/s"));
                    }
                }
            }
        }
    }

    private static float factor(Context context) {
        if (cheryFactor < 0f) cheryFactor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getFloat(KEY_FACTOR, 0f);
        return cheryFactor;
    }

    /** Hold heading saw the car speed say stopped while the GPS clearly said moving for too long. */
    static void distrust(String why) {
        if (givenUp) return;
        givenUp = true;
        state = "distrusted";
        ReportLog.w(TAG, "Car speed not used in this process: " + why);
    }

    static String state() {
        int u = using;
        return u == LAUNCHER ? state + ", from MyLauncher" : u >= 0 ? state + ", " + NAMES[u] : state;
    }

    private static synchronized void wake() {
        if (givenUp || polling || !Utils.isContextSet()) return;
        if (worker == null) {
            HandlerThread thread = new HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        polling = true;
        worker.post(CarSpeed::poll);
    }

    // Worker thread.
    private static void poll() {
        long next = POLL_MS;
        try {
            if (givenUp) {
                stop();
                return;
            }
            if (SystemClock.elapsedRealtime() - lastFixAt > IDLE_AFTER_MS) {
                stop();
                return;
            }
            Float fromLauncher = launcherSpeed();
            if (fromLauncher != null) {
                speed = fromLauncher;
                speedAt = SystemClock.elapsedRealtime();
                failures = 0;
                if (using != LAUNCHER) { using = LAUNCHER; ReportLog.i(TAG, "Car speed from MyLauncher"); }
                setState("reading");
            } else if (directOff) {
                next = RETRY_MS / 6;                                       // only the launcher may still answer
            } else if (manager == null && !connect()) {
                next = RETRY_MS;
            } else if (manager != null) {
                Context context = Utils.getContext();
                if (context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                    setState("no_permission");
                    askOnce(context);
                    next = RETRY_MS;
                } else {
                    Float mps = readBest(context);
                    if (mps != null) {
                        speed = mps;
                        speedAt = SystemClock.elapsedRealtime();
                        failures = 0;
                        setState("reading");
                    } else if (allDead()) {
                        directOff = true;
                        setState("no_usable_signal");
                        ReportLog.i(TAG, "No car speed signal works: GPS speed only");
                    }
                }
            }
        } catch (Throwable error) {
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof SecurityException) {
                setState("no_permission");
                askOnce(Utils.getContext());
            } else if (++failures >= MAX_FAILURES) {
                directOff = true;
                setState("failed");
                ReportLog.w(TAG, "Car speed unreadable, GPS speed only", cause);
            }
            next = RETRY_MS;
        }
        Handler current = worker;
        if (current != null) current.postDelayed(CarSpeed::poll, next);
    }

    // Worker thread. Reads every live signal; returns the first real one in m/s (a 0 counts only when none moves).
    private static Float readBest(Context context) throws Throwable {
        Float zero = null;
        int zeroAt = -1;
        for (int i = 0; i < IDS.length; i++) {
            if (dead[i]) continue;
            float v;
            try {
                v = Math.abs((Float) getFloat.invoke(manager, IDS[i], 0));
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                if (cause instanceof SecurityException && IDS[i] == PERF_VEHICLE_SPEED) throw cause;   // CAR_SPEED missing: ask
                synchronized (raw) { dead[i] = true; }
                ReportLog.i(TAG, NAMES[i] + " can't be read (" + cause.getClass().getSimpleName() + "): skipped");
                continue;
            }
            if (Float.isNaN(v) || v > 400f) continue;
            synchronized (raw) { raw[i] = v; haveRaw[i] = true; }
            float mps = i < 2 ? v / (factor(context) == 3.6f ? 1f : 3.6f) : v;     // Chery: km/h unless learned as m/s
            if (mps > 100f / 3.6f * 3f) continue;                                // > 300 km/h: nonsense
            if (v >= 0.5f) {
                if (using != i) { using = i; ReportLog.i(TAG, "Car speed from " + NAMES[i]); }
                return mps;
            }
            if (zero == null) { zero = mps; zeroAt = i; }
        }
        if (zero != null && using != zeroAt) using = zeroAt;
        return zero;
    }

    // Worker thread. MyLauncher's car speed in m/s, or null (no launcher, too old, not allowed, or its speed isn't from the car).
    private static Float launcherSpeed() {
        if (launcherOff && SystemClock.elapsedRealtime() < launcherRetryAt) return null;
        try {
            Bundle out = Utils.getContext().getContentResolver().call(LAUNCHER_PROVIDER, "speed", null, null);
            if (out == null || !out.containsKey("source")) { launcherOff(); return null; }   // no launcher, or before 4.61
            launcherOff = false;
            if (!"car".equals(out.getString("source")) || !out.containsKey("mps")) return null;
            float v = Math.abs(out.getFloat("mps"));
            return v <= 100f ? v : null;
        } catch (Throwable error) {
            launcherOff();
            return null;
        }
    }

    private static void launcherOff() {
        if (!launcherOff) ReportLog.i(TAG, "MyLauncher doesn't give the car speed (not installed or before 4.61)");
        launcherOff = true;
        launcherRetryAt = SystemClock.elapsedRealtime() + 60_000;
    }

    private static boolean allDead() {
        synchronized (raw) {
            for (boolean d : dead) if (!d) return false;
            return true;
        }
    }

    private static synchronized void stop() {
        polling = false;
    }

    // Worker thread. Car.createCar(Context) waits for the car service on Android 10.
    private static boolean connect() {
        try {
            Context context = Utils.getContext();
            Class<?> carClass = Class.forName("android.car.Car");
            Object car = carClass.getMethod("createCar", Context.class).invoke(null, context.getApplicationContext());
            if (car == null) throw new IllegalStateException("no car service");
            Object property = carClass.getMethod("getCarManager", String.class).invoke(car, "property");
            if (property == null) throw new IllegalStateException("no property manager");
            getFloat = property.getClass().getMethod("getFloatProperty", int.class, int.class);
            manager = property;
            setState("connected");
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException error) {
            directOff = true;
            setState("no_car_service");
            ReportLog.i(TAG, "No car service API: GPS speed only");
        } catch (Throwable error) {
            if (++failures >= MAX_FAILURES) {
                directOff = true;
                setState("no_car_service");
                ReportLog.w(TAG, "Car service unreachable: GPS speed only", error);
            }
        }
        return false;
    }

    private static void setState(String value) {
        if (value.equals(state)) return;
        state = value;
        ReportLog.i(TAG, "Car speed " + value);
    }

    // Asks for CAR_SPEED on the next resumed Maps screen, once per install.
    private static synchronized void askOnce(Context context) {
        if (askWatch || context == null) return;
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        if (preferences.getBoolean(KEY_ASKED, false)) return;
        Context application = context.getApplicationContext();
        if (!(application instanceof Application)) return;
        askWatch = true;
        new Handler(Looper.getMainLooper()).post(() -> ((Application) application).registerActivityLifecycleCallbacks(new Ask(preferences)));
    }

    private static final class Ask implements Application.ActivityLifecycleCallbacks {
        private final SharedPreferences preferences;

        Ask(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public void onActivityResumed(Activity activity) {
            if (!"com.google.android.maps.MapsActivity".equals(activity.getClass().getName())) return;
            activity.getApplication().unregisterActivityLifecycleCallbacks(this);
            try {
                if (activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) return;
                preferences.edit().putBoolean(KEY_ASKED, true).apply();
                ReportLog.i(TAG, "Asking for the car speed permission");
                activity.requestPermissions(new String[]{PERMISSION}, REQUEST_CODE);
            } catch (Throwable error) {
                ReportLog.w(TAG, "Car speed permission not asked", error);
            }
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
        }
    }
}
