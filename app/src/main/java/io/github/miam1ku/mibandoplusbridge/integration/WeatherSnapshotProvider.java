// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import android.content.ContentProvider;
import android.content.Intent;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import io.github.miam1ku.mibandoplusbridge.HostIdentity;
import org.json.JSONArray;
import org.json.JSONObject;

/** Weather handoff for Health. Callers are checked by package name. The location stays in this provider, so a device-space card cannot read it. */
public final class WeatherSnapshotProvider extends ContentProvider {
    public static final Uri URI = Uri.parse("content://io.github.miam1ku.mibandoplusbridge.weather/request");
    public static final Uri UPDATED = Uri.parse("content://io.github.miam1ku.mibandoplusbridge.weather/snapshot");
    private static final String HEALTH = "com.heytap.health";
    private static final long WINDOW_MS = 90_000;
    private static final String AIR_PREFS = "weather-air-quality";
    private static final String AIR_KEY = "openMeteo";
    private static final String WAQI_KEY = "waqiToken";
    /** Raised on every change to the air quality settings; see {@link AirQualityRevision}. */
    private static final String REVISION_KEY = "revision";

    @Override public boolean onCreate() { return true; }

    /**
     * Off until the user turns it on: with it on, OHealth sends Open-Meteo a rounded position
     * whenever its own weather has no air quality. Bridge process only.
     */
    public static boolean airQualityLookup(android.content.Context context) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, AIR_PREFS).getBoolean(AIR_KEY, false);
    }

    public static boolean setAirQualityLookup(android.content.Context context, boolean enabled) {
        var prefs = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, AIR_PREFS);
        if (prefs.getBoolean(AIR_KEY, false) == enabled) return true;
        return prefs.edit().putBoolean(AIR_KEY, enabled)
                .putInt(REVISION_KEY, prefs.getInt(REVISION_KEY, 0) + 1).commit();
    }

    /** Bridge process only. */
    public static int airQualityRevision(android.content.Context context) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, AIR_PREFS).getInt(REVISION_KEY, 0);
    }

    /**
     * The user's own WAQI token, or null. It stays in the app's no_backup storage and goes to
     * OHealth only with a pending weather request. Bridge process only.
     */
    public static String waqiToken(android.content.Context context) {
        String token = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, AIR_PREFS).getString(WAQI_KEY, "");
        return WaqiAirQuality.acceptableToken(token) ? token : null;
    }

    /** Null or blank removes the token. */
    public static boolean setWaqiToken(android.content.Context context, String token) {
        var prefs = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, AIR_PREFS);
        String stored = prefs.getString(WAQI_KEY, "");
        int next = prefs.getInt(REVISION_KEY, 0) + 1;
        if (token == null || token.isBlank()) {
            return stored.isEmpty() || prefs.edit().remove(WAQI_KEY).putInt(REVISION_KEY, next).commit();
        }
        if (!WaqiAirQuality.acceptableToken(token)) return false;
        return token.equals(stored) || prefs.edit().putString(WAQI_KEY, token).putInt(REVISION_KEY, next).commit();
    }

    @Override public synchronized Bundle call(String method, String arg, Bundle extras) {
        boolean self = Binder.getCallingUid() == Process.myUid();
        if (!self) {
            HostIdentity.requireCaller(getContext(), HEALTH);
        }
        try {
            var prefs = getContext().getSharedPreferences("weather-bridge", 0);
            return switch (method) {
                case "requestRefresh" -> {
                    requireSelf(self);
                    // No weather polling or sending while the official app owns the band.
                    if (!nativeMode()) yield status("OFFICIAL_MODE");
                    if (isPending(prefs)) {
                        getContext().grantUriPermission(HEALTH, URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        Bundle existing = status("WEATHER_REQUESTED");
                        existing.putString("requestId", prefs.getString("request", ""));
                        yield existing;
                    }
                    String request = openRequest(prefs);
                    if (request == null) yield status("WEATHER_REQUEST_STORAGE_FAILED");
                    Bundle response = status("WEATHER_REQUESTED");
                    response.putString("requestId", request);
                    yield response;
                }
                case "getPendingRequest" -> {
                    if (self) throw new SecurityException("OHEALTH_CALLER_REQUIRED");
                    boolean pending = isPending(prefs);
                    if (!pending) getContext().revokeUriPermission(HEALTH, URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    Bundle response = status(pending ? "WEATHER_REQUESTED" : "NO_PENDING_REQUEST");
                    if (pending) {
                        response.putString("requestId", prefs.getString("request", ""));
                        response.putBoolean("airQualityLookup", airQualityLookup(getContext()));
                        String waqi = waqiToken(getContext());
                        if (waqi != null) response.putString("waqiToken", waqi);
                        // OHealth reads the settings now, so this request stands for this revision.
                        int revision = airQualityRevision(getContext());
                        response.putBoolean("airQualityFresh",
                                AirQualityRevision.fresh(prefs.getInt("snapshotRevision", 0), revision));
                        prefs.edit().putInt("pickedRevision", revision).commit();
                    }
                    yield response;
                }
                case "publishWeather" -> {
                    if (self || extras == null) throw new SecurityException("OHEALTH_CALLER_REQUIRED");
                    String request = extras.getString("requestId");
                    if (!isPending(prefs) || !prefs.getString("request", "").equals(request)) {
                        throw new SecurityException("WEATHER_REQUEST_EXPIRED");
                    }
                    String json = extras.getString("snapshot");
                    if (json == null || json.length() > 131_072) throw new IllegalArgumentException("WEATHER_SNAPSHOT_SIZE_INVALID");
                    JSONObject snapshot = new JSONObject(json);
                    validate(snapshot);
                    int revision = airQualityRevision(getContext());
                    int picked = prefs.getInt("pickedRevision", revision);
                    if (!prefs.edit().putString("snapshot", snapshot.toString()).putString("request", "")
                            .putString("error", "").putLong("updatedAtMs", System.currentTimeMillis())
                            .putInt("snapshotRevision", AirQualityRevision.stored(snapshot, picked, revision)).commit()) {
                        yield status("WEATHER_STORAGE_FAILED");
                    }
                    getContext().revokeUriPermission(HEALTH, URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if (AirQualityRevision.followUp(snapshot, picked, revision)) followUp(prefs);
                    getContext().getContentResolver().notifyChange(UPDATED, null);
                    yield status("WEATHER_STORED");
                }
                case "reportFailure" -> {
                    if (self || extras == null || !isPending(prefs)
                            || !prefs.getString("request", "").equals(extras.getString("requestId"))) {
                        throw new SecurityException("WEATHER_REQUEST_EXPIRED");
                    }
                    String error = sourceFailure(extras.getString("status", ""));
                    if (!prefs.edit().putString("request", "").putString("error", error).commit()) {
                        yield status("WEATHER_STORAGE_FAILED");
                    }
                    getContext().revokeUriPermission(HEALTH, URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    int revision = airQualityRevision(getContext());
                    if (AirQualityRevision.followUp(null, prefs.getInt("pickedRevision", revision), revision)) {
                        followUp(prefs);
                    }
                    getContext().getContentResolver().notifyChange(UPDATED, null);
                    yield status(error);
                }
                case "getSnapshot" -> {
                    requireSelf(self);
                    boolean pending = isPending(prefs);
                    String error = prefs.getString("error", "");
                    if (!pending && !prefs.getString("request", "").isEmpty()) error = "OHEALTH_WEATHER_TIMEOUT";
                    Bundle response = status(error);
                    String stored = prefs.getString("snapshot", "");
                    response.putString("snapshot", stored);
                    response.putBoolean("airQualityStale", AirQualityRevision.stale(stored,
                            prefs.getInt("snapshotRevision", 0), airQualityRevision(getContext())));
                    response.putLong("updatedAtMs", prefs.getLong("updatedAtMs", 0));
                    response.putBoolean("pending", pending);
                    response.putLong("remainingMs", pending ? Math.max(0, Math.min(
                            prefs.getLong("expiryWallMs", 0) - System.currentTimeMillis(),
                            prefs.getLong("expiryElapsedMs", 0) - SystemClock.elapsedRealtime())) : 0);
                    yield response;
                }
                default -> throw new IllegalArgumentException("UNSUPPORTED_WEATHER_OPERATION");
            };
        } catch (SecurityException | IllegalArgumentException rejected) {
            if (rejected instanceof IllegalArgumentException && "publishWeather".equals(method)) {
                Log.i("OplusBandBridge", "OHEALTH_WEATHER_REJECTED " + rejected.getMessage());
            }
            throw rejected;
        } catch (Exception failure) {
            return status("WEATHER_PROVIDER_UNAVAILABLE");
        }
    }

    private static void validate(JSONObject value) throws Exception {
        String key = value.getString("locationKey");
        String city = value.getString("cityName");
        String place = value.getString("locationName");
        String zone = value.getString("timezone");
        String unit = value.getString("unit");
        long published = value.getLong("publishedAtMs");
        int code = value.getInt("conditionCode");
        double temp = value.getDouble("temperature");
        if (!key.matches("[A-Za-z0-9:_-]{1,64}")) {
            throw new IllegalArgumentException("WEATHER_LOCATION_KEY_INVALID");
        }
        if (city.isBlank() || city.length() > 80 || place.isBlank() || place.length() > 80) {
            throw new IllegalArgumentException("WEATHER_CITY_INVALID");
        }
        if (zone.isBlank() || zone.length() > 64) throw new IllegalArgumentException("WEATHER_TIMEZONE_INVALID");
        if (!("c".equals(unit) || "f".equals(unit))) throw new IllegalArgumentException("WEATHER_UNIT_INVALID");
        if (published < 1_000_000_000_000L || published > System.currentTimeMillis() + 3_600_000L) {
            Log.i("OplusBandBridge", "OHEALTH_PUBLICATION_SHAPE epochSeconds="
                    + (published >= 1_000_000_000L && published < 10_000_000_000L)
                    + " future=" + (published > System.currentTimeMillis() + 3_600_000L));
            throw new IllegalArgumentException("WEATHER_PUBLICATION_TIME_INVALID");
        }
        if (code < 0 || code > 71) throw new IllegalArgumentException("WEATHER_CONDITION_INVALID");
        if (value.has("aqi") && (value.getInt("aqi") < 0 || value.getInt("aqi") > 500)) {
            throw new IllegalArgumentException("WEATHER_AQI_INVALID");
        }
        String aqiSource = value.optString("aqiSource", "");
        if (value.has("aqiSource") && (!value.has("aqi")
                || !(OpenMeteoAirQuality.SOURCE.equals(aqiSource) || WaqiAirQuality.SOURCE.equals(aqiSource)))) {
            throw new IllegalArgumentException("WEATHER_AQI_SOURCE_INVALID");
        }
        if (value.has("aqiCredit")) {
            String credit = value.getString("aqiCredit");
            if (!WaqiAirQuality.SOURCE.equals(aqiSource) || credit.isBlank()
                    || credit.length() > WaqiAirQuality.MAX_CREDIT || credit.matches("(?s).*\\p{Cntrl}.*")) {
                throw new IllegalArgumentException("WEATHER_AQI_CREDIT_INVALID");
            }
        }
        if (!Double.isFinite(temp) || temp < -130 || temp > 140) {
            throw new IllegalArgumentException("WEATHER_TEMPERATURE_INVALID");
        }
        JSONArray daily = value.getJSONArray("daily");
        JSONArray hourly = value.getJSONArray("hourly");
        if (daily.length() > 7 || hourly.length() > 23) {
            throw new IllegalArgumentException("WEATHER_FORECAST_INCOMPLETE");
        }
        for (int i = 0; i < daily.length(); i++) {
            JSONObject day = daily.getJSONObject(i);
            if (!day.has("timeMs") || !day.has("dayCode") || !day.has("nightCode")
                    || !day.has("maxTemp") || !day.has("minTemp")) throw new IllegalArgumentException("WEATHER_DAY_INCOMPLETE");
        }
        for (int i = 0; i < hourly.length(); i++) {
            JSONObject hour = hourly.getJSONObject(i);
            if (!hour.has("timeMs") || !hour.has("conditionCode") || !hour.has("temperature")) {
                throw new IllegalArgumentException("WEATHER_HOUR_INCOMPLETE");
            }
        }
    }

    private static String sourceFailure(String code) {
        return switch (code) {
            case "OHEALTH_LOCATION_PERMISSION_REQUIRED", "OHEALTH_LOCATION_DISABLED",
                    "OHEALTH_LOCATION_UNAVAILABLE", "OHEALTH_WEATHER_TIMEOUT",
                    "OHEALTH_WEATHER_CLOUD_UNAVAILABLE", "OHEALTH_WEATHER_STORAGE_FAILED",
                    "OHEALTH_WEATHER_EXTRACT_FAILED", "OHEALTH_WEATHER_REQUEST_FAILED" -> code;
            default -> "OHEALTH_WEATHER_UNAVAILABLE";
        };
    }

    private boolean nativeMode() {
        return "NATIVE".equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(getContext(), "ownership")
                .getString("mode", "OFFICIAL"));
    }

    /** Stores a new request and tells OHealth. Null when it could not be stored. */
    private String openRequest(android.content.SharedPreferences prefs) {
        getContext().grantUriPermission(HEALTH, URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        String request = java.util.UUID.randomUUID().toString();
        long expiry = System.currentTimeMillis() + WINDOW_MS;
        if (!prefs.edit().putString("request", request).putString("error", "")
                .putLong("expiryWallMs", expiry)
                .putLong("expiryElapsedMs", SystemClock.elapsedRealtime() + WINDOW_MS).commit()) return null;
        getContext().getContentResolver().notifyChange(URI, null);
        return request;
    }

    /**
     * The air quality settings changed while OHealth was answering with the earlier ones. Ask once
     * more right away; the bridge's pending refresh then waits for this answer before it sends.
     */
    private void followUp(android.content.SharedPreferences prefs) {
        if (!nativeMode() || isPending(prefs)) return;
        if (openRequest(prefs) != null) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(getContext(), "WEATHER_AIR_QUALITY_FOLLOW_UP");
        }
    }

    private static boolean isPending(android.content.SharedPreferences prefs) {
        return !prefs.getString("request", "").isEmpty()
                && System.currentTimeMillis() < prefs.getLong("expiryWallMs", 0)
                && SystemClock.elapsedRealtime() < prefs.getLong("expiryElapsedMs", 0);
    }
    private static void requireSelf(boolean self) {
        if (!self) throw new SecurityException("OWNER_ONLY");
    }
    private static Bundle status(String code) {
        Bundle result = new Bundle();
        result.putString("status", code);
        return result;
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        throw new SecurityException("WEATHER_QUERY_FORBIDDEN");
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new SecurityException("WEATHER_WRITE_FORBIDDEN"); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        throw new SecurityException("WEATHER_WRITE_FORBIDDEN");
    }
    @Override public int delete(Uri uri, String where, String[] args) { throw new SecurityException("WEATHER_DELETE_FORBIDDEN"); }
}
