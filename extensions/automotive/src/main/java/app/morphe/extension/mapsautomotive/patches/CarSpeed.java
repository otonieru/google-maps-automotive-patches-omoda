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
 * service's wheel speed (PERF_VEHICLE_SPEED, m/s, the same value MyLauncher's sensing radar uses) reacts at once.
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
    private static final int PERF_VEHICLE_SPEED = 0x11600207;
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

    /** Hold heading saw the car speed say stopped while the GPS clearly said moving for too long. */
    static void distrust(String why) {
        if (givenUp) return;
        givenUp = true;
        state = "distrusted";
        ReportLog.w(TAG, "Car speed not used in this process: " + why);
    }

    static String state() {
        return state;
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
            if (manager == null && !connect()) {
                next = RETRY_MS;
            } else if (manager != null) {
                Context context = Utils.getContext();
                if (context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                    setState("no_permission");
                    askOnce(context);
                    next = RETRY_MS;
                } else {
                    float value = (Float) getFloat.invoke(manager, PERF_VEHICLE_SPEED, 0);
                    value = Math.abs(value);
                    if (value <= 100f) {
                        speed = value;
                        speedAt = SystemClock.elapsedRealtime();
                        failures = 0;
                        setState("reading");
                    }
                }
            }
        } catch (Throwable error) {
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof SecurityException) {
                setState("no_permission");
                askOnce(Utils.getContext());
            } else if (++failures >= MAX_FAILURES) {
                givenUp = true;
                setState("failed");
                ReportLog.w(TAG, "Car speed unreadable, GPS speed only", cause);
            }
            next = RETRY_MS;
        }
        Handler current = worker;
        if (current != null) current.postDelayed(CarSpeed::poll, next);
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
            givenUp = true;
            setState("no_car_service");
            ReportLog.i(TAG, "No car service API: GPS speed only");
        } catch (Throwable error) {
            if (++failures >= MAX_FAILURES) {
                givenUp = true;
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
