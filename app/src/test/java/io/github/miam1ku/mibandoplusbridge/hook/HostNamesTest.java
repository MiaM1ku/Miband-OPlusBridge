// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Set;
import org.junit.Test;

/** One name table per shrunk OPPO Health build, chosen by the device manager facade. */
public final class HostNamesTest {
    @Test public void facadeWithManagerApiSelectsTheBuild() {
        assertEquals("6.13.3", HostNames.detect((type, field) ->
                type.equals("np.k") && field.equals("managerApi")).build);
        assertEquals("6.11.7", HostNames.detect((type, field) ->
                type.equals("et.n") && field.equals("managerApi")).build);
    }

    @Test public void leftoverShortNamesDoNotSelectTheOldTable() {
        // 6.13.3 still ships classes called lq.e, dr.c and nt.a, but et.n is gone.
        Set<String> present = Set.of("lq.e", "dr.c", "nt.a", "kd.a", "np.k");
        assertEquals("6.13.3", HostNames.detect((type, field) ->
                present.contains(type) && (!type.equals("np.k") || field.equals("managerApi"))).build);
    }

    @Test public void unknownBuildKeepsThePreviousTable() {
        assertEquals("6.11.7", HostNames.detect((type, field) -> false).build);
    }

    @Test public void everyNameIsSetInBothTables() throws Exception {
        for (HostNames names : new HostNames[] {HostNames.v6117(), HostNames.v6133()}) {
            for (Field field : HostNames.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) continue;
                Object value = field.get(names);
                assertNotNull(names.build + "." + field.getName(), value);
                if (value instanceof String text) assertTrue(field.getName(), !text.isBlank());
                if (value instanceof String[] texts) assertTrue(field.getName(), texts.length > 0);
            }
        }
    }

    @Test public void selectionResetIsNotTheOldLetterOn6133() {
        // L() still exists on the 6.13.3 controller and does something else.
        assertEquals("L", HostNames.v6117().resetSelection);
        assertNotEquals("L", HostNames.v6133().resetSelection);
    }
}
