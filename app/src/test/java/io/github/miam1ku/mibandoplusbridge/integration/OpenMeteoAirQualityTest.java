// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class OpenMeteoAirQualityTest {
    static final String ANSWER = "{\"latitude\":31.2,\"longitude\":121.4,"
            + "\"current_units\":{\"time\":\"iso8601\",\"interval\":\"seconds\",\"us_aqi\":\"USAQI\"},"
            + "\"current\":{\"time\":\"2026-12-20T05:00\",\"interval\":900,\"us_aqi\":42}}";

    @Test public void onlyARoundedPositionLeavesThePhone() {
        assertEquals("https://air-quality-api.open-meteo.com/v1/air-quality"
                + "?latitude=31.2&longitude=121.5&current=us_aqi", OpenMeteoAirQuality.url(31.234567, 121.476543));
        assertEquals("https://air-quality-api.open-meteo.com/v1/air-quality"
                + "?latitude=-33.9&longitude=-70.7&current=us_aqi", OpenMeteoAirQuality.url(-33.8749, -70.6693));
        assertNull(OpenMeteoAirQuality.url(Double.NaN, 0));
        assertNull(OpenMeteoAirQuality.url(91, 0));
        assertNull(OpenMeteoAirQuality.url(0, 180.5));
    }

    @Test public void readsTheCurrentUsIndex() {
        var reading = OpenMeteoAirQuality.parse(ANSWER);
        assertEquals(42, reading.index());
        assertEquals("open-meteo", reading.source());
        assertNull(reading.credit());
        assertEquals(43, OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":42.6}}").index());
        assertEquals(500, OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":612}}").index());
        assertEquals(0, OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":0}}").index());
    }

    @Test public void anythingElseIsNoValue() {
        assertNull(OpenMeteoAirQuality.parse(null));
        assertNull(OpenMeteoAirQuality.parse(""));
        assertNull(OpenMeteoAirQuality.parse("<html>busy</html>"));
        assertNull(OpenMeteoAirQuality.parse("{\"error\":true,\"reason\":\"Latitude must be in range\"}"));
        assertNull(OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":null}}"));
        assertNull(OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":\"-\"}}"));
        assertNull(OpenMeteoAirQuality.parse("{\"current\":{\"us_aqi\":-1}}"));
        assertNull(OpenMeteoAirQuality.parse("{\"current\":{}}"));
        assertNull(OpenMeteoAirQuality.parse("{\"hourly\":{\"us_aqi\":[42]}}"));
    }
}
