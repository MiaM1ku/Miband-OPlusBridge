// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class LockedBodyTest {
    @Test public void onlyAnExistingTextIsReplaced() {
        assertEquals("text", LockedBody.shown("text", false));
        assertEquals(LockedBody.HIDDEN, LockedBody.shown("text", true));
        assertEquals("", LockedBody.shown("", true));
        assertEquals("", LockedBody.shown(null, true));
        assertEquals("", LockedBody.shown(null, false));
    }
}
