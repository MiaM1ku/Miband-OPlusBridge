// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.lang.reflect.Method;
import java.util.List;
import org.junit.Test;

/** MyDevices 17.25.30 opens a device through the card plugin of its package; the bridge borrows Health's. */
public final class MyDevicesCardLookupTest {
    interface Provider {}

    static final class Lookup {
        static Provider a(Lookup self, String type, String pkg) { return self.b(type, pkg); }
        Provider b(String type, String pkg) { return null; }
        String c(String type, String pkg) { return type + pkg; }
        Provider d(String type) { return null; }
    }

    @Test public void onlyTheTypeAndPackageLookupIsPicked() {
        List<Method> found = MyDevicesHook.cardLookups(Lookup.class, Provider.class);
        assertEquals(1, found.size());
        assertEquals("b", found.get(0).getName());
    }

    @Test public void bridgePackageBecomesHealth() {
        Object[] band = {"wristband", "io.github.miam1ku.mibandoplusbridge"};
        MyDevicesHook.healthPlugin(band);
        assertArrayEquals(new Object[] {"wristband", "com.heytap.health"}, band);
    }

    @Test public void otherPackagesAreUntouched() {
        Object[] earbuds = {"bt-airpods", "com.heytap.mydevices"};
        MyDevicesHook.healthPlugin(earbuds);
        assertArrayEquals(new Object[] {"bt-airpods", "com.heytap.mydevices"}, earbuds);
    }
}
