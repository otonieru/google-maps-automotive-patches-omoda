package app.morphe.extension.mapsautomotive.patches;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

/** Android's last GPS fix, without asking for a new one. */
final class GpsFix {
    private static final String TAG = "MorpheStuckPosition";
    private static volatile LocationManager manager;
    private static volatile boolean deniedLogged, failedLogged;

    private GpsFix() {
    }

    /** Null without a fix or a location permission. */
    static Location last(Context context) {
        try {
            LocationManager locations = manager;
            if (locations == null) {
                Context app = context.getApplicationContext();
                locations = (LocationManager) (app != null ? app : context).getSystemService(Context.LOCATION_SERVICE);
                if (locations == null) return null;
                manager = locations;
            }
            return locations.getLastKnownLocation(LocationManager.GPS_PROVIDER);
        } catch (SecurityException error) {
            if (!deniedLogged) {
                deniedLogged = true;
                ReportLog.w(TAG, "last GPS fix unavailable: no location permission (" + error.getClass().getSimpleName() + ")");
            }
            return null;
        } catch (Throwable error) {
            if (!failedLogged) {
                failedLogged = true;
                ReportLog.w(TAG, "last GPS fix unavailable: " + error.getClass().getName());
            }
            return null;
        }
    }

    /**
     * For the problem report (an owner's car showed no position): the last GPS fix's age, accuracy and satellite count (its extras,
     * when the provider gives one), never its position; "fix" false without a fix or a location permission.
     */
    static JSONObject reportFix(Context context) throws JSONException {
        Location fix = last(context);
        JSONObject json = new JSONObject().put("fix", fix != null);
        if (fix == null) return json;
        long fixNanos = fix.getElapsedRealtimeNanos();
        long ageS = fixNanos > 0 ? (SystemClock.elapsedRealtimeNanos() - fixNanos) / 1_000_000_000L : -1;
        int satellites = -1;
        try {
            Bundle extras = fix.getExtras();
            if (extras != null) satellites = extras.getInt("satellites", -1);
        } catch (RuntimeException ignored) {
            // A provider's extras that do not unparcel: no count.
        }
        return json.put("fix_age_s", ageS >= 0 ? (Object) ageS : JSONObject.NULL)
                .put("accuracy_m", fix.hasAccuracy() ? (Object) (Math.round(fix.getAccuracy() * 10) / 10.0) : JSONObject.NULL)
                .put("satellites", satellites >= 0 ? (Object) satellites : JSONObject.NULL);
    }
}
