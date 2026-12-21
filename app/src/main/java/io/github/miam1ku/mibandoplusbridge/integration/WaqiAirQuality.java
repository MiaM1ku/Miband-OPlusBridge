// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Measured index from the nearest World Air Quality Index (WAQI) station, with the user's own
 * token. The token ties every request to the user's WAQI account, so this source is off until a
 * token is saved, and the position is still rounded to 0.1 degree. Stations are dense in big
 * cities and sparse elsewhere: a station over 50 km away, or a reading over two hours old, is left
 * to the next source. WAQI's {@code time.v} is local clock time read as UTC, so only
 * {@code time.iso}, or {@code time.s} with {@code time.tz}, is trusted.
 */
public final class WaqiAirQuality {
    public static final String SOURCE = "waqi";
    public static final String TOKEN_PAGE = "https://aqicn.org/data-platform/token/";
    static final String HOST = "https://api.waqi.info";
    static final double MAX_DISTANCE_KM = 50;
    static final long MAX_AGE_MS = 2 * 3_600_000L;
    static final int MAX_CREDIT = 160;
    private static final String PROJECT = "World Air Quality Index Project";

    public enum TokenCheck { ACCEPTED, REJECTED, UNKNOWN }

    private WaqiAirQuality() {}

    /** Letters, digits and {@code ._-} only, so a token never needs escaping in a URL. */
    public static boolean acceptableToken(String token) {
        return token != null && token.matches("[A-Za-z0-9._-]{4,128}");
    }

    static String url(double latitude, double longitude, String token) {
        if (!acceptableToken(token) || !Double.isFinite(latitude) || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
        return String.format(Locale.ROOT, "%s/feed/geo:%.1f;%.1f/?token=%s", HOST,
                Math.round(latitude * 10) / 10.0, Math.round(longitude * 10) / 10.0, token);
    }

    /**
     * A good answer is {@code {"status":"ok","data":{"aqi":29,"time":{"iso":...},"city":{"geo":[lat,lng]},
     * "attributions":[{"name":...}]}}}. A station without a value says {@code "aqi":"-"};
     * a bad token gives {@code {"status":"error","data":"Invalid key"}}.
     */
    static AirQualityClient.Reading parse(String body, long nowMs, double latitude, double longitude) {
        if (body == null) return null;
        try {
            JSONObject root = new JSONObject(body);
            if (!"ok".equals(root.optString("status", ""))) return null;
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            Integer index = AirQualityClient.index(data.opt("aqi"));
            Long measured = measuredAt(data.optJSONObject("time"));
            if (index == null || measured == null
                    || nowMs - measured > MAX_AGE_MS || measured - nowMs > 3_600_000L) return null;
            JSONObject city = data.optJSONObject("city");
            JSONArray geo = city == null ? null : city.optJSONArray("geo");
            if (geo != null && geo.length() == 2
                    && !(distanceKm(latitude, longitude, geo.optDouble(0), geo.optDouble(1)) <= MAX_DISTANCE_KM)) {
                return null;
            }
            return new AirQualityClient.Reading(index, SOURCE, credit(data.optJSONArray("attributions")));
        } catch (Exception invalid) {
            return null;
        }
    }

    static Long measuredAt(JSONObject time) {
        if (time == null) return null;
        try {
            String iso = time.optString("iso", "");
            if (!iso.isEmpty()) return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
            String local = time.optString("s", "");
            String zone = time.optString("tz", "");
            if (!local.isEmpty() && !zone.isEmpty()) {
                return LocalDateTime.parse(local.replace(' ', 'T')).atOffset(ZoneOffset.of(zone))
                        .toInstant().toEpochMilli();
            }
        } catch (RuntimeException unreadable) {
            // Treated as an unknown time: the reading is not used.
        }
        return null;
    }

    /** The agencies behind the station, which WAQI asks users to credit along with itself. */
    static String credit(JSONArray attributions) {
        if (attributions == null) return null;
        var names = new LinkedHashSet<String>();
        for (int i = 0; i < attributions.length(); i++) {
            JSONObject one = attributions.optJSONObject(i);
            String name = one == null ? "" : one.optString("name", "")
                    .replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
            if (!name.isEmpty() && !PROJECT.equalsIgnoreCase(name)) names.add(name);
        }
        if (names.isEmpty()) return null;
        String joined = String.join("、", names);
        if (joined.length() <= MAX_CREDIT) return joined;
        int end = MAX_CREDIT - 1;
        if (Character.isHighSurrogate(joined.charAt(end - 1))) end--;
        return joined.substring(0, end) + "…";
    }

    static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public static AirQualityClient.Reading lookup(AirQualityClient client, double latitude, double longitude,
                                                  String token, LongSupplier wallClock) {
        return lookup(client, latitude, longitude, token, wallClock, false);
    }

    /** {@code fresh}: the settings just changed, so a remembered answer or failure is skipped once. */
    public static AirQualityClient.Reading lookup(AirQualityClient client, double latitude, double longitude,
                                                  String token, LongSupplier wallClock, boolean fresh) {
        return client.fetch(url(latitude, longitude, token),
                body -> parse(body, wallClock.getAsLong(), latitude, longitude), fresh);
    }

    /**
     * Checks a token before it is saved, against WAQI's own example city rather than the user's
     * position. Only a token WAQI calls invalid is refused; anything else is UNKNOWN.
     */
    public static TokenCheck check(String token, AirQualityClient.Download download) {
        if (!acceptableToken(token)) return TokenCheck.REJECTED;
        try {
            return tokenCheck(download.get(HOST + "/feed/shanghai/?token=" + token));
        } catch (IOException unreachable) {
            return TokenCheck.UNKNOWN;
        }
    }

    static TokenCheck tokenCheck(String body) {
        try {
            JSONObject root = new JSONObject(body);
            String status = root.optString("status", "");
            if ("ok".equals(status)) return TokenCheck.ACCEPTED;
            if ("error".equals(status) && "Invalid key".equals(root.optString("data", ""))) return TokenCheck.REJECTED;
        } catch (Exception unreadable) {
            // Not WAQI's JSON: the network answered with something else.
        }
        return TokenCheck.UNKNOWN;
    }
}
