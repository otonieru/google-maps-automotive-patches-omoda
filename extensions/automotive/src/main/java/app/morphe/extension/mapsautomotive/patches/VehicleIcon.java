package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import app.morphe.extension.shared.Utils;

/**
 * A 3D car on the map instead of the arrow (patch "Vehicle icon", switch "vehicle_icon"): the Omoda in one of its
 * colors, or Google's car, SUV or truck, chosen in the "Vehicle icon" row in Maps' Settings. The arrow is the
 * default.
 * <p>
 * Maps for Android Automotive has the code that shows such an icon, but no screen to choose one, and Google's switch for
 * it is off. The class that shows it ({@link Controller}, which the patch adds) reads the icon's name from Maps' own
 * store, looks it up in a list of models, loads the model and gives it to the map. The list and the model come from the
 * head unit ({@link VehicleModels}, which downloads or makes the model once). When a step fails, Maps keeps the arrow without a
 * word, so the steps are noted here for the problem report.
 * <p>
 * The owner's choice is kept here and copied into Maps' store before Maps reads it. While the arrow is chosen and no icon
 * was used since Maps started, Google's switch keeps its value and Maps runs as without the patch. With an icon chosen the
 * switch is off until its model is there, then on. After a change back to the arrow it stays on until Maps restarts, so
 * that Maps itself takes the icon off the map.
 */
@SuppressWarnings("unused")
public final class VehicleIcon {
    private static final String TAG = "MorpheVehicleIcon";
    private static final String PREFERENCES = "morphe_vehicle_icon", KEY_ICON = "icon";
    /** The last chosen color of the Omoda and its name for Maps. */
    private static final String KEY_MODEL = "model", KEY_MODEL_NAME = "model_name";
    /** Google's names of its models; an empty name is Maps' arrow. */
    static final String ARROW = "", CAR = "car", SUV = "SUV", TRUCK = "truck";
    /** In Maps' name of the marker while it shows a model. */
    private static final String MODEL_MARKER = "CUSTOM_3D_CHEVRON";
    static final String[] GOOGLE_ICONS = {CAR, SUV, TRUCK};

    /** Maps' class that shows the icon. The patch makes it implement this. */
    public interface Controller {
        /** The icon's name in Maps' store, empty for the arrow. */
        String morpheIcon();

        /** Puts a name in Maps' store. */
        void morpheSetIcon(String name);

        /** Maps reads its store and shows the icon or the arrow. Main thread. */
        void morpheShowIcon();

        /** What the map shows now, a constant of Maps' enum of position markers. */
        Object morpheMarker();
    }

    /** What the owner chose: the arrow, one of {@link #GOOGLE_ICONS}, or the Omoda in the color [own] with its id as [icon]. */
    static final class Choice {
        final String icon;
        final OmodaIcon.Color own;
        /** The name in Maps' store and list. */
        final String mapsName;

        private Choice(String icon, OmodaIcon.Color own, String mapsName) {
            this.icon = icon;
            this.own = own;
            this.mapsName = mapsName;
        }

        private static Choice google(String icon) {
            return new Choice(icon, null, icon);
        }

        /** [own] in Maps' other place for the Omoda than the last one, unless it is still that color. */
        private static Choice own(Context context, OmodaIcon.Color own) {
            SharedPreferences preferences = preferences(context);
            OmodaIcon.Color last = OmodaIcon.Color.of(preferences.getString(KEY_MODEL, ""));
            boolean first = VehicleModels.OWN[0].equals(preferences.getString(KEY_MODEL_NAME, VehicleModels.OWN[0]));
            boolean stays = last == null || last == own;
            return new Choice(own.id, own, VehicleModels.OWN[first == stays ? 0 : 1]);
        }

        String label(AppLanguage.Language language) {
            if (own != null) return own.label(language);
            switch (icon) {
                case CAR: return language.choose("Car", "รถเก๋ง", "Coche");
                case SUV: return "SUV";
                case TRUCK: return language.choose("Truck", "รถกระบะ", "Camioneta");
                default: return language.choose("Arrow", "ลูกศร", "Flecha");
            }
        }
    }

    /** The controllers of the maps that run now. */
    private static final Set<Controller> running = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    /** The owner's choice, null before it is read. */
    private static volatile Choice chosen;
    /** Google's own switch at Maps' last read, null before it. */
    private static volatile Boolean mapsFlag;
    /** What the first map of this process was told: Maps keeps it, so an icon needs a restart when it was false. Null before. */
    private static volatile Boolean firstAnswer;
    /** Where the icon was chosen, while its model is made or downloaded and Maps then has to restart. Main thread. */
    private static WeakReference<Activity> restartHost;
    private static long restartAskedAt;
    private static final long RESTART_ASK_MS = 90_000, RESTART_ASK_DELAY_MS = 2_500;
    /** Above this zoom Maps keeps the icon's size; here it grows on, by this much for each zoom level, up to MOST_GROWTH. */
    private static final float GROWS_FROM = 16f, GROWTH = 0.2f, MOST_GROWTH = 1.6f;
    /** The display size chosen in Settings for an app context that does not have it; 0 when there is none. */
    private static volatile int chosenDpi = -1;
    /** Whether Maps was let to show an icon in this process. */
    private static volatile boolean used;
    /** Why Maps gave up since the last start of a map: loading the list or the model, and making the model from the file. */
    private static volatile String loadError, readError;
    /** Whether Maps made the last model, null before the first one since the last choice. */
    private static volatile Boolean lastRead;
    private static final AtomicInteger modelsRead = new AtomicInteger(), noModels = new AtomicInteger();
    /** Maps may have no model because its map is not ready yet, so the maps start again after these times, then no more. */
    private static final long[] RETRY_MS = {5_000, 15_000, 60_000};

    private VehicleIcon() {
    }

    /** Injection point: Google's switch for the vehicle icon, [maps] is its value. */
    public static boolean flag(boolean maps) {
        boolean answer = answer(maps);
        if (firstAnswer == null) firstAnswer = answer;
        return answer;
    }

    private static boolean answer(boolean maps) {
        mapsFlag = maps;
        try {
            if (!SafeMode.on(SafeMode.VEHICLE_ICON)) return maps;
            Context context = Utils.getContext();
            if (!choice(context).icon.isEmpty()) {
                // Maps would load a list of its own and keep it until it restarts.
                if (!VehicleModels.ready(context)) return false;
                used = true;
            }
            return maps || used;
        } catch (Throwable error) {
            ReportLog.w(TAG, "choice not read, Google's switch is kept", error);
            return maps;
        }
    }

    /** Injection point: Maps is about to read its store and show the icon, when a map starts or on {@link #refresh}. */
    public static void started(Controller controller) {
        try {
            running.add(controller);
            loadError = readError = null;
            Context context = Utils.getContext();
            if (wanted(context)) VehicleModels.prepare(context);
            // Without a choice Maps' store stays as Maps has it. Switched off, the arrow comes back.
            if (!preferences(context).contains(KEY_ICON)) return;
            String wanted = SafeMode.on(SafeMode.VEHICLE_ICON) ? choice(context).mapsName : ARROW;
            if (wanted.equals(controller.morpheIcon())) return;
            controller.morpheSetIcon(wanted);
            // One form of Maps' store takes an icon for driving only.
            String stored = controller.morpheIcon();
            ReportLog.i(TAG, "Maps' icon set to " + name(wanted) + (wanted.equals(stored) ? "" : ", but Maps keeps " + name(stored)));
        } catch (Throwable error) {
            ReportLog.w(TAG, "Maps' icon not set", error);
        }
    }

    /**
     * Injection point, in place of Maps' own: the icon's size for the map's [zoom] and [tilt] (degrees). Maps goes from
     * [far] tilted or [flatFar] flat at zoom 12 to 1 or [flatNear] at zoom 16 and stays there. Called for every frame.
     */
    public static float zoomFactor(float zoom, float tilt, float far, float flatFar, float flatNear) {
        float near = (Math.max(12f, Math.min(zoom, 16f)) - 12f) / 4f;
        float tilted = far + (1f - far) * near, flat = flatFar + (flatNear - flatFar) * near;
        float size = flat + (tilted - flat) * (Math.max(0f, Math.min(tilt, 55f)) / 55f);
        return zoom > GROWS_FROM ? size * Math.min(MOST_GROWTH, 1f + (zoom - GROWS_FROM) * GROWTH) : size;
    }

    /** Injection point: the density for the icon. The display size from Settings counts, also where Maps uses the system's. */
    public static float density(DisplayMetrics metrics) {
        try {
            int chosen = chosenDpi;
            if (chosen < 0) {
                Context context = Utils.getContext();
                chosen = SafeMode.on(SafeMode.UI_DENSITY) ? Math.max(0, UiDensityPatch.getTargetDensityDpi(context)) : 0;
                chosenDpi = chosen;
                ReportLog.i(TAG, "icon density " + metrics.densityDpi + " dpi, display size " + (chosen > 0 ? chosen + " dpi" : "the system's"));
            }
            if (chosen > 0 && metrics.densityDpi == Resources.getSystem().getConfiguration().densityDpi) return chosen / 160f;
        } catch (Throwable error) {
            chosenDpi = 0;
            ReportLog.w(TAG, "display size not read for the icon", error);
        }
        return metrics.density;
    }

    /** Injection point: a map stops. */
    public static void stopped(Controller controller) {
        running.remove(controller);
    }

    /** Injection point: Maps wants to download [url] to [name] in [directory]. True: the file is there, no download. */
    public static boolean file(String url, String name, File directory) {
        return wanted(Utils.getContext()) && VehicleModels.give(url, name, directory);
    }

    /** Injection point: Maps could not load the list or the model. */
    public static void loadFailed(Throwable error) {
        if (error instanceof CancellationException) return;
        loadError = String.valueOf(error);
        ReportLog.w(TAG, "Maps did not load the icon: " + loadError);
    }

    /** Injection point: Maps could not make the model from its file, or not put it on the map. */
    public static void readFailed(Throwable error) {
        if (error instanceof CancellationException || error instanceof NoModel) return;
        readError = String.valueOf(error);
        ReportLog.w(TAG, "Maps could not show the model", error);
    }

    /**
     * Injection point: Maps made [model] from the file, or [none] when it could not. Maps takes [none] for a model: it
     * changes the marker and loads the file again at once, without end. Thrown here, it is a failed load: the arrow stays.
     */
    public static void read(Object model, Object none) {
        boolean made = model != none;
        lastRead = made;
        if (made) {
            readError = null;
            modelsRead.incrementAndGet();
            ReportLog.i(TAG, "Maps read the model");
            return;
        }
        if (!wanted(Utils.getContext())) return;
        int times = noModels.incrementAndGet();
        ReportLog.w(TAG, "Maps has no model to show (" + times + ")");
        if (times <= RETRY_MS.length) Utils.runOnMainThreadDelayed(VehicleIcon::modelsReady, RETRY_MS[times - 1]);
        throw new NoModel();
    }

    private static final class NoModel extends IllegalStateException {
        NoModel() {
            super("no model to show");
        }
    }

    /** Whether an icon is chosen and the patch is on. */
    static boolean wanted(Context context) {
        return SafeMode.on(SafeMode.VEHICLE_ICON) && !choice(context).icon.isEmpty();
    }

    /** The model is there, or it is time to try again: the running maps start again. Main thread. */
    static void modelsReady() {
        Context context = Utils.getContext();
        if (wanted(context) && VehicleModels.ready(context)) {
            refresh();
            askRestart();
        }
    }

    static Choice choice(Context context) {
        Choice choice = chosen;
        if (choice == null) {
            choice = saved(preferences(context));
            chosen = choice;
        }
        return choice;
    }

    private static Choice saved(SharedPreferences preferences) {
        String icon = preferences.getString(KEY_ICON, ARROW);
        for (String google : GOOGLE_ICONS) if (google.equals(icon)) return Choice.google(google);
        if (!icon.isEmpty()) {
            OmodaIcon.Color own = OmodaIcon.Color.of(icon);
            if (own != null) return new Choice(icon, own, preferences.getString(KEY_MODEL_NAME, VehicleModels.OWN[0]));
            ReportLog.w(TAG, "the saved vehicle icon is unknown: " + icon);
        }
        return Choice.google(ARROW);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private static List<Controller> controllers() {
        synchronized (running) {
            return new ArrayList<>(running);
        }
    }

    // Main thread. Every map that runs; one that fails does not stop the others.
    private static void refresh() {
        List<Controller> maps = controllers();
        int done = 0;
        for (Controller controller : maps) {
            try {
                controller.morpheShowIcon();
                done++;
            } catch (Throwable error) {
                ReportLog.w(TAG, "a map was not refreshed", error);
            }
        }
        ReportLog.i(TAG, "maps refreshed, " + done + " of " + maps.size());
    }

    // ---- Settings row ----

    /** Injection point: the row title. */
    public static String getSettingsTitle(Context context) {
        return UiDensityPatch.language(context).choose("Vehicle icon", "ไอคอนรถ", "Icono de vehículo");
    }

    /** Injection point: the row subtitle, the current choice. */
    public static String getSettingsSummary(Context context) {
        AppLanguage.Language language = UiDensityPatch.language(context);
        if (!SafeMode.on(context, SafeMode.VEHICLE_ICON)) {
            return language.choose("Arrow for now (back on in ", "ลูกศรชั่วคราว (เปิดคืนใน ", "Flecha por ahora (se reactiva en ")
                    + ReportPatch.reportPlace(context, language) + ")";
        }
        return choice(context).label(language);
    }

    /** Injection point: the row's click action. */
    public static Runnable getSettingsAction(Context context, View container) {
        // Built right after the subtitle: the text the row shows, by which the row is found to change it in place.
        String[] subtitle = {getSettingsSummary(context)};
        return () -> showChooser(context, container, subtitle);
    }

    private static void showChooser(Context context, View container, String[] subtitle) {
        Activity activity = UiDensityPatch.findActivity(context);
        if (activity == null && container != null) activity = UiDensityPatch.findActivity(container.getContext());
        if (activity == null || activity.isFinishing()) {
            ReportLog.w(TAG, "No activity for the vehicle icon chooser: " + context);
            return;
        }
        chooser(activity, container, subtitle);
    }

    /** The rows of the chooser: the arrow, the Omoda's colors where the head unit has its model, and Google's models. */
    private static List<Choice> choices(Context context) {
        List<Choice> choices = new ArrayList<>();
        choices.add(Choice.google(ARROW));
        if (OmodaIcon.here()) for (OmodaIcon.Color color : OmodaIcon.Color.values()) choices.add(Choice.own(context, color));
        for (String google : GOOGLE_ICONS) choices.add(Choice.google(google));
        Choice now = choice(context);
        if (index(choices, now) < 0) choices.add(now);
        return choices;
    }

    private static int index(List<Choice> choices, Choice choice) {
        for (int i = 0; i < choices.size(); i++) if (choices.get(i).icon.equals(choice.icon)) return i;
        return -1;
    }

    private static void chooser(Activity host, View container, String[] subtitle) {
        AppLanguage.Language language = UiDensityPatch.language(host);
        List<Choice> choices = choices(host);
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = choices.get(i).label(language);
        int selected = index(choices, choice(host));
        String message = OmodaIcon.here()
                ? language.choose("The Omoda is made from your head unit's own model of the car. That takes a few seconds the first time. Car, SUV and Truck are downloaded from Google once (up to 0.3 MB).",
                "Omoda สร้างจากโมเดลรถในเครื่องของคุณ ครั้งแรกใช้เวลาไม่กี่วินาที ส่วนรถเก๋ง SUV และรถกระบะโหลดจาก Google ครั้งเดียว (ไม่เกิน 0.3 MB)",
                "El Omoda se crea a partir del modelo del coche que tiene tu unidad. La primera vez tarda unos segundos. Coche, SUV y Camioneta se descargan de Google una vez (hasta 0,3 MB).")
                : language.choose("An icon is downloaded from Google once (up to 0.3 MB).",
                "ไอคอนโหลดจาก Google ครั้งเดียว (ไม่เกิน 0.3 MB)",
                "El icono se descarga de Google una vez (hasta 0,3 MB).");
        message += language.choose(" Until then you see the one you have now. If an icon can't be shown, you see the arrow.",
                " ระหว่างนั้นจะเห็นไอคอนเดิมก่อน ถ้าแสดงไอคอนไม่ได้จะเห็นลูกศร",
                " Hasta entonces ves el actual. Si un icono no se puede mostrar, ves la flecha.");
        new M3.Builder(host)
                .setTitle(getSettingsTitle(host))
                .setMessage(message)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != selected) choose(host, choices.get(which), container, subtitle);
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), null)
                .show();
    }

    private static void choose(Activity activity, Choice choice, View container, String[] subtitle) {
        SharedPreferences.Editor editor = preferences(activity).edit().putString(KEY_ICON, choice.icon);
        if (choice.own != null) editor.putString(KEY_MODEL, choice.own.id).putString(KEY_MODEL_NAME, choice.mapsName);
        boolean saved = editor.commit();
        chosen = choice;
        lastRead = null;
        noModels.set(0);
        ReportLog.i(TAG, "vehicle icon set to " + name(choice.icon) + " (saved " + saved + ")");
        // Without the model the maps start again when it is there.
        restartHost = needsRestart(activity) ? new WeakReference<>(activity) : null;
        restartAskedAt = SystemClock.elapsedRealtime();
        if (wanted(activity) && !VehicleModels.ready(activity)) VehicleModels.prepare(activity.getApplicationContext());
        else if (SafeMode.on(SafeMode.VEHICLE_ICON)) {
            refresh();
            askRestart();
        }
        // Maps keeps its Settings screen, so the row's subtitle is changed in place.
        String now = getSettingsSummary(activity);
        View title = PositionArrow.findText(container != null ? container : activity.getWindow().getDecorView(), getSettingsTitle(activity));
        TextView row = subtitleBeside(title, subtitle[0]);
        if (row != null) {
            row.setText(now);
            subtitle[0] = now;
        }
        ReportBuilder.saveSnapshot(activity.getApplicationContext(), true);
    }

    // Maps reads its switch for icons once, at its start: the first icon after the arrow shows only after a restart.
    private static boolean needsRestart(Context context) {
        return wanted(context) && !Boolean.TRUE.equals(firstAnswer);
    }

    /** Once the model is there: Maps gets a moment to show it without a restart first. Main thread. */
    private static void askRestart() {
        WeakReference<Activity> host = restartHost;
        restartHost = null;
        if (host != null) Utils.runOnMainThreadDelayed(() -> askRestart(host.get()), RESTART_ASK_DELAY_MS);
    }

    // Only soon after the choice: later the driver is busy with something else.
    private static void askRestart(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !needsRestart(activity)
                || SystemClock.elapsedRealtime() - restartAskedAt > RESTART_ASK_MS || shown()) return;
        AppLanguage.Language language = UiDensityPatch.language(activity);
        new M3.Builder(activity)
                .setTitle(language.choose("Restart Maps?", "เริ่ม Maps ใหม่?", "¿Reiniciar Maps?"))
                .setMessage(language.choose("Maps needs one restart to show the vehicle icon. Active navigation stops.",
                        "ต้องเริ่ม Maps ใหม่หนึ่งครั้งเพื่อแสดงไอคอนรถ การนำทางที่กำลังทำงานจะหยุด",
                        "Maps necesita un reinicio para mostrar el icono. La navegación activa se detendrá."))
                .setPositiveButton(language.choose("Restart", "เริ่มใหม่", "Reiniciar"), (dialog, which) -> {
                    ReportLog.i(TAG, "restarting for the vehicle icon");
                    Utils.restartApp(activity);
                })
                .setNegativeButton(language.choose("Later", "ภายหลัง", "Más tarde"), null)
                .show();
    }

    // The subtitle in the row of [title]: "Car" or "Arrow" alone could be another row's text.
    private static TextView subtitleBeside(View title, String text) {
        for (Object parent = title != null ? title.getParent() : null; parent instanceof View; parent = ((View) parent).getParent()) {
            TextView found = PositionArrow.findText((View) parent, text);
            if (found != null) return found;
        }
        return null;
    }

    private static String name(String icon) {
        return icon.isEmpty() ? "arrow" : icon;
    }

    /**
     * For the problem report (main process): the choice, Google's switch, how far the icon got, the files, and per running
     * map Maps' stored icon and marker.
     */
    static JSONObject report(Context context) throws JSONException {
        JSONArray maps = new JSONArray();
        boolean shown = false;
        for (Controller controller : controllers()) {
            JSONObject map = new JSONObject();
            try {
                String marker = String.valueOf(controller.morpheMarker());
                shown |= marker.contains(MODEL_MARKER);
                map.put("stored", name(controller.morpheIcon())).put("marker", marker);
            } catch (Throwable error) {
                map.put("error", error.toString());
            }
            maps.put(map);
        }
        return new JSONObject()
                .put("chosen", name(choice(context).icon))
                .put("maps_flag", mapsFlag != null ? mapsFlag : JSONObject.NULL)
                .put("used", used)
                .put("first_answer", firstAnswer != null ? firstAnswer : JSONObject.NULL)
                .put("step", step(context, maps.length() > 0, shown))
                .put("load_error", loadError != null ? loadError : JSONObject.NULL)
                .put("read_error", readError != null ? readError : JSONObject.NULL)
                .put("models_read", modelsRead.get())
                .put("no_models", noModels.get())
                .put("models", VehicleModels.report(context))
                .put("maps", maps);
    }

    private static boolean shown() {
        for (Controller controller : controllers()) {
            try {
                if (String.valueOf(controller.morpheMarker()).contains(MODEL_MARKER)) return true;
            } catch (Throwable error) {
                ReportLog.w(TAG, "a map's marker was not read", error);
            }
        }
        return false;
    }

    /** The first step that is not done, or that the model is on the map. */
    private static String step(Context context, boolean map, boolean shown) {
        if (!wanted(context)) return "arrow";
        if (!VehicleModels.ready(context)) return VehicleModels.unusable() ? "the file can't be used" : "waiting for the file";
        if (!map) return "no map runs";
        // The marker changes only after Maps has the model.
        if (shown) return "model on the map";
        if (loadError != null) return "Maps did not load the files";
        if (VehicleModels.modelsGiven() == 0) return "Maps did not ask for the model";
        if (readError != null || Boolean.FALSE.equals(lastRead)) return "Maps could not read the model";
        return lastRead == null ? "Maps did not read the model" : "Maps has the model, arrow on the map";
    }
}
