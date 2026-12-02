// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import android.net.Uri;
import android.os.Bundle;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.StepAggregateAuditStore.Request;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class HealthQueueProviderTest {
    private static final Set<String> BATCH_KEYS = Set.of("account", "recordIds", "revisions");

    private static Request request(String account, String device, String nativeDevice, LocalDate day) {
        int date = day.getYear() * 10_000 + day.getMonthValue() * 100 + day.getDayOfMonth();
        long startMs = day.atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        return new Request(account, device, nativeDevice, date, startMs, "Asia/Shanghai", 500, 1);
    }

    @Test public void queryIsNotSynchronizedWhileCallRemainsSynchronized() throws Exception {
        Method query = HealthQueueProvider.class.getMethod(
                "query", Uri.class, String[].class, String.class, String[].class, String.class);
        Method call = HealthQueueProvider.class.getMethod(
                "call", String.class, String.class, Bundle.class);
        assertFalse("query() must allow concurrent WAL readers", Modifier.isSynchronized(query.getModifiers()));
        assertTrue("call() keeps mutation serialization", Modifier.isSynchronized(call.getModifiers()));
    }

    @Test public void ackBatchRejectsSelfCallerAndMalformedPayloads() {
        AtomicInteger storeCalls = new AtomicInteger();
        AtomicInteger notifyCalls = new AtomicInteger();
        HealthQueueProvider.Operations.BatchAckStore store = (a, ids, revs) -> {
            storeCalls.incrementAndGet();
            return ids.length;
        };

        SecurityException selfError = assertThrows(SecurityException.class, () ->
                HealthQueueProvider.Operations.handleAckBatch(true, BATCH_KEYS, "acc",
                        new String[]{"r1"}, new int[]{1}, store, notifyCalls::incrementAndGet));
        assertEquals("OHEALTH_CALLER_REQUIRED", selfError.getMessage());

        for (Set<String> badKeys : List.of(
                Set.of("account", "recordIds"),
                Set.of("account", "recordIds", "revisions", "extra"))) {
            IllegalArgumentException keyError = assertThrows(IllegalArgumentException.class, () ->
                    HealthQueueProvider.Operations.handleAckBatch(false, badKeys, "acc",
                            new String[]{"r1"}, new int[]{1}, store, notifyCalls::incrementAndGet));
            assertEquals("HEALTH_RECEIPT_REQUIRED", keyError.getMessage());
        }
        IllegalArgumentException nullKeysError = assertThrows(IllegalArgumentException.class, () ->
                HealthQueueProvider.Operations.handleAckBatch(false, null, "acc",
                        new String[]{"r1"}, new int[]{1}, store, notifyCalls::incrementAndGet));
        assertEquals("HEALTH_RECEIPT_REQUIRED", nullKeysError.getMessage());

        String[] overLimitIds = new String[HealthRecordStore.PAGE_SIZE + 1];
        int[] overLimitRevs = new int[HealthRecordStore.PAGE_SIZE + 1];
        Arrays.fill(overLimitIds, "r");
        Arrays.fill(overLimitRevs, 1);

        for (Object[] bad : new Object[][]{
                {null, new int[]{1}},
                {new String[]{"r1"}, null},
                {new String[]{"r1", "r2"}, new int[]{1}},
                {overLimitIds, overLimitRevs}}) {
            IllegalArgumentException receiptError = assertThrows(IllegalArgumentException.class, () ->
                    HealthQueueProvider.Operations.handleAckBatch(false, BATCH_KEYS, "acc",
                            (String[]) bad[0], (int[]) bad[1], store, notifyCalls::incrementAndGet));
            assertEquals("INVALID_HEALTH_RECEIPT", receiptError.getMessage());
        }

        assertEquals(0, storeCalls.get());
        assertEquals(0, notifyCalls.get());
    }

    @Test public void ackBatchNotifiesOnceWhenRemovedPositiveAndSkipsNotifyWhenZero() {
        AtomicInteger storeCalls = new AtomicInteger();
        AtomicInteger notifyCalls = new AtomicInteger();

        String[] maxIds = new String[HealthRecordStore.PAGE_SIZE];
        int[] maxRevs = new int[HealthRecordStore.PAGE_SIZE];
        Arrays.fill(maxIds, "r");
        Arrays.fill(maxRevs, 1);

        int removed = HealthQueueProvider.Operations.handleAckBatch(false, BATCH_KEYS, "acc", maxIds, maxRevs,
                (account, ids, revs) -> {
                    storeCalls.incrementAndGet();
                    assertEquals("acc", account);
                    assertEquals(HealthRecordStore.PAGE_SIZE, ids.length);
                    assertEquals(HealthRecordStore.PAGE_SIZE, revs.length);
                    return 175;
                }, notifyCalls::incrementAndGet);
        assertEquals(175, removed);
        assertEquals(1, storeCalls.get());
        assertEquals(1, notifyCalls.get());

        int zero = HealthQueueProvider.Operations.handleAckBatch(false, BATCH_KEYS, "acc",
                new String[]{"r1"}, new int[]{1},
                (account, ids, revs) -> 0, notifyCalls::incrementAndGet);
        assertEquals(0, zero);
        assertEquals(1, notifyCalls.get());
    }

    @Test public void stepAuditValidationHoistsCollectionCheckOnceAcrossAllEntries() {
        List<Request> requests = new ArrayList<>();
        LocalDate base = LocalDate.of(2026, 11, 26);
        for (int i = 0; i < 26; i++) {
            requests.add(request("acct-1", "miband11_dev", "02:00:00:00:00:11", base.minusDays(i)));
        }
        String accountHash = requests.get(0).accountHash();
        AtomicInteger collectionChecks = new AtomicInteger();

        HealthQueueProvider.Operations.validateStepRequests(requests, accountHash, "miband11_dev", "02:00:00:00:00:11",
                collectionChecks::incrementAndGet);
        assertEquals(1, collectionChecks.get());

        HealthQueueProvider.Operations.validateStepRequests(List.of(), accountHash, "miband11_dev", "02:00:00:00:00:11",
                collectionChecks::incrementAndGet);
        assertEquals(1, collectionChecks.get());
    }

    @Test public void stepAuditValidationRejectsIdentityMismatchBeforeCollectionCheck() {
        Request valid = request("acct-1", "miband11_dev", "02:00:00:00:00:11", LocalDate.of(2026, 11, 26));
        Request wrongMac = request("acct-1", "miband11_dev", "02:00:00:00:00:99", LocalDate.of(2026, 11, 25));
        AtomicInteger collectionChecks = new AtomicInteger();

        SecurityException mismatch = assertThrows(SecurityException.class, () ->
                HealthQueueProvider.Operations.validateStepRequests(List.of(valid, wrongMac),
                        valid.accountHash(), "miband11_dev", "02:00:00:00:00:11",
                        collectionChecks::incrementAndGet));
        assertEquals("STEP_AUDIT_IDENTITY_CHANGED", mismatch.getMessage());
        assertEquals(0, collectionChecks.get());

        SecurityException wrongAccount = assertThrows(SecurityException.class, () ->
                HealthQueueProvider.Operations.requireStepRequestIdentity(valid, "0".repeat(64),
                        "miband11_dev", "02:00:00:00:00:11"));
        assertEquals("STEP_AUDIT_IDENTITY_CHANGED", wrongAccount.getMessage());

        SecurityException wrongDevice = assertThrows(SecurityException.class, () ->
                HealthQueueProvider.Operations.requireStepRequestIdentity(valid, valid.accountHash(),
                        "other_dev", "02:00:00:00:00:11"));
        assertEquals("STEP_AUDIT_IDENTITY_CHANGED", wrongDevice.getMessage());
    }
}
