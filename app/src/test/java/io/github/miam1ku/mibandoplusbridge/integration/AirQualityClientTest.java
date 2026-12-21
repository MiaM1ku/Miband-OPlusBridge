// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class AirQualityClientTest {
    @Test public void aValueIsReusedForAnHourAndAFailureForTenMinutes() {
        AtomicLong now = new AtomicLong(5_000);
        List<String> asked = new ArrayList<>();
        String[] answer = {OpenMeteoAirQualityTest.ANSWER};
        var client = new AirQualityClient(url -> {
            asked.add(url);
            if (answer[0] == null) throw new IOException("offline");
            return answer[0];
        }, now::get);

        assertEquals(42, OpenMeteoAirQuality.lookup(client, 31.21, 121.44).index());
        now.addAndGet(AirQualityClient.FRESH_MS - 1);
        assertEquals(42, OpenMeteoAirQuality.lookup(client, 31.24, 121.41).index());
        assertEquals(1, asked.size());

        now.addAndGet(1);
        answer[0] = null;
        assertNull(OpenMeteoAirQuality.lookup(client, 31.21, 121.44));
        assertEquals(2, asked.size());
        now.addAndGet(AirQualityClient.RETRY_MS - 1);
        assertNull(OpenMeteoAirQuality.lookup(client, 31.21, 121.44));
        assertEquals(2, asked.size());

        now.addAndGet(1);
        answer[0] = "{\"current\":{\"us_aqi\":77}}";
        assertEquals(77, OpenMeteoAirQuality.lookup(client, 31.21, 121.44).index());
        assertEquals(3, asked.size());

        assertEquals(77, OpenMeteoAirQuality.lookup(client, 39.9, 116.4).index());
        assertEquals(4, asked.size());
        assertTrue(asked.get(3).contains("latitude=39.9&longitude=116.4"));
    }

    @Test public void aFreshLookupAsksAgainAndRefillsTheMemory() {
        AtomicLong now = new AtomicLong(5_000);
        List<String> asked = new ArrayList<>();
        String[] answer = {null};
        var client = new AirQualityClient(url -> {
            asked.add(url);
            if (answer[0] == null) throw new IOException("offline");
            return answer[0];
        }, now::get);

        assertNull(OpenMeteoAirQuality.lookup(client, 31.21, 121.44));
        answer[0] = OpenMeteoAirQualityTest.ANSWER;
        assertNull(OpenMeteoAirQuality.lookup(client, 31.21, 121.44));
        assertEquals(1, asked.size());

        assertEquals(42, OpenMeteoAirQuality.lookup(client, 31.21, 121.44, true).index());
        assertEquals(2, asked.size());
        assertEquals(42, OpenMeteoAirQuality.lookup(client, 31.21, 121.44).index());
        assertEquals(2, asked.size());

        answer[0] = "{\"status\":\"error\",\"data\":\"Invalid key\"}";
        assertNull(WaqiAirQuality.lookup(client, 31.2, 121.4, "abcd1234", () -> 0L, true));
        assertNull(WaqiAirQuality.lookup(client, 31.2, 121.4, "abcd1234", () -> 0L, true));
        assertEquals(4, asked.size());
    }

    @Test public void eachServiceIsRememberedSeparately() {
        List<String> asked = new ArrayList<>();
        var client = new AirQualityClient(url -> {
            asked.add(url);
            return url.contains("waqi") ? "{\"status\":\"error\",\"data\":\"Invalid key\"}" : OpenMeteoAirQualityTest.ANSWER;
        }, () -> 1_000L);
        assertNull(WaqiAirQuality.lookup(client, 31.2, 121.4, "abcd1234", () -> 0L));
        assertEquals(42, OpenMeteoAirQuality.lookup(client, 31.2, 121.4).index());
        assertNull(WaqiAirQuality.lookup(client, 31.2, 121.4, "abcd1234", () -> 0L));
        assertEquals(2, asked.size());
    }

    @Test public void indexAcceptsNumbersAndNumericText() {
        assertEquals(Integer.valueOf(29), AirQualityClient.index(29));
        assertEquals(Integer.valueOf(30), AirQualityClient.index(29.5));
        assertEquals(Integer.valueOf(29), AirQualityClient.index("29"));
        assertEquals(Integer.valueOf(500), AirQualityClient.index(999));
        assertNull(AirQualityClient.index("-"));
        assertNull(AirQualityClient.index(""));
        assertNull(AirQualityClient.index(-3));
        assertNull(AirQualityClient.index(Double.NaN));
        assertNull(AirQualityClient.index(null));
    }
}
