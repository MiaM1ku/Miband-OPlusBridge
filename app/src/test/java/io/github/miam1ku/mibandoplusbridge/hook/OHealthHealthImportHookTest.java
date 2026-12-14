// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class OHealthHealthImportHookTest {

    private static HealthRecord heart(String id, int revision) {
        return new HealthRecord(id, "dev-1", "heart_rate", 60_000L, 120_000L,
                72, null, revision, "+08:00", "continuous", false);
    }

    @Test public void acknowledgeRecordsUsesSingleAckBatchPerPage() throws Exception {
        List<HealthRecord> records = List.of(heart("r1", 1), heart("r2", 2), heart("r3", 3));
        AtomicInteger accountChecks = new AtomicInteger();
        AtomicInteger batchCalls = new AtomicInteger();
        AtomicInteger singleCalls = new AtomicInteger();

        int acked = OHealthHealthImportHook.acknowledgeRecords("acct", records, accountChecks::incrementAndGet,
                new OHealthHealthImportHook.ReceiptTransport() {
                    @Override public int ackBatch(String account, String[] recordIds, int[] revisions) {
                        batchCalls.incrementAndGet();
                        assertEquals("acct", account);
                        assertArrayEquals(new String[]{"r1", "r2", "r3"}, recordIds);
                        assertArrayEquals(new int[]{1, 2, 3}, revisions);
                        return 3;
                    }
                    @Override public int ackSingle(String account, String recordId, int revision) {
                        singleCalls.incrementAndGet();
                        return 1;
                    }
                });
        assertEquals(3, acked);
        assertEquals(1, batchCalls.get());
        assertEquals(0, singleCalls.get());
        assertEquals(1, accountChecks.get());
    }

    @Test public void acknowledgeRecordsChunksLargeListsToPageSize() throws Exception {
        List<HealthRecord> records = new ArrayList<>();
        for (int i = 0; i < HealthRecordStore.PAGE_SIZE + 5; i++) {
            records.add(heart("r-" + i, 1));
        }
        List<Integer> batchSizes = new ArrayList<>();
        int acked = OHealthHealthImportHook.acknowledgeRecords("acct", records, () -> {},
                new OHealthHealthImportHook.ReceiptTransport() {
                    @Override public int ackBatch(String account, String[] recordIds, int[] revisions) {
                        batchSizes.add(recordIds.length);
                        return recordIds.length;
                    }
                    @Override public int ackSingle(String account, String recordId, int revision) {
                        throw new AssertionError("Should not fall back");
                    }
                });
        assertEquals(HealthRecordStore.PAGE_SIZE + 5, acked);
        assertEquals(List.of(HealthRecordStore.PAGE_SIZE, 5), batchSizes);
    }

    @Test public void acknowledgeRecordsFallsBackToSingleAckOnlyOnIllegalArgumentException() throws Exception {
        List<HealthRecord> records = List.of(heart("r1", 1), heart("r2", 2));
        List<String> singleIds = new ArrayList<>();
        AtomicInteger accountChecks = new AtomicInteger();

        int acked = OHealthHealthImportHook.acknowledgeRecords("acct", records, accountChecks::incrementAndGet,
                new OHealthHealthImportHook.ReceiptTransport() {
                    @Override public int ackBatch(String account, String[] recordIds, int[] revisions) {
                        throw new IllegalArgumentException("UNSUPPORTED_HEALTH_OPERATION");
                    }
                    @Override public int ackSingle(String account, String recordId, int revision) {
                        singleIds.add(recordId + ":" + revision);
                        return 1;
                    }
                });
        assertEquals(2, acked);
        assertEquals(List.of("r1:1", "r2:2"), singleIds);
        assertEquals(3, accountChecks.get());

        // Non-IllegalArgumentException errors must propagate without falling back.
        AtomicInteger singleAfterSecurity = new AtomicInteger();
        assertThrows(SecurityException.class, () -> OHealthHealthImportHook.acknowledgeRecords(
                "acct", records, () -> {},
                new OHealthHealthImportHook.ReceiptTransport() {
                    @Override public int ackBatch(String account, String[] recordIds, int[] revisions) {
                        throw new SecurityException("HEALTH_ACCOUNT_NOT_CONFIRMED");
                    }
                    @Override public int ackSingle(String account, String recordId, int revision) {
                        singleAfterSecurity.incrementAndGet();
                        return 1;
                    }
                }));
        assertEquals(0, singleAfterSecurity.get());
    }

    @Test public void triggerSuppressesSelfAckNotificationsArrivingDuringCall() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        assertFalse(trigger.request()); // Coalesced while pending

        trigger.beginRun();
        trigger.beginSelfAck();
        assertFalse(trigger.onProviderChange(false, 100)); // URI echo during call
        assertFalse(trigger.onProviderChange(true, 101));  // RECORDS_URI echo during call
        assertFalse(trigger.endSelfAck(true, 102));
        assertFalse(trigger.finishRun(false)); // No redundant second pass
    }

    @Test public void triggerSuppressesSelfAckNotificationsArrivingAfterCallAndAfterFinish() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        trigger.beginSelfAck();
        assertFalse(trigger.endSelfAck(true, 1_000));
        // One echo arrives during rest of runScheduled, the other arrives shortly after finishRun.
        assertFalse(trigger.onProviderChange(false, 1_010));
        assertFalse(trigger.finishRun(false));
        assertFalse(trigger.onProviderChange(true, 1_020));

        // Next genuine external change immediately schedules a new run.
        assertTrue(trigger.onProviderChange(false, 1_030));
    }

    @Test public void triggerPreservesExternalChangeArrivingDuringSelfAck() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        // Both self-ack AND external enqueue fire while call("ackBatch") is in flight.
        trigger.beginSelfAck();
        assertFalse(trigger.onProviderChange(false, 1_000));
        assertFalse(trigger.onProviderChange(true, 1_000));
        assertFalse(trigger.onProviderChange(false, 1_001));
        assertFalse(trigger.onProviderChange(true, 1_001));
        assertFalse(trigger.endSelfAck(true, 1_002)); // Sets rerunRequested while running
        assertTrue(trigger.finishRun(false));         // Schedules follow-up pass!
    }

    @Test public void triggerPreservesExternalChangeWhenSelfAckRemovedNothing() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        trigger.beginSelfAck();
        assertFalse(trigger.onProviderChange(false, 2_000)); // External change while ack was in flight
        assertFalse(trigger.endSelfAck(false, 2_001));       // notified=false => expected 0 self echoes
        assertTrue(trigger.finishRun(false));                // External change is NOT lost
    }

    @Test public void triggerSchedulesSingleFollowUpForExternalChangesDuringRun() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        assertFalse(trigger.onProviderChange(false, 500));
        assertFalse(trigger.onProviderChange(true, 501));
        assertFalse(trigger.request());
        assertTrue(trigger.finishRun(false));
        assertFalse(trigger.request()); // Already scheduled for follow-up
    }

    @Test public void triggerExpiresUnconsumedSelfSuppressionWindow() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        trigger.beginSelfAck();
        assertFalse(trigger.endSelfAck(true, 1_000)); // Expects echoes until 6_000
        assertFalse(trigger.finishRun(false));

        // After SUPPRESS_WINDOW_MS passes, external notification is never swallowed.
        assertTrue(trigger.onProviderChange(false, 1_000 + OHealthHealthImportHook.ImportTrigger.SUPPRESS_WINDOW_MS + 1));
    }

    @Test public void triggerDoesNotDoubleScheduleWhenRetryAlreadyPosted() {
        var trigger = new OHealthHealthImportHook.ImportTrigger();
        assertTrue(trigger.request());
        trigger.beginRun();

        assertFalse(trigger.onProviderChange(false, 500));
        assertFalse(trigger.finishRun(true)); // Retry is already delayed on worker
        assertFalse(trigger.request());       // Stays scheduled until retry runs
    }

    @Test public void systemicHostFailureClassifiesEngineErrorsButNotDayMismatches() {
        assertTrue(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("IMPORT_INSERT_UNCONFIRMED")));
        assertTrue(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("IMPORT_INSERT_FAILED_101001")));
        assertTrue(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("IMPORT_READ_FAILED_100015")));
        assertTrue(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("HEALTH_DELETE_FAILED_100005")));
        assertTrue(OHealthHealthImportHook.systemicHostFailure(
                new java.lang.reflect.InvocationTargetException(
                        new IllegalStateException("IMPORT_INSERT_FAILED_100001"))));

        assertFalse(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("SLEEP_SEGMENT_UNCONFIRMED rows=10 want=12")));
        assertFalse(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("SLEEP_STAT_UNCONFIRMED_0")));
        assertFalse(OHealthHealthImportHook.systemicHostFailure(
                new IllegalStateException("STEP_STAT_UNCONFIRMED")));
        assertFalse(OHealthHealthImportHook.systemicHostFailure(null));
    }

    @Test public void failureBackoffEscalatesRepeatedFailuresAndCapsTransientSpins() {
        // Non-transient failures back off exponentially from 60s up to 15m.
        assertEquals(60_000L, OHealthHealthImportHook.failureBackoffMs(false, 1));
        assertEquals(120_000L, OHealthHealthImportHook.failureBackoffMs(false, 2));
        assertEquals(240_000L, OHealthHealthImportHook.failureBackoffMs(false, 3));
        assertEquals(480_000L, OHealthHealthImportHook.failureBackoffMs(false, 4));
        assertEquals(900_000L, OHealthHealthImportHook.failureBackoffMs(false, 5));
        assertEquals(900_000L, OHealthHealthImportHook.failureBackoffMs(false, 20));

        // Transient bind failures retry at 2s during startup, then escalate if stuck (e.g. low storage 100015).
        for (int attempt = 1; attempt <= OHealthHealthImportHook.MAX_TRANSIENT_FAST_RETRIES; attempt++) {
            assertEquals(2_000L, OHealthHealthImportHook.failureBackoffMs(true, attempt));
        }
        assertEquals(60_000L, OHealthHealthImportHook.failureBackoffMs(
                true, OHealthHealthImportHook.MAX_TRANSIENT_FAST_RETRIES + 1));
        assertEquals(120_000L, OHealthHealthImportHook.failureBackoffMs(
                true, OHealthHealthImportHook.MAX_TRANSIENT_FAST_RETRIES + 2));
        assertEquals(900_000L, OHealthHealthImportHook.failureBackoffMs(
                true, OHealthHealthImportHook.MAX_TRANSIENT_FAST_RETRIES + 8));

        assertTrue(OHealthHealthImportHook.transientImport(
                new IllegalStateException("IMPORT_INSERT_FAILED_100015")));
        assertFalse(OHealthHealthImportHook.transientImport(
                new IllegalStateException("IMPORT_INSERT_FAILED_101001")));
    }
}
