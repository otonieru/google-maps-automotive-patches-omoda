package app.morphe.extension.mapsautomotive.patches;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;

import app.morphe.extension.shared.Utils;

/**
 * Offline map downloads that stay at 0% (patch "Offline map downloads", fork addition).
 * <p>
 * <b>Country.</b> The cause on the Omoda: Google refuses the request for an area's files when it names no country. Maps
 * gets it from the SIM, the network or the position, else from the region of its language; a head unit without a SIM, set to
 * "English" without a region, has none. Then {@link #country} gives the one of the car's time zone. Always on.
 * <p>
 * For other causes there are two switches in the report screen and a choice, all off by default:
 * <p>
 * <b>Engine.</b> Maps fetches the files of an offline area through Cronet, which it takes from Play services, here
 * MicroG-RE, whose Cronet is much older than the one Maps was built for. With the switch on, only the file downloader gets
 * the Java engine that is inside Maps (JavaCronetProvider, on HttpURLConnection). Its HTTPS connections use the head
 * unit's own TLS, because Maps' default one asks Play services again. Everything else in Maps keeps its engine.
 * <p>
 * <b>Identity.</b> Before any file, Maps asks Google which files an area needs. Like all its requests, that one names the
 * app's package and certificate, here those of the patched app. With the choice on "Car version" or "Phone version", this
 * one request names Google's own Maps instead: the package, and the certificate of Maps for cars (this APK's own, before it
 * was patched) or of Maps for phones (the one MicroG-RE signs in with). Idea from RestoreMapDataPatch in
 * bearinmindcat/morphe-patches. Every other request stays as it is.
 * <p>
 * <b>Log.</b> How Maps asks Google which files an area needs, what Google answers, and what Maps does with each file, in files/morphe_offline/log.txt (at most 64 KiB, this app's private
 * storage) and in logcat (tag MorpheOffline). It has no addresses but the server's name, and no place names: files are
 * numbered. Of the map it names only the country, as a code. Turning the switch off deletes it.
 * <p>
 * Each switch is read once per process, so a change applies after a restart. No hook may throw into Maps.
 */
@SuppressWarnings("unused")
public final class OfflineDownloads {
    private static final String TAG = "MorpheOffline";
    private static final String DIR = "morphe_offline", FILE = "log.txt";
    private static final int MAX_FILE_BYTES = 64 * 1024, MAX_LINES_SHOWN = 300, MAX_NUMBERS = 1000, MAX_CAUSES = 4, MAX_TEXT_CHARS = 160, MAX_KIND_CHARS = 320, MAX_DETAIL_CHARS = 900, MAX_OUTLINE_CHARS = 700;
    private static final Pattern ERROR_CODE = Pattern.compile("errorCode=([A-Z_]+)");
    private static final int CONNECT_TIMEOUT_MS = 20_000, READ_TIMEOUT_MS = 60_000;
    private static final long CHECK_GAP_MS = 10_000;
    /** The head unit's own TLS provider (Conscrypt's name in the platform). */
    private static final String PLATFORM_TLS = "AndroidOpenSSL";
    static final char INFO = 'I', GOOD = 'G', BAD = 'E';

    private static final String GOOGLE_PACKAGE = "com.google.android.apps.maps";
    /** SHA-1 of the signing certificates, as Maps writes it: upper case, without separators. */
    private static final String CAR_CERTIFICATE = "58E1C4133F7441EC3D2C270270A14802DA47BA0E",
            PHONE_CERTIFICATE = "38918A453D07199354F8B19AF05EC6562CED5788";

    private static volatile Boolean engineOn, logOn;
    /** The country of the car's time zone, asked once per zone: null when the zone has none or Maps never needed it. */
    private static volatile String zoneCountry, zoneAsked;
    /** The certificate the list request names, "" for the app's own; null before it is read. */
    private static volatile String certificate;
    private static final Object lock = new Object(), fileLock = new Object();
    // Guarded by lock.
    private static final Map<String, Integer> numbers = new LinkedHashMap<String, Integer>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > MAX_NUMBERS;
        }
    };
    private static final Map<Object, Integer> requests = new WeakHashMap<>();
    private static final Map<Object, Boolean> listRequests = new WeakHashMap<>();
    private static int lastNumber;
    private static long lastCheck, lastBroken;
    private static ExecutorService writer;
    private static SSLSocketFactory platformTls;
    /** Whether the request for the list that this thread judges failed. */
    private static final ThreadLocal<Boolean> failedList = new ThreadLocal<>();
    /** Whether this thread puts the headers on the request for the list. */
    private static final ThreadLocal<Boolean> sendingList = new ThreadLocal<>();
    /** The file whose request this thread builds. */
    private static final ThreadLocal<Integer> asking = new ThreadLocal<>();
    /** Why the download this thread reports ended, until Maps hands the result on. */
    private static final ThreadLocal<Throwable> failure = new ThreadLocal<>();

    private OfflineDownloads() {
    }

    /** One line of the log: when, how it reads (INFO, GOOD, BAD) and the text. */
    static final class Line {
        final long at;
        final char kind;
        final String text;

        Line(long at, char kind, String text) {
            this.at = at;
            this.kind = kind;
            this.text = text;
        }
    }

    private static boolean engineOn() {
        Boolean on = engineOn;
        if (on == null) engineOn = on = SafeMode.on(SafeMode.OFFLINE_ENGINE);
        return on;
    }

    private static boolean logOn() {
        Boolean on = logOn;
        if (on == null) logOn = on = SafeMode.on(SafeMode.OFFLINE_LOG);
        return on;
    }

    private static String certificate() {
        String chosen = certificate;
        if (chosen == null) {
            certificate = chosen = SafeMode.on(SafeMode.OFFLINE_AS_CAR) ? CAR_CERTIFICATE
                    : SafeMode.on(SafeMode.OFFLINE_AS_PHONE) ? PHONE_CERTIFICATE : "";
        }
        return chosen;
    }

    // The identity.

    /** Injection point: the object that puts the headers on one request; [list] when that is the request for the list. */
    public static void request(Object sender, boolean list) {
        try {
            if (!list || certificate().isEmpty()) return;
            synchronized (lock) {
                listRequests.put(sender, true);
            }
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: [sender] starts to put the headers on its request, in this thread. */
    public static void sending(Object sender) {
        try {
            if (certificate().isEmpty()) return;
            boolean list;
            synchronized (lock) {
                list = listRequests.containsKey(sender);
            }
            if (list) sendingList.set(true);
            else sendingList.remove();
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the certificate a request names. */
    public static String certificate(String own) {
        try {
            String chosen = certificate();
            if (chosen.isEmpty() || sendingList.get() == null) return own;
            add(INFO, "This request names " + (chosen.equals(CAR_CERTIFICATE) ? "Google's Maps for cars" : "Google's Maps for phones"));
            return chosen;
        } catch (Throwable error) {
            lost(error);
            return own;
        }
    }

    /** Injection point: the package a request names. */
    public static String packageName(String own) {
        try {
            return certificate().isEmpty() || sendingList.get() == null ? own : GOOGLE_PACKAGE;
        } catch (Throwable error) {
            lost(error);
            return own;
        }
    }

    // The engine.

    /** Injection point: the Cronet engine the file downloader gets; the one it keeps comes back. */
    public static Object engine(Object current) {
        Object engine = current;
        boolean own = false;
        try {
            if (engineOn()) {
                Object made = javaEngine();
                if (made != null) {
                    engine = made;
                    own = true;
                }
            }
        } catch (Throwable error) {
            ReportLog.w(TAG, "Maps' own engine not made, the downloads keep the usual one", error);
            add(BAD, "Maps' own engine could not start: " + describe(error));
        }
        try {
            if (own) ReportLog.i(TAG, "offline downloads use Maps' own engine");
            if (logOn()) add(INFO, "Engine: " + (own ? "Maps' own" : "the usual one") + " (" + version(engine) + ")");
        } catch (Throwable ignored) {
            // Only the log line is lost.
        }
        return engine;
    }

    // new JavaCronetProvider(context).createBuilder().build(), by reflection: these names are Cronet's public API, which R8 keeps.
    private static Object javaEngine() throws ReflectiveOperationException {
        Context context = Utils.getContext();
        ClassLoader loader = context.getClassLoader();
        Object provider = loader.loadClass("org.chromium.net.impl.JavaCronetProvider").getConstructor(Context.class).newInstance(context);
        Object builder = loader.loadClass("org.chromium.net.CronetProvider").getMethod("createBuilder").invoke(provider);
        Object engine = loader.loadClass("org.chromium.net.CronetEngine$Builder").getMethod("build").invoke(builder);
        return loader.loadClass("org.chromium.net.CronetEngine").isInstance(engine) ? engine : null;
    }

    private static String version(Object engine) {
        if (engine == null) return "none";
        try {
            return String.valueOf(maps("org.chromium.net.CronetEngine").getMethod("getVersionString").invoke(engine));
        } catch (ReflectiveOperationException | RuntimeException error) {
            return "version unknown";
        }
    }

    /** Injection point: replaces URL.openConnection() in Maps' own engine. */
    public static URLConnection openConnection(URL url) throws IOException {
        URLConnection connection = url.openConnection();
        try {
            if (engineOn()) {
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                if (connection instanceof HttpsURLConnection) ((HttpsURLConnection) connection).setSSLSocketFactory(platformTls());
            }
        } catch (Throwable error) {
            ReportLog.w(TAG, "the head unit's own TLS not used", error);
            add(BAD, "The car's own secure connection could not be used: " + describe(error));
        }
        return connection;
    }

    // Certificates and host names are checked as by any app: the platform's default trust managers.
    private static SSLSocketFactory platformTls() throws Exception {
        synchronized (lock) {
            if (platformTls == null) {
                SSLContext context = SSLContext.getInstance("TLS", PLATFORM_TLS);
                context.init(null, null, null);
                platformTls = context.getSocketFactory();
            }
            return platformTls;
        }
    }

    // The log's hooks.

    /** Injection point: Maps asks its offline store which file to fetch next. */
    public static void checked() {
        try {
            if (!logOn()) return;
            synchronized (lock) {
                long now = SystemClock.elapsedRealtime();
                if (lastCheck != 0 && now - lastCheck < CHECK_GAP_MS) return;
                lastCheck = now;
            }
            add(INFO, "Maps looked for files to download. " + network());
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: Maps skips a file because of Incognito mode. */
    public static void incognito() {
        try {
            if (logOn()) add(BAD, "Skipped: Maps is in Incognito mode");
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: a call of Maps' offline store failed. */
    public static void storeFailed(String call, Throwable reason) {
        try {
            if (logOn()) add(BAD, "Maps' offline store failed in " + call + ": " + describe(reason));
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: whether Maps has marked its offline store as damaged, which stops every download. */
    public static void storeBroken(boolean broken) {
        try {
            if (!broken || !logOn()) return;
            synchronized (lock) {
                long now = SystemClock.elapsedRealtime();
                if (lastBroken != 0 && now - lastBroken < CHECK_GAP_MS) return;
                lastBroken = now;
            }
            add(BAD, "Maps has marked its offline store as damaged, so nothing is downloaded");
        } catch (Throwable error) {
            lost(error);
        }
    }

    // The list of files an area needs, which comes before any file.

    /** Injection point: Maps prepares to ask Google for the list. */
    public static void listAsked() {
        try {
            if (logOn()) add(INFO, "Asking Google which files the map needs. " + network());
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the Google account the map belongs to is not signed in to Maps. */
    public static void noAccount() {
        try {
            if (logOn()) add(BAD, "Maps cannot find the Google account this map belongs to");
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the request for the list failed. [kind] names the error and holds what Google says about it. */
    public static void listFailed(Object kind, Throwable reason) {
        try {
            if (!logOn()) return;
            Matcher code = ERROR_CODE.matcher(String.valueOf(kind));
            Throwable root = reason;
            for (int i = 0; root != null && root.getCause() != null && root.getCause() != root && i < 10; i++) root = root.getCause();
            String said = root == null || root.getMessage() == null ? describe(root) : clean(root.getMessage(), MAX_KIND_CHARS);
            add(BAD, "Google sent no list: " + (code.find() ? code.group(1) + ", " : "") + said);
            details(kind);
        } catch (Throwable error) {
            lost(error);
        }
    }

    // What came with the error: messages by their type, each as a string of bytes, in the one Map the error holds.
    private static void details(Object kind) throws ReflectiveOperationException {
        boolean any = false;
        for (Field field : kind == null ? new Field[0] : kind.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType() != Map.class) continue;
            field.setAccessible(true);
            Map<?, ?> map = (Map<?, ?>) field.get(kind);
            if (map == null) continue;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                any = true;
                String type = String.valueOf(entry.getKey());
                byte[] bytes = bytes(entry.getValue());
                add(BAD, "Google's details, " + type.substring(type.lastIndexOf('/') + 1) + ": "
                        + (bytes == null ? "unreadable" : clean(texts(bytes), MAX_DETAIL_CHARS) + " (" + bytes.length + " bytes)"));
            }
        }
        if (!any) add(INFO, "Google gave no details about it");
    }

    // A string of bytes has one public method without parameters that returns them all.
    private static byte[] bytes(Object value) throws ReflectiveOperationException {
        if (value instanceof byte[]) return (byte[]) value;
        for (Class<?> type = value == null ? null : value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getReturnType() != byte[].class || method.getParameterTypes().length != 0 || Modifier.isStatic(method.getModifiers())) continue;
                method.setAccessible(true);
                return (byte[]) method.invoke(value);
            }
        }
        return null;
    }

    /** The readable texts in a message, whatever its fields are. */
    static String texts(byte[] message) {
        StringBuilder all = new StringBuilder(), run = new StringBuilder();
        for (int i = 0; i <= message.length; i++) {
            char next = i < message.length ? (char) (message[i] & 0xFF) : 0;
            if (next >= ' ' && next < 127) {
                run.append(next);
                continue;
            }
            if (run.length() >= 4) all.append(all.length() == 0 ? "" : " | ").append(run);
            run.setLength(0);
        }
        return all.length() == 0 ? "no text" : all.toString();
    }

    /**
     * Injection point: the country Maps works with, as a two-letter code. It comes from the SIM, the network or the
     * position, else from the language's region; "" when none has one, and then Google refuses every offline map.
     * Only then the country of the car's time zone goes in. What Maps knows itself stays as it is.
     */
    public static String country(String known) {
        if (known != null && !known.isEmpty()) return known;
        String zone = null;
        try {
            zone = java.util.TimeZone.getDefault().getID();
            if (!zone.equals(zoneAsked)) {
                String region = android.icu.util.TimeZone.getRegion(zone);
                // Zones that belong to no country, such as GMT+7, have "001", the world.
                zoneCountry = region != null && region.matches("[A-Z]{2}") ? region : null;
                zoneAsked = zone;
                ReportLog.i(TAG, "Maps knows no country; its time zone gives " + (zoneCountry == null ? "none" : zoneCountry));
            }
        } catch (Throwable error) {
            zoneCountry = null;
            zoneAsked = zone;
            ReportLog.w(TAG, "No country from the time zone", error);
        }
        String found = zoneCountry;
        return found != null ? found : known;
    }

    /** Injection point: the request for the list as Maps' offline store prepared it (field 1 of its message). */
    public static void listContents(byte[] prepared) {
        try {
            if (!logOn()) return;
            Object request = field(prepared, 1);
            if (!(request instanceof byte[])) {
                add(BAD, "Maps' offline store prepared no request");
                return;
            }
            // Its shape only: which fields, how long. The area is in here, so no values.
            add(INFO, "The request, " + ((byte[]) request).length + " bytes: " + outline((byte[]) request, 3, false));
            // Field 6 describes the app: the map drawing (1), routing (2), search (3).
            Object app = field((byte[]) request, 6);
            if (!(app instanceof byte[])) {
                add(BAD, "The request does not describe the app");
                return;
            }
            add(INFO, "About the app: " + outline((byte[]) app, 2, true));
            Object drawing = field((byte[]) app, 1), client = drawing instanceof byte[] ? field((byte[]) drawing, 5) : null;
            add(INFO, "About its map drawing: " + (client instanceof byte[] ? outline((byte[]) client, 2, true) : "nothing"));
            // Field 8: the country. Google refuses the request without one.
            Object country = client instanceof byte[] ? field((byte[]) client, 8) : null;
            String named = country instanceof byte[] ? new String((byte[]) country, StandardCharsets.UTF_8) : "";
            if (named.isEmpty()) add(BAD, "Country sent to Google: none. Google refuses a request without one");
            else add(INFO, "Country sent to Google: " + named + (named.equals(zoneCountry) ? ", from the car's time zone" : ""));
        } catch (Throwable error) {
            lost(error);
        }
    }

    /**
     * A message's fields by number: "1=en 5{2=3 7:120b}". A length-delimited field is opened as a message down to [depth] when
     * it reads as one. Without [values] only its shape: a number's place is "#", a text's its length.
     */
    static String outline(byte[] message, int depth, boolean values) {
        StringBuilder text = new StringBuilder();
        int[] at = {0};
        while (at[0] < message.length && text.length() < MAX_OUTLINE_CHARS) {
            long tag = varint(message, at);
            int type = (int) (tag & 7), number = (int) (tag >>> 3);
            if (number == 0) return text + " ?";
            if (text.length() > 0) text.append(' ');
            text.append(number);
            if (type == 0) {
                long value = varint(message, at);
                text.append(values ? "=" + value : "#");
            } else if (type == 5 && at[0] + 4 <= message.length) {
                float value = ByteBuffer.wrap(message, at[0], 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
                at[0] += 4;
                text.append(values ? "=" + value : "#");
            } else if (type == 1 && at[0] + 8 <= message.length) {
                at[0] += 8;
                text.append("#");
            } else if (type == 2) {
                long length = varint(message, at);
                if (length < 0 || length > message.length - at[0]) return text + " ?";
                byte[] part = Arrays.copyOfRange(message, at[0], at[0] + (int) length);
                at[0] += (int) length;
                if (values && length > 0 && length <= 40 && readable(part)) text.append('=').append(new String(part, StandardCharsets.UTF_8));
                else if (depth > 1 && length > 0 && whole(part)) text.append('{').append(outline(part, depth - 1, values)).append('}');
                else text.append(':').append(length).append('b');
            } else {
                return text + " ?";
            }
        }
        return text.length() > MAX_OUTLINE_CHARS ? text.substring(0, MAX_OUTLINE_CHARS) + "\u2026" : text.toString();
    }

    private static boolean readable(byte[] part) {
        for (byte next : part) if (next < ' ' || next == 127) return false;
        // Not what looks like an identifier.
        return !new String(part, StandardCharsets.UTF_8).matches("[A-Za-z0-9_=+/-]{20,}");
    }

    /** Whether the bytes read as one message, to the last of them. */
    private static boolean whole(byte[] part) {
        int[] at = {0};
        while (at[0] < part.length) {
            long tag = varint(part, at);
            int type = (int) (tag & 7);
            if (tag >>> 3 == 0 || tag >>> 3 > 100_000) return false;
            long skip = type == 1 ? 8 : type == 5 ? 4 : type == 2 ? varint(part, at) : 0;
            if (type == 0) varint(part, at);
            else if (type != 1 && type != 2 && type != 5) return false;
            if (skip < 0 || skip > part.length - at[0]) return false;
            at[0] += (int) skip;
        }
        return true;
    }

    /** Injection point: Maps judges how the request went. [error]: its number for a failed one, 0 for an answer. */
    public static void listJudged(int cause, int error) {
        // A failed request was logged with its error; the store's verdict on it says nothing more.
        if (error != 0) failedList.set(true);
        else failedList.remove();
    }

    /** Injection point: what came of the request, as Maps hands it to its offline store. Only its size and status are kept. */
    public static void listAnswer(byte[] message) {
        try {
            if (!logOn()) return;
            Object answer = field(message, 1);
            if (!(answer instanceof byte[])) return;
            Object status = field((byte[]) answer, 4);
            add(INFO, "Google answered, status " + (status == null ? 0 : status) + ", " + ((byte[]) answer).length + " bytes");
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the offline store's verdict on the answer. */
    public static void listVerdict(byte[] message) {
        try {
            if (!logOn() || failedList.get() != null) return;
            Object refused = field(message, 1), later = field(message, 2), asks = field(message, 3);
            if (refused instanceof byte[]) {
                Object reason = field((byte[]) refused, 1);
                add(BAD, "Maps did not accept the answer, reason " + (reason == null ? 0 : reason));
            } else if (later instanceof byte[]) {
                Object wait = field((byte[]) later, 1);
                add(INFO, "Maps asks again in " + (wait instanceof Long ? (Long) wait / 1000 : 0) + " s");
            } else if (asks instanceof byte[]) {
                Object size = field((byte[]) asks, 1);
                add(BAD, "Maps holds the download back: " + (size instanceof Long ? size((Long) size) : "size unknown"));
            } else {
                add(GOOD, "List accepted, the files come next");
            }
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** The last value of a field in a protocol buffer message: a Long, a byte[], or null when it is not there. */
    static Object field(byte[] message, int wanted) {
        Object found = null;
        int[] at = {0};
        while (message != null && at[0] < message.length) {
            long tag = varint(message, at);
            int type = (int) (tag & 7), number = (int) (tag >>> 3);
            Object value = null;
            if (type == 0) {
                value = varint(message, at);
            } else if (type == 2) {
                long length = varint(message, at);
                if (length < 0 || length > message.length - at[0]) return found;
                value = Arrays.copyOfRange(message, at[0], at[0] + (int) length);
                at[0] += (int) length;
            } else if (type == 1) {
                at[0] += 8;
            } else if (type == 5) {
                at[0] += 4;
            } else {
                return found;
            }
            if (number == wanted && value != null) found = value;
        }
        return found;
    }

    private static long varint(byte[] message, int[] at) {
        long value = 0;
        for (int shift = 0; shift < 64 && at[0] < message.length; shift += 7) {
            byte next = message[at[0]++];
            value |= (long) (next & 0x7F) << shift;
            if (next >= 0) break;
        }
        return value;
    }

    /** Injection point: a file is in the downloader's queue. */
    public static void queued(URI address) {
        try {
            if (!logOn() || address == null) return;
            add(INFO, "File " + number(address.toString()) + " waiting (" + server(address.getScheme(), address.getHost()) + ")");
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: a request for the file is made, once per try. */
    public static void asked(String address) {
        try {
            if (!logOn() || address == null) return;
            int number = number(address);
            asking.set(number);
            add(INFO, "File " + number + " asked for");
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the object that hears about the request the same thread is making. */
    public static void listening(Object listener) {
        try {
            if (!logOn()) return;
            Integer number = asking.get();
            asking.remove();
            if (number == null || listener == null) return;
            synchronized (lock) {
                requests.put(listener, number);
            }
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the server's answer. */
    public static void answered(Object listener, Object request, Object response) {
        try {
            if (!logOn()) return;
            int status = (Integer) response("getHttpStatusCode", response);
            add(status >= 400 ? BAD : INFO, file(listener) + ": server answered " + status);
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: the whole file came. */
    public static void received(Object listener, Object request, Object response) {
        try {
            if (!logOn()) return;
            long bytes = (Long) response("getReceivedByteCount", response);
            add(INFO, file(listener) + ": received" + (bytes > 0 ? ", " + size(bytes) : ""));
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: a try failed. */
    public static void broke(Object listener, Object request, Object response, Object reason) {
        try {
            if (logOn()) add(BAD, file(listener) + ": connection failed, " + describe(reason instanceof Throwable ? (Throwable) reason : null));
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: a download ended with this error; {@link #finished} follows in the same thread if it was a file's. */
    public static void failed(Throwable reason) {
        try {
            if (logOn()) failure.set(reason);
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: a download ended well; {@link #finished} follows in the same thread if it was a file's. */
    public static void succeeded() {
        try {
            if (logOn()) failure.remove();
        } catch (Throwable error) {
            lost(error);
        }
    }

    /** Injection point: Maps hands a file's result to its offline store. */
    public static void finished(String address) {
        try {
            if (!logOn()) return;
            Throwable reason = failure.get();
            failure.remove();
            String file = "File " + number(address);
            if (reason == null) add(GOOD, file + " saved");
            else add(BAD, file + " failed: " + describe(reason));
        } catch (Throwable error) {
            lost(error);
        }
    }

    private static void lost(Throwable error) {
        ReportLog.w(TAG, "a log line is lost", error);
    }

    private static int number(String address) {
        synchronized (lock) {
            Integer number = numbers.get(address);
            if (number == null) {
                number = ++lastNumber;
                numbers.put(address, number);
            }
            return number;
        }
    }

    private static String file(Object listener) {
        synchronized (lock) {
            Integer number = requests.get(listener);
            return number == null ? "A file" : "File " + number;
        }
    }

    private static String server(String scheme, String host) {
        return host != null ? host : scheme != null ? scheme : "no server";
    }

    private static Class<?> maps(String name) throws ClassNotFoundException {
        return Utils.getContext().getClassLoader().loadClass(name);
    }

    private static Object response(String method, Object response) throws ReflectiveOperationException {
        return maps("org.chromium.net.UrlResponseInfo").getMethod(method).invoke(response);
    }

    private static String size(long bytes) {
        return bytes < 1024 * 1024 ? Math.max(1, bytes / 1024) + " KB" : bytes * 10 / (1024 * 1024) / 10.0 + " MB";
    }

    private static String network() {
        try {
            ConnectivityManager manager = (ConnectivityManager) Utils.getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            Network network = manager.getActiveNetwork();
            NetworkCapabilities can = network == null ? null : manager.getNetworkCapabilities(network);
            if (can == null) return "No network";
            String kind = can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                    : can.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "Mobile data" : "Other network";
            return kind + (can.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? ", internet OK" : ", no internet")
                    + (can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ? "" : ", metered");
        } catch (RuntimeException error) {
            return "Network unknown";
        }
    }

    /** The error and its causes. Addresses in the messages are left out, since a file's address can tell the area. */
    static String describe(Throwable error) {
        if (error == null) return "no reason given";
        StringBuilder text = new StringBuilder();
        Throwable next = error;
        for (int i = 0; next != null && i < MAX_CAUSES; i++) {
            if (i > 0) text.append(" < ");
            text.append(next.getClass().getSimpleName()).append(numbers(next));
            String message = next.getMessage();
            if (message != null && !message.isEmpty()) text.append(": ").append(clean(message));
            next = next.getCause() == next ? null : next.getCause();
        }
        return text.toString();
    }

    // Maps' own errors keep their code in a number field, whose name is not readable any more.
    private static String numbers(Throwable error) {
        StringBuilder text = new StringBuilder();
        Class<?> type = error.getClass();
        if (type.getClassLoader() == Throwable.class.getClassLoader()) return "";
        try {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != int.class && field.getType() != Integer.class) continue;
                field.setAccessible(true);
                text.append(text.length() == 0 ? " " : ", ").append(field.get(error));
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // The name and the message are enough.
        }
        return text.toString();
    }

    static String clean(String message) {
        return clean(message, MAX_TEXT_CHARS);
    }

    private static String clean(String message, int most) {
        String text = message.replaceAll("[a-zA-Z][a-zA-Z0-9+.-]*://\\S+", "(address)").replaceAll("/(data|storage)/\\S+", "(file)").replaceAll("-?\\d{1,3}\\.\\d{3,}", "(number)")
                .replaceAll("\\s+", " ").trim();
        return text.length() > most ? text.substring(0, most - 1) + "\u2026" : text;
    }

    // The file.

    private static File file(Context context) {
        return new File(new File(context.getFilesDir(), DIR), FILE);
    }

    private static void add(char kind, String text) {
        if (!logOn()) return;
        Log.println(kind == BAD ? Log.WARN : Log.INFO, TAG, text);
        long at = System.currentTimeMillis();
        Context context = Utils.getContext();
        if (context == null) return;
        synchronized (lock) {
            if (writer == null) {
                writer = Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, TAG);
                    thread.setPriority(Thread.MIN_PRIORITY);
                    thread.setDaemon(true);
                    return thread;
                });
            }
            writer.execute(() -> write(file(context), at + "\t" + kind + "\t" + text + "\n"));
        }
    }

    private static void write(File file, String line) {
        synchronized (fileLock) {
            try {
                File dir = file.getParentFile();
                if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                if (file.length() + bytes.length > MAX_FILE_BYTES) halve(file);
                try (OutputStream out = new FileOutputStream(file, true)) {
                    out.write(bytes);
                }
            } catch (IOException | RuntimeException error) {
                // The line is lost; logcat still has it.
            }
        }
    }

    // Full: keeps the newer half.
    private static void halve(File file) throws IOException {
        String text = new String(ReportStore.readFile(file), StandardCharsets.UTF_8);
        int from = text.indexOf('\n', text.length() / 2);
        File temporary = new File(file.getParentFile(), FILE + ".tmp");
        try (OutputStream out = new FileOutputStream(temporary, false)) {
            if (from >= 0) out.write(text.substring(from + 1).getBytes(StandardCharsets.UTF_8));
        }
        if (!temporary.renameTo(file)) throw new IOException("log not replaced");
    }

    /** For the report screen, off the main thread: the newest lines, oldest first. */
    static List<Line> lines(Context context) {
        List<Line> lines = new ArrayList<>();
        File file = file(context);
        if (!file.isFile()) return lines;
        try {
            for (String line : new String(ReportStore.readFile(file), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.split("\t", 3);
                if (parts.length != 3 || parts[1].length() != 1) continue;
                try {
                    lines.add(new Line(Long.parseLong(parts[0]), parts[1].charAt(0), parts[2]));
                } catch (NumberFormatException ignored) {
                    // A damaged line.
                }
            }
        } catch (IOException error) {
            ReportLog.w(TAG, "log unreadable", error);
        }
        return lines.size() > MAX_LINES_SHOWN ? new ArrayList<>(lines.subList(lines.size() - MAX_LINES_SHOWN, lines.size())) : lines;
    }

    /** For the report screen, off the main thread: deletes the log. */
    static void delete(Context context) {
        File file = file(context);
        if (file.isFile() && !file.delete()) ReportLog.w(TAG, "log not deleted");
    }
}
