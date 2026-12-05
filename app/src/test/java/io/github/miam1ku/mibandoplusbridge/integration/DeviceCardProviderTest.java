// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import org.junit.Test;
import static org.junit.Assert.*;

public final class DeviceCardProviderTest {
    @Test public void yieldOnlyAppliesToMatchingNonNegativeBootCount() {
        assertTrue(DeviceCardProvider.SpaceYield.shouldYield(true, 12, 12));
        assertFalse(DeviceCardProvider.SpaceYield.shouldYield(false, 12, 12));
        assertFalse(DeviceCardProvider.SpaceYield.shouldYield(true, 11, 12));
        assertFalse(DeviceCardProvider.SpaceYield.shouldYield(true, -1, 12));
        assertFalse(DeviceCardProvider.SpaceYield.shouldYield(true, -1, -1));
    }
}
