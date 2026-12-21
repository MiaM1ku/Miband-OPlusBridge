// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.util.Locale;
import org.json.JSONObject;

/**
 * Modelled US AQI from Open-Meteo: anonymous, no key, any place on earth. Open-Meteo only receives
 * the position rounded to 0.1 degree (about 11 km); the CAMS global forecast behind it is
 * 0.4 degree anyway. Data: Open-Meteo.com, CC BY 4.0, from Copernicus CAMS.
 */
public final class OpenMeteoAirQuality {
    public static final String SOURCE = "open-meteo";
    static final String ENDPOINT = "https://air-quality-api.open-meteo.com/v1/air-quality";

    private OpenMeteoAirQuality() {}

    static String url(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
        return String.format(Locale.ROOT, "%s?latitude=%.1f&longitude=%.1f&current=us_aqi",
                ENDPOINT, Math.round(latitude * 10) / 10.0, Math.round(longitude * 10) / 10.0);
    }

    /** Reads {@code current.us_aqi}. Open-Meteo reports a failure as {@code {"error":true,"reason":...}}. */
    static AirQualityClient.Reading parse(String body) {
        if (body == null) return null;
        try {
            JSONObject root = new JSONObject(body);
            if (root.optBoolean("error", false)) return null;
            JSONObject current = root.optJSONObject("current");
            Integer index = current == null ? null : AirQualityClient.index(current.opt("us_aqi"));
            return index == null ? null : new AirQualityClient.Reading(index, SOURCE, null);
        } catch (Exception invalid) {
            return null;
        }
    }

    /** The lookup itself: {@code url} then {@code parse}, through the shared client's memory. */
    public static AirQualityClient.Reading lookup(AirQualityClient client, double latitude, double longitude) {
        return lookup(client, latitude, longitude, false);
    }

    /** {@code fresh}: the settings just changed, so a remembered answer or failure is skipped once. */
    public static AirQualityClient.Reading lookup(AirQualityClient client, double latitude, double longitude,
                                                  boolean fresh) {
        return client.fetch(url(latitude, longitude), OpenMeteoAirQuality::parse, fresh);
    }
}
