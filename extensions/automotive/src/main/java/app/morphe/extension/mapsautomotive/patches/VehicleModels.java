package app.morphe.extension.mapsautomotive.patches;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import app.morphe.extension.shared.Utils;

/**
 * The 3D models for {@link VehicleIcon}, kept on the head unit: Google's car, SUV and truck, downloaded once when one is
 * chosen, and the Omoda, made from the head unit's own model of it ({@link OmodaIcon}). Fork: upstream's server with more
 * cars is left out.
 * <p>
 * Maps' own download takes the list its server names at that moment and the model anew for every map, and says nothing
 * when that fails. Here Maps gets both from the head unit whenever it wants to download them ({@link #give}), so it needs
 * no internet for the icon later. Its list is always ours ({@link #mapsList}): Google's list has a size, a direction and
 * lights that do not fit this Maps. Maps reads the list once in a process, and the Omoda's colors share two places in it
 * ({@link #OWN}).
 */
final class VehicleModels {
    private static final String TAG = "MorpheVehicleIcon";
    private static final String GOOGLE = "https://ssl.gstatic.com/maps/chevrons/";
    /**
     * The names in Maps' list, and in its store, of whichever color of the Omoda is chosen, and their file. Two, used in
     * turn: a map keeps the model it has when the next one has the same name.
     */
    static final String[] OWN = {"morphe_vehicle", "morphe_vehicle_2"};
    private static final String OWN_FILE = "fbx/morphe_vehicle.fbx";
    private static final String DIRECTORY = "morphe_vehicle_icon";
    /** Maps' folder for the model in use and its name of list 1, the version the patch writes in Maps' store. */
    private static final String MAPS_DIRECTORY = "customchevron", MAPS_LIST = "manifest_1.json";
    /** Maps' names of the files it downloads: the list, and the model with or without "temp_". */
    private static final String MAPS_NEW_LIST = "temp_manifest_", MAPS_MODEL = "model.fbx";
    /**
     * The model's longest side in dp, before the factor for the zoom and the tilt ({@link VehicleIcon#zoomFactor}); 60 is the size of
     * Maps' own marker. A real car is longer for its width than Google's three, so it gets more (66 looked small in the car).
     */
    static final int SIZE_DP = 60, OWN_SIZE_DP = 78;
    /**
     * Stands the models on their wheels with the front in the driving direction. Maps takes the points as the files hold
     * them, front +X and top +Z (seen on the Dolphin); "Z_UP" makes the top Maps' own Y first.
     */
    static final String BASIS = "Z_UP", DIRECTION = "rotX 90 rotY -90 rotZ 0";
    private static final byte[] MODEL_START = "Kaydara FBX Binary".getBytes(StandardCharsets.US_ASCII);
    private static final int CONNECT_TIMEOUT_MS = 15_000, READ_TIMEOUT_MS = 20_000, MAX_BYTES = 4 * 1024 * 1024;
    /** After a failure without an answer, as before the car's internet is up. The last one repeats. */
    private static final long[] RETRY_SECONDS = {15, 60, 300, 900};

    /** The models that are whole and on the head unit, by {@link #key}; what is in here stays usable while Maps runs. */
    private static final Map<String, File> kept = new ConcurrentHashMap<>();
    // Guarded by the class.
    private static ScheduledExecutorService worker;
    private static Future<?> next;
    /** Failures in a row since the last {@link #prepare}. */
    private static volatile int failures;
    // For the report.
    private static volatile int tries, listsGiven, modelsGiven;
    private static volatile String error, lastGiven;
    private static volatile boolean unusable;

    private VehicleModels() {
    }

    /** The answer is not a file that can be used: asking again does not help. */
    private static final class Unusable extends Exception {
        Unusable(String message) {
            super(message);
        }
    }

    /** Google's file of its model [icon]. */
    private static String googleFile(String icon) {
        return "fbx/" + icon.toLowerCase(Locale.ROOT) + ".fbx";
    }

    /** The file name on the head unit. */
    static String key(String icon, OmodaIcon.Color own) {
        return own == null ? icon + ".fbx" : own.file();
    }

    /** Whether the chosen model is on the head unit. */
    static boolean ready(Context context) {
        VehicleIcon.Choice choice = VehicleIcon.choice(context);
        return kept.containsKey(key(choice.icon, choice.own));
    }

    /** Whether the answer was a file that can't be used. The next map start or choice asks again. */
    static boolean unusable() {
        return unusable;
    }

    static int modelsGiven() {
        return modelsGiven;
    }

    /** Checks the chosen model's file and downloads or makes it when needed, in the background; {@link VehicleIcon#modelsReady} follows. */
    static void prepare(Context context) {
        // Before the lock, which a copy for Maps may hold: this runs on the main thread.
        if (ready(context)) return;
        synchronized (VehicleModels.class) {
            failures = 0;
            later(context, 0);
        }
    }

    private static synchronized ScheduledExecutorService worker() {
        if (worker == null) {
            worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
                // Making the Omoda takes seconds of work: after the map's and the other apps' own.
                Thread thread = new Thread(() -> {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    runnable.run();
                }, TAG);
                thread.setDaemon(true);
                return thread;
            });
        }
        return worker;
    }

    private static synchronized void later(Context context, long seconds) {
        if (next != null) next.cancel(false);
        next = worker().schedule(() -> attempt(context), seconds, TimeUnit.SECONDS);
    }

    private static void attempt(Context context) {
        VehicleIcon.Choice choice = VehicleIcon.choice(context);
        if (!VehicleIcon.wanted(context) || ready(context)) return;
        int now = ++tries;
        unusable = false;
        String key = key(choice.icon, choice.own);
        try {
            File file = keep(new File(context.getFilesDir(), DIRECTORY), choice.icon, choice.own);
            // An older list in Maps' folder must not be read before ours is there.
            File maps = mapsListFile(context);
            byte[] ours = mapsList();
            if (!maps.isFile() || !Arrays.equals(read(maps), ours)) write(maps, ours, true);
            error = null;
            kept.put(key, file);
            ReportLog.i(TAG, "model on the head unit: " + key + " (try " + now + ")");
            Utils.runOnMainThread(VehicleIcon::modelsReady);
        } catch (Unusable problem) {
            error = problem.getMessage();
            unusable = true;
            ReportLog.w(TAG, "the model can't be used: " + error);
        } catch (OutOfMemoryError full) {
            // Only the Omoda needs that much; the arrow stays until it is chosen again or Maps restarts.
            error = "no memory to make the model";
            unusable = true;
            ReportLog.w(TAG, error, full);
        } catch (IOException | JSONException | RuntimeException problem) {
            error = problem.toString();
            // Another choice in the meantime has its own attempt waiting.
            if (!key.equals(currentKey(context))) return;
            long wait = RETRY_SECONDS[Math.min(++failures, RETRY_SECONDS.length) - 1];
            ReportLog.w(TAG, "model not there (try " + now + ", again in " + wait + " s): " + error);
            later(context, wait);
        }
    }

    private static String currentKey(Context context) {
        VehicleIcon.Choice choice = VehicleIcon.choice(context);
        return key(choice.icon, choice.own);
    }

    // ---- Files ----

    private static File mapsListFile(Context context) {
        return new File(context.getDir(MAPS_DIRECTORY, Context.MODE_PRIVATE), MAPS_LIST);
    }

    /** The model's file in [directory], downloaded or made first when it is missing or damaged. */
    private static File keep(File directory, String icon, OmodaIcon.Color own) throws IOException, Unusable {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("no folder " + directory.getName());
        File file = new File(directory, key(icon, own));
        if (file.isFile() && isModel(read(file))) return file;
        byte[] body;
        if (own == null) {
            body = download(googleFile(icon));
        } else {
            long from = SystemClock.elapsedRealtime();
            try {
                body = OmodaIcon.make(own);
            } catch (CarModel.Unusable problem) {
                throw new Unusable("the head unit's car model " + problem.getMessage());
            }
            ReportLog.i(TAG, own.id + " made from the head unit's model in " + (SystemClock.elapsedRealtime() - from) + " ms, " + body.length + " bytes");
        }
        if (!isModel(body)) throw new Unusable(icon + " is no FBX model (" + body.length + " bytes)");
        write(file, body, true);
        // An earlier file of the same color.
        File[] all = own == null ? null : directory.listFiles((folder, name) -> name.startsWith(own.id + "-") && !name.equals(file.getName()));
        if (all != null) for (File old : all) {
            kept.remove(old.getName());
            if (!old.delete()) ReportLog.w(TAG, old.getName() + " not deleted");
        }
        return file;
    }

    /**
     * The list as Maps gets it: Google's three and the places of the Omoda. Without lights in the list Maps uses its
     * own, which both shine from above, so that the roof is the brightest part.
     */
    static byte[] mapsList() throws JSONException {
        JSONArray entries = new JSONArray();
        for (String icon : VehicleIcon.GOOGLE_ICONS) entries.put(entry(icon, googleFile(icon), SIZE_DP));
        for (String own : OWN) entries.put(entry(own, OWN_FILE, OWN_SIZE_DP));
        return new JSONObject().put("models", entries).toString().getBytes(StandardCharsets.UTF_8);
    }

    private static JSONObject entry(String name, String file, int size) throws JSONException {
        return new JSONObject().put("name", name).put("filename", file).put("scale", String.valueOf(size)).put("modelBasis", BASIS)
                .put("transform", DIRECTION).put("animations", new JSONArray(Arrays.asList("idle", "drive", "left", "right")));
    }

    static boolean isModel(byte[] body) {
        return body.length > 1024 && Arrays.equals(Arrays.copyOf(body, MODEL_START.length), MODEL_START);
    }

    /** [name] from {@link #GOOGLE}. */
    private static byte[] download(String name) throws IOException, Unusable {
        HttpURLConnection connection = (HttpURLConnection) new URL(GOOGLE + name).openConnection();
        try {
            // A Wi-Fi sign-in page or another host must not answer for it.
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            // Without compression the length tells whether the file is whole.
            connection.setRequestProperty("Accept-Encoding", "identity");
            int status = connection.getResponseCode();
            if (status >= 400 && status < 500 && status != 408 && status != 429) throw new Unusable("HTTP " + status + " for " + name);
            if (status != 200) throw new IOException("HTTP " + status + " for " + name);
            byte[] body;
            try (InputStream in = connection.getInputStream()) {
                body = UpdateCheck.readAll(in, MAX_BYTES);
            }
            if (body == null) throw new Unusable(name + " is over " + MAX_BYTES + " bytes");
            long length = connection.getContentLengthLong();
            if (length >= 0 && body.length != length) throw new IOException("got " + body.length + " of " + length + " bytes of " + name);
            return body;
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
            byte[] buffer = new byte[16 * 1024];
            for (int count; (count = in.read(buffer)) > 0; ) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    /** Whole or not at all; with [sync] also when the head unit loses power. */
    private static void write(File file, byte[] body, boolean sync) throws IOException {
        File part = new File(file.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(body);
            if (sync) out.getFD().sync();
        }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Maps wants to download [url] to [name] in [directory]. True when the file is there now, from the head unit; false when
     * it is none of ours. A failed copy is thrown: Maps then keeps the arrow, as after a failed download.
     */
    static synchronized boolean give(String url, String name, File directory) {
        boolean newList = name.startsWith(MAPS_NEW_LIST);
        File file = null;
        if (!newList) {
            if (!name.endsWith(MAPS_MODEL)) return false;
            if (url.endsWith(OWN_FILE)) {
                VehicleIcon.Choice choice = VehicleIcon.choice(Utils.getContext());
                file = choice.own != null ? kept.get(key(choice.icon, choice.own)) : null;
                // Google has no such file to ask for.
                if (file == null) throw new IllegalStateException("the chosen car is not on the head unit yet");
            } else {
                for (String icon : VehicleIcon.GOOGLE_ICONS) if (url.endsWith(googleFile(icon))) file = kept.get(key(icon, null));
                if (file == null) return false;
            }
        }
        String given = newList ? "the list" : file.getName();
        try {
            // Maps asks for these again at every start of a map.
            write(new File(directory, name), newList ? mapsList() : read(file), false);
        } catch (IOException | JSONException problem) {
            error = given + " not given to Maps: " + problem;
            ReportLog.w(TAG, error);
            throw new IllegalStateException(error, problem);
        }
        error = null;
        if (newList) listsGiven++;
        else modelsGiven++;
        lastGiven = given;
        ReportLog.i(TAG, "Maps got " + given);
        return true;
    }

    /** The size and direction of [icon] in the list that Maps has now, or why there is none. */
    private static Object inMapsList(Context context, String icon) {
        try {
            JSONArray entries = new JSONObject(new String(read(mapsListFile(context)), StandardCharsets.UTF_8)).getJSONArray("models");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                if (!icon.equals(entry.optString("name"))) continue;
                return new JSONObject().put("scale", entry.opt("scale")).put("transform", entry.opt("transform"))
                        .put("lights", entry.has("lights")).put("basis", entry.opt("modelBasis"));
            }
            return "not in the list";
        } catch (IOException | JSONException problem) {
            return "no list: " + problem.getClass().getSimpleName();
        }
    }

    static JSONObject report(Context context) throws JSONException {
        VehicleIcon.Choice choice = VehicleIcon.choice(context);
        String icon = choice.mapsName;
        JSONObject files = new JSONObject();
        File[] all = new File(context.getFilesDir(), DIRECTORY).listFiles();
        if (all != null) for (File file : all) files.put(file.getName(), file.length());
        return new JSONObject()
                .put("ready", ready(context))
                .put("wanted_file", icon.isEmpty() ? JSONObject.NULL : key(choice.icon, choice.own))
                .put("omoda_model", OmodaIcon.state())
                .put("tries", tries)
                .put("error", error != null ? error : JSONObject.NULL)
                .put("file_bytes", files)
                .put("in_maps_list", icon.isEmpty() ? JSONObject.NULL : inMapsList(context, icon))
                .put("lists_given", listsGiven)
                .put("models_given", modelsGiven)
                .put("last_given", lastGiven != null ? lastGiven : JSONObject.NULL);
    }
}
