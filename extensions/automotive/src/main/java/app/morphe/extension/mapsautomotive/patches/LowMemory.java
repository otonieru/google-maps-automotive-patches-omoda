package app.morphe.extension.mapsautomotive.patches;

import android.app.ActivityManager;

/**
 * Low memory mode (patch "Low memory mode", experimental, off by default).
 * <p>
 * Fork addition for the Chery Omoda: its head unit has 3 GB, and with Maps, music, the voice engine and the factory
 * services open it runs out of memory and starts re-reading app code from storage (stutter). Maps sizes its caches
 * from what Android reports, so every Maps call of {@link ActivityManager#isLowRamDevice()},
 * {@link ActivityManager#getMemoryClass()} and {@link ActivityManager#getLargeMemoryClass()} passes through here:
 * while the feature is on, Maps sees a low-memory device with a memory class of at most {@link #MEMORY_CLASS_MB} MB
 * ({@link #LARGE_MEMORY_CLASS_MB} MB large), and keeps smaller caches. Off (switched off in Report Maps, or by safe
 * mode after crashes), Maps gets Android's real values.
 * <p>
 * Decided once per process at Maps' first call, so all of Maps sizes its caches the same way; a switch change
 * applies after a restart.
 */
@SuppressWarnings("unused")
public final class LowMemory {
    private static final String TAG = "MorpheLowMemory";
    static final int MEMORY_CLASS_MB = 128;
    static final int LARGE_MEMORY_CLASS_MB = 192;

    /** Whether this process reports a low-memory device, null before Maps' first call. */
    private static volatile Boolean on;

    private LowMemory() {
    }

    /** Injection point: replaces ActivityManager.isLowRamDevice(). */
    public static boolean isLowRamDevice(ActivityManager am) {
        return on() || am.isLowRamDevice();
    }

    /** Injection point: replaces ActivityManager.getMemoryClass(). */
    public static int getMemoryClass(ActivityManager am) {
        int real = am.getMemoryClass();
        return on() ? Math.min(real, MEMORY_CLASS_MB) : real;
    }

    /** Injection point: replaces ActivityManager.getLargeMemoryClass(). */
    public static int getLargeMemoryClass(ActivityManager am) {
        int real = am.getLargeMemoryClass();
        return on() ? Math.min(real, LARGE_MEMORY_CLASS_MB) : real;
    }

    private static boolean on() {
        Boolean feature = on;
        if (feature == null) feature = decide();
        return feature;
    }

    private static synchronized boolean decide() {
        Boolean feature = on;
        if (feature == null) {
            feature = SafeMode.on(SafeMode.LOW_MEMORY);
            on = feature;
            ReportLog.i(TAG, "Low memory mode " + (feature
                    ? "on (memory class at most " + MEMORY_CLASS_MB + " / " + LARGE_MEMORY_CLASS_MB + " MB)"
                    : "off (switched off)"));
        }
        return feature;
    }
}
