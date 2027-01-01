package app.morphe.extension.mapsautomotive.patches;

/**
 * Offline maps that stay at 0%: Google refuses the request for an area's files when it names no country. Maps takes the
 * country from the SIM, the network or the position, else from the language's region; a head unit without a SIM, in a plain
 * "English" without a region, has none. Then the country of the car's time zone goes in. What Maps knows itself stays.
 */
@SuppressWarnings("unused")
public final class OfflineCountry {
    private static final String TAG = "MorpheOffline";
    /** The country of the car's time zone, asked once per zone: null when the zone has none or Maps never needed it. */
    private static volatile String zoneCountry, zoneAsked;

    private OfflineCountry() {
    }

    /** Injection point: the country Maps works with, as a two-letter code, "" when it knows none. */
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
}
