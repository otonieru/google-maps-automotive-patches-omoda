package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.View;

import org.json.JSONException;
import org.json.JSONObject;

import app.morphe.extension.shared.Utils;

/**
 * Driver side, chosen in Maps' Settings (row "Driver side").
 * <p>
 * Maps for Android Automotive puts its cards (search, route, guidance) on the driver's side and its
 * map buttons on the other side. Its central display takes the side from the car's driver seat
 * (INFO_DRIVER_SEAT). A head unit whose car service gives no seat makes Maps draw the left-hand-drive
 * layout.
 * <p>
 * The patch passes the seat Maps' central display reads through {@link #driverSeat}: left-hand drive
 * gives the front left seat and right-hand drive the front right seat. Auto keeps Maps' seat (the car's
 * INFO_DRIVER_SEAT); without one Maps keeps its own (left-hand drive) layout. Maps then lays out its screens as in a car with that
 * seat. The choice is read once per process (Maps builds its layout as the activity starts), so a
 * new choice applies after a restart.
 */
@SuppressWarnings("unused")
public final class DriverSide {
    private static final String TAG = "MorpheDriverSide";
    private static final String PREFERENCES = "morphe_driver_side";
    private static final String KEY_SIDE = "side";
    static final String AUTO = "auto", LEFT = "left", RIGHT = "right", CENTER = "center";
    private static final String[] CHOICES = {AUTO, LEFT, RIGHT};
    /** VehicleAreaSeat ROW_1_LEFT and ROW_1_RIGHT. */
    private static final int SEAT_LEFT = 0x1, SEAT_RIGHT = 0x4;
    /** The seats Maps counts as a right-hand driver: ROW_1_RIGHT, ROW_2_RIGHT, ROW_3_RIGHT. */
    private static final int[] RIGHT_SEATS = {SEAT_RIGHT, 0x40, 0x400};
    /** The centre seats: ROW_1_CENTER, ROW_2_CENTER, ROW_3_CENTER. */
    private static final int[] CENTER_SEATS = {0x2, 0x20, 0x200};
    /**
     * The seats Maps' central display turns into a driver position: left, centre and right of rows 1
     * to 3. Maps counts any other value as no seat, and so does Auto.
     */
    private static final int[] MAPS_SEATS = {0x1, 0x2, 0x4, 0x10, 0x20, 0x40, 0x100, 0x200, 0x400};
    /** Where Auto's side comes from (report and log). */
    static final String FROM_MAPS = "maps_seat", FROM_DEFAULT = "default", FROM_OFF = "off";
    private static final int UNSET = Integer.MIN_VALUE;

    /** The choice this process uses, read at Maps' first ask. */
    private static volatile String applied;
    /** Whether Auto looks beyond Maps' seat in this process: the feature is on. Set before {@link #applied}. */
    private static volatile boolean detecting;
    /**
     * The seat Maps' central display read, UNSET before it asked. 0 when Maps' car info has no seat: no
     * driver seat from the car service.
     */
    private static volatile int mapsSeat = UNSET;
    /**
     * The seat Maps' car info read from the car (INFO_DRIVER_SEAT, 0 when the read failed), UNSET
     * without that car info (no automotive feature).
     */
    private static volatile int carSeat = UNSET;
    /** The seat this process gave Maps' central display last, UNSET before Maps asked. */
    private static volatile int givenSeat = UNSET;
    private static volatile String loggedAuto;

    private DriverSide() {
    }

    /**
     * Injection point: the driver seat Maps' central display turns into a driver position. Returns
     * the front seat of the chosen side, or Auto's seat.
     */
    public static int driverSeat(int maps) {
        if (mapsSeat != maps) {
            mapsSeat = maps;
            ReportLog.i(TAG, "Maps' driver seat " + maps);
        }
        String side = choice();
        int seat;
        if (LEFT.equals(side)) seat = SEAT_LEFT;
        else if (RIGHT.equals(side)) seat = SEAT_RIGHT;
        else if (detecting) seat = auto(maps);
        else seat = maps;
        givenSeat = seat;
        return seat;
    }

    /** Injection point: the driver seat Maps read from the car (INFO_DRIVER_SEAT, 0 when unreadable). For the report. */
    public static void carDriverSeat(int seat) {
        if (carSeat != seat) {
            carSeat = seat;
            ReportLog.i(TAG, "The car's driver seat " + seat);
        }
    }

    private static boolean isRightSeat(int seat) {
        return contains(RIGHT_SEATS, seat);
    }

    private static boolean isMapsSeat(int seat) {
        return contains(MAPS_SEATS, seat);
    }

    private static boolean contains(int[] seats, int seat) {
        for (int each : seats) if (seat == each) return true;
        return false;
    }

    /** The side of Maps' cards for a seat: right for a right-hand driver, else left (as in Maps). */
    private static String cardsOf(int seat) {
        return isRightSeat(seat) ? RIGHT : LEFT;
    }

    /** The driver's side for a seat: left, right or center; no seat counts as left, as in Maps' layout. */
    private static String sideOf(int seat) {
        if (isRightSeat(seat)) return RIGHT;
        return contains(CENTER_SEATS, seat) ? CENTER : LEFT;
    }

    // Auto. The decision itself has no Android dependency.

    /** Auto's seat: Maps' own seat (none: Maps' default layout). */
    static int autoSeat(int maps) {
        return maps;
    }

    /** Where {@link #autoSeat}'s seat comes from: Maps' seat or neither (Maps' default). */
    static String autoSource(int maps) {
        return isMapsSeat(maps) ? FROM_MAPS : FROM_DEFAULT;
    }

    /** Auto's seat in this process. */
    private static int auto(int maps) {
        int seat = autoSeat(maps);
        String line = "Auto: " + sideOf(seat) + " (" + autoSource(maps) + " " + maps + ")";
        if (!line.equals(loggedAuto)) {
            loggedAuto = line;
            ReportLog.i(TAG, line);
        }
        return seat;
    }

    /** The choice for this process: the stored one while the feature is on, else Auto with Maps' seat. */
    static String choice() {
        String value = applied;
        if (value != null) return value;
        // Without a context the stored choice cannot be read yet; Maps' seat until then.
        if (!Utils.isContextSet()) return AUTO;
        boolean on = SafeMode.on(SafeMode.DRIVER_SIDE);
        value = on ? stored(Utils.getContext()) : AUTO;
        detecting = on;
        applied = value;
        ReportLog.i(TAG, "Driver side " + value + (on ? "" : " (switched off)"));
        return value;
    }

    /** The stored choice, Auto when none or unknown. */
    static String stored(Context context) {
        String value = storedOrNull(context);
        return value == null ? AUTO : value;
    }

    private static String storedOrNull(Context context) {
        try {
            String value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_SIDE, null);
            if (value == null) return null;
            for (String choice : CHOICES) if (choice.equals(value)) return value;
            ReportLog.w(TAG, "Ignoring unknown stored driver side " + value);
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "Could not read the driver side choice", error);
        }
        return null;
    }

    /** The side of Maps' cards from Maps' own seat (none = left), null before Maps asked in this process. */
    private static String mapsCards() {
        int seat = mapsSeat;
        return seat == UNSET ? null : cardsOf(seat);
    }

    /** The side of Maps' cards in this process, from the seat Maps got; null before Maps asked. */
    private static String cards() {
        int seat = givenSeat;
        return seat == UNSET ? null : cardsOf(seat);
    }

    /** For the problem report (main process): the choice, the seats, Auto's side and the side in use. */
    static JSONObject report(Context context) throws JSONException {
        int maps = mapsSeat, car = carSeat;
        String autoSide = null, source = null;
        if (maps != UNSET) {
            boolean off = applied != null && !detecting;
            int seat = off ? maps : autoSeat(maps);
            autoSide = sideOf(seat);
            source = off ? FROM_OFF : autoSource(maps);
        }
        return new JSONObject()
                .put("choice", orNull(storedOrNull(context)))
                .put("applied", orNull(applied))
                .put("maps_driver_seat", maps != UNSET ? maps : JSONObject.NULL)
                .put("car_driver_seat", car != UNSET ? car : JSONObject.NULL)
                .put("auto_side", orNull(autoSide))
                .put("auto_source", orNull(source))
                .put("maps_cards", orNull(mapsCards()))
                .put("cards", orNull(cards()));
    }

    private static Object orNull(Object value) {
        return value != null ? value : JSONObject.NULL;
    }

    // Settings row. The patch adds it to Maps' Settings list, after UI density.

    /** Injection point: the row title. */
    public static String getSettingsTitle(Context context) {
        return UiDensityPatch.isIndonesian(context) ? "Sisi kemudi (Driver side)" : "Driver side";
    }

    /** Injection point: the row subtitle, the current choice. */
    public static String getSettingsSummary(Context context) {
        boolean indo = UiDensityPatch.isIndonesian(context);
        if (!SafeMode.on(context, SafeMode.DRIVER_SIDE)) {
            return (indo ? "Sementara memakai sisi dari Maps · sakelarnya di " : "Maps' side for now · switch in ")
                    + ReportPatch.reportPlace(context, indo);
        }
        return describedLabel(context, stored(context));
    }

    /**
     * Injection point: the row's click action. The container view of the Settings screen, if the
     * patch found one, gives the activity when the given context is not one.
     */
    public static Runnable getSettingsAction(Context context, View container) {
        return () -> showChooser(context, container);
    }

    private static void showChooser(Context context, View container) {
        Activity activity = UiDensityPatch.findActivity(context);
        if (activity == null && container != null) activity = UiDensityPatch.findActivity(container.getContext());
        if (activity == null || activity.isFinishing()) {
            ReportLog.w(TAG, "No activity for the driver side chooser: " + context);
            return;
        }
        Activity host = activity;
        boolean indo = UiDensityPatch.isIndonesian(host);
        String current = stored(host);
        String[] labels = new String[CHOICES.length];
        int checked = 0;
        for (int index = 0; index < CHOICES.length; index++) {
            labels[index] = describedLabel(host, CHOICES[index]);
            if (CHOICES[index].equals(current)) checked = index;
        }
        new AlertDialog.Builder(host)
                .setTitle(getSettingsTitle(host))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (CHOICES[which].equals(current)) return;
                    if (SafeMode.on(host, SafeMode.DRIVER_SIDE)) confirmRestart(host, CHOICES[which]);
                    else saveForLater(host, CHOICES[which]);
                })
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .show();
    }

    // While the switch is off this process uses Maps' seat whatever is stored, so a restart would change
    // nothing: the choice is saved for the next process with the switch on.
    private static void saveForLater(Activity activity, String side) {
        boolean saved = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(KEY_SIDE, side).commit();
        ReportLog.i(TAG, "Driver side set to " + side + " (saved " + saved + ") while switched off, no restart");
        ReportBuilder.saveSnapshot(activity.getApplicationContext(), true);
        boolean indo = UiDensityPatch.isIndonesian(activity);
        // Plain "Auto": what it detects is known only once the switch is on.
        String label = AUTO.equals(side) ? (indo ? "Otomatis" : "Auto") : choiceLabel(activity, side);
        new AlertDialog.Builder(activity)
                .setTitle(getSettingsTitle(activity))
                .setMessage(indo
                        ? "Tersimpan. " + label + " dipakai setelah Driver side dinyalakan lagi di " + ReportPatch.reportPlace(activity, true)
                        : "Saved. " + label + " is used once Driver side is switched on again in "
                        + ReportPatch.reportPlace(activity, false) + ".")
                .setPositiveButton(indo ? "OK" : "OK", null)
                .show();
    }

    // Maps reads the side when it builds its views, so the app restarts to use a new choice.
    private static void confirmRestart(Activity activity, String side) {
        boolean indo = UiDensityPatch.isIndonesian(activity);
        String label = choiceLabel(activity, side);
        new AlertDialog.Builder(activity)
                .setTitle(getSettingsTitle(activity))
                .setMessage(indo
                        ? "Maps dimulai ulang untuk memakai " + label + ". Navigasi yang berjalan akan berhenti"
                        : "Maps restarts to use " + label + ". Active navigation stops.")
                .setPositiveButton(indo ? "Mulai ulang" : "Restart", (dialog, which) -> {
                    // commit, not apply: the process exits right after.
                    boolean saved = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                            .edit().putString(KEY_SIDE, side).commit();
                    ReportLog.i(TAG, "Driver side set to " + side + " (saved " + saved + "), restarting");
                    Utils.restartApp(activity);
                })
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .show();
    }

    private static String choiceLabel(Context context, String side) {
        boolean indo = UiDensityPatch.isIndonesian(context);
        if (LEFT.equals(side)) return indo ? "Setir kiri" : "Left-hand drive";
        if (RIGHT.equals(side)) return indo ? "Setir kanan" : "Right-hand drive";
        return autoLabel(context, indo);
    }

    /**
     * Auto with the side it gives and where that comes from; "Auto" before Maps asked. While the
     * switch is off Auto gives Maps' seat, after a restart too, the same as on.
     */
    private static String autoLabel(Context context, boolean indo) {
        int maps = mapsSeat;
        if (maps == UNSET) return indo ? "Otomatis" : "Auto";
        String side = sideOf(autoSeat(maps));
        boolean fromCar = !FROM_DEFAULT.equals(autoSource(maps));
        String drive = RIGHT.equals(side) ? (indo ? "Setir kanan" : "right-hand drive")
                : CENTER.equals(side) ? (indo ? "kursi tengah" : "center seat")
                : (indo ? "Setir kiri" : "left-hand drive");
        if (indo) return "Otomatis (" + drive + " " + (fromCar ? "dari mobil" : "bawaan Maps") + ")";
        return "Auto (" + drive + ", " + (fromCar ? "from the car" : "Maps' default") + ")";
    }

    /** The label for the chooser and the Settings row; Left and Right also say where the cards go. */
    private static String describedLabel(Context context, String side) {
        if (AUTO.equals(side)) return choiceLabel(context, side);
        boolean indo = UiDensityPatch.isIndonesian(context);
        String where = LEFT.equals(side) ? (indo ? "kartu di kiri" : "cards on the left")
                : (indo ? "kartu di kanan" : "cards on the right");
        return choiceLabel(context, side) + " · " + where;
    }
}
