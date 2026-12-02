// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.app.NotificationManager;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class BandNotificationListenerFilterTest {
    private static final String SELF = "io.github.miam1ku.mibandoplusbridge";

    @Test public void earlyPackageRejectionsSkipHealthBlockAndRankingLookup() {
        AtomicInteger healthCalls = new AtomicInteger();
        AtomicInteger rankingCalls = new AtomicInteger();

        assertEquals("self", BandNotificationListener.blockReason(
                SELF, SELF, Set.of(), () -> { healthCalls.incrementAndGet(); return null; },
                true, false, () -> { rankingCalls.incrementAndGet(); return NotificationManager.IMPORTANCE_DEFAULT; }));
        assertEquals("clock", BandNotificationListener.blockReason(
                SELF, PhoneAlarmNotice.CLOCK, Set.of(), () -> { healthCalls.incrementAndGet(); return null; },
                true, false, () -> { rankingCalls.incrementAndGet(); return NotificationManager.IMPORTANCE_DEFAULT; }));
        assertEquals("package", BandNotificationListener.blockReason(
                SELF, "com.blocked", Set.of("com.allowed"), () -> { healthCalls.incrementAndGet(); return null; },
                true, false, () -> { rankingCalls.incrementAndGet(); return NotificationManager.IMPORTANCE_DEFAULT; }));

        assertEquals(0, healthCalls.get());
        assertEquals(0, rankingCalls.get());
    }

    @Test public void healthBlockIsEvaluatedOncePerNotification() {
        AtomicInteger healthCalls = new AtomicInteger();
        AtomicInteger rankingCalls = new AtomicInteger();

        assertEquals("screen", BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return "screen"; },
                true, false,
                () -> { rankingCalls.incrementAndGet(); return NotificationManager.IMPORTANCE_DEFAULT; }));

        assertEquals(1, healthCalls.get());
        assertEquals(0, rankingCalls.get());
    }

    @Test public void visibilityRankingAndImportanceFollowExactOrderAfterSingleHealthCheck() {
        AtomicInteger healthCalls = new AtomicInteger();

        assertEquals("empty", BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return null; },
                false, false, () -> NotificationManager.IMPORTANCE_DEFAULT));
        assertEquals(1, healthCalls.get());

        assertEquals("secret", BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return null; },
                true, true, () -> NotificationManager.IMPORTANCE_DEFAULT));
        assertEquals(2, healthCalls.get());

        assertEquals("ranking", BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return null; },
                true, false, () -> null));
        assertEquals(3, healthCalls.get());

        assertEquals("importance", BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return null; },
                true, false, () -> NotificationManager.IMPORTANCE_LOW));
        assertEquals(4, healthCalls.get());
    }

    @Test public void admittedNotificationReturnsNullAfterSinglePass() {
        AtomicInteger healthCalls = new AtomicInteger();
        AtomicInteger rankingCalls = new AtomicInteger();

        assertNull(BandNotificationListener.blockReason(
                SELF, "com.allowed", Set.of("com.allowed"),
                () -> { healthCalls.incrementAndGet(); return null; },
                true, false,
                () -> { rankingCalls.incrementAndGet(); return NotificationManager.IMPORTANCE_DEFAULT; }));

        assertEquals(1, healthCalls.get());
        assertEquals(1, rankingCalls.get());
    }
}
