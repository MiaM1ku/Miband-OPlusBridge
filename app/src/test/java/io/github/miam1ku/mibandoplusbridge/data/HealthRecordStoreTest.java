// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class HealthRecordStoreTest {

    @Test public void schemaVersionIsThreeAndIndexDdlCoversPageAndDeviceSleepQueries() {
        assertEquals(3, HealthRecordStore.SCHEMA_VERSION);
        assertEquals("CREATE INDEX IF NOT EXISTS measurements_page ON measurements("
                + "account_hash, device_id, kind, record_id, start_ms, end_ms)",
                HealthRecordStore.INDEX_MEASUREMENTS_PAGE);
        assertEquals("CREATE INDEX IF NOT EXISTS measurements_device_sleep ON measurements("
                + "device_id, kind, record_id, start_ms, end_ms)",
                HealthRecordStore.INDEX_MEASUREMENTS_DEVICE_SLEEP);
    }

    @Test public void upgradeV2ToV3CreatesOnlyNewIndexes() {
        AtomicInteger v1Runs = new AtomicInteger();
        List<String> sql = new ArrayList<>();
        HealthRecordStore.runUpgrade(2, 3, v1Runs::incrementAndGet, sql::add);
        assertEquals(0, v1Runs.get());
        assertEquals(List.of(
                HealthRecordStore.INDEX_MEASUREMENTS_PAGE,
                HealthRecordStore.INDEX_MEASUREMENTS_DEVICE_SLEEP), sql);
    }

    @Test public void upgradeV1ToV3RunsV1MigrationThenCreatesV3Indexes() {
        List<String> steps = new ArrayList<>();
        HealthRecordStore.runUpgrade(1, 3, () -> steps.add("v1->v2"), steps::add);
        assertEquals(List.of(
                "v1->v2",
                HealthRecordStore.INDEX_MEASUREMENTS_PAGE,
                HealthRecordStore.INDEX_MEASUREMENTS_DEVICE_SLEEP), steps);
    }

    @Test public void upgradeV1ToV2RunsOnlyV1Migration() {
        List<String> steps = new ArrayList<>();
        HealthRecordStore.runUpgrade(1, 2, () -> steps.add("v1->v2"), steps::add);
        assertEquals(List.of("v1->v2"), steps);
    }

    @Test public void invalidUpgradeTransitionsThrow() {
        for (int[] pair : new int[][]{{0, 3}, {3, 3}, {3, 2}, {2, 1}, {2, 4}, {1, 4}}) {
            IllegalStateException error = assertThrows(
                    "Transition " + pair[0] + "->" + pair[1],
                    IllegalStateException.class,
                    () -> HealthRecordStore.runUpgrade(pair[0], pair[1], () -> {}, sql -> {}));
            assertEquals("HEALTH_OUTBOX_MIGRATION_REQUIRED", error.getMessage());
        }
    }

    @Test public void validateReceiptBatchEnforcesSameBoundsAsSingleReceipt() {
        HealthRecordStore.validateReceiptBatch(new String[0], new int[0]);

        String[] maxIds = new String[HealthRecordStore.PAGE_SIZE];
        int[] maxRevs = new int[HealthRecordStore.PAGE_SIZE];
        Arrays.fill(maxIds, "rec-1");
        Arrays.fill(maxRevs, 1);
        HealthRecordStore.validateReceiptBatch(maxIds, maxRevs);

        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(null, new int[0]));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[0], null));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[]{"a"}, new int[]{1, 2}));

        String[] tooManyIds = new String[HealthRecordStore.PAGE_SIZE + 1];
        int[] tooManyRevs = new int[HealthRecordStore.PAGE_SIZE + 1];
        Arrays.fill(tooManyIds, "rec");
        Arrays.fill(tooManyRevs, 1);
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(tooManyIds, tooManyRevs));

        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[]{"ok", null}, new int[]{1, 1}));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[]{"ok", "  "}, new int[]{1, 1}));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(
                new String[]{"ok", "x".repeat(257)}, new int[]{1, 1}));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[]{"ok", "ok2"}, new int[]{1, 0}));
        assertInvalidReceipt(() -> HealthRecordStore.validateReceiptBatch(new String[]{"ok", "ok2"}, new int[]{1, -3}));
    }

    @Test public void deleteReceiptBatchSumsTotalRemovedAcrossEntries() {
        List<String> deleted = new ArrayList<>();
        int removed = HealthRecordStore.deleteReceiptBatch(
                "hash-1",
                new String[]{"r1", "r2", "r3"},
                new int[]{1, 2, 3},
                (hash, id, rev) -> {
                    deleted.add(hash + ":" + id + ":" + rev);
                    return "r2".equals(id) ? 0 : 1;
                });
        assertEquals(2, removed);
        assertEquals(List.of("hash-1:r1:1", "hash-1:r2:2", "hash-1:r3:3"), deleted);
    }

    @Test public void readOnlyQueryMethodsDoNotHoldCoarseInstanceMonitor() throws Exception {
        Method[] readMethods = {
                HealthRecordStore.class.getMethod("records", String.class, String.class, String.class,
                        long.class, long.class, String.class),
                HealthRecordStore.class.getMethod("pending", String.class),
                HealthRecordStore.class.getMethod("localMeasurements", String.class, String.class,
                        long.class, long.class, String.class),
                HealthRecordStore.class.getMethod("storedSteps", String.class, long.class, long.class),
                HealthRecordStore.class.getMethod("storedRecords", String.class, String.class,
                        long.class, long.class),
                HealthRecordStore.class.getMethod("hasCapacity"),
                HealthRecordStore.class.getMethod("count"),
                HealthRecordStore.class.getMethod("accountState"),
                HealthRecordStore.class.getMethod("confirmedAccountHash"),
                HealthRecordStore.class.getMethod("authorizedAccount", String.class),
                HealthRecordStore.class.getMethod("ownsDeviceArchive", String.class),
        };
        for (Method method : readMethods) {
            assertFalse(method.getName() + " should not be synchronized",
                    Modifier.isSynchronized(method.getModifiers()));
        }
    }

    private static void assertInvalidReceipt(Runnable action) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, action::run);
        assertEquals("INVALID_HEALTH_RECEIPT", error.getMessage());
    }
}
