// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import org.junit.Test;
import static org.junit.Assert.*;

public final class MyDevicesHookRetryTest {
    @Test public void retryDelaysBackOffAndCap() {
        assertEquals(2_000L, MyDevicesHook.refreshRetryDelayMs(0));
        assertEquals(4_000L, MyDevicesHook.refreshRetryDelayMs(1));
        assertEquals(8_000L, MyDevicesHook.refreshRetryDelayMs(2));
        assertEquals(15_000L, MyDevicesHook.refreshRetryDelayMs(3));
        assertEquals(15_000L, MyDevicesHook.refreshRetryDelayMs(7));
        assertEquals(-1L, MyDevicesHook.refreshRetryDelayMs(-1));
        assertEquals(-1L, MyDevicesHook.refreshRetryDelayMs(8));
    }
}
