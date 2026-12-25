// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The forward log says where a late post waited: before this process, or inside it. */
public final class NotificationLagTest {
    @Test public void splitsArrivalFromTotal() {
        assertEquals("12/40", OHealthDeviceHook.lag(1_000L, 1_012L, 1_040L));
    }

    @Test public void arrivalOfAnotherPostIsNotUsed() {
        assertEquals("?/40", OHealthDeviceHook.lag(1_000L, 900L, 1_040L));
        assertEquals("?/40", OHealthDeviceHook.lag(1_000L, 2_000L, 1_040L));
    }

    @Test public void missingPostTimeIsUnknown() {
        assertEquals("unknown", OHealthDeviceHook.lag(0L, 5L, 10L));
        assertEquals("unknown", OHealthDeviceHook.lag(20L, 5L, 10L));
    }
}
