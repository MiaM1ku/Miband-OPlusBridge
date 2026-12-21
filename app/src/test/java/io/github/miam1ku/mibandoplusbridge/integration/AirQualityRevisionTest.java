// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public final class AirQualityRevisionTest {
    private static JSONObject snapshot(String json) throws Exception { return new JSONObject(json); }

    @Test public void ohealthsOwnIndexFitsAnySettings() throws Exception {
        JSONObject own = snapshot("{\"aqi\":35}");
        assertTrue(AirQualityRevision.fromOHealth(own));
        assertEquals(7, AirQualityRevision.stored(own, 5, 7));
        assertFalse(AirQualityRevision.followUp(own, 5, 7));
        assertFalse(AirQualityRevision.stale("{\"aqi\":35}", 5, 7));
    }

    @Test public void aChangeDuringARequestAsksOnceMore() throws Exception {
        JSONObject filled = snapshot("{\"aqi\":61,\"aqiSource\":\"waqi\"}");
        JSONObject empty = snapshot("{}");
        assertEquals(5, AirQualityRevision.stored(filled, 5, 7));
        assertTrue(AirQualityRevision.followUp(filled, 5, 7));
        assertTrue(AirQualityRevision.followUp(empty, 5, 7));
        assertTrue(AirQualityRevision.followUp(null, 5, 7));
        assertFalse(AirQualityRevision.followUp(filled, 7, 7));
        assertFalse(AirQualityRevision.followUp(null, 7, 7));
    }

    @Test public void lookupsSkipMemoryUntilTheNewSettingsAreStored() {
        assertTrue(AirQualityRevision.fresh(5, 7));
        assertFalse(AirQualityRevision.fresh(7, 7));
        // Installs from before this field have neither number: nothing to catch up.
        assertFalse(AirQualityRevision.fresh(0, 0));
    }

    @Test public void staleOnlyForASnapshotFromEarlierSettings() {
        assertTrue(AirQualityRevision.stale("{\"aqi\":42,\"aqiSource\":\"open-meteo\"}", 5, 7));
        assertTrue(AirQualityRevision.stale("{}", 5, 7));
        assertFalse(AirQualityRevision.stale("{\"aqi\":42,\"aqiSource\":\"open-meteo\"}", 7, 7));
        assertFalse(AirQualityRevision.stale("", 5, 7));
        assertFalse(AirQualityRevision.stale(null, 5, 7));
        assertFalse(AirQualityRevision.stale("not json", 5, 7));
    }
}
