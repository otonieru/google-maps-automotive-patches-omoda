package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.lang.ref.WeakReference;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import app.morphe.extension.BuildConfig;
import app.morphe.extension.shared.Utils;

/**
 * The problem report: the report screen ({@link ReportActivity}, "Report" and the app's name in the
 * launcher) and its row in Maps' Settings. The user builds a report of the app's own state and logs
 * ({@link ReportBuilder}), sees all of it, and only Send queues it for the developer's server
 * ({@link ReportUploader}). The screen lists queued and sent reports with their IDs and deletes them,
 * and holds the feature switches and safe mode ({@link SafeMode}). The server URL and app key are set
 * when the bundle is built; a build without them has no send button.
 * <p>
 * After a crash, a notification leads to the screen and the next start shows a toast once; the row
 * says so until a report with the crash is queued. No dialog opens over the map, because the app may
 * restart while driving. The main process also watches its main thread ({@link MainWatchdog}), keeps
 * its own logcat lines from the start ({@link StartLogcat}) and looks for native crashes in the crash
 * log ({@link NativeCrashes}).
 */
@SuppressWarnings("unused")
public final class ReportPatch {
    static final String TAG = "MorpheReport";
    static final String URL = BuildConfig.MAPS_CAR_REPORT_URL, KEY = BuildConfig.MAPS_CAR_REPORT_KEY;
    /** The public repository (Gradle property projectUrl), shown at the top of the report screen. */
    private static final String PROJECT_URL = BuildConfig.MAPS_CAR_PROJECT_URL;
    /** The launcher alias the patch adds for {@link ReportActivity}. */
    private static final String LAUNCHER_ENTRY = "app.morphe.extension.mapsautomotive.patches.ReportLauncher";
    private static final long CRASH_TOAST_DELAY_MS = 8000;
    private static final String[] REDACTION_KEYS = {"coordinates", "map_links", "url_queries", "send_to_car_extras",
            "emails", "vins", "ip_addresses", "long_ids"};
    /** The report screen's label from the manifest, read once. */
    private static volatile String reportName;
    /** The open report screen's refresh, which a status dialog over it keeps running. */
    private static Runnable screenRefresh;
    /** The open report ID dialog's refresh, which the screen hands to the uploader again when it resumes. Main thread. */
    private static Runnable statusRefresh;
    /** The screen these belong to. */
    private static WeakReference<Activity> screenHost;
    /** Switches changed on the screen and not yet applied, so a refresh keeps them. */
    private static final Map<String, Boolean> pendingSwitches = new HashMap<>();
    /** The open screen's look and its two pages; the log's is null while it is closed. Main thread. */
    private static ReportLook look;
    private static ReportLook.Page page, logPage;
    private static final long LOG_REFRESH_MS = 3000;

    private ReportPatch() {
    }

    static boolean configured() {
        return URL.startsWith("https://") && !KEY.isEmpty();
    }

    /**
     * From Application.onCreate (CrashLogPatch), in the main process: the uploader, the native crash
     * check, the main thread watchdog, the start log, the network and boot line and the start notices.
     */
    static void onAppStart(Context context) {
        try {
            if (!context.getPackageName().equals(Application.getProcessName())) return;
            if (configured()) ReportUploader.start(context);
            Utils.runOnBackgroundThread(() -> NativeCrashes.check(context, true));
            Utils.runOnBackgroundThread(() -> ReportDiagnostics.logStart(context));
            SendToCarStatus.refreshAfterStart(context);
            SendToCarPush.install(context);
            UpdateCheck.start(context);
            MainWatchdog.start();
            StartLogcat.start(context);
            Utils.runOnBackgroundThread(() -> setLauncherEntry(context));
            new Handler(Looper.getMainLooper()).postDelayed(() -> showStartNotice(context), CRASH_TOAST_DELAY_MS);
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "problem report not started", error);
        }
    }

    /**
     * The report's launcher entry, off in the manifest and turned on here, except on DiLink 5: its
     * launcher shows one entry per app, showed this one instead of the app (issue #3) and keeps
     * what it read at install, so the entry must be off from the install. Maps' Settings row and the
     * crash notification still open the report there. Set at each start, so a later build can change it.
     * On a background thread, so any error is caught: the entry then keeps its state.
     */
    private static void setLauncherEntry(Context context) {
        try {
            boolean on = true;
            PackageManager manager = context.getPackageManager();
            ComponentName entry = new ComponentName(context, LAUNCHER_ENTRY);
            int state = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            if (manager.getComponentEnabledSetting(entry) == state) return;
            manager.setComponentEnabledSetting(entry, state, PackageManager.DONT_KILL_APP);
            ReportLog.i(TAG, "Report launcher entry " + (on ? "on" : "off (TS car adapter, one entry per app)"));
        } catch (Throwable error) {
            ReportLog.w(TAG, "launcher entry not set", error);
        }
    }

    /**
     * Where the report screen opens from, for texts that send the user there: its launcher entry ("Report"
     * and the app's name the patch was given), or Maps' Settings row where the entry is off or its label
     * cannot be read.
     */
    static String reportPlace(Context context, boolean indo) {
        String name = reportName(context);
        if (name != null) return name;
        return indo ? "Setelan > Laporkan masalah" : "Settings > Report a problem";
    }

    /** The report screen's label in the manifest, the same as its launcher entry's; null when unreadable. */
    static String reportName(Context context) {
        String name = reportName;
        if (name != null) return name;
        try {
            PackageManager manager = context.getPackageManager();
            CharSequence label = manager.getActivityInfo(new ComponentName(context, ReportActivity.class), 0).loadLabel(manager);
            if (label == null || label.length() == 0) return null;
            name = label.toString();
            reportName = name;
            return name;
        } catch (Throwable error) {
            ReportLog.w(TAG, "report label unreadable", error);
            return null;
        }
    }

    // One toast per start: safe mode ended by an update, safe mode, or the last crash (once).
    private static void showStartNotice(Context context) {
        try {
            boolean indo = UiDensityPatch.isIndonesian(context);
            String text = null;
            if (SafeMode.takeClearedByUpdate(context)) {
                text = indo ? "Sudah diperbarui. Keluar dari safe mode dan fitur tambahan menyala lagi"
                        : "Updated: safe mode ended and the extra features are back on.";
            } else if (SafeMode.automatic()) {
                ReportStore.takeCrashToast(context);
                ReportNotice.safeMode(context);
                text = indo ? "Dalam safe mode, fitur tambahan mati. Lihat di " + reportPlace(context, true)
                        : "Safe mode: extra features are off. See " + reportPlace(context, false) + ".";
            } else if (ReportStore.takeCrashToast(context)) {
                text = indo ? "Aplikasi tertutup tiba-tiba terakhir kali. Kirim laporan di " + reportPlace(context, true)
                        : "The app closed unexpectedly last time. Open " + reportPlace(context, false) + " to send a report.";
            }
            if (text != null) Toast.makeText(context, text, Toast.LENGTH_LONG).show();
        } catch (Throwable error) {
            ReportLog.w(TAG, "start notice not shown", error);
        }
    }

    // Settings row. The patch adds it to Maps' Settings list, before About & help.

    /** Injection point: the row title. */
    public static String getSettingsTitle(Context context) {
        return UiDensityPatch.isIndonesian(context) ? "Laporkan masalah" : "Report a problem";
    }

    /** Injection point: the row subtitle. */
    public static String getSettingsSummary(Context context) {
        boolean indo = UiDensityPatch.isIndonesian(context);
        try {
            if (ReportStore.pendingCrash(context) != null && configured()) {
                return indo ? "Ada crash baru · ketuk untuk mengirim laporan" : "New crash · tap to send a report";
            }
            int off = SafeMode.switchedOff();
            if (off > 0) return indo ? "Fitur mati: " + off + " · ketuk untuk melihat" : off + (off == 1 ? " feature" : " features") + " off · tap to see";
            if (!configured()) return indo ? "Pengiriman laporan tidak diatur di build ini · fitur tambahan" : "Not set up in this build · extra features";
            int queued = ReportStore.queuedCount(context);
            if (queued > 0) return indo ? "Menunggu kirim: " + queued + " laporan" : queued + " waiting to send";
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "report state unreadable", error);
        }
        return indo ? "Kirim catatan ke pengembang patch, bisa dilihat dulu · fitur tambahan" : "Send logs to the patch developer, reviewed first · extra features";
    }

    /** Injection point: the row's click action, which opens the report screen. */
    public static Runnable getSettingsAction(Context context, View container) {
        return () -> ReportActivity.open(context);
    }

    /** From ReportActivity: builds the screen on it and returns its refresh. */
    static Runnable attachScreen(Activity host) {
        boolean indo = UiDensityPatch.isIndonesian(host);
        ReportLook shown = new ReportLook(host);
        ReportLook.Page features = shown.new Page(indo ? "Fitur Maps" : "Maps features", versions(host, indo),
                indo ? "Kembali" : "Back", host::finish);
        shown.show(features);
        look = shown;
        page = features;
        logPage = null;
        pendingSwitches.clear();
        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            if (!host.isFinishing() && !host.isDestroyed()) fillScreen(host, shown, features, indo, refresh[0]);
        };
        screenRefresh = refresh[0];
        screenHost = new WeakReference<>(host);
        // A native crash since the last check shows as a new crash.
        Context app = host.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            NativeCrashes.check(app, false);
            host.runOnUiThread(refresh[0]);
        });
        return refresh[0];
    }

    /** From ReportActivity: the screen [host] comes to the front or leaves it. */
    static void screenShown(Activity host, boolean shown) {
        if (look == null || screenHost == null || screenHost.get() != host) return;
        if (shown) look.resume();
        else look.pause();
    }

    /** From ReportActivity's back button: closes the download log. False when the features show. */
    static boolean closeLog(Activity host) {
        if (logPage == null || look == null || screenHost == null || screenHost.get() != host) return false;
        logPage = null;
        look.show(page);
        refreshScreen();
        return true;
    }

    /** The uploader's listener while the screen shows: the report ID dialog over it, if open, then the screen. */
    static Runnable onUploadChange(Runnable screen) {
        return () -> {
            Runnable status = statusRefresh;
            if (status != null) status.run();
            if (screen != null) screen.run();
        };
    }

    /** Fills the open report screen again, if there is one in this process (its update row after a check). Main thread. */
    static void refreshScreen() {
        Runnable refresh = screenRefresh;
        if (refresh != null) refresh.run();
    }

    /** Whether a switch on the open screen differs from its stored state and waits for its restart. Main thread. */
    static boolean switchesChanged() {
        for (Map.Entry<String, Boolean> pending : pendingSwitches.entrySet()) {
            if (pending.getValue() != (!SafeMode.automatic() && SafeMode.switchOn(pending.getKey()))) return true;
        }
        return false;
    }

    /** Only for the screen that attached last: a screen opened again can attach before the old one is destroyed. */
    static void detachScreen(Activity host) {
        if (screenHost == null || screenHost.get() != host) return;
        screenHost = null;
        screenRefresh = null;
        statusRefresh = null;
        pendingSwitches.clear();
        if (look != null) look.pause();
        look = null;
        page = null;
        logPage = null;
    }

    // The screen: safe mode, the offline map switches, the other switches, then reports, updates and the GitHub row.
    private static void fillScreen(Activity host, ReportLook look, ReportLook.Page page, boolean indo, Runnable refresh) {
        LinearLayout content = page.body;
        content.removeAllViews();
        Context app = host.getApplicationContext();
        SafeMode.refresh(app);
        if (SafeMode.automatic()) {
            String since = localFormat(indo).format(new Date(SafeMode.automaticSince()));
            look.note(content, indo ? "Safe mode: semua fitur mati, karena Maps crash 2 kali dalam 10 menit (" + since
                    + "). Nyalakan yang mau dicoba, lalu mulai ulang Maps. Kalau crash 2 kali lagi dalam 10 menit, safe mode kembali"
                    : "Safe mode: every feature is off, because Maps crashed twice within 10 minutes (" + since
                    + "). Turn on the ones to try, then restart Maps. Two more crashes within 10 minutes bring safe mode back.", ReportLook.RED);
        }
        addOffline(host, look, page, content, indo);
        addFeatures(host, look, page, content, indo);
        addReports(host, look, content, indo, refresh);
        LinearLayout help = look.group(content, indo ? "Bantuan dan pembaruan" : "Help and updates");
        look.addRow(help, UpdateCheck.getSettingsTitle(host), UpdateCheck.getSettingsSummary(host),
                () -> UpdateCheck.show(host, null), look.more(null));
        look.addRow(help, indo ? "Kode sumber dan laporan masalah" : "Source code and issues",
                PROJECT_URL.replaceFirst("^https://", ""),
                () -> showGitHub(host, null, Utils.getPatchesReleaseVersion(), appVersion(host), indo),
                look.more(indo ? "Kode QR" : "QR code"));
        showRestart(host, look, page, indo);
    }

    // The button that applies the switches, while there is something to apply (always in safe mode, which it ends).
    private static void showRestart(Activity host, ReportLook look, ReportLook.Page page, boolean indo) {
        page.action.removeAllViews();
        if (!SafeMode.automatic() && !switchesChanged()) return;
        page.action.addView(look.accentButton(indo ? "Mulai ulang Maps" : "Restart Maps to apply", () -> confirmRestart(host, indo)));
    }

    private static void confirmRestart(Activity host, boolean indo) {
        Map<String, Boolean> chosen = new HashMap<>();
        for (String feature : SafeMode.FEATURES) if (SafeMode.included(feature)) chosen.put(feature, chosen(feature));
        new AlertDialog.Builder(host)
                .setTitle(indo ? "Mulai ulang Maps?" : "Restart Maps?")
                .setMessage(indo ? "Maps ditutup lalu dibuka lagi dengan fitur yang dipilih. Navigasi yang berjalan akan berhenti"
                        : "Maps closes and opens again with the chosen features. Active navigation stops.")
                .setPositiveButton(indo ? "Mulai ulang" : "Restart", (dialog, which) -> {
                    Context app = host.getApplicationContext();
                    if (SafeMode.apply(app, chosen)) {
                        pendingSwitches.clear();
                        SafeMode.restartMaps(host);
                        // After Maps has ended, so its last line cannot bring the log back.
                        if (!Boolean.TRUE.equals(chosen.get(SafeMode.OFFLINE_LOG))) Utils.runOnBackgroundThread(() -> OfflineDownloads.delete(app));
                    } else {
                        message(host, indo ? "Pengaturan tidak tersimpan, coba lagi" : "The switches could not be saved. Try again.");
                    }
                })
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .show();
    }

    /** What a switch shows: the change not yet applied, else what is stored. In safe mode every feature is off. */
    private static boolean chosen(String feature) {
        Boolean pending = pendingSwitches.get(feature);
        return pending != null ? pending : !SafeMode.automatic() && SafeMode.switchOn(feature);
    }

    private static void addSwitch(Activity host, ReportLook look, ReportLook.Page page, LinearLayout group, String feature,
            String line, boolean indo) {
        String name = featureName(feature, indo);
        ReportLook.Toggle toggle = look.new Toggle(chosen(feature), name);
        toggle.onChange(() -> {
            pendingSwitches.put(feature, toggle.isOn());
            showRestart(host, look, page, indo);
        });
        look.addRow(group, name, line, toggle::flip, toggle);
    }

    // The two switches for offline maps that stay at 0% and the log's row (OfflineDownloads).
    private static void addOffline(Activity host, ReportLook look, ReportLook.Page page, LinearLayout content, boolean indo) {
        if (!SafeMode.included(SafeMode.OFFLINE_ENGINE)) return;
        LinearLayout group = look.group(content, indo ? "Peta offline" : "Offline maps");
        // Drop-downs first, then switches, as in MyLauncher.
        String title = indo ? "Kenalkan diri sebagai" : "Identify as";
        int current = chosen(SafeMode.OFFLINE_AS_CAR) ? 1 : chosen(SafeMode.OFFLINE_AS_PHONE) ? 2 : 0;
        look.addRow(group, title, indo ? "Aplikasi yang disebut Maps saat meminta daftar file peta offline ke Google. Lainnya tidak berubah"
                : "The app Maps names when it asks Google for the offline map\u2019s files. Nothing else changes", null,
                look.choice(title, indo ? new String[]{"Aplikasi ini", "Maps versi mobil", "Maps versi HP"}
                        : new String[]{"This app", "Car version", "Phone version"}, current, indo ? "Batal" : "Cancel", which -> {
                    pendingSwitches.put(SafeMode.OFFLINE_AS_CAR, which == 1);
                    pendingSwitches.put(SafeMode.OFFLINE_AS_PHONE, which == 2);
                    refreshScreen();
                }));
        addSwitch(host, look, page, group, SafeMode.OFFLINE_ENGINE, indo
                ? "Hanya untuk peta offline, sebagai ganti mesin microG. Coba ini kalau unduhan tetap 0%"
                : "For offline maps only, instead of microG\u2019s. Try it if a download stays at 0%", indo);
        addSwitch(host, look, page, group, SafeMode.OFFLINE_LOG, indo
                ? "Menyimpan catatan singkat di mobil ini. Kalau dimatikan, catatannya dihapus"
                : "Keeps a short log in this car. Turning it off deletes the log", indo);
        look.addRow(group, indo ? "Catatan unduhan offline" : "Offline download log",
                indo ? "Apa yang terjadi pada setiap file" : "What happened to each file", () -> openLog(host, indo), look.more(null));
    }

    private static void openLog(Activity host, boolean indo) {
        ReportLook shown = look;
        if (shown == null) return;
        ReportLook.Page log = shown.new Page(indo ? "Catatan unduhan offline" : "Offline download log",
                indo ? "Tanpa nama tempat dan akun. Yang terbaru di atas" : "No place names, no account. Newest first",
                indo ? "Kembali" : "Back", () -> closeLog(host));
        Context app = host.getApplicationContext();
        log.action.addView(shown.button(indo ? "Hapus" : "Clear", () -> Utils.runOnBackgroundThread(() -> {
            OfflineDownloads.delete(app);
            host.runOnUiThread(() -> fillLog(shown, log, new ArrayList<>(), indo));
        })));
        logPage = log;
        shown.show(log);
        followLog(host, shown, log, indo);
    }

    // Reads the log again every few seconds while it shows, and stops with the page or the screen.
    private static void followLog(Activity host, ReportLook shown, ReportLook.Page log, boolean indo) {
        if (logPage != log || host.isFinishing() || host.isDestroyed()) return;
        Runnable again = () -> followLog(host, shown, log, indo);
        if (!host.hasWindowFocus() && log.body.getChildCount() > 0) {
            log.view.postDelayed(again, LOG_REFRESH_MS);
            return;
        }
        Context app = host.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            List<OfflineDownloads.Line> lines = OfflineDownloads.lines(app);
            host.runOnUiThread(() -> {
                if (logPage != log) return;
                fillLog(shown, log, lines, indo);
                log.view.postDelayed(again, LOG_REFRESH_MS);
            });
        });
    }

    private static void fillLog(ReportLook shown, ReportLook.Page log, List<OfflineDownloads.Line> lines, boolean indo) {
        // Unchanged: the lines stay, and so does the place scrolled to.
        long last = lines.isEmpty() ? 0 : lines.get(lines.size() - 1).at;
        String state = lines.size() + " " + last;
        if (state.equals(log.body.getTag())) return;
        log.body.setTag(state);
        log.body.removeAllViews();
        if (lines.isEmpty()) {
            shown.note(log.body, SafeMode.switchOn(SafeMode.OFFLINE_LOG)
                    ? (indo ? "Belum ada catatan. Mulai unduh peta offline di Maps, lalu buka lagi halaman ini"
                    : "Nothing yet. Start an offline map download in Maps, then come back here.")
                    : (indo ? "Nyalakan \"Catat unduhan offline\", mulai ulang Maps, lalu unduh peta offline"
                    : "Turn on \u201cRecord offline downloads\u201d, restart Maps, then download an offline map."), ReportLook.DIM);
            return;
        }
        LinearLayout group = shown.group(log.body, null);
        SimpleDateFormat time = new SimpleDateFormat("HH.mm.ss", Locale.US);
        for (int i = lines.size() - 1; i >= 0; i--) {
            OfflineDownloads.Line line = lines.get(i);
            LinearLayout row = shown.row();
            row.setGravity(Gravity.TOP);
            row.setPadding(shown.px(20), shown.px(13), shown.px(20), shown.px(13));
            row.addView(shown.text(time.format(new Date(line.at)), 20, ReportLook.DIM, false),
                    new LinearLayout.LayoutParams(shown.px(130), ViewGroup.LayoutParams.WRAP_CONTENT));
            int color = line.kind == OfflineDownloads.BAD ? ReportLook.RED : line.kind == OfflineDownloads.GOOD ? ReportLook.GREEN : ReportLook.TEXT;
            row.addView(shown.text(line.text, 22, color, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            shown.divide(group);
            group.addView(row);
        }
    }

    // A new report and the queued, sent, failed and expired ones. Without a server only old ones, if there are any.
    private static void addReports(Activity host, ReportLook look, LinearLayout content, boolean indo, Runnable refresh) {
        Context app = host.getApplicationContext();
        List<ReportStore.Entry> entries = ReportStore.entries(app);
        if (!configured() && entries.isEmpty()) return;
        LinearLayout group = look.group(content, indo ? "Laporan masalah" : "Problem reports");
        if (configured()) {
            int queued = 0;
            for (ReportStore.Entry entry : entries) if (ReportStore.QUEUED.equals(entry.state)) queued++;
            boolean full = queued >= ReportStore.MAX_QUEUED;
            boolean crash = ReportStore.pendingCrash(app) != null;
            LinearLayout create = look.addRow(group, indo ? "Buat laporan baru" + (crash ? " (termasuk crash baru)" : "")
                    : "New report" + (crash ? " (with the new crash)" : ""),
                    full ? (indo ? "Sudah ada " + ReportStore.MAX_QUEUED + " laporan menunggu kirim. Hapus dulu laporan yang menunggu"
                            : ReportStore.MAX_QUEUED + " reports are waiting already. Delete a waiting one first.")
                            : (indo ? "Kirim catatan aplikasi ke pengembang patch. Semua bisa dilihat dulu sebelum dikirim dan bisa dihapus kapan saja"
                            : "Sends the app's logs to the patch developer. You see everything first and can delete it any time."),
                    full ? null : () -> startReport(host), look.more(null));
            create.setAlpha(full ? 0.5f : 1f);
        }
        for (ReportStore.Entry entry : entries) {
            List<View> buttons = new ArrayList<>();
            if (ReportStore.SENT.equals(entry.state) && entry.id != null) {
                // The issue QR code with this report's ID, also after its status dialog was closed.
                buttons.add(look.rowButton(indo ? "Kode QR" : "QR code", ReportLook.TEXT,
                        () -> showGitHub(host, entry.id, entry.patchesVersion, entry.appVersion, indo)));
            }
            buttons.add(look.rowButton(indo ? "Hapus" : "Delete", ReportLook.RED, () -> confirmDelete(host, entry, indo, refresh)));
            look.addRow(group, stateText(entry, indo), entryDetails(entry, indo), null, buttons.toArray(new View[0]));
        }
    }

    /** "Patches 0.1.5 · Google Maps 26.10.120003.E", this build's: the report screen's subtitle. */
    static String versions(Context context, boolean indo) {
        return versionLine(Utils.getPatchesReleaseVersion(), appVersion(context), indo);
    }

    private static String versionLine(String patches, String maps, boolean indo) {
        return (indo ? "Patch " : "Patches ") + patches + " · Google Maps " + maps;
    }

    private static String appVersion(Context context) {
        try {
            String name = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable error) {
            ReportLog.w(TAG, "app version unreadable", error);
        }
        return "unknown";
    }

    /**
     * Fills a field of the problem form for a new issue (its id in .github/ISSUE_TEMPLATE/problem.yml) when the
     * value is known; true if it did.
     */
    private static boolean field(StringBuilder url, String id, String value) {
        if (value == null || value.isEmpty() || "unknown".equals(value)) return false;
        try {
            url.append('&').append(id).append('=').append(URLEncoder.encode(value, "UTF-8"));
            return true;
        } catch (UnsupportedEncodingException impossible) {
            return false; // every Android has UTF-8
        }
    }

    /**
     * The QR code of a new GitHub issue (the report ID and versions filled in where known), for a phone to
     * scan: the head unit may have no browser, and a phone has the user's GitHub sign-in. A browser on this
     * device gets a button too. Beside the text in landscape, so the dialog stays low on a wide screen.
     * For a report, patches and maps are the versions it was made with (null in entries from older builds).
     */
    private static void showGitHub(Activity host, String reportId, String patches, String maps, boolean indo) {
        String form = PROJECT_URL + "/issues/new?template=problem.yml";
        StringBuilder filledForm = new StringBuilder(form);
        boolean idFilled = field(filledForm, "report-id", reportId);
        boolean bundleFilled = field(filledForm, "bundle", patches);
        boolean mapsFilled = field(filledForm, "maps", maps);
        String url = filledForm.toString();
        QrCode code = QrCode.encode(url);
        if (code == null) {
            url = form; // too long for a version 10 code
            code = QrCode.encode(url);
            idFilled = bundleFilled = mapsFilled = false;
        }
        // Both, or the text does not say "versions".
        boolean versionsFilled = bundleFilled && mapsFilled;
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle(indo ? "Laporkan masalah di GitHub" : "Report on GitHub");
        Views views = new Views(builder.getContext());
        int screen = Math.min(host.getResources().getDisplayMetrics().widthPixels, host.getResources().getDisplayMetrics().heightPixels);
        QrLayout layout = QrLayout.of(host, views, Math.min(views.px(280), screen / 2));
        boolean landscape = layout.sideBySide;
        LinearLayout content = landscape ? views.horizontal() : views.vertical();
        content.setPadding(views.px(24), views.px(8), views.px(24), views.px(8));
        if (code != null) {
            ImageView image = new ImageView(views.themed);
            image.setImageBitmap(qrBitmap(code, layout.qrSide));
            image.setContentDescription(indo ? "Kode QR untuk issue baru" : "QR code of a new issue");
            LinearLayout.LayoutParams imageLayout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            imageLayout.gravity = Gravity.CENTER_HORIZONTAL;
            content.addView(image, imageLayout);
        }
        boolean both = idFilled && versionsFilled;
        StringBuilder text = new StringBuilder(indo
                ? "Pindai dengan HP untuk membuka issue baru di GitHub" + (idFilled || versionsFilled ? " yang sudah berisi " + (idFilled ? "ID laporan" : "")
                        + (both ? " dan " : "") + (versionsFilled ? "versi" : "") + "" : "")
                : "Scan it with your phone to open a new GitHub issue" + (idFilled || versionsFilled ? " with " + (idFilled ? "the report ID" : "")
                        + (both ? " and " : "") + (versionsFilled ? "the versions" : "") + " filled in" : "") + ".");
        if (reportId == null && configured()) {
            text.append(indo ? " Kirim laporan dulu kalau bisa. QR dari laporan yang sudah terkirim juga mengisi ID-nya"
                    : " Send a report first if you can. A sent report's QR code fills in its ID too.");
        }
        text.append("\n\n");
        if (reportId != null) text.append(indo ? "ID laporan " : "Report ID ").append(reportId).append('\n');
        if (reportId != null && patches == null && maps == null) {
            // An entry from a build before 0.1.5 stored no versions.
            text.append(indo ? "Laporan ini dari build sebelumnya, jadi versinya belum terisi. Isi versi yang dipakai saat masalah terjadi"
                    + " atau versi sekarang di bawah judul layar kalau masalahnya masih terjadi"
                    : "This report is from an earlier build, so the versions are not filled in. Enter the ones you had when the"
                    + " problem happened, or the current ones under the screen's title if it still happens.");
        } else {
            text.append(versionLine(patches != null ? patches : "unknown", maps != null ? maps : "unknown", indo));
        }
        text.append("\n\n").append(PROJECT_URL.replaceFirst("^https://", ""));
        TextView message = views.text(15, views.secondary, false);
        message.setLineSpacing(0, 1.2f);
        message.setText(text);
        if (landscape) {
            message.setPadding(views.px(24), 0, 0, 0);
            content.addView(message, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        } else {
            message.setPadding(0, views.px(12), 0, 0);
            content.addView(message);
        }
        ScrollView root = new ScrollView(views.themed);
        root.addView(content);
        builder.setView(root).setPositiveButton(indo ? "Tutup" : "Close", null);
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        boolean browser = hasBrowser(host, view);
        if (browser) builder.setNeutralButton(indo ? "Buka di browser" : "Open in browser", (dialog, which) -> openLink(host, view, indo));
        ReportLog.i(TAG, "GitHub dialog: " + (code == null ? "no QR code" : "QR version " + code.version + ", mask " + code.mask)
                + ", filled:" + (idFilled ? " report-id" : "") + (bundleFilled ? " bundle" : "") + (mapsFilled ? " maps" : "")
                + (idFilled || bundleFilled || mapsFilled ? "" : " none") + (browser ? ", browser" : ", no browser")
                + ", " + layout.describe(views));
        layout.apply(builder.show());
    }

    static boolean hasBrowser(Context context, Intent view) {
        try {
            return view.resolveActivity(context.getPackageManager()) != null;
        } catch (RuntimeException error) {
            return false;
        }
    }

    static void openLink(Activity host, Intent view, boolean indo) {
        try {
            host.startActivity(view);
        } catch (RuntimeException error) {
            ReportLog.w(TAG, "link not opened", error);
            Toast.makeText(host, indo ? "Browser tidak bisa dibuka, pakai kode QR" : "No browser opened it. Scan the QR code instead.",
                    Toast.LENGTH_LONG).show();
        }
    }

    // Black on white with the four-module quiet zone, whole pixels per module and no density scaling, so it stays sharp.
    static Bitmap qrBitmap(QrCode code, int maxSide) {
        int modules = code.size + 8, scale = Math.max(1, maxSide / modules), side = modules * scale;
        int[] pixels = new int[side * side];
        Arrays.fill(pixels, Color.WHITE);
        for (int y = 0; y < code.size; y++) {
            for (int x = 0; x < code.size; x++) {
                if (!code.isDark(x, y)) continue;
                int left = (x + 4) * scale;
                for (int row = (y + 4) * scale; row < (y + 5) * scale; row++) {
                    Arrays.fill(pixels, row * side + left, row * side + left + scale, Color.BLACK);
                }
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888);
        bitmap.setDensity(Bitmap.DENSITY_NONE);
        return bitmap;
    }

    /**
     * A QR dialog's width and layout, from the window's width rather than the screen's orientation: a half screen is
     * still "landscape", but Maps gives a dialog there only about 320 dp, which left the text beside the code a few
     * letters wide (before 0.1.8). The width is the window's less 16 dp a side, at most 672 dp (840 px at Maps Car's
     * 200 dpi, the dialog's width on the full screen), so a half screen gets the full-screen layout. The code sits beside
     * the text only when 280 dp of text fit next to it; else it goes above the text, no wider than the dialog's inside.
     */
    static final class QrLayout {
        final int width, qrSide;
        final boolean sideBySide;

        private QrLayout(int width, int qrSide, boolean sideBySide) {
            this.width = width;
            this.qrSide = qrSide;
            this.sideBySide = sideBySide;
        }

        /** For a code of at most [wantedQr] px. */
        static QrLayout of(Activity host, Views views, int wantedQr) {
            int window = 0;
            try {
                window = host.getWindow().getDecorView().getWidth();
            } catch (RuntimeException error) {
                ReportLog.w(TAG, "window width unreadable", error);
            }
            if (window <= 0) window = host.getResources().getDisplayMetrics().widthPixels;
            int width = Math.max(Math.min(window - views.px(32), views.px(672)), Math.min(window, views.px(280)));
            // 24 dp of padding a side, 24 dp between the code and the text, 280 dp of text.
            boolean side = width >= wantedQr + views.px(24 + 24 + 24 + 280);
            int qr = side ? wantedQr : Math.max(views.px(120), Math.min(wantedQr, width - views.px(48)));
            return new QrLayout(width, qr, side);
        }

        /** After show(): the dialog's window takes the width. */
        void apply(AlertDialog dialog) {
            try {
                Window window = dialog.getWindow();
                if (window != null) window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            } catch (RuntimeException error) {
                ReportLog.w(TAG, "dialog width not set", error);
            }
        }

        /** For the log: "672 dp, side by side" and the like. */
        String describe(Views views) {
            return Math.round(width / (views.px(100) / 100f)) + " dp, " + (sideBySide ? "side by side" : "code above the text");
        }
    }

    // The feature switches. They apply when Maps starts again, so the button at the top restarts it.
    private static void addFeatures(Activity host, ReportLook look, ReportLook.Page page, LinearLayout content, boolean indo) {
        LinearLayout group = look.group(content, indo ? "Fitur tambahan" : "Extra features");
        for (String feature : SafeMode.FEATURES) {
            if (!SafeMode.included(feature) || SafeMode.OPT_IN.contains(feature)) continue;
            addSwitch(host, look, page, group, feature, (indo ? "Jika mati: " : "If off: ") + featureOff(feature, indo), indo);
        }
        LinearLayout buttons = look.row();
        buttons.setPadding(0, look.px(18), 0, 0);
        buttons.addView(look.button(indo ? "Nyalakan semua" : "Turn all on", () -> {
            for (String feature : SafeMode.FEATURES) {
                if (SafeMode.included(feature) && !SafeMode.OPT_IN.contains(feature)) pendingSwitches.put(feature, true);
            }
            refreshScreen();
        }));
        content.addView(buttons);
    }

    private static String featureName(String feature, boolean indo) {
        switch (feature) {
            case SafeMode.UI_DENSITY: return indo ? "Ukuran tampilan (UI density)" : "UI density";
            case SafeMode.LANGUAGE: return indo ? "Bahasa (Language)" : "Language";
            case SafeMode.DRIVER_SIDE: return indo ? "Sisi kemudi (Driver side)" : "Driver side";
            case SafeMode.COLOR_SCHEME: return indo ? "Skema warna (Color scheme)" : "Color scheme";
            case SafeMode.CLUSTER_SATELLITE: return indo ? "Satelit di peta panel instrumen" : "Satellite on the cluster map";
            case SafeMode.BUILDINGS_3D: return indo ? "Gedung 3D (3D buildings)" : "3D buildings";
            case SafeMode.SEND_TO_CAR: return "Send to car";
            case SafeMode.TTS_WARMUP: return indo ? "Siapkan suara navigasi lebih awal (TTS)" : "Voice guidance warm-up (TTS)";
            case SafeMode.WINDOW_REFRESH: return indo ? "Sesuaikan tata letak saat layar dibagi" : "Split-screen layout refresh";
            case SafeMode.CARD_ROOM: return indo ? "Ruang untuk kartu musik MyLauncher" : "Room for MyLauncher's music card";
            case SafeMode.LOW_MEMORY: return indo ? "Mode memori rendah (eksperimental)" : "Low memory mode (experimental)";
            case SafeMode.OFFLINE_ENGINE: return indo ? "Pakai mesin unduhan Maps sendiri" : "Use Maps\u2019 own download engine";
            case SafeMode.OFFLINE_LOG: return indo ? "Catat unduhan offline" : "Record offline downloads";
            default: return indo ? "Baris tambahan di Setelan" : "Extra rows in Settings";
        }
    }

    private static String featureOff(String feature, boolean indo) {
        switch (feature) {
            case SafeMode.UI_DENSITY: return indo ? "memakai ukuran sistem" : "the system density";
            case SafeMode.LANGUAGE: return indo ? "memakai bahasa sistem" : "the system language";
            case SafeMode.DRIVER_SIDE: return indo ? "Maps memilih sisi kartu sendiri" : "Maps picks the cards' side";
            case SafeMode.COLOR_SCHEME: return indo ? "memakai warna Maps" : "Maps' colors";
            case SafeMode.CLUSTER_SATELLITE: return indo ? "peta panel instrumen tanpa satelit" : "no satellite on the cluster map";
            case SafeMode.BUILDINGS_3D: return indo ? "lapisan peta tanpa gedung 3D" : "no 3D buildings in the map layers";
            case SafeMode.SEND_TO_CAR: return indo ? "tidak menerima rute dari HP, dan HP melihat nama mobil dari Maps" : "trips from the phone do not arrive, and phone Maps shows Maps' car name";
            case SafeMode.TTS_WARMUP: return indo ? "suara navigasi pertama mungkin suara cadangan" : "the first prompt may use the canned voice";
            case SafeMode.WINDOW_REFRESH: return indo ? "kartu bisa terlalu besar setelah layar dibagi" : "cards may stay too large after a split-screen change";
            case SafeMode.CARD_ROOM: return indo ? "tombol Maps bisa tertutup dok dan kartu musik" : "Maps' buttons may sit under the dock and music card";
            case SafeMode.LOW_MEMORY: return indo ? "Maps memakai cache seukuran biasa" : "Maps keeps its normal-size caches";
            default: return indo ? "Setelan Maps tanpa baris tambahan" : "Maps' Settings without the extra rows";
        }
    }

    private static String stateText(ReportStore.Entry entry, boolean indo) {
        switch (entry.state) {
            case ReportStore.SENT:
                return (indo ? "Terkirim · " : "Sent · ") + entry.id;
            case ReportStore.QUEUED:
                if (entry.error == null) return indo ? "Menunggu kirim" : "Waiting to send";
                if ("network".equals(entry.error)) return indo ? "Menunggu kirim (tidak ada internet)" : "Waiting to send (no internet)";
                return indo ? "Menunggu kirim (dicoba ulang otomatis · " + entry.error + ")" : "Waiting to send (retried automatically · " + entry.error + ")";
            case ReportStore.EXPIRED:
                return indo ? "Kedaluwarsa, tidak terkirim" : "Expired, not sent";
            default:
                if ("bad_key".equals(entry.error) || "schema_unsupported".equals(entry.error)) {
                    return indo ? "Tidak terkirim · perbarui aplikasi untuk mengirim laporan" : "Not sent · update the app to send reports";
                }
                if ("too_large".equals(entry.error)) return indo ? "Tidak terkirim · terlalu besar, buat laporan baru" : "Not sent · too large, make a new report";
                return (indo ? "Tidak terkirim (" : "Not sent (") + entry.error + ")";
        }
    }

    // A time on this screen: "6 Nov 13:40", Indonesian month names in Indonesian. From the language in use, not the process's
    // default locale, which a configuration change in this process sets back to the system's.
    private static SimpleDateFormat localFormat(boolean indo) {
        return new SimpleDateFormat("d MMM HH:mm", indo ? new Locale("id", "ID") : Locale.UK);
    }

    private static String entryDetails(ReportStore.Entry entry, boolean indo) {
        SimpleDateFormat local = localFormat(indo);
        String text = (indo ? "Dibuat " : "Made ") + local.format(new Date(entry.created));
        long expires = ReportBuilder.parseUtc(entry.expiresAt);
        if (ReportStore.SENT.equals(entry.state) && expires != Long.MAX_VALUE) {
            text += (indo ? " · terhapus otomatis " : " · deleted automatically ") + local.format(new Date(expires));
        }
        return text;
    }

    private static void confirmDelete(Activity host, ReportStore.Entry entry, boolean indo, Runnable refresh) {
        boolean sent = ReportStore.SENT.equals(entry.state);
        new AlertDialog.Builder(host)
                .setTitle(indo ? "Hapus laporan?" : "Delete the report?")
                .setMessage(sent
                        ? (indo ? "Menghapus laporan " + entry.id + " dari server dan dari daftar ini" : "Deletes report " + entry.id + " from the server and this list.")
                        : (indo ? "Dihapus dari perangkat ini. Laporan ini tidak ada di server" : "Deletes it from this device. It is not on the server."))
                .setPositiveButton(indo ? "Hapus" : "Delete", (dialog, which) ->
                        ReportUploader.delete(host.getApplicationContext(), entry, (deleted, error) -> {
                            if (!deleted && !host.isFinishing()) {
                                Toast.makeText(host, (indo ? "Tidak terhapus (" : "Not deleted (") + error
                                        + (indo ? "), coba lagi nanti" : "), try again later"), Toast.LENGTH_LONG).show();
                            }
                            refresh.run();
                        }))
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .show();
    }

    // Building, off the main thread, then the preview.
    private static void startReport(Activity host) {
        boolean indo = UiDensityPatch.isIndonesian(host);
        // The report screen is not Maps' window: the window state comes from the main process (ReportBuilder).
        ReportBuilder.Screen screen = new ReportBuilder.Screen();
        AlertDialog progress = new AlertDialog.Builder(host)
                .setTitle(getSettingsTitle(host))
                .setMessage(indo ? "Mengumpulkan data…" : "Collecting the report…")
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .show();
        Context app = host.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            ReportBuilder.Draft built = null;
            Throwable failure = null;
            try {
                built = ReportBuilder.build(app, screen);
            } catch (Throwable error) {
                failure = error;
            }
            ReportBuilder.Draft draft = built;
            Throwable error = failure;
            host.runOnUiThread(() -> {
                if (!progress.isShowing() || host.isFinishing() || host.isDestroyed()) return;
                progress.dismiss();
                if (draft == null) {
                    ReportLog.w(TAG, "report not built", error);
                    message(host, indo ? "Laporan tidak bisa dibuat, coba lagi" : "The report could not be made. Try again.");
                    return;
                }
                showPreview(host, draft, indo);
            });
        });
    }

    private static void showPreview(Activity host, ReportBuilder.Draft draft, boolean indo) {
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle(indo ? "Periksa laporan sebelum dikirim" : "Review the report");
        Views views = new Views(builder.getContext());
        LinearLayout content = views.vertical();
        content.setPadding(0, views.px(4), 0, views.px(8));
        ScrollView root = new ScrollView(views.themed);
        root.addView(content);
        // The comment first: it is the one thing only the user can add. The container takes the first focus, so the
        // keyboard stays down until the box is tapped.
        content.setFocusableInTouchMode(true);
        EditText comment = new EditText(views.themed);
        comment.setHint(indo ? "Jelaskan masalahnya (opsional), misalnya sedang apa, apa yang terjadi, jam berapa" : "What happened, and when? (optional)");
        comment.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        comment.setMinLines(2);
        comment.setMaxLines(6);
        comment.setFilters(new InputFilter[]{new InputFilter.LengthFilter(ReportBuilder.MAX_COMMENT_CHARS)});
        LinearLayout.LayoutParams commentLayout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        commentLayout.setMargins(views.px(20), views.px(8), views.px(20), views.px(4));
        content.addView(comment, commentLayout);

        TextView summary = views.paragraph("");
        summary.setText(summary(draft.report, indo));
        summary.setTextColor(views.primary);
        content.addView(summary);

        JSONObject logs = draft.logs();
        JSONArray lines = logs == null ? new JSONArray() : logs.optJSONArray("lines");
        int count = lines == null ? 0 : lines.length(), dropped = logs == null ? 0 : logs.optInt("dropped");
        TextView logRow = views.action((indo ? "Catatan " + count + " baris" : count + " log lines")
                + (dropped > 0 ? (indo ? " (yang lebih lama dibuang " + dropped + ")" : " (" + dropped + " older left out)") : "")
                + (indo ? " · lihat" : " · view"));
        logRow.setOnClickListener(view -> showLines(host, indo ? "Catatan yang akan dikirim" : "Logs to send", strings(lines), indo));
        content.addView(logRow);

        JSONObject mainLogcat = logs == null ? null : logs.optJSONObject("main_logcat");
        if (mainLogcat != null) {
            JSONArray systemLines = mainLogcat.optJSONArray("lines");
            int systemCount = systemLines == null ? 0 : systemLines.length();
            boolean now = "running".equals(mainLogcat.optString("source"));
            TextView systemRow = views.action((indo ? "Log sistem aplikasi " + systemCount + " baris" : "App system log: " + systemCount + " lines")
                    + (now ? (indo ? " (sekarang)" : " (now)") : (indo ? " (saat mulai terakhir)" : " (from its last start)"))
                    + (indo ? " · lihat" : " · view"));
            systemRow.setOnClickListener(view -> showLines(host, indo ? "Log sistem aplikasi (peringatan dan kesalahan)"
                    : "App system log (warnings and errors)", strings(systemLines), indo));
            content.addView(systemRow);
        }

        JSONArray exits = draft.report.optJSONArray("exits");
        if (exits != null && exits.length() > 0) {
            TextView exitRow = views.action((indo ? "Penyebab tertutup terakhir " + exits.length() + " entri" : "Why the app closed: " + exits.length() + " entries")
                    + (indo ? " · lihat" : " · view"));
            exitRow.setOnClickListener(view -> showLines(host, indo ? "Penyebab aplikasi tertutup" : "Why the app closed", exitLines(exits), indo));
            content.addView(exitRow);
        }

        JSONArray crashes = draft.crashes();
        if (crashes == null || crashes.length() == 0) {
            content.addView(views.paragraph(indo ? "Tidak ada file crash" : "No crash files"));
        } else {
            for (int i = 0; i < crashes.length(); i++) {
                JSONObject crash = crashes.optJSONObject(i);
                if (crash == null) continue;
                String name = crash.optString("file_name");
                JSONArray logcat = crash.optJSONArray("logcat");
                int logcatLines = logcat == null ? 0 : logcat.length();
                TextView crashRow = views.action((indo ? "File crash: " : "Crash file: ") + name
                        + (logcatLines == 0 ? "" : indo ? " + log sistem " + logcatLines + " baris" : " + " + logcatLines + " system log lines")
                        + (indo ? " · lihat" : " · view"));
                crashRow.setOnClickListener(view -> {
                    List<String> shown = new ArrayList<>(Arrays.asList(crash.optString("text").split("\n")));
                    if (logcatLines > 0) {
                        shown.add("");
                        shown.add(indo ? "--- log sistem proses ini (peringatan dan kesalahan) ---" : "--- this process's system log (warnings and errors) ---");
                        shown.addAll(strings(logcat));
                    }
                    showLines(host, name, shown, indo);
                });
                content.addView(crashRow);
            }
        }

        content.addView(views.paragraph(redactionText(draft.redactor.counts(), indo)));

        content.addView(views.divider());
        content.addView(views.paragraph(consentText(host, indo)));

        builder.setView(root)
                .setPositiveButton(indo ? "Kirim" : "Send", null)
                .setNegativeButton(indo ? "Batal" : "Cancel", null)
                .setNeutralButton(indo ? "Lihat semua data" : "View all data", null);
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(shown -> {
            // These buttons keep the preview open.
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> showLines(host, indo
                    ? "Data yang akan dikirim (pesan dan persetujuan ditambahkan saat Kirim)" : "Data to send (comment and consent added at Send)",
                    jsonLines(draft.report), indo));
            Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            send.setOnClickListener(view -> send(host, dialog, send, draft, comment.getText().toString(), indo));
        });
        dialog.show();
    }

    private static CharSequence summary(JSONObject report, boolean indo) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        JSONObject app = object(report, "app"), device = object(report, "device"), ui = object(report, "ui"), window = object(ui, "window");
        line(text, indo ? "Aplikasi" : "App", app.optString("version_name") + (indo ? " · patch " : " · patches ") + app.optString("patches_version"));
        line(text, indo ? "Perangkat" : "Device", device.optString("manufacturer") + " " + device.optString("model")
                + " · Android " + device.optString("android_release"));
        String screen = window.isNull("decor_width_px") ? "–" : window.optInt("decor_width_px") + "×" + window.optInt("decor_height_px");
        if (window.optBoolean("multi_window")) screen += indo ? " · layar dibagi" : " · split screen";
        if (!ui.isNull("density_applied_dpi")) screen += " · " + ui.optInt("density_applied_dpi") + " dpi";
        line(text, indo ? "Layar" : "Window", screen);
        JSONObject safeMode = object(report, "safe_mode"), features = object(safeMode, "features");
        StringBuilder off = new StringBuilder();
        for (Iterator<String> keys = features.keys(); keys.hasNext(); ) {
            String feature = keys.next();
            if (features.optBoolean(feature, true)) continue;
            if (off.length() > 0) off.append(", ");
            off.append(featureName(feature, indo));
        }
        line(text, indo ? "Fitur mati" : "Features off", (safeMode.optBoolean("automatic") ? "safe mode · " : "")
                + (off.length() == 0 ? (indo ? "tidak ada" : "none") : off));
        return text;
    }

    private static String redactionText(Map<String, Integer> counts, boolean indo) {
        StringBuilder text = new StringBuilder();
        for (String key : REDACTION_KEYS) {
            Integer count = counts.get(key);
            if (count == null || count == 0) continue;
            if (text.length() > 0) text.append(" · ");
            text.append(redactionName(key, indo)).append(' ').append(count);
        }
        if (text.length() == 0) return indo ? "Tidak ada lokasi, tautan peta, email, VIN, IP atau nomor ID panjang yang perlu dihapus"
                : "No locations, map links, e-mail addresses, VINs, IP addresses or long ID numbers to remove.";
        return (indo ? "Sudah dihapus di perangkat ini: " : "Removed on this device: ") + text;
    }

    private static String redactionName(String key, boolean indo) {
        switch (key) {
            case "coordinates": return indo ? "koordinat" : "coordinates";
            case "map_links": return indo ? "tautan peta" : "map links";
            case "url_queries": return indo ? "isi URL" : "URL queries";
            case "send_to_car_extras": return indo ? "data Send to car" : "Send to car data";
            case "emails": return indo ? "email" : "e-mail addresses";
            case "vins": return "VIN";
            case "long_ids": return indo ? "nomor ID panjang" : "long ID numbers";
            default: return "IP";
        }
    }

    /**
     * The consent text, version 9: version 8 plus the setup state for Send to car (battery optimization of the app
     * and MicroG-RE, the push token count and the newest one's age, the network type and whether it reaches the
     * internet, the boot and sleep time). Version 8: version 7
     * (headlight state) plus the BYD battery's drive summaries and Maps'
     * battery-on-arrival forecasts. Version 6 dropped the app's name, which a patch option now sets: "the app", the
     * patch developer, Google Maps as the other app, and the report screen's actual name.
     */
    private static CharSequence consentText(Context context, boolean indo) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        String heading = indo ? "Kirim laporan masalah ke pengembang patch" : "Send a problem report to the patch developer";
        text.append(heading);
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, heading.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append('\n').append(indo
                ? "Yang dikirim: versi aplikasi dan patch, model perangkat dan versi Android, ukuran memory page, platform mobil (Android Automotive,"
                + " SDK mobil, system library), status layar"
                + ", pengaturan fitur tambahan, aplikasi yang mungkin mengganggu (Google Maps, Google Play services)"
                + ", pengecualian penghemat baterai untuk aplikasi dan MicroG-RE, jumlah push token aplikasi dan umur yang terbaru (token tidak dikirim)"
                + ", jenis jaringan dan akses internet (tanpa nama Wi-Fi atau IP), waktu boot dan lama tidur perangkat, catatan aplikasi"
                + " paling lama 3 hari terakhir, baris peringatan dan kesalahan di log sistem proses utama aplikasi (termasuk kode Maps"
                + " milik Google walau tidak crash), file crash (kalau ada) dengan baris yang sama dari proses yang crash, penyebab proses aplikasi"
                + " tertutup terakhir (Android 11 ke atas), dan pesan yang Anda ketik\n"
                + "Lokasi, koordinat, tautan peta, email, VIN, IP dan nomor ID panjang sudah dihapus di perangkat ini sebelum ditampilkan di atas\n"
                + "Hanya dipakai untuk memperbaiki aplikasi ini. Disimpan di Cloudflare (mungkin diproses di luar Indonesia) selama 14 hari lalu dihapus otomatis."
                + " IP tidak disimpan bersama laporan\n"
                + "Laporan bisa dihapus kapan saja di " + reportPlace(context, true) + " atau sebutkan ID laporan di GitHub Issues proyek ini\n"
                + "Ketuk \"Kirim\" untuk setuju"
                : "Sent: app and patch versions, device and Android version, memory page size, the car platform (Android"
                + " Automotive, car SDKs, system libraries), window state, the extra features' settings, other apps that may interfere (Google Maps, Google Play"
                + " services), whether the app and MicroG-RE are exempt from battery optimization, how many push tokens the app"
                + " holds and how old the newest is (not the tokens), the network type and whether it reaches the internet (no"
                + " Wi-Fi name or IP address), when the head unit booted and how long it slept, the app's own logs from the last 3 days at most, the warning and error lines the app's main"
                + " process wrote to the system log (Google's Maps code included, even without a crash), crash files (if"
                + " any) with the same lines from the crashed process, why the app's processes last closed (Android 11"
                + " and newer), and your"
                + " comment.\n"
                + "Locations, coordinates, map links, e-mail addresses, VINs, IP addresses and long ID numbers were removed"
                + " on this device before the preview above.\n"
                + "Used only to fix this app. Stored on Cloudflare (possibly outside Indonesia) for 14 days, then deleted"
                + " automatically. Your IP address is not stored with the report.\n"
                + "Delete it any time in " + reportPlace(context, false) + ", or send the report ID through the project's"
                + " GitHub Issues.\n"
                + "Tap \"Send\" to agree.");
        return text;
    }

    // Send: the final body off the main thread, then the queue and the status.
    private static void send(Activity host, AlertDialog preview, Button button, ReportBuilder.Draft draft, String comment, boolean indo) {
        button.setEnabled(false);
        Context app = host.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            ReportStore.Entry queued = null;
            String problem;
            try {
                byte[] body = ReportBuilder.finish(draft, comment, indo);
                if (body == null) {
                    problem = indo ? "Laporan terlalu besar walau catatan sudah dipotong. Persingkat pesan lalu coba lagi"
                            : "The report is too large even without its logs. Shorten the comment and try again.";
                } else {
                    JSONObject appInfo = object(draft.report, "app");
                    queued = ReportStore.enqueue(app, body, draft.crash, text(appInfo, "patches_version"), text(appInfo, "version_name"));
                    problem = queued != null ? null : indo ? "Laporan tidak bisa disimpan, atau sudah ada " + ReportStore.MAX_QUEUED + " laporan menunggu kirim"
                            : "The report could not be saved, or " + ReportStore.MAX_QUEUED + " reports are waiting already.";
                }
            } catch (JSONException | RuntimeException error) {
                ReportLog.w(TAG, "report not finished", error);
                problem = indo ? "Laporan tidak bisa dibuat, coba lagi" : "The report could not be made. Try again.";
            }
            ReportStore.Entry entry = queued;
            String failure = problem;
            host.runOnUiThread(() -> {
                if (entry == null) {
                    button.setEnabled(true);
                    if (!host.isFinishing()) message(host, failure);
                    return;
                }
                ReportStore.markCrashSeen(app, draft.crash);
                ReportNotice.cancel(app);
                ReportLog.i(TAG, "report queued (" + entry.bytes + " bytes" + (draft.crash != null ? ", after a crash" : "") + ")");
                preview.dismiss();
                ReportUploader.kick();
                if (!host.isFinishing()) showStatus(host, entry.key, indo);
            });
        });
    }

    // Sending, then the report ID in large text and a button for the QR code of an issue with it.
    private static void showStatus(Activity host, String key, boolean indo) {
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle(getSettingsTitle(host));
        Views views = new Views(builder.getContext());
        LinearLayout content = views.vertical();
        content.setPadding(views.px(24), views.px(8), views.px(24), views.px(8));
        TextView status = views.text(17, views.primary, false);
        TextView id = views.text(34, views.accent, true);
        id.setTextIsSelectable(true);
        id.setPadding(0, views.px(8), 0, views.px(8));
        TextView note = views.text(14, views.secondary, false);
        note.setLineSpacing(0, 1.2f);
        content.addView(status);
        content.addView(id);
        content.addView(note);
        builder.setView(content).setPositiveButton(indo ? "Tutup" : "Close", null)
                .setNeutralButton(indo ? "QR untuk GitHub" : "GitHub QR code", null);
        AlertDialog dialog = builder.create();
        // Creates the buttons now, so the QR button is hidden or shown before the first frame.
        dialog.create();
        Context app = host.getApplicationContext();
        // The sent entry with its ID, for the QR button.
        ReportStore.Entry[] sentEntry = new ReportStore.Entry[1];
        Button qr = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        // Its own listener keeps the status open under the QR code.
        if (qr != null) qr.setOnClickListener(view -> {
            ReportStore.Entry shown = sentEntry[0];
            if (shown != null) showGitHub(host, shown.id, shown.patchesVersion, shown.appVersion, indo);
        });
        Runnable refresh = () -> {
            ReportStore.Entry entry = null;
            for (ReportStore.Entry candidate : ReportStore.entries(app)) if (candidate.key.equals(key)) entry = candidate;
            boolean sent = entry != null && ReportStore.SENT.equals(entry.state);
            sentEntry[0] = sent && entry.id != null ? entry : null;
            id.setVisibility(sent ? View.VISIBLE : View.GONE);
            if (qr != null) qr.setVisibility(sentEntry[0] != null ? View.VISIBLE : View.GONE);
            if (entry == null) {
                status.setText(indo ? "Laporan dihapus" : "The report was deleted.");
                note.setText("");
            } else if (sent) {
                status.setText(indo ? "Terkirim · ID laporan" : "Sent · report ID");
                id.setText(entry.id);
                note.setText(indo ? "Pengembang tidak bisa membalas lewat laporan ini. Kalau perlu jawaban, ketuk QR untuk GitHub lalu pindai dengan HP"
                        + " untuk issue yang sudah berisi ID ini. Laporan terhapus otomatis dalam 14 hari"
                        : "The developer cannot reply to a report. For an answer, tap GitHub QR code and scan it with your"
                        + " phone to open an issue with this ID filled in. The report is deleted automatically after 14 days.");
            } else if (ReportStore.QUEUED.equals(entry.state)) {
                status.setText(entry.attempts == 0 ? (indo ? "Mengirim…" : "Sending…") : stateText(entry, indo));
                note.setText(indo ? "Aplikasi mengirim sendiri saat ada internet selama aplikasi terbuka. Jendela ini boleh ditutup"
                        : "The app sends it when it has internet while it is open. You can close this.");
            } else {
                status.setText(stateText(entry, indo));
                note.setText("");
            }
        };
        // The screen below keeps refreshing too, and alone again once this closes. statusRefresh keeps this one
        // refreshing after the screen pauses and resumes (ReportActivity.onResume).
        Runnable screen = screenRefresh;
        dialog.setOnShowListener(shown -> {
            statusRefresh = refresh;
            // The listener first, so a send that ends in between still refreshes this.
            ReportUploader.setListener(onUploadChange(screen));
            refresh.run();
        });
        dialog.setOnDismissListener(dismissed -> {
            if (statusRefresh == refresh) statusRefresh = null;
            ReportUploader.setListener(screen);
        });
        refresh.run();
        dialog.show();
    }

    // A long text, one list row per line, so thousands of lines scroll smoothly.
    private static void showLines(Activity host, String title, List<String> lines, boolean indo) {
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle(title);
        Views views = new Views(builder.getContext());
        ListView list = new ListView(views.themed);
        list.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return lines.size();
            }

            @Override
            public Object getItem(int position) {
                return lines.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = convertView instanceof TextView ? (TextView) convertView : views.text(12, views.primary, false);
                if (convertView == null) {
                    row.setTypeface(Typeface.MONOSPACE);
                    row.setPadding(views.px(16), views.px(2), views.px(16), views.px(2));
                }
                row.setText(lines.get(position));
                return row;
            }
        });
        builder.setView(list).setPositiveButton(indo ? "Tutup" : "Close", null).show();
    }

    private static void message(Activity host, String text) {
        new AlertDialog.Builder(host).setTitle(getSettingsTitle(host)).setMessage(text).setPositiveButton("OK", null).show();
    }

    private static List<String> jsonLines(JSONObject report) {
        try {
            return Arrays.asList(report.toString(2).split("\n"));
        } catch (JSONException error) {
            return Arrays.asList(report.toString());
        }
    }

    private static List<String> strings(JSONArray array) {
        List<String> list = new ArrayList<>();
        if (array != null) for (int i = 0; i < array.length(); i++) list.add(array.optString(i));
        return list;
    }

    // One line per exit, then its description and an ANR's main thread, indented.
    private static List<String> exitLines(JSONArray exits) {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < exits.length(); i++) {
            JSONObject exit = exits.optJSONObject(i);
            if (exit == null) continue;
            list.add(exit.optString("at") + " " + exit.optString("process") + " " + exit.optString("reason")
                    + " · status " + exit.optInt("status") + " · importance " + exit.optInt("importance"));
            if (!exit.isNull("description")) list.add("  " + exit.optString("description"));
            for (String line : strings(exit.optJSONArray("trace"))) list.add("  " + line);
        }
        return list;
    }

    private static String text(JSONObject json, String name) {
        return json.isNull(name) ? null : json.optString(name, null);
    }

    private static JSONObject object(JSONObject parent, String name) {
        JSONObject value = parent == null ? null : parent.optJSONObject(name);
        return value != null ? value : new JSONObject();
    }

    private static void line(SpannableStringBuilder text, String label, String value) {
        int start = text.length();
        text.append(label).append(": ");
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append(value).append('\n');
    }

    /** Views styled from the dialog theme, sized for a head unit at arm's length. */
    static final class Views {
        final Context themed;
        final int primary, secondary, accent;

        Views(Context themed) {
            this.themed = themed;
            primary = color(android.R.attr.textColorPrimary, new TextView(themed).getCurrentTextColor());
            secondary = color(android.R.attr.textColorSecondary, primary & 0x00FFFFFF | 0xB3 << 24);
            accent = color(android.R.attr.colorAccent, primary);
        }

        TextView text(int sp, int color, boolean bold) {
            TextView view = new TextView(themed);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            view.setTextColor(color);
            if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
            return view;
        }

        TextView paragraph(CharSequence value) {
            TextView view = text(15, secondary, false);
            view.setText(value);
            view.setLineSpacing(0, 1.2f);
            view.setPadding(px(24), px(8), px(24), px(4));
            return view;
        }

        /** A tappable line in the accent color, 48 dp high. */
        TextView action(String value) {
            TextView view = text(16, accent, true);
            view.setText(value);
            view.setMinHeight(px(48));
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(px(24), 0, px(24), 0);
            TypedValue ripple = new TypedValue();
            if (themed.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                view.setBackgroundResource(ripple.resourceId);
            }
            return view;
        }

        View divider() {
            View divider = new View(themed);
            divider.setBackgroundColor(secondary & 0x00FFFFFF | 0x40 << 24);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(1)));
            params.setMargins(px(24), px(8), px(24), px(8));
            divider.setLayoutParams(params);
            return divider;
        }

        LinearLayout vertical() {
            LinearLayout layout = new LinearLayout(themed);
            layout.setOrientation(LinearLayout.VERTICAL);
            return layout;
        }

        LinearLayout horizontal() {
            LinearLayout layout = new LinearLayout(themed);
            layout.setOrientation(LinearLayout.HORIZONTAL);
            layout.setGravity(Gravity.CENTER_VERTICAL);
            return layout;
        }

        int px(int dp) {
            return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, themed.getResources().getDisplayMetrics());
        }

        private int color(int attribute, int fallback) {
            TypedValue value = new TypedValue();
            if (!themed.getTheme().resolveAttribute(attribute, value, true)) return fallback;
            if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) return value.data;
            try {
                if (value.resourceId != 0) return themed.getColorStateList(value.resourceId).getDefaultColor();
            } catch (RuntimeException ignored) {
                // The fallback.
            }
            return fallback;
        }
    }
}
