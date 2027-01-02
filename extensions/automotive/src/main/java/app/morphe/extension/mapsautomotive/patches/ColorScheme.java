package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import app.morphe.extension.shared.Utils;

/**
 * Color scheme, chosen in Maps' Settings (row "Color scheme").
 * <p>
 * Maps for Android Automotive takes its day or night colors, for its screens and for the map, from its
 * night mode controller. Its own Day/Night preferences are not stored in this build, so the controller
 * follows the system: night colors while the system configuration is in night mode.
 * <p>
 * The patch passes the controller's night value through {@link #night}: System (the default) keeps Maps' own value, Day
 * gives day colors, Night night colors. A change applies at once: the patch makes the controller a {@link Controller},
 * which runs its update again on the main thread and, when the value changed, refreshes Maps' screens (its cards take
 * their colors when they are bound). While the value is Maps' own, a change of the system night flag is applied the same
 * way as soon as Maps' process sees it. Upstream's Auto, which follows a BYD's low beam, is left out in this fork.
 * <p>
 * Auto (time): night colors from the set night start to the set day start (default 18:00 to 06:00,
 * local time; the night may cross midnight). The clock is checked on the main thread just after each minute starts,
 * while Auto (time) is chosen, and a change applies the same way; that check also catches a clock set after a start.
 * <p>
 * System gives Maps' own value, for head units whose system night mode follows the car's day/night setting.
 * <p>
 * The controller also turns night on when the car maker's instrument cluster settings ask for it. Without such
 * settings (BYD sends none) Maps falls back to a map style value, which on some cars says night all day for the
 * cluster map. That fallback passes through {@link #oemNight}: "not night" while Color scheme is on, so the cluster map
 * and the main map follow the same value.
 */
@SuppressWarnings("unused")
public final class ColorScheme {
    /**
     * Maps' night mode controller, which the patch makes implement this: runs its own configuration update again
     * and, when its night value changed, refreshes Maps' screens. Returns whether the value changed. Main thread.
     */
    public interface Controller {
        boolean morpheRefreshNight(Configuration configuration);
    }

    private static final String TAG = "MorpheColorScheme";
    private static final String PREFERENCES = "morphe_color_scheme";
    private static final String KEY_CHOICE = "choice";
    /** Auto (time): the minute of the day (local time) night colors start, and the one day colors start. */
    private static final String KEY_NIGHT_FROM = "night_from", KEY_DAY_FROM = "day_from";
    static final int DEFAULT_NIGHT_FROM = 18 * 60, DEFAULT_DAY_FROM = 6 * 60;
    static final int MINUTES_PER_DAY = 24 * 60;
    /** Auto (time) checks the clock this long after each minute starts. */
    static final long CLOCK_MARGIN_MS = 250;
    /** SYSTEM follows the head unit's day/night (Maps' own value). */
    static final String TIME = "time", SYSTEM = "system", DAY = "day", NIGHT = "night";
    /** In the chooser's order. */
    // MyLauncher switches the system's day/night.
    private static final String[] CHOICES = {SYSTEM, TIME, DAY, NIGHT};
    /** Where the night value comes from (report and log). */
    static final String FROM_TIME = "time", FROM_MAPS = "maps",
            FROM_CHOICE = "choice", FROM_OFF = "off";

    /** Each Maps activity's controller: the main screen's first (main thread). */
    private static final List<WeakReference<Controller>> controllers = new ArrayList<>();
    /** Maps' own night value at its last update, null before. */
    private static volatile Boolean mapsNight;
    /** The value given to Maps last and where it came from, null before Maps asked. */
    private static volatile Boolean givenNight;
    private static volatile String givenSource;
    /** The stored choice, read once and kept current by the chooser. */
    private static volatile String choice;
    /** Auto (time)'s night start and day start (minutes of the day), read once and kept current by the chooser. */
    private static volatile int[] times;
    /** Auto (time)'s clock check is scheduled (main thread). */
    private static boolean clockRunning;
    private static volatile Boolean switchOn;
    private static Handler main;
    private static volatile String loggedLine;
    /** The system night flag of the last configuration Maps' process saw; null before the watch starts (main thread). */
    private static Boolean systemNight;
    private static boolean systemWatchStarted;
    /** The Settings row whose subtitle the chooser set in place, null before a choice (main thread). */
    private static SubtitleRow subtitleRow;
    /** Maps' car maker night fallback at its last use, null before Maps used it. */
    private static volatile Boolean oemFallback;

    private ColorScheme() {
    }

    /**
     * Injection point: Maps' fallback for the car maker's two night flags (screens and map) when the car maker sends no
     * instrument cluster settings, at each use, on any thread. "Not night" while Color scheme is on; Maps' value when
     * it is switched off.
     */
    public static boolean oemNight(boolean mapsValue) {
        try {
            boolean on = on();
            if (!Objects.equals(oemFallback, mapsValue)) {
                oemFallback = mapsValue;
                ReportLog.i(TAG, "Maps' car maker night fallback " + (mapsValue ? "night" : "day")
                        + (on ? ", not used (Color scheme on)" : ", used (switched off)"));
            }
            return !on && mapsValue;
        } catch (Throwable error) {
            return mapsValue;
        }
    }

    /**
     * Injection point: the night value of Maps' night mode controller in its configuration update (the
     * system night flag), on the main thread. Returns the value for the chosen color scheme.
     */
    public static boolean night(Controller maps, boolean mapsValue) {
        try {
            if (maps != null && !controllers().contains(maps)) controllers.add(new WeakReference<>(maps));
            mapsNight = mapsValue;
            watchSystemNight();
            boolean on = on();
            String chosen = on ? choice() : SYSTEM;
            boolean timed = TIME.equals(chosen);
            if (timed) startClock();
            boolean value = decide(chosen, mapsValue, timed && clockNight());
            String source = source(on, chosen);
            Boolean before = givenNight;
            boolean changed = !Objects.equals(before, value) || !source.equals(givenSource);
            givenNight = value;
            givenSource = source;
            String line = (value ? "night" : "day") + " (" + source + ", choice " + chosen + ", Maps " + (mapsValue ? "night" : "day") + ")";
            if (!line.equals(loggedLine)) {
                loggedLine = line;
                ReportLog.i(TAG, "Colors " + line);
            }
            // Maps can ask for one screen alone (a configuration change): the others get the new value too. From here on
            // the clock check sees no difference any more, so it would leave them in the old colors.
            if (before != null && before != value) refresh("another screen's change", maps);
            if (changed) saveSnapshot();
            return value;
        } catch (Throwable error) {
            ReportLog.w(TAG, "Color scheme failed, Maps' value", error);
            return mapsValue;
        }
    }

    /** The controllers still in use; the others are forgotten (main thread). */
    private static List<Controller> controllers() {
        List<Controller> alive = new ArrayList<>();
        for (Iterator<WeakReference<Controller>> all = controllers.iterator(); all.hasNext(); ) {
            Controller maps = all.next().get();
            if (maps != null) alive.add(maps);
            else all.remove();
        }
        return alive;
    }

    // The decision itself has no Android dependency.

    /** The night value: Maps' value for System; Day false, Night true; By time [clockNight]. */
    static boolean decide(String choice, boolean mapsValue, boolean clockNight) {
        if (DAY.equals(choice)) return false;
        if (NIGHT.equals(choice)) return true;
        return TIME.equals(choice) ? clockNight : mapsValue;
    }

    /** Where {@link #decide}'s value comes from. */
    static String source(boolean on, String choice) {
        if (!on) return FROM_OFF;
        if (TIME.equals(choice)) return FROM_TIME;
        return SYSTEM.equals(choice) ? FROM_MAPS : FROM_CHOICE;
    }

    /** Whether [minute] (of the day) is in the night from [nightFrom] to [dayFrom], which may cross midnight. */
    static boolean nightAt(int minute, int nightFrom, int dayFrom) {
        if (nightFrom == dayFrom) return false;
        if (nightFrom < dayFrom) return minute >= nightFrom && minute < dayFrom;
        return minute >= nightFrom || minute < dayFrom;
    }

    /** Milliseconds from [now] (wall clock) to {@link #CLOCK_MARGIN_MS} after the next minute starts. */
    static long untilNextMinute(long now) {
        return 60_000L - Math.floorMod(now, 60_000L) + CLOCK_MARGIN_MS;
    }

    /** Night start and day start that Auto (time) can use: each a minute of the day, and not the same. */
    static boolean validTimes(int nightFrom, int dayFrom) {
        return nightFrom >= 0 && nightFrom < MINUTES_PER_DAY && dayFrom >= 0 && dayFrom < MINUTES_PER_DAY && nightFrom != dayFrom;
    }

    /** A minute of the day as HH:MM (24-hour). */
    static String hhmm(int minute) {
        return String.format(Locale.US, "%02d:%02d", minute / 60, minute % 60);
    }

    /** Night start to day start, as the Settings row shows it. */
    static String span(int[] window) {
        return hhmm(window[0]) + "–" + hhmm(window[1]);
    }

    // Auto (time): the clock, checked on the main thread just after each minute starts while Auto (time) is chosen.

    private static int minuteNow() {
        Calendar now = Calendar.getInstance();
        return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
    }

    private static boolean clockNight() {
        int[] window = times();
        return nightAt(minuteNow(), window[0], window[1]);
    }

    // Main thread.
    private static void startClock() {
        if (clockRunning) return;
        clockRunning = true;
        ReportLog.i(TAG, "Clock check started: night " + span(times()) + ", now " + hhmm(minuteNow()));
        scheduleClock();
    }

    private static void scheduleClock() {
        mainHandler().postDelayed(ColorScheme::clockTick, untilNextMinute(System.currentTimeMillis()));
    }

    // Main thread. When the clock's value differs from the colors given, Maps' update runs again. Stops once Auto (time)
    // is no longer chosen or the switch is off.
    private static void clockTick() {
        try {
            if (!on() || !TIME.equals(choice())) {
                clockRunning = false;
                ReportLog.i(TAG, "Clock check stopped");
                return;
            }
            boolean night = clockNight();
            if (!Objects.equals(givenNight, night)) refresh("clock " + hhmm(minuteNow()));
        } catch (Throwable error) {
            ReportLog.w(TAG, "Clock check failed", error);
        }
        scheduleClock();
    }

    /** The report screen reads the main process's snapshot: saved again when the colors or the lights change. */
    private static void saveSnapshot() {
        try {
            if (Utils.isContextSet()) ReportBuilder.saveSnapshot(Utils.getContext(), true);
        } catch (Throwable error) {
            ReportLog.w(TAG, "Color scheme snapshot not saved", error);
        }
    }

    private static Handler mainHandler() {
        synchronized (ColorScheme.class) {
            if (main == null) main = new Handler(Looper.getMainLooper());
            return main;
        }
    }

    /**
     * Runs Maps' night mode update again on the main thread in each Maps activity, so a new value applies at once; where
     * the value changed, Maps' screens are refreshed with it. [reason] is for the log.
     */
    private static void refresh(String reason) {
        refresh(reason, null);
    }

    /** As {@link #refresh(String)}, without [except]'s activity, which has the value already. */
    private static void refresh(String reason, Controller except) {
        mainHandler().post(() -> {
            if (!Utils.isContextSet()) return;
            List<Controller> all = controllers();
            int changed = 0;
            for (Controller maps : all) {
                if (maps == except) continue;
                // One activity that fails does not keep the others in the old colors.
                try {
                    if (maps.morpheRefreshNight(liveConfiguration())) changed++;
                } catch (Throwable error) {
                    ReportLog.w(TAG, "Color refresh failed", error);
                }
            }
            if (changed == 0) return;
            ReportLog.i(TAG, "Maps' screens refreshed for " + (Boolean.TRUE.equals(givenNight) ? "night" : "day")
                    + " colors (" + reason + "), activities " + changed + " of " + all.size());
            // The refresh binds a Settings row again with the subtitle it was built with.
            subtitleAfterRefresh();
        });
    }

    /**
     * The process's current configuration, from the application: Utils may hold a copy of the configuration made at the
     * start (for a language setting), whose night flag never changes.
     */
    private static Context application() {
        Context context = Utils.getContext();
        Context application = context.getApplicationContext();
        return application != null ? application : context;
    }

    private static Configuration liveConfiguration() {
        return application().getResources().getConfiguration();
    }

    // The system night flag, for Auto while it shows Maps' own value.

    /** Starts the watch once, from Maps' first night update (main thread). */
    private static void watchSystemNight() {
        if (systemWatchStarted || !Utils.isContextSet()) return;
        systemWatchStarted = true;
        try {
            Context application = application();
            systemNight = nightFlag(application.getResources().getConfiguration().uiMode);
            application.registerComponentCallbacks(new ComponentCallbacks() {
                @Override
                public void onConfigurationChanged(Configuration configuration) {
                    systemConfigurationChanged(configuration);
                }

                @Override
                public void onLowMemory() {
                }
            });
        } catch (Throwable error) {
            ReportLog.w(TAG, "System night watch not started", error);
        }
    }

    // Main thread (the application's configuration callbacks).
    private static void systemConfigurationChanged(Configuration configuration) {
        try {
            if (configuration == null) return;
            boolean night = nightFlag(configuration.uiMode);
            Boolean before = systemNight;
            systemNight = night;
            if (before == null || before == night) return;
            boolean on = on();
            String source = source(on, on ? choice() : SYSTEM);
            boolean follow = followsSystem(source);
            ReportLog.i(TAG, "System night mode " + (night ? "on" : "off")
                    + (follow ? ": Maps' colors follow it now" : " (colors from " + source + ")"));
            if (follow) refresh("system night mode " + (night ? "on" : "off"));
        } catch (Throwable error) {
            ReportLog.w(TAG, "System night change not handled", error);
        }
    }

    /** Whether a change of the system night flag changes the colors given: only while they are Maps' own value. */
    static boolean followsSystem(String source) {
        return FROM_MAPS.equals(source);
    }

    /** The night flag of a Configuration.uiMode value. */
    static boolean nightFlag(int uiMode) {
        return (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Whether Maps shows its night colors now, as given to Maps last; null before Maps' first night update. */
    static Boolean givenNight() {
        return givenNight;
    }

    /**
     * Whether Maps shows its night colors now: the value given to Maps last, else [context]'s night flag (before Maps'
     * first night update). Our dialogs use it, so they match the map behind them (BYD keeps the system in night mode).
     */
    static boolean nightColors(Context context) {
        Boolean given = givenNight;
        if (given != null) return given;
        try {
            return nightFlag(context.getResources().getConfiguration().uiMode);
        } catch (RuntimeException error) {
            return true;
        }
    }

    // The choice and the switch.

    private static boolean on() {
        Boolean value = switchOn;
        if (value != null) return value;
        if (!Utils.isContextSet()) return false;
        boolean on = SafeMode.on(SafeMode.COLOR_SCHEME);
        switchOn = on;
        return on;
    }

    private static String choice() {
        String value = choice;
        if (value != null) return value;
        if (!Utils.isContextSet()) return SYSTEM;
        value = stored(Utils.getContext());
        choice = value;
        return value;
    }

    private static int[] times() {
        int[] value = times;
        if (value != null) return value;
        if (!Utils.isContextSet()) return new int[]{DEFAULT_NIGHT_FROM, DEFAULT_DAY_FROM};
        value = storedTimes(Utils.getContext());
        times = value;
        return value;
    }

    /** Auto (time)'s stored night start and day start; the defaults when none or not {@link #validTimes}. */
    static int[] storedTimes(Context context) {
        try {
            SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
            int nightFrom = preferences.getInt(KEY_NIGHT_FROM, DEFAULT_NIGHT_FROM);
            int dayFrom = preferences.getInt(KEY_DAY_FROM, DEFAULT_DAY_FROM);
            if (validTimes(nightFrom, dayFrom)) return new int[]{nightFrom, dayFrom};
            ReportLog.w(TAG, "Ignoring stored color scheme times " + nightFrom + "/" + dayFrom);
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "Could not read the color scheme times", error);
        }
        return new int[]{DEFAULT_NIGHT_FROM, DEFAULT_DAY_FROM};
    }

    /** The stored choice, System when none or unknown. */
    static String stored(Context context) {
        String value = storedOrNull(context);
        return value == null ? SYSTEM : value;
    }

    private static String storedOrNull(Context context) {
        try {
            String value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_CHOICE, null);
            if (value == null) return null;
            for (String each : CHOICES) if (each.equals(value)) return value;
            ReportLog.w(TAG, "Ignoring unknown stored color scheme " + value);
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "Could not read the color scheme choice", error);
        }
        return null;
    }

    /** For the problem report (main process): the choice, Auto (time)'s times, Maps' value, and the value given. */
    static JSONObject report(Context context) throws JSONException {
        Boolean maps = mapsNight, given = givenNight;
        int[] window = storedTimes(context);
        return new JSONObject()
                .put("choice", orNull(storedOrNull(context)))
                .put("night_from", hhmm(window[0]))
                .put("day_from", hhmm(window[1]))
                .put("maps_night", orNull(maps))
                .put("night", orNull(given))
                .put("source", orNull(givenSource))
                .put("oem_night_fallback", orNull(oemFallback));
    }

    private static Object orNull(Object value) {
        return value != null ? value : JSONObject.NULL;
    }

    // Settings row. The patch adds it to Maps' Settings list, after Driver side.

    /** Injection point: the row title. */
    public static String getSettingsTitle(Context context) {
        return UiDensityPatch.language(context).choose("Day/night colors", "สีกลางวัน/กลางคืน", "Colores de día/noche");
    }

    /** Injection point: the row subtitle, the current choice. */
    public static String getSettingsSummary(Context context) {
        AppLanguage.Language language = UiDensityPatch.language(context);
        if (!SafeMode.on(context, SafeMode.COLOR_SCHEME)) {
            return language.choose("Maps' colors for now (back on in ", "ใช้สีของ Maps ชั่วคราว (เปิดคืนใน ",
                    "Colores de Maps por ahora (se reactivan en ")
                    + ReportPatch.reportPlace(context, language) + ")";
        }
        // The row is built once per Settings screen, so it names the choice, not the colors at that moment.
        String chosen = stored(context);
        int[] window = storedTimes(context);
        return rowLabel(chosen, language, window);
    }

    /**
     * Injection point: the row's click action. The container view of the Settings screen, if the
     * patch found one, gives the activity when the given context is not one.
     */
    public static Runnable getSettingsAction(Context context, View container) {
        // Built right after the subtitle: [0] the text the row shows, updated after each live choice; [1] the text the
        // row was built with, which it shows again after Maps' screens refresh.
        String summary = getSettingsSummary(context);
        String[] shown = {summary, summary};
        return () -> showChooser(context, container, shown);
    }

    private static void showChooser(Context context, View container, String[] shown) {
        Activity activity = UiDensityPatch.findActivity(context);
        if (activity == null && container != null) activity = UiDensityPatch.findActivity(container.getContext());
        if (activity == null || activity.isFinishing()) {
            ReportLog.w(TAG, "No activity for the color scheme chooser: " + context);
            return;
        }
        Activity host = activity;
        AppLanguage.Language language = UiDensityPatch.language(host);
        String current = stored(host);
        int[] window = storedTimes(host);
        String[] labels = new String[CHOICES.length];
        int checked = 0;
        for (int index = 0; index < CHOICES.length; index++) {
            labels[index] = choiceLabel(CHOICES[index], language, window);
            if (CHOICES[index].equals(current)) checked = index;
        }
        new M3.Builder(host)
                .setTitle(getSettingsTitle(host))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    // Auto (time) opens its times, also when it is the current choice: that is where they change.
                    if (TIME.equals(CHOICES[which])) {
                        showTimes(host, container, shown, window[0], window[1]);
                        return;
                    }
                    if (CHOICES[which].equals(current)) return;
                    choose(host, CHOICES[which], null, container, shown);
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), null)
                .show();
    }

    /**
     * Auto (time)'s times: a row for the night start and one for the day start, each opening Android's time picker,
     * then Save. Nothing is stored before Save; Cancel keeps the choice and times as they were.
     */
    private static void showTimes(Activity host, View container, String[] shown, int nightFrom, int dayFrom) {
        if (host.isFinishing() || host.isDestroyed()) return;
        AppLanguage.Language language = UiDensityPatch.language(host);
        String[] rows = {
                language.choose("Night colors from ", "สีกลางคืนตั้งแต่ ", "Colores de noche desde ") + hhmm(nightFrom),
                language.choose("Day colors from ", "สีกลางวันตั้งแต่ ", "Colores de día desde ") + hhmm(dayFrom),
        };
        new M3.Builder(host)
                .setTitle(language.choose("Auto (time)", "อัตโนมัติ (ตามเวลา)", "Automático (hora)"))
                .setItems(rows, (dialog, which) -> pickTime(host, container, shown, nightFrom, dayFrom, which == 0))
                .setPositiveButton(language.choose("Save", "บันทึก", "Guardar"), (dialog, which) -> {
                    if (validTimes(nightFrom, dayFrom)) {
                        choose(host, TIME, new int[]{nightFrom, dayFrom}, container, shown);
                        return;
                    }
                    new M3.Builder(host)
                            .setMessage(language.choose("Night colors and day colors cannot start at the same time.",
                                    "เวลาเริ่มสีกลางคืนกับสีกลางวันต้องไม่ตรงกัน",
                                    "Los colores de noche y de día no pueden empezar a la misma hora."))
                            .setPositiveButton(language.choose("OK", "ตกลง", "Aceptar"), null)
                            .setOnDismissListener(message -> showTimes(host, container, shown, nightFrom, dayFrom))
                            .show();
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), null)
                .show();
    }

    // Android's time picker (24-hour) for the night start ([night]) or the day start; back to the times either way. Not
    // ours to draw: it takes the dark or light theme of Maps' colors, as our M3 dialogs do.
    private static void pickTime(Activity host, View container, String[] shown, int nightFrom, int dayFrom, boolean night) {
        int current = night ? nightFrom : dayFrom;
        try {
            int theme = M3.colors(host).night ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                    : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
            TimePickerDialog picker = new TimePickerDialog(host, theme, (view, hour, minute) -> {
                int picked = hour * 60 + minute;
                showTimes(host, container, shown, night ? picked : nightFrom, night ? dayFrom : picked);
            }, current / 60, current % 60, true);
            picker.setOnCancelListener(dialog -> showTimes(host, container, shown, nightFrom, dayFrom));
            picker.show();
        } catch (Throwable error) {
            // A head unit whose theme the picker cannot use: whole hours from a list instead.
            ReportLog.w(TAG, "Time picker failed, hour list instead", error);
            pickHour(host, container, shown, nightFrom, dayFrom, night);
        }
    }

    private static void pickHour(Activity host, View container, String[] shown, int nightFrom, int dayFrom, boolean night) {
        AppLanguage.Language language = UiDensityPatch.language(host);
        String[] hours = new String[24];
        for (int hour = 0; hour < hours.length; hour++) hours[hour] = hhmm(hour * 60);
        new M3.Builder(host)
                .setTitle(night ? language.choose("Night colors from", "สีกลางคืนตั้งแต่", "Colores de noche desde")
                        : language.choose("Day colors from", "สีกลางวันตั้งแต่", "Colores de día desde"))
                .setSingleChoiceItems(hours, (night ? nightFrom : dayFrom) / 60, (dialog, which) -> {
                    dialog.dismiss();
                    showTimes(host, container, shown, night ? which * 60 : nightFrom, night ? dayFrom : which * 60);
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), (dialog, which) -> dialog.cancel())
                .setOnCancelListener(dialog -> showTimes(host, container, shown, nightFrom, dayFrom))
                .show();
    }

    // No restart: Maps' controller applies the new value at once. While the switch is off, the choice is
    // kept for when it is on again. [window]: Auto (time)'s times to store with it, else null.
    private static void choose(Activity activity, String chosen, int[] window, View container, String[] shown) {
        SharedPreferences.Editor editor = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(KEY_CHOICE, chosen);
        if (window != null) editor.putInt(KEY_NIGHT_FROM, window[0]).putInt(KEY_DAY_FROM, window[1]);
        boolean saved = editor.commit();
        choice = chosen;
        if (window != null) times = window.clone();
        boolean on = SafeMode.on(activity, SafeMode.COLOR_SCHEME);
        ReportLog.i(TAG, "Color scheme set to " + chosen + (window != null ? ", night " + span(window) : "")
                + " (saved " + saved + ")" + (on ? "" : " while switched off"));
        ReportBuilder.saveSnapshot(activity.getApplicationContext(), true);
        // Maps keeps its Settings screen (no restart), so the row's subtitle is updated in place, and again after each
        // refresh of Maps' screens, which binds the row with the subtitle it was built with.
        TextView subtitle = updateSubtitle(activity, container, shown);
        subtitleRow = subtitle != null ? new SubtitleRow(activity, subtitle, shown) : null;
        if (on) {
            if (TIME.equals(chosen)) startClock();
            refresh("choice " + chosen);
            return;
        }
        AppLanguage.Language language = UiDensityPatch.language(activity);
        int[] shownTimes = storedTimes(activity);
        new M3.Builder(activity)
                .setTitle(getSettingsTitle(activity))
                .setMessage(language.choose("Saved. " + choiceLabel(chosen, language, shownTimes) + " is used once Day/night colors is switched on again in "
                                + ReportPatch.reportPlace(activity, language) + ".",
                        "บันทึกแล้ว จะใช้" + choiceLabel(chosen, language, shownTimes) + " เมื่อเปิดสีกลางวัน/กลางคืนอีกครั้งใน "
                                + ReportPatch.reportPlace(activity, language),
                        "Guardado. " + choiceLabel(chosen, language, shownTimes) + " se usará cuando Colores de día/noche se reactive en "
                                + ReportPatch.reportPlace(activity, language) + "."))
                .setPositiveButton(language.choose("OK", "ตกลง", "Aceptar"), null)
                .show();
    }

    /** The row subtitle the chooser set last, while it is on screen (weak references; main thread). */
    private static final class SubtitleRow {
        final WeakReference<Activity> activity;
        final WeakReference<TextView> view;
        final String[] shown;

        SubtitleRow(Activity activity, TextView view, String[] shown) {
            this.activity = new WeakReference<>(activity);
            this.view = new WeakReference<>(view);
            this.shown = shown;
        }
    }

    // Main thread, after a refresh that changed Maps' value (its screens were bound again). Only the subtitle view the
    // chooser changed, only while it is attached and shows the text the row was built with ([shown] 1) again.
    private static void subtitleAfterRefresh() {
        SubtitleRow row = subtitleRow;
        if (row == null) return;
        Activity activity = row.activity.get();
        TextView view = row.view.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || view == null || !view.isAttachedToWindow()) {
            subtitleRow = null;
            return;
        }
        try {
            String now = getSettingsSummary(activity);
            CharSequence text = view.getText();
            if (text != null && row.shown[1].contentEquals(text) && !now.equals(row.shown[1])) {
                view.setText(now);
                row.shown[0] = now;
            }
        } catch (Throwable error) {
            ReportLog.w(TAG, "Settings row subtitle not updated", error);
        }
    }

    /**
     * Shows the current choice in the row's subtitle, the TextView showing [shown] 0 (what the row shows) or, when the
     * row was bound again meanwhile, [shown] 1 (the text it was built with), and returns that view; null when neither
     * is found.
     */
    private static TextView updateSubtitle(Activity activity, View container, String[] shown) {
        try {
            String now = getSettingsSummary(activity);
            View root = container != null ? container : activity.getWindow().getDecorView();
            TextView view = findText(root, shown[0]);
            if (view == null && !shown[1].equals(shown[0])) view = findText(root, shown[1]);
            if (view == null) {
                if (!now.equals(shown[0])) ReportLog.i(TAG, "Settings row subtitle not found");
                return null;
            }
            CharSequence text = view.getText();
            if (text == null || !now.contentEquals(text)) view.setText(now);
            shown[0] = now;
            return view;
        } catch (Throwable error) {
            ReportLog.w(TAG, "Settings row subtitle not updated", error);
            return null;
        }
    }

    /** The first TextView under [view] showing exactly [text]. */
    private static TextView findText(View view, String text) {
        if (view instanceof TextView) {
            CharSequence shown = ((TextView) view).getText();
            return shown != null && text.contentEquals(shown) ? (TextView) view : null;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                TextView found = findText(group.getChildAt(index), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The chooser's and the row's name of a choice; Auto (time) with its times ([window]). */
    /** The Settings row's short form of {@link #choiceLabel}. */
    static String rowLabel(String chosen, AppLanguage.Language language, int[] window) {
        if (SYSTEM.equals(chosen)) return language.choose("System", "ตามระบบ", "Sistema");
        if (TIME.equals(chosen)) return language.choose("By time · ", "ตามเวลา · ", "Por hora · ") + span(window);
        return choiceLabel(chosen, language, window);
    }

    static String choiceLabel(String chosen, AppLanguage.Language language, int[] window) {
        if (DAY.equals(chosen)) return language.choose("Day", "กลางวัน", "Día");
        if (NIGHT.equals(chosen)) return language.choose("Night", "กลางคืน", "Noche");
        if (SYSTEM.equals(chosen)) return language.choose("System (head unit day/night)", "ตามระบบ (กลางวัน/กลางคืนของจอ)",
                "Sistema (día/noche de la unidad)");
        return language.choose("Auto (time) · night " + span(window), "อัตโนมัติ (ตามเวลา) · กลางคืน " + span(window),
                "Automático (hora) · noche " + span(window));
    }
}
