// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.io.IOException;
import java.time.OffsetDateTime;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class WaqiAirQualityTest {
    private static final long NOW = OffsetDateTime.parse("2026-12-20T15:20:00+08:00").toInstant().toEpochMilli();

    /** Shape of a geo feed answer, as WAQI's own clients record it. */
    private static String station(String aqi, String time, double lat, double lon) {
        return "{\"status\":\"ok\",\"data\":{\"aqi\":" + aqi + ",\"idx\":1437,"
                + "\"attributions\":[{\"url\":\"https://example.org/\",\"name\":\" City  Environmental\\nMonitoring Centre \"},"
                + "{\"url\":\"https://waqi.info/\",\"name\":\"World Air Quality Index Project\"}],"
                + "\"city\":{\"geo\":[" + lat + "," + lon + "],\"name\":\"Station\",\"url\":\"https://aqicn.org/city/x\"},"
                + "\"dominentpol\":\"pm25\",\"iaqi\":{\"pm25\":{\"v\":" + aqi + "}},"
                + "\"time\":" + time + "}}";
    }

    private static final String FRESH = "{\"s\":\"2026-12-20 15:00:00\",\"tz\":\"+08:00\",\"v\":1797778800,"
            + "\"iso\":\"2026-12-20T15:00:00+08:00\"}";

    @Test public void tokenAndRoundedPositionMakeTheAddress() {
        assertEquals("https://api.waqi.info/feed/geo:31.2;121.5/?token=abc123def",
                WaqiAirQuality.url(31.234, 121.476, "abc123def"));
        assertNull(WaqiAirQuality.url(31.2, 121.4, "bad token"));
        assertNull(WaqiAirQuality.url(31.2, 121.4, "abc&x=1"));
        assertNull(WaqiAirQuality.url(31.2, 121.4, null));
        assertNull(WaqiAirQuality.url(Double.NaN, 121.4, "abc123def"));
        assertTrue(WaqiAirQuality.acceptableToken("0123456789abcdef0123456789abcdef01234567"));
        assertFalse(WaqiAirQuality.acceptableToken("abc"));
    }

    @Test public void aFreshNearbyStationGivesItsIndexAndCredit() {
        var reading = WaqiAirQuality.parse(station("57", FRESH, 31.23, 121.47), NOW, 31.2, 121.5);
        assertEquals(57, reading.index());
        assertEquals("waqi", reading.source());
        assertEquals("City Environmental Monitoring Centre", reading.credit());
        assertEquals(57, WaqiAirQuality.parse(station("\"57\"", FRESH, 31.23, 121.47), NOW, 31.2, 121.5).index());
    }

    @Test public void stationTimeComesFromIsoOrLocalTimeWithZone() throws Exception {
        assertEquals(Long.valueOf(NOW - 20 * 60_000L), WaqiAirQuality.measuredAt(new org.json.JSONObject(FRESH)));
        assertEquals(Long.valueOf(NOW - 20 * 60_000L), WaqiAirQuality.measuredAt(
                new org.json.JSONObject("{\"s\":\"2026-12-20 15:00:00\",\"tz\":\"+08:00\",\"v\":1797778800}")));
        assertEquals(Long.valueOf(OffsetDateTime.parse("2026-12-20T07:00:00Z").toInstant().toEpochMilli()),
                WaqiAirQuality.measuredAt(new org.json.JSONObject("{\"iso\":\"2026-12-20T07:00:00Z\"}")));
        // v alone is local clock time read as UTC, so it is not trusted.
        assertNull(WaqiAirQuality.measuredAt(new org.json.JSONObject("{\"tz\":\"+03:00\",\"v\":1797778800}")));
    }

    @Test public void missingOldDistantOrRefusedReadingsAreLeftToTheNextSource() {
        assertNull(WaqiAirQuality.parse(station("\"-\"", FRESH, 31.23, 121.47), NOW, 31.2, 121.5));
        String old = "{\"iso\":\"2026-12-20T13:10:00+08:00\"}";
        assertNull(WaqiAirQuality.parse(station("57", old, 31.23, 121.47), NOW, 31.2, 121.5));
        String noTime = "{\"tz\":\"+08:00\",\"v\":0}";
        assertNull(WaqiAirQuality.parse(station("57", noTime, 31.23, 121.47), NOW, 31.2, 121.5));
        assertNull(WaqiAirQuality.parse(station("57", FRESH, 32.0, 121.5), NOW, 31.2, 121.5));
        assertEquals(57, WaqiAirQuality.parse(station("57", FRESH, 31.6, 121.5), NOW, 31.2, 121.5).index());
        assertNull(WaqiAirQuality.parse("{\"status\":\"error\",\"data\":\"Invalid key\"}", NOW, 31.2, 121.5));
        assertNull(WaqiAirQuality.parse("{\"status\":\"error\",\"data\":\"Over quota\"}", NOW, 31.2, 121.5));
        assertNull(WaqiAirQuality.parse("<html></html>", NOW, 31.2, 121.5));
        assertNull(WaqiAirQuality.parse(null, NOW, 31.2, 121.5));
    }

    @Test public void creditDropsWaqiItselfAndStaysShort() throws Exception {
        var names = new org.json.JSONArray();
        for (int i = 0; i < 20; i++) names.put(new org.json.JSONObject().put("name", "Agency number " + i));
        names.put(new org.json.JSONObject().put("name", "World Air Quality Index Project"));
        String credit = WaqiAirQuality.credit(names);
        assertTrue(credit.length() <= WaqiAirQuality.MAX_CREDIT);
        assertTrue(credit.endsWith("…"));
        assertFalse(credit.contains("World Air Quality"));
        assertNull(WaqiAirQuality.credit(new org.json.JSONArray().put(
                new org.json.JSONObject().put("name", "World Air Quality Index Project"))));
        assertNull(WaqiAirQuality.credit(null));
    }

    @Test public void onlyATokenWaqiRefusesIsTurnedAway() {
        assertEquals(WaqiAirQuality.TokenCheck.ACCEPTED, WaqiAirQuality.check("abcd1234", url -> {
            assertEquals("https://api.waqi.info/feed/shanghai/?token=abcd1234", url);
            return station("57", FRESH, 31.23, 121.47);
        }));
        assertEquals(WaqiAirQuality.TokenCheck.REJECTED,
                WaqiAirQuality.check("abcd1234", url -> "{\"status\":\"error\",\"data\":\"Invalid key\"}"));
        assertEquals(WaqiAirQuality.TokenCheck.UNKNOWN,
                WaqiAirQuality.check("abcd1234", url -> "{\"status\":\"error\",\"data\":\"Over quota\"}"));
        assertEquals(WaqiAirQuality.TokenCheck.UNKNOWN, WaqiAirQuality.check("abcd1234", url -> {
            throw new IOException("offline");
        }));
        assertEquals(WaqiAirQuality.TokenCheck.REJECTED, WaqiAirQuality.check("a b", url -> "{}"));
    }
}
