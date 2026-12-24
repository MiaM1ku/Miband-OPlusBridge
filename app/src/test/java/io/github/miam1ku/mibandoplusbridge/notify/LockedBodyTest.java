// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class LockedBodyTest {
    @Test public void titleAndBodyPassUntouchedUnlessHidden() {
        assertEquals("sender", LockedBody.title("sender", false));
        assertEquals("text", LockedBody.body("text", false));
        assertEquals("", LockedBody.title(null, false));
        assertEquals("", LockedBody.body(null, false));
    }

    @Test public void everyHiddenPostReadsTheSame() {
        for (String value : new String[]{"text", "", null}) {
            assertEquals(LockedBody.HIDDEN_TITLE, LockedBody.title(value, true));
            assertEquals(LockedBody.HIDDEN, LockedBody.body(value, true));
        }
    }
}
