// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class HostIdentityTest {
    @After public void tearDown() {
        HostIdentity.clearCacheForTest();
    }

    @Test public void rejectsNullInputsGracefully() {
        Context nullPmContext = new ContextWrapper(null) {
            @Override public PackageManager getPackageManager() { return null; }
        };
        assertFalse(HostIdentity.uidHas(null, 10001, HostIdentity.HEALTH_PACKAGE));
        assertFalse(HostIdentity.uidHas(nullPmContext, 10001, null));
        assertFalse(HostIdentity.uidHas(nullPmContext, 10001, HostIdentity.HEALTH_PACKAGE));
    }

    @Test public void cachesPackagesPerUidForPositiveAndNegativeLookups() {
        Object scope = new Object();
        AtomicInteger calls = new AtomicInteger();

        assertFalse(HostIdentity.uidHasCached(scope, 10001, HostIdentity.DEVICES_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.HEALTH_PACKAGE};
        }));
        assertTrue(HostIdentity.uidHasCached(scope, 10001, HostIdentity.HEALTH_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.HEALTH_PACKAGE};
        }));
        assertEquals(1, calls.get());

        // Unknown UID returning null is also cached to avoid repeated IPCs.
        assertFalse(HostIdentity.uidHasCached(scope, 10999, HostIdentity.HEALTH_PACKAGE, uid -> {
            calls.incrementAndGet();
            return null;
        }));
        assertFalse(HostIdentity.uidHasCached(scope, 10999, HostIdentity.DEVICES_PACKAGE, uid -> {
            calls.incrementAndGet();
            return null;
        }));
        assertEquals(2, calls.get());
    }

    @Test public void expiresCachedEntryAfterTtl() {
        AtomicLong now = new AtomicLong(10_000L);
        HostIdentity.setClockForTest(now::get);
        Object scope = new Object();
        AtomicInteger calls = new AtomicInteger();

        assertTrue(HostIdentity.uidHasCached(scope, 10001, HostIdentity.HEALTH_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.HEALTH_PACKAGE};
        }));
        assertEquals(1, calls.get());

        now.set(10_000L + HostIdentity.UID_CACHE_TTL_MS - 1);
        assertTrue(HostIdentity.uidHasCached(scope, 10001, HostIdentity.HEALTH_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.DEVICES_PACKAGE};
        }));
        assertEquals(1, calls.get());

        now.set(10_000L + HostIdentity.UID_CACHE_TTL_MS);
        assertFalse(HostIdentity.uidHasCached(scope, 10001, HostIdentity.HEALTH_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.DEVICES_PACKAGE};
        }));
        assertTrue(HostIdentity.uidHasCached(scope, 10001, HostIdentity.DEVICES_PACKAGE, uid -> {
            calls.incrementAndGet();
            return new String[] {HostIdentity.DEVICES_PACKAGE};
        }));
        assertEquals(2, calls.get());
    }

    @Test public void boundsCacheEntriesAndIsolatesScopes() {
        Object scopeA = new Object();
        Object scopeB = new Object();
        AtomicInteger calls = new AtomicInteger();

        for (int uid = 0; uid < HostIdentity.UID_CACHE_MAX_ENTRIES + 5; uid++) {
            final int current = uid;
            assertTrue(HostIdentity.uidHasCached(scopeA, current, "pkg." + current, ignored -> {
                calls.incrementAndGet();
                return new String[] {"pkg." + current};
            }));
        }
        int afterFill = calls.get();
        assertEquals(HostIdentity.UID_CACHE_MAX_ENTRIES + 5, afterFill);

        // Oldest UID (0) was evicted by LRU bound.
        assertTrue(HostIdentity.uidHasCached(scopeA, 0, "pkg.0", ignored -> {
            calls.incrementAndGet();
            return new String[] {"pkg.0"};
        }));
        assertEquals(afterFill + 1, calls.get());

        // Most recent UID is still cached in scopeA, but isolated from scopeB.
        int latestUid = HostIdentity.UID_CACHE_MAX_ENTRIES + 4;
        assertTrue(HostIdentity.uidHasCached(scopeA, latestUid, "pkg." + latestUid, ignored -> {
            calls.incrementAndGet();
            return new String[] {"pkg." + latestUid};
        }));
        assertEquals(afterFill + 1, calls.get());

        assertFalse(HostIdentity.uidHasCached(scopeB, latestUid, "pkg." + latestUid, ignored -> {
            calls.incrementAndGet();
            return new String[] {"other.pkg"};
        }));
        assertEquals(afterFill + 2, calls.get());
    }
}
