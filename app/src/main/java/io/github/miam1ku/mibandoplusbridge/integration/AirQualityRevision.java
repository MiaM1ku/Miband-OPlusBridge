// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import org.json.JSONObject;

/**
 * Which air quality settings a weather snapshot was built with. Each change to the WAQI token or
 * the Open-Meteo switch raises a revision number in the bridge. OHealth reads the settings when it
 * picks up a request, so the request remembers that revision and the stored snapshot keeps it.
 * A change made while a request is out is then caught up by one more request when it ends, instead
 * of being folded into the answer that was already on its way.
 */
public final class AirQualityRevision {
    private AirQualityRevision() {}

    /** OHealth's own index, wherever its weather has one: the air quality settings play no part in it. */
    public static boolean fromOHealth(JSONObject snapshot) {
        return snapshot != null && snapshot.has("aqi") && !snapshot.has("aqiSource");
    }

    /** The revision a newly stored snapshot stands for. OHealth's own index fits every revision. */
    public static int stored(JSONObject snapshot, int picked, int current) {
        return fromOHealth(snapshot) ? current : picked;
    }

    /**
     * After the answer (a snapshot) or a failure (null) for a request that OHealth read with
     * {@code picked}: true when the settings changed in the meantime, so one more request follows.
     */
    public static boolean followUp(JSONObject snapshot, int picked, int current) {
        return picked != current && !fromOHealth(snapshot);
    }

    /** Until a snapshot is built with the current settings, lookups skip the remembered answers. */
    public static boolean fresh(int storedRevision, int current) {
        return storedRevision != current;
    }

    /** True when the stored snapshot's air quality came from earlier settings. */
    public static boolean stale(String snapshotJson, int storedRevision, int current) {
        if (snapshotJson == null || snapshotJson.isBlank() || storedRevision == current) return false;
        try {
            return !fromOHealth(new JSONObject(snapshotJson));
        } catch (Exception unreadable) {
            return false;
        }
    }
}
