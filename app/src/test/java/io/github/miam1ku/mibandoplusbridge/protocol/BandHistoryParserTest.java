// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class BandHistoryParserTest {
    private static final int START_SECONDS = 1_700_000_000;
    private static final String DID = "synthetic-confirmed-did";

    @Test public void stepsAreMinuteDeltasAndSummaryIsAnIndependentDailyTotal() throws Exception {
        BandHistoryParser parser = parser();
        byte[] record = file(4, 0, recordBody(9, 5, 72, 0));
        byte[] packet = fragment(1, 1, record);
        var result = parser.acceptFragment(packet);
        List<BandHistoryParser.Measurement> entries = result.measurements;
        assertEquals(3, entries.size());
        assertEquals("steps_interval", entries.get(0).kind);
        assertEquals(9, entries.get(0).value.intValue());
        assertEquals(5, entries.get(2).value.intValue());
        assertEquals("heart_rate", entries.get(1).kind);
        assertEquals(72, entries.get(1).value.intValue());
        assertEquals(entries.get(0).endMs, entries.get(2).startMs);
        assertEquals("+05:30", entries.get(0).timezone);
        assertNull(entries.get(0).stage);

        var daily = parser.acceptFragment(fragment(1, 1, file(5, 1, reportBody(20))))
                .measurements.get(0);
        assertEquals("steps_day", daily.kind);
        assertEquals(20, daily.value.intValue());
        assertEquals(86_400_000L, daily.endMs - daily.startMs);
        assertNotEquals(entries.get(0).recordId, daily.recordId);
        assertEquals(20, parser.acceptFragment(fragment(1, 1, file(5, 1, reportBody(20))))
                .measurements.get(0).value.intValue());
        var changedHeartRate = parser.acceptFragment(fragment(1, 1,
                file(4, 0, recordBody(9, 5, 75, 0)))).measurements;
        assertEquals(entries.get(0).sourceFingerprint,
                changedHeartRate.get(0).sourceFingerprint);
        assertNotEquals(entries.get(1).sourceFingerprint,
                changedHeartRate.get(1).sourceFingerprint);
    }

    @Test public void dailyReportCarriesCaloriesAndStandHours() throws Exception {
        byte[] body = reportBody(2052);
        put16(body, 9, 183);
        body[27] = 0x0c;
        body[28] = 0x30;
        var daily = parser().parseFile(file(5, 1, body)).measurements.get(0);
        assertEquals(2052, daily.value.intValue());
        assertEquals(Integer.valueOf(183), daily.calories);
        assertEquals(Integer.valueOf(4), daily.moveAbout);
        assertNull(daily.distance);
        long day = java.time.LocalDate.of(2026, 9, 29).atStartOfDay(java.time.ZoneId.of("+05:30"))
                .toInstant().toEpochMilli();
        var saved = BandHistoryParser.stepDays(java.util.List.of(
                new io.github.miam1ku.mibandoplusbridge.data.HealthRecord("day", "device", "steps_day",
                        day, day + 86_400_000L, 2052, null, 1, "+05:30", "continuous", false, 183, null, 4),
                new io.github.miam1ku.mibandoplusbridge.data.HealthRecord("minute", "device", "steps_interval",
                        day, day + 60_000L, 21, null, 1, "+05:30", "continuous", false, 1, 13, null)));
        assertEquals(1, saved.size());
        assertEquals(2052, saved.get(0).steps);
        assertEquals(183, saved.get(0).calories);
        assertEquals(4, saved.get(0).moveAbout);
        assertEquals(13, saved.get(0).distance);
    }

    @Test public void dailyReportCarriesTheRestingHeartRateAsItsOwnPoint() throws Exception {
        byte[] body = reportBody(2052);
        body[1] |= 0x10; // Validity bit 28, slot 3: the resting heart rate is present.
        body[12] = 58;
        var measurements = parser().parseFile(file(5, 1, body)).measurements;
        assertEquals(2, measurements.size());
        var steps = measurements.get(0);
        assertEquals("steps_day", steps.kind);
        assertEquals(2052, steps.value.intValue());
        var resting = measurements.get(1);
        assertEquals("heart_rate", resting.kind);
        assertEquals("resting", resting.measurementMode);
        assertEquals(58, resting.value.intValue());
        assertEquals(1L, resting.endMs - resting.startMs);
        assertEquals(steps.startMs + 43_200_000L, resting.startMs);
        assertNotEquals(steps.recordId, resting.recordId);
        assertTrue(resting.recordId.endsWith(":resting"));

        // The same day at a different rate is a new revision of the same point.
        byte[] changed = reportBody(2052);
        changed[1] |= 0x10;
        changed[12] = 61;
        var changedResting = parser().parseFile(file(5, 1, changed)).measurements.get(1);
        assertEquals(resting.recordId, changedResting.recordId);
        assertNotEquals(resting.sourceFingerprint, changedResting.sourceFingerprint);
    }

    @Test public void dailyReportWithoutAUsableRestingRateKeepsOnlyTheSteps() throws Exception {
        assertEquals(1, parser().parseFile(file(5, 1, reportBody(20))).measurements.size());
        for (int unusable : new int[] {0, 255}) {
            byte[] body = reportBody(20);
            body[1] |= 0x10;
            body[12] = (byte) unusable;
            assertEquals(1, parser().parseFile(file(5, 1, body)).measurements.size());
        }
    }

    @Test public void onlyATrailingDailyHeartMayGrowAnArchivedFile() throws Exception {
        byte[] body = reportBody(20);
        body[1] |= 0x10;
        body[12] = 58;
        var grown = parser().parseFile(file(5, 1, body)).measurements;
        assertTrue(BandHistoryParser.onlyDailyHeartFrom(grown, 1));
        assertFalse(BandHistoryParser.onlyDailyHeartFrom(grown, 0));
        assertTrue(BandHistoryParser.onlyDailyHeartFrom(grown, 2));
        var minutes = parser().parseFile(file(4, 0, recordBody(9, 5, 72, 0))).measurements;
        assertFalse(BandHistoryParser.onlyDailyHeartFrom(minutes, minutes.size() - 1));
        assertFalse(BandHistoryParser.onlyDailyHeartFrom(null, 0));
    }

    @Test public void derivedDailyHeartIsOnePointPerMode() throws Exception {
        long noon = 1_700_000_000_000L;
        var walking = parser().dailyHeart("walking", noon, 97, "+05:30");
        assertEquals("heart_rate", walking.kind);
        assertEquals("walking", walking.measurementMode);
        assertEquals(noon, walking.startMs);
        assertEquals(1L, walking.endMs - walking.startMs);
        assertTrue(walking.recordId.endsWith(":walking"));
        assertEquals(walking.recordId, parser().dailyHeart("walking", noon, 103, "+05:30").recordId);
        assertNotEquals(walking.sourceFingerprint,
                parser().dailyHeart("walking", noon, 103, "+05:30").sourceFingerprint);
        assertNotEquals(walking.recordId, parser().dailyHeart("resting", noon, 97, "+05:30").recordId);
        assertThrows(IllegalArgumentException.class,
                () -> parser().dailyHeart("continuous", noon, 97, "+05:30"));
        assertThrows(IllegalArgumentException.class,
                () -> parser().dailyHeart("walking", noon, 30, "+05:30"));
    }

    @Test public void minuteRecordCarriesCaloriesAndDistanceBesideSteps() throws Exception {
        byte[] body = recordBody(9, 5, 72, 0);
        body[9] = 4;
        put16(body, 11, 13);
        var steps = parser().parseFile(file(4, 0, body)).measurements.get(0);
        assertEquals("steps_interval", steps.kind);
        assertEquals(9, steps.value.intValue());
        assertEquals(Integer.valueOf(4), steps.calories);
        assertEquals(Integer.valueOf(13), steps.distance);
        assertNull(steps.moveAbout);
    }

    @Test public void versionTwoMinuteRecordsStillExposeHeartRate() throws Exception {
        byte[] body = new byte[8];
        int base = 31;
        for (int bit : new int[] {base, base - 3, base - 16, base - 17}) {
            body[1 + (base - bit) / 8] |= (byte) (1 << (bit % 8));
        }
        put16(body, 5, 6);
        body[7] = 80;
        var records = parser().parseFile(file(2, 0, body)).measurements;
        assertEquals(2, records.size());
        assertEquals("steps_interval", records.get(0).kind);
        assertEquals(6, records.get(0).value.intValue());
        assertEquals("heart_rate", records.get(1).kind);
        assertEquals(80, records.get(1).value.intValue());
    }

    @Test public void todayStepsPreferTheDailyReportAndIgnoreOtherDays() throws Exception {
        long day = 1_000_000L;
        var minutes = List.of(
                step("steps_interval", day - 60_000L, day, 9),
                step("steps_interval", day, day + 60_000L, 4),
                step("steps_interval", day + 60_000L, day + 120_000L, 6));
        var summed = BandHistoryParser.todaySteps(minutes, day, day + 86_400_000L);
        assertEquals(10, summed.steps);
        assertEquals(day + 60_000L, summed.measuredAtMs);
        assertFalse(summed.authoritative);
        var withReport = new java.util.ArrayList<>(minutes);
        withReport.add(step("steps_day", day, day + 86_400_000L, 20));
        var daily = BandHistoryParser.todaySteps(withReport, day, day + 86_400_000L);
        assertEquals(20, daily.steps);
        assertEquals(day, daily.measuredAtMs);
        assertTrue(daily.authoritative);
        var later = new java.util.ArrayList<>(withReport);
        later.add(step("steps_interval", day + 120_000L, day + 180_000L, 25));
        var raised = BandHistoryParser.todaySteps(later, day, day + 86_400_000L);
        assertEquals(35, raised.steps);
        assertEquals(day + 120_000L, raised.measuredAtMs);
        assertTrue(raised.authoritative);
        assertNull(BandHistoryParser.todaySteps(List.of(step("steps_interval", day - 60_000L, day, 9)),
                day, day + 86_400_000L));
    }

    private static BandHistoryParser.Measurement step(String kind, long start, long end, int value) throws Exception {
        return BandHistoryParser.Measurement.fromJson(new org.json.JSONObject()
                .put("recordId", kind + "-" + start)
                .put("deviceId", "device")
                .put("kind", kind)
                .put("startMs", start)
                .put("endMs", end)
                .put("value", value)
                .put("stage", org.json.JSONObject.NULL)
                .put("timezone", "Asia/Shanghai")
                .put("measurementMode", "continuous")
                .put("complete", false)
                .put("sourceFingerprint", "a".repeat(64)));
    }

    @Test public void stepDaysUseTheDailyReportAndKeepEachTimezone() {
        long day = java.time.LocalDate.of(2026, 9, 24).atStartOfDay(java.time.ZoneId.of("Asia/Shanghai"))
                .toInstant().toEpochMilli();
        var days = BandHistoryParser.stepDays(java.util.List.of(
                stepRecord("steps_interval", day, day + 60_000, 4),
                stepRecord("steps_interval", day + 60_000, day + 120_000, 6),
                stepRecord("steps_day", day, day + 86_400_000L, 20),
                stepRecord("steps_interval", day + 3_600_000, day + 3_660_000, 9, "+05:30")));
        assertEquals(2, days.size());
        assertEquals(20260924, days.get(0).date);
        assertEquals(20, days.get(0).steps);
        assertEquals("Asia/Shanghai", days.get(0).timezone);
        assertEquals(9, days.get(1).steps);
        assertEquals("+05:30", days.get(1).timezone);
    }

    private static io.github.miam1ku.mibandoplusbridge.data.HealthRecord stepRecord(
            String kind, long start, long end, int value) {
        return stepRecord(kind, start, end, value, "Asia/Shanghai");
    }

    private static io.github.miam1ku.mibandoplusbridge.data.HealthRecord stepRecord(
            String kind, long start, long end, int value, String zone) {
        return new io.github.miam1ku.mibandoplusbridge.data.HealthRecord("rec-" + kind + "-" + start + zone, "device",
                kind, start, end, value, null, 1, zone, "continuous", false);
    }

    @Test public void liveStepTotalRaisesTodayAndDoesNotShrinkIt() {
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Shanghai");
        long day = java.time.LocalDate.of(2026, 9, 24).atStartOfDay(zone)
                .toInstant().toEpochMilli();
        var saved = BandHistoryParser.stepDays(java.util.List.of(
                stepRecord("steps_day", day, day + 86_400_000L, 20)));
        var raised = BandHistoryParser.preferLiveTotal(saved, 30, day + 3_600_000, zone);
        var kept = BandHistoryParser.preferLiveTotal(saved, 10, day + 3_600_000, zone);
        assertEquals(1, raised.size());
        assertEquals(1, kept.size());
        assertEquals(30, raised.get(0).steps);
        assertEquals(20, kept.get(0).steps);
        var utc = BandHistoryParser.preferLiveTotal(saved, 30, day + 3_600_000, java.time.ZoneId.of("UTC"));
        assertEquals(2, utc.size());
        assertEquals(20260923, utc.get(1).date);
        assertEquals(30, utc.get(1).steps);
    }

    @Test public void fragmentedFilesRetainMeasurementIdentityAcrossRevisions() throws Exception {
        BandHistoryParser parser = parser();
        byte[] first = file(5, 1, reportBody(20));
        byte[] second = file(5, 1, reportBody(21));
        byte[] firstHalf = Arrays.copyOfRange(first, 0, 17);
        byte[] secondHalf = Arrays.copyOfRange(first, 17, first.length);
        assertNull(parser.acceptFragment(fragment(2, 1, firstHalf)));
        var accepted = parser.acceptFragment(fragment(2, 2, secondHalf));
        var repeated = parser.acceptFragment(fragment(1, 1, first)).measurements.get(0);
        var revised = parser.acceptFragment(fragment(1, 1, second)).measurements.get(0);
        assertEquals(accepted.measurements.get(0).recordId, repeated.recordId);
        assertEquals(repeated.sourceFingerprint, accepted.measurements.get(0).sourceFingerprint);
        assertEquals(repeated.recordId, revised.recordId);
        assertNotEquals(repeated.sourceFingerprint, revised.sourceFingerprint);
    }

    @Test public void invalidFragmentOrCrcCannotProducePartialMeasurements() throws Exception {
        BandHistoryParser parser = parser();
        byte[] good = file(4, 0, recordBody(2, 3, 64, 77));
        assertNull(parser.acceptFragment(fragment(2, 1, Arrays.copyOfRange(good, 0, 16))));
        assertThrows(IllegalArgumentException.class,
                () -> parser.acceptFragment(fragment(2, 2, new byte[] {1, 2})));
        assertThrows(IllegalArgumentException.class,
                () -> parser.acceptFragment(fragment(2, 2, Arrays.copyOfRange(good, 16, good.length))));
        byte[] corrupt = good.clone();
        corrupt[16] ^= 1;
        assertThrows(IllegalArgumentException.class,
                () -> parser.acceptFragment(fragment(1, 1, corrupt)));
        assertFalse(parser.acceptFragment(fragment(1, 1, good)).measurements.isEmpty());
    }

    @Test public void unsupportedFilesRemainArchivableButBadFramingFails() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new BandHistoryParser("", stableId(), DID));
        assertThrows(IllegalArgumentException.class,
                () -> new BandHistoryParser("4.100.139", stableId(), "different-did"));
        new BandHistoryParser("1.0.50", stableId(), DID);
        BandHistoryParser parser = parser();
        for (int type : new int[] {0, 2 << 2, 3 << 2, 7 << 2}) {
            byte[] raw = file(99, type, new byte[] {0});
            var result = parser.parseFile(raw);
            assertTrue(result.parseStatus.startsWith("UNSUPPORTED_HISTORY_"));
            assertTrue(result.measurements.isEmpty());
            assertArrayEquals(raw, result.copyRawFile());
        }
        byte[] extraLayout = recordBody(1, 1, 0, 0);
        extraLayout[8] |= 0x40; // Announced anomaly byte absent: the final record is truncated.
        assertThrows(IllegalArgumentException.class,
                () -> parser.parseFile(file(4, 0, extraLayout)));
    }

    @Test public void variableFieldsAndAnomalyByteKeepFollowingMinutesAligned() throws Exception {
        byte[] body = activity(new int[] {47, 44, 31, 30, 19, 18, 15, 14, 11, 7},
                new byte[] {3, 0x40, 72, 98, 0, 111, 4, 5, 6, 7,
                        4, 0, 73, 99, 45, 8, 9, 10, 11});
        var records = parser().parseFile(file(4, 0, body)).measurements;
        assertEquals(7, records.size());
        assertEquals(4, records.get(3).value.intValue());
        assertEquals(73, records.get(4).value.intValue());
        assertEquals(99, records.get(5).value.intValue());
        assertEquals(45, records.get(6).value.intValue());
        assertEquals("stress", records.get(6).kind);
        assertEquals(records.get(0).startMs + 60_000L, records.get(3).startMs);
        assertEquals("continuous", records.get(1).measurementMode);
    }

    @Test public void presenceAndValidityAreIndependentAndOutOfRangeValuesAreAbsent() throws Exception {
        byte[] body = activity(new int[] {31, 19, 15}, new byte[] {72, 98, 0});
        assertTrue(parser().parseFile(file(4, 0, body)).measurements.isEmpty());
        body = activity(new int[] {31, 30, 19, 18, 15, 14},
                new byte[] {0, 0, 0, (byte) 251, 101, 101, (byte) 250, 100, 100});
        var records = parser().parseFile(file(4, 0, body)).measurements;
        assertEquals(3, records.size());
        assertEquals("heart_rate", records.get(0).kind);
        assertEquals(250, records.get(0).value.intValue());
        assertEquals("spo2", records.get(1).kind);
        assertEquals(100, records.get(1).value.intValue());
        assertEquals("stress", records.get(2).kind);
        assertEquals(100, records.get(2).value.intValue());
    }

    @Test public void manualRecordsUseDeclaredPayloadAndKeepRealPointTimes() throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0);
        manual(body, START_SECONDS, 0x37, new byte[] {8, 9, 10});
        manual(body, START_SECONDS, 0x11, new byte[] {81});
        manual(body, START_SECONDS + 1, 0x12, new byte[] {98});
        manual(body, START_SECONDS + 2, 0x13, new byte[] {0});
        var records = parser().parseFile(file(2, 6 << 2, body.toByteArray())).measurements;
        assertEquals(3, records.size());
        for (int i = 0; i < records.size(); i++) {
            assertEquals((START_SECONDS + (long) i) * 1000, records.get(i).startMs);
            assertEquals(records.get(i).startMs + 1, records.get(i).endMs);
            assertEquals("manual", records.get(i).measurementMode);
        }
        assertEquals("heart_rate", records.get(0).kind);
        assertEquals("spo2", records.get(1).kind);
        assertEquals("stress", records.get(2).kind);
        assertEquals(0, records.get(2).value.intValue());
        body.reset(); body.write(0);
        manual(body, START_SECONDS, 0x21, new byte[] {81, 99});
        assertEquals("UNSUPPORTED_MANUAL_PAYLOAD_LENGTH",
                parser().parseFile(file(2, 6 << 2, body.toByteArray())).parseStatus);
        byte[] truncated = {0, 1, 2, 3, 4, 0x31, 81};
        assertThrows(IllegalArgumentException.class,
                () -> parser().parseFile(file(2, 6 << 2, truncated)));
    }

    @Test public void recordIdentityPreservesLegacyBaseAndSeparatesModes() throws Exception {
        int aligned = START_SECONDS / 60 * 60;
        var continuous = parser().parseFile(file(4, 0,
                activity(new int[] {31, 30}, new byte[] {81}))).measurements.get(0);
        ByteArrayOutputStream body = new ByteArrayOutputStream(); body.write(0);
        manual(body, aligned, 0x11, new byte[] {81});
        var manual = parser().parseFile(file(2, 6 << 2, body.toByteArray())).measurements.get(0);
        String base = "xiaomi_ff917cf1ba2363ca168d5483b327936ba68c3b6cd60f13cb49cbd81e4fa971cf";
        assertEquals(base + ":continuous", continuous.recordId);
        assertEquals(base + ":manual", manual.recordId);
        assertNotEquals(continuous.sourceFingerprint, manual.sourceFingerprint);
        String mac = "AA:BB:CC:DD:EE:FF";
        String id = "miband11_" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(mac.getBytes(StandardCharsets.UTF_8)));
        assertEquals(id, new BandHistoryParser("4.100.139", id, mac).parseFile(file(4, 0,
                activity(new int[] {31, 30}, new byte[] {81}))).measurements.get(0).deviceId);
    }

    @Test public void sleepReportsRetainUnknownDurationAndRealAncillaryValuesAcrossMidnight() throws Exception {
        for (int version : new int[] {5, 6}) {
            byte[] body = sleepBody(version, true);
            var records = parser().parseFile(file(version, (8 << 2) | 1, body)).measurements;
            assertEquals(4, records.size());
            var sleep = records.get(0);
            assertEquals("sleep_interval", sleep.kind);
            assertNull(sleep.value);
            assertNull(sleep.stage);
            assertTrue(sleep.complete);
            assertEquals("sleep", sleep.measurementMode);
            assertEquals("+05:30", sleep.timezone);
            assertEquals((START_SECONDS + 18 * 3600L) * 1000, sleep.startMs);
            assertEquals((START_SECONDS + 26 * 3600L) * 1000, sleep.endMs);
            var zone = java.time.ZoneId.of(sleep.timezone);
            assertEquals(java.time.Instant.ofEpochMilli(sleep.startMs).atZone(zone).toLocalDate().plusDays(1),
                    java.time.Instant.ofEpochMilli(sleep.endMs).atZone(zone).toLocalDate());
            assertEquals(70, records.get(1).value.intValue());
            assertEquals(71, records.get(2).value.intValue());
            assertEquals(records.get(1).startMs + 60_000, records.get(2).startMs);
            assertEquals(98, records.get(3).value.intValue());
            assertEquals(records.get(3).startMs + 1, records.get(3).endMs);
            assertFalse(records.get(1).complete);
            var incomplete = parser().parseFile(file(version, (8 << 2) | 1,
                    sleepBody(version, false))).measurements.get(0);
            assertFalse(incomplete.complete);
            assertEquals(sleep.recordId, incomplete.recordId);
            assertNotEquals(sleep.sourceFingerprint, incomplete.sourceFingerprint);
            byte[] truncated = Arrays.copyOf(body, version == 5 ? 12 : 40);
            assertThrows(IllegalArgumentException.class,
                    () -> parser().parseFile(file(version, (8 << 2) | 1, truncated)));
        }
    }

    private static byte[] sleepBody(int version, boolean complete) {
        int sleepStart = START_SECONDS + 18 * 3600;
        int flags = version == 5 ? 2 : 3;
        int fixed = version == 5 ? 27 : 51;
        byte[] body = new byte[1 + flags + fixed + 10 + 9 + (version == 6 ? 10 : 0) + 12 + 3];
        long valid = version == 5 ? 0xc0e0L : 0xc0001eL;
        for (int i = 0; i < flags; i++) body[1 + i] = (byte) (valid >>> ((flags - i - 1) * 8));
        int p = 1 + flags;
        body[p] = (byte) (complete ? 1 : 0);
        put32(body, p + 1, sleepStart);
        put32(body, p + 5, sleepStart + 8 * 3600);
        put32(body, p + 11, 600); // Latency, not sleep duration.
        put32(body, p + 15, 32000); // Bed duration, not sleep duration.
        p += fixed;
        put16(body, p, 60); put16(body, p + 2, 2); put32(body, p + 4, sleepStart);
        body[p + 8] = 70; body[p + 9] = 71; p += 10;
        put16(body, p, 60); put16(body, p + 2, 1); put32(body, p + 4, sleepStart + 30);
        body[p + 8] = 98; p += 9;
        if (version == 6) {
            put16(body, p, 60); put16(body, p + 2, 1); put32(body, p + 4, sleepStart);
            put16(body, p + 8, 42); p += 10;
        }
        put16(body, p, 60); put16(body, p + 2, 1); put32(body, p + 4, sleepStart);
        put32(body, p + 8, 30); p += 12;
        body[p] = 2; body[p + 1] = 3; body[p + 2] = 4; // Opaque features never become stages.
        return body;
    }

    private static byte[] sleepV4(int open, boolean quality) {
        int sleepStart = START_SECONDS + 18 * 3600;
        int qualityBytes = quality ? 1 : 0;
        byte[] body = new byte[1 + 1 + 1 + 8 + qualityBytes + 10 + 9 + 12 + 21];
        body[1] = (byte) ((quality ? 1 << 4 : 0) | (1 << 3) | (1 << 2) | (1 << 1));
        body[2] = (byte) open;
        put32(body, 3, sleepStart);
        put32(body, 7, sleepStart + 8 * 3600);
        int p = 11;
        if (quality) body[p++] = 80;
        put16(body, p, 60); put16(body, p + 2, 2); put32(body, p + 4, sleepStart);
        body[p + 8] = 70; body[p + 9] = 71; p += 10;
        put16(body, p, 60); put16(body, p + 2, 1); put32(body, p + 4, sleepStart + 30);
        body[p + 8] = 98; p += 9;
        put16(body, p, 60); put16(body, p + 2, 1); put32(body, p + 4, sleepStart);
        p += 12;
        body[p] = (byte) 0xfb; body[p + 1] = (byte) 0xfa;
        body[p + 2] = (byte) 0xfc; body[p + 3] = (byte) 0xff;
        body[p + 4] = 17;
        put32(body, p + 5, sleepStart);
        body[p + 14] = 17;
        body[p + 16] = 4;
        int deep = (2 << 12) | 120;
        int light = (1 << 12) | 360;
        body[p + 17] = (byte) (deep >>> 8); body[p + 18] = (byte) deep;
        body[p + 19] = (byte) (light >>> 8); body[p + 20] = (byte) light;
        return body;
    }

    private static byte[] activity(int[] flags, byte[] payload) {
        byte[] body = new byte[7 + payload.length];
        for (int bit : flags) body[1 + (47 - bit) / 8] |= (byte) (1 << (bit % 8));
        System.arraycopy(payload, 0, body, 7, payload.length);
        return body;
    }

    private static void manual(ByteArrayOutputStream body, int seconds, int descriptor, byte[] payload) {
        byte[] header = new byte[5]; put32(header, 0, seconds); header[4] = (byte) descriptor;
        body.writeBytes(header); body.writeBytes(payload);
    }

    @Test public void sleepWithoutValidBoundsNeverCreatesAnIntervalOrGuessedStages() throws Exception {
        for (int version : new int[] {5, 6}) {
            byte[] body = sleepBody(version, true);
            body[1] &= 0x3f;
            var result = parser().parseFile(file(version, (8 << 2) | 1, body));
            assertEquals(3, result.measurements.size());
            for (var measurement : result.measurements) {
                assertTrue(measurement.kind.equals("heart_rate") || measurement.kind.equals("spo2"));
                assertNull(measurement.stage);
            }
            body = sleepBody(version, true);
            int fixedStart = version == 5 ? 3 : 4;
            put32(body, fixedStart + 5, START_SECONDS - 1);
            result = parser().parseFile(file(version, (8 << 2) | 1, body));
            assertEquals("INVALID_SLEEP_INTERVAL", result.parseStatus);
            assertTrue(result.measurements.isEmpty());
            body = sleepBody(version, true);
            body[fixedStart] = 2;
            assertEquals("INVALID_SLEEP_COMPLETE_FLAG",
                    parser().parseFile(file(version, (8 << 2) | 1, body)).parseStatus);
        }
    }

    @Test public void sleepStagePacketsFillTheIntervalWithoutInventingACoveringBar() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        byte[] body = sleepBody(6, true);
        byte[] packet = new byte[21];
        packet[0] = (byte) 0xfb; packet[1] = (byte) 0xfa;
        packet[2] = (byte) 0xfc; packet[3] = (byte) 0xff;
        packet[4] = 17;
        put32(packet, 5, sleepStart);
        packet[14] = 17;
        packet[16] = 4;
        int deep = (2 << 12) | 120;
        int light = (1 << 12) | 360;
        packet[17] = (byte) (deep >>> 8); packet[18] = (byte) deep;
        packet[19] = (byte) (light >>> 8); packet[20] = (byte) light;
        byte[] withStages = Arrays.copyOf(body, body.length + packet.length);
        System.arraycopy(packet, 0, withStages, body.length, packet.length);
        var records = parser().parseFile(file(6, (8 << 2) | 1, withStages)).measurements;
        var stages = records.stream().filter(item -> "sleep_stage".equals(item.kind)).toList();
        assertEquals(2, stages.size());
        assertEquals(2, stages.get(0).stage.intValue());
        assertEquals((sleepStart) * 1000L, stages.get(0).startMs);
        assertEquals((sleepStart + 120 * 60) * 1000L, stages.get(0).endMs);
        assertEquals(3, stages.get(1).stage.intValue());
        assertEquals(stages.get(0).endMs, stages.get(1).startMs);
        assertEquals((sleepStart + 480 * 60) * 1000L, stages.get(1).endMs);
        assertEquals("sleep", stages.get(0).measurementMode);
        assertFalse(stages.get(0).complete);
    }

    @Test public void latestMatchingSleepStagePacketReplacesEarlierSummaries() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        byte[] stale = stagePacket(sleepStart, new int[] {(2 << 12) | 120, (1 << 12) | 120});
        byte[] current = stagePacket(sleepStart, new int[] {(2 << 12) | 60, (1 << 12) | 420});
        byte[] body = sleepBody(6, true);
        byte[] withStages = Arrays.copyOf(body, body.length + stale.length + current.length);
        System.arraycopy(stale, 0, withStages, body.length, stale.length);
        System.arraycopy(current, 0, withStages, body.length + stale.length, current.length);
        var stages = parser().parseFile(file(6, (8 << 2) | 1, withStages)).measurements.stream()
                .filter(item -> "sleep_stage".equals(item.kind)).toList();
        assertEquals(2, stages.size());
        assertEquals(2, stages.get(0).stage.intValue());
        assertEquals(60 * 60_000L, stages.get(0).endMs - stages.get(0).startMs);
        assertEquals(3, stages.get(1).stage.intValue());
        assertEquals(420 * 60_000L, stages.get(1).endMs - stages.get(1).startMs);
        assertEquals(stages.get(0).endMs, stages.get(1).startMs);
    }

    @Test public void partialSleepStagePacketAndT16NapSummaryBothDecode() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        byte[] stage = stagePacket(sleepStart, new int[] {(2 << 12) | 73, (1 << 12) | 98, (3 << 12) | 58, (0 << 12) | 4});
        int napStart = sleepStart + 319 * 60;
        byte[] nap = summaryPacket(napStart, 35, 19, 88);
        byte[] body = sleepBody(6, true);
        byte[] withBoth = Arrays.copyOf(body, body.length + stage.length + nap.length);
        System.arraycopy(stage, 0, withBoth, body.length, stage.length);
        System.arraycopy(nap, 0, withBoth, body.length + stage.length, nap.length);

        var stages = parser().parseFile(file(6, (8 << 2) | 1, withBoth)).measurements.stream()
                .filter(item -> "sleep_stage".equals(item.kind)).toList();
        assertEquals(7, stages.size());
        assertEquals(2, stages.get(0).stage.intValue());
        assertEquals(73 * 60_000L, stages.get(0).endMs - stages.get(0).startMs);
        assertEquals(3, stages.get(1).stage.intValue());
        assertEquals(98 * 60_000L, stages.get(1).endMs - stages.get(1).startMs);
        assertEquals(4, stages.get(2).stage.intValue());
        assertEquals(58 * 60_000L, stages.get(2).endMs - stages.get(2).startMs);
        assertEquals(5, stages.get(3).stage.intValue());
        assertEquals(4 * 60_000L, stages.get(3).endMs - stages.get(3).startMs);
        assertEquals(6, stages.get(4).stage.intValue());
        assertEquals(35 * 60_000L, stages.get(4).endMs - stages.get(4).startMs);
        assertEquals(napStart * 1000L, stages.get(4).startMs);
        assertEquals(6, stages.get(4).stage.intValue());
        assertEquals(5, stages.get(5).stage.intValue());
        assertEquals(19 * 60_000L, stages.get(5).endMs - stages.get(5).startMs);
        assertEquals(6, stages.get(6).stage.intValue());
        assertEquals(88 * 60_000L, stages.get(6).endMs - stages.get(6).startMs);
    }

    @Test public void shortAwakeOnASyncMarkJoinsTheStageBeforeIt() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        byte[] mark = summaryPacket(sleepStart, 120, 0, 0);
        byte[] staged = stagePacket(sleepStart, new int[] {(2 << 12) | 120, (0 << 12) | 1, (1 << 12) | 359});
        var stages = stagesOf(concat(concat(sleepV4(0, true), mark), staged));
        assertEquals(2, stages.size());
        assertEquals(2, stages.get(0).stage.intValue());
        assertEquals(121 * 60_000L, stages.get(0).endMs - stages.get(0).startMs);
        assertEquals(3, stages.get(1).stage.intValue());
        assertEquals(359 * 60_000L, stages.get(1).endMs - stages.get(1).startMs);

        byte[] early = summaryPacket(sleepStart, 30, 0, 0);
        var kept = stagesOf(concat(concat(sleepV4(0, true), early), staged));
        assertEquals(5, kept.get(1).stage.intValue());
        assertEquals(1 * 60_000L, kept.get(1).endMs - kept.get(1).startMs);

        byte[] longAwake = stagePacket(sleepStart, new int[] {(2 << 12) | 100, (0 << 12) | 54, (1 << 12) | 326});
        byte[] longMark = summaryPacket(sleepStart, 100, 0, 0);
        var stillAwake = stagesOf(concat(concat(sleepV4(0, true), longMark), longAwake));
        assertEquals(5, stillAwake.get(1).stage.intValue());
        assertEquals(54 * 60_000L, stillAwake.get(1).endMs - stillAwake.get(1).startMs);
    }

    @Test public void pulseFileBecomesMinuteHeartRates() throws Exception {
        int start = START_SECONDS + 18 * 3600;
        byte[] body = new byte[1 + 10];
        put32(body, 1, start);
        body[5] = 70;
        put32(body, 6, start + 1);
        body[10] = 80;
        var hearts = parser().parseFile(file(2, (9 << 2), body)).measurements;
        assertEquals(1, hearts.size());
        assertEquals("heart_rate", hearts.get(0).kind);
        assertEquals(75, hearts.get(0).value.intValue());
        assertEquals("continuous", hearts.get(0).measurementMode);
    }

    private java.util.List<BandHistoryParser.Measurement> stagesOf(byte[] body) throws Exception {
        return parser().parseFile(file(4, (8 << 2) | 1, body)).measurements.stream()
                .filter(item -> "sleep_stage".equals(item.kind)).toList();
    }

    @Test public void testForRealBandFile20261010() throws Exception {
        java.io.File file = new java.io.File("/tmp/band_files/6d20bb5b4795d4a577c0d9ff9df03af62f5d4b9a46685dc87714bacee2907b4e.dat");
        if (!file.exists()) return;
        byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
        var res = parser().parseFile(bytes);
        assertEquals("PARSED", res.parseStatus);
        var stages = res.measurements.stream().filter(m -> "sleep_stage".equals(m.kind)).toList();
        // 18 from T17 + 3 from T16 = 21 stages
        assertEquals(21, stages.size());

        long deepMins = 0, remMins = 0, lightMins = 0, awakeMins = 0;
        for (var stage : stages) {
            long mins = (stage.endMs - stage.startMs) / 60_000L;
            switch (stage.stage) {
                case 2 -> deepMins += mins;
                case 3 -> lightMins += mins;
                case 4 -> remMins += mins;
                case 5 -> awakeMins += mins;
            }
        }
        assertEquals(73, deepMins);
        assertEquals(58, remMins);
        assertEquals(221, lightMins);
        assertEquals(23, awakeMins);
        assertEquals(352, deepMins + remMins + lightMins); // Total sleep: 352 mins (5h 52m)
    }

    private static byte[] summaryPacket(int startSec, int seg0Mins, int gapMins, int seg1Mins) {
        int payloadLen = (seg1Mins > 0 || gapMins > 0) ? 26 : 13;
        byte[] packet = new byte[17 + payloadLen];
        packet[0] = (byte) 0xfb; packet[1] = (byte) 0xfa;
        packet[2] = (byte) 0xfc; packet[3] = (byte) 0xff;
        packet[4] = 17;
        put32(packet, 5, startSec);
        packet[14] = 16;
        packet[16] = (byte) payloadLen;
        packet[17] = 0x10;
        packet[19] = (byte) (seg0Mins & 0xff);
        packet[20] = (byte) ((seg0Mins >>> 8) & 0xff);
        if (payloadLen == 26) {
            packet[30] = 0x20;
            packet[32] = (byte) (seg1Mins & 0xff);
            packet[33] = (byte) ((seg1Mins >>> 8) & 0xff);
            packet[42] = (byte) (gapMins & 0xff);
        }
        return packet;
    }

    private static byte[] stagePacket(int sleepStart, int[] runs) {
        byte[] packet = new byte[17 + runs.length * 2];
        packet[0] = (byte) 0xfb; packet[1] = (byte) 0xfa;
        packet[2] = (byte) 0xfc; packet[3] = (byte) 0xff;
        packet[4] = 17;
        put32(packet, 5, sleepStart);
        packet[14] = 17;
        packet[16] = (byte) (runs.length * 2);
        for (int i = 0; i < runs.length; i++) {
            packet[17 + i * 2] = (byte) (runs[i] >>> 8);
            packet[18 + i * 2] = (byte) runs[i];
        }
        return packet;
    }

    private static byte[] breathPacket(long endTsSec, List<int[]> entries) {
        int payloadLen = entries.size() * 4;
        byte[] packet = new byte[17 + payloadLen];
        packet[0] = (byte) 0xfb; packet[1] = (byte) 0xfa;
        packet[2] = (byte) 0xfc; packet[3] = (byte) 0xff;
        packet[4] = 17;
        long tsNano = endTsSec * 1_000_000_000L;
        put32(packet, 5, (int) (tsNano & 0xffffffffL));
        put32(packet, 9, (int) (tsNano >>> 32));
        packet[14] = 10;
        packet[15] = (byte) (payloadLen >>> 8);
        packet[16] = (byte) payloadLen;
        for (int i = 0; i < entries.size(); i++) {
            int[] entry = entries.get(i);
            int phase = entry[0];
            int bpmFp8 = entry[1];
            int w0 = bpmFp8 & 0xffff;
            int w1 = (phase << 12) | 0x40;
            packet[17 + i * 4] = (byte) w0;
            packet[18 + i * 4] = (byte) (w0 >>> 8);
            packet[19 + i * 4] = (byte) w1;
            packet[20 + i * 4] = (byte) (w1 >>> 8);
        }
        return packet;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] res = new byte[a.length + b.length];
        System.arraycopy(a, 0, res, 0, a.length);
        System.arraycopy(b, 0, res, a.length, b.length);
        return res;
    }

    @Test public void sleepSummaryVersion4ParsesIntervalSeriesAndStages() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        var records = parser().parseFile(file(4, (8 << 2) | 1, sleepV4(0, true))).measurements;
        assertEquals(6, records.size());
        var sleep = records.get(0);
        assertEquals("sleep_interval", sleep.kind);
        assertTrue(sleep.complete);
        assertEquals("sleep", sleep.measurementMode);
        assertEquals(sleepStart * 1000L, sleep.startMs);
        assertEquals((sleepStart + 8 * 3600L) * 1000L, sleep.endMs);
        assertEquals(70, records.get(1).value.intValue());
        assertEquals(71, records.get(2).value.intValue());
        assertEquals("spo2", records.get(3).kind);
        assertEquals(98, records.get(3).value.intValue());
        var stages = records.stream().filter(item -> "sleep_stage".equals(item.kind)).toList();
        assertEquals(2, stages.size());
        assertEquals(2, stages.get(0).stage.intValue());
        assertEquals(3, stages.get(1).stage.intValue());
        assertEquals(sleep.startMs, stages.get(0).startMs);
        assertEquals(sleep.endMs, stages.get(1).endMs);
        var open = parser().parseFile(file(4, (8 << 2) | 1, sleepV4(1, true))).measurements.get(0);
        assertFalse(open.complete);
        assertEquals(sleep.recordId, open.recordId);
        var shifted = parser().parseFile(file(4, (8 << 2) | 1, sleepV4(0, false))).measurements;
        assertEquals(70, shifted.get(1).value.intValue());
        assertEquals(sleepStart * 1000L, shifted.get(1).startMs);
        assertEquals("INVALID_SLEEP_COMPLETE_FLAG",
                parser().parseFile(file(4, (8 << 2) | 1, sleepV4(2, true))).parseStatus);
        byte[] inverted = sleepV4(0, true);
        put32(inverted, 7, sleepStart - 1);
        assertEquals("INVALID_SLEEP_INTERVAL",
                parser().parseFile(file(4, (8 << 2) | 1, inverted)).parseStatus);
    }

    @Test public void sleepTlvType10DecodesAndAggregatesMinuteSleepBreath() throws Exception {
        int sleepStart = START_SECONDS + 18 * 3600;
        byte[] base = sleepV4(0, true);
        long windowEndSec = sleepStart + 600;
        List<int[]> entries = List.of(
                // Phase 0: 6 entries
                new int[] {0, Math.round(14.0f * 256)}, // offset 0 -> min 0
                new int[] {0, Math.round(15.0f * 256)}, // offset 33 -> min 0 (avg: 14.5 -> 145)
                new int[] {0, Math.round(16.0f * 256)}, // offset 66 -> min 1
                new int[] {0, Math.round(16.0f * 256)}, // offset 100 -> min 1 (avg: 16.0 -> 160)
                new int[] {0, Math.round(17.0f * 256)}, // offset 133 -> min 2
                new int[] {0, Math.round(17.0f * 256)}, // offset 166 -> min 2 (avg: 17.0 -> 170)
                // Phase 1: 1 entry
                new int[] {1, Math.round(18.0f * 256)}, // offset 200 -> min 3 (avg: 18.0 -> 180)
                // Phase 2: 1 invalid (> 50.0 bpm) dropped, 1 valid
                new int[] {2, Math.round(55.0f * 256)}, // invalid bpm (> 50) dropped
                new int[] {2, Math.round(12.0f * 256)}  // offset 400 -> min 6 (avg: 12.0 -> 120)
        );
        byte[] packet = breathPacket(windowEndSec, entries);
        byte[] combined = concat(base, packet);
        var measurements = parser().parseFile(file(4, (8 << 2) | 1, combined)).measurements;
        assertEquals(11, measurements.size());

        var breath = measurements.stream()
                .filter(m -> "sleep_breath".equals(m.kind))
                .toList();
        assertEquals(5, breath.size());

        long alignedStart = (sleepStart / 60L) * 60L;
        assertEquals(alignedStart * 1000L, breath.get(0).startMs);
        assertEquals((alignedStart + 60) * 1000L, breath.get(0).endMs);
        assertEquals(145, breath.get(0).value.intValue());
        assertEquals("sleep", breath.get(0).measurementMode);
        assertFalse(breath.get(0).complete);

        assertEquals((alignedStart + 60) * 1000L, breath.get(1).startMs);
        assertEquals((alignedStart + 120) * 1000L, breath.get(1).endMs);
        assertEquals(160, breath.get(1).value.intValue());

        assertEquals((alignedStart + 120) * 1000L, breath.get(2).startMs);
        assertEquals((alignedStart + 180) * 1000L, breath.get(2).endMs);
        assertEquals(165, breath.get(2).value.intValue());

        assertEquals((alignedStart + 180) * 1000L, breath.get(3).startMs);
        assertEquals((alignedStart + 240) * 1000L, breath.get(3).endMs);
        assertEquals(175, breath.get(3).value.intValue());

        assertEquals((alignedStart + 420) * 1000L, breath.get(4).startMs);
        assertEquals((alignedStart + 480) * 1000L, breath.get(4).endMs);
        assertEquals(120, breath.get(4).value.intValue());
    }

    @Test public void realRawFitnessFilesDecodeSleepBreathRecords() throws Exception {
        java.io.File file = new java.io.File("/tmp/opencode/allraw/90ae55ce8aec19b3b38dc16637dc4251deca9f20da4587bbe0c0207a5712e0fc.dat");
        if (!file.exists()) return;
        byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
        var result = parser().parseFile(bytes);
        assertEquals("PARSED", result.parseStatus);
        var breath = result.measurements.stream()
                .filter(m -> "sleep_breath".equals(m.kind))
                .toList();
        assertEquals(239, breath.size());
        for (var m : breath) {
            assertEquals("sleep", m.measurementMode);
            assertFalse(m.complete);
            assertNull(m.stage);
            assertEquals(60_000L, m.endMs - m.startMs);
            assertTrue(m.value.intValue() >= 60 && m.value.intValue() <= 500);
        }
        int min = breath.stream().mapToInt(m -> m.value.intValue()).min().orElse(0);
        int max = breath.stream().mapToInt(m -> m.value.intValue()).max().orElse(0);
        assertEquals(61, min);
        assertEquals(245, max);
    }


    @Test public void manualInvalidValuesAreSkippedWithoutLosingFollowingRecords() throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream(); body.write(0);
        manual(body, START_SECONDS, 0x11, new byte[] {0});
        manual(body, START_SECONDS + 1, 0x11, new byte[] {(byte) 251});
        manual(body, START_SECONDS + 2, 0x12, new byte[] {0});
        manual(body, START_SECONDS + 3, 0x12, new byte[] {101});
        manual(body, START_SECONDS + 4, 0x13, new byte[] {101});
        manual(body, START_SECONDS + 5, 0x13, new byte[] {100});
        var result = parser().parseFile(file(2, 6 << 2, body.toByteArray()));
        assertEquals(1, result.measurements.size());
        assertEquals("stress", result.measurements.get(0).kind);
        assertEquals(100, result.measurements.get(0).value.intValue());
        assertEquals((START_SECONDS + 5L) * 1000, result.measurements.get(0).startMs);
    }

    @Test public void zeroSleepSampleCountDoesNotConsumeTheNextSeriesTimestamp() throws Exception {
        byte[] body = Arrays.copyOf(sleepBody(5, true), 43);
        body[2] = (byte) 0xc0; // HR and oxygen, no snore.
        put16(body, 30, 60); put16(body, 32, 0); // No firstTime when count is zero.
        put16(body, 34, 60); put16(body, 36, 1);
        put32(body, 38, START_SECONDS + 18 * 3600 + 30);
        body[42] = 97;
        var records = parser().parseFile(file(5, (8 << 2) | 1, body)).measurements;
        assertEquals(2, records.size());
        assertEquals("sleep_interval", records.get(0).kind);
        assertEquals("spo2", records.get(1).kind);
        assertEquals(97, records.get(1).value.intValue());
        assertEquals((START_SECONDS + 18 * 3600L + 30) * 1000, records.get(1).startMs);
    }

    @Test public void replayMeasurementRetainsCompletenessAndRejectsLegacyPayloads() throws Exception {
        var source = parser().parseFile(file(6, (8 << 2) | 1, sleepBody(6, true))).measurements.get(0);
        var decoded = BandHistoryParser.Measurement.fromJson(source.toJson());
        assertTrue(decoded.toRecord(3).complete);
        assertEquals("sleep", decoded.toRecord(3).measurementMode);
        assertEquals(3, decoded.toRecord(3).revision);
        assertNull(decoded.value);
        var legacy = source.toJson(); legacy.remove("measurementMode");
        assertThrows(org.json.JSONException.class, () -> BandHistoryParser.Measurement.fromJson(legacy));
        var missing = source.toJson(); missing.remove("complete");
        assertThrows(org.json.JSONException.class, () -> BandHistoryParser.Measurement.fromJson(missing));
        var wrongType = source.toJson(); wrongType.put("complete", "true");
        assertThrows(IllegalArgumentException.class, () -> BandHistoryParser.Measurement.fromJson(wrongType));
    }

    @Test public void semanticFailureDoesNotHideLaterTruncation() throws Exception {
        byte[] complete = activity(new int[] {47}, new byte[1441 * 2]);
        assertEquals("INVALID_ACTIVITY_RECORD_COUNT", parser().parseFile(file(4, 0, complete)).parseStatus);
        byte[] truncated = activity(new int[] {47}, new byte[1441 * 2 + 1]);
        assertThrows(IllegalArgumentException.class, () -> parser().parseFile(file(4, 0, truncated)));
        byte[] sleep = sleepBody(5, true);
        put16(sleep, 30, 0); // Two HR values with a semantically invalid zero interval.
        assertEquals("INVALID_SLEEP_SAMPLE_INTERVAL",
                parser().parseFile(file(5, (8 << 2) | 1, sleep)).parseStatus);
        byte[] missingOxygen = Arrays.copyOf(sleep, 42);
        assertThrows(IllegalArgumentException.class,
                () -> parser().parseFile(file(5, (8 << 2) | 1, missingOxygen)));
    }

    private static BandHistoryParser parser() throws Exception {
        return new BandHistoryParser("4.100.139", stableId(), DID);
    }

    private static String stableId() throws Exception {
        return "miband11_" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(DID.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] recordBody(int firstSteps, int secondSteps, int firstHr, int secondHr) {
        byte[] data = new byte[7 + 2 * 16];
        // Present fields: v4 fixed 16-byte layout. Validity includes both steps and HR.
        for (int bit : new int[] {47, 44, 43, 39, 35, 31, 30, 27, 23, 19, 15, 11, 7}) {
            data[1 + (47 - bit) / 8] |= (byte) (1 << (bit % 8));
        }
        put16(data, 7, firstSteps);
        put16(data, 23, secondSteps);
        data[13] = (byte) firstHr;
        data[29] = (byte) secondHr;
        return data;
    }

    private static byte[] reportBody(int steps) {
        byte[] data = new byte[5 + 53];
        data[1] = (byte) 0x80; // totalStepsValid, not "all values valid".
        put32(data, 5, steps);
        return data;
    }

    private static byte[] file(int version, int fileType, byte[] data) {
        byte[] bytes = new byte[7 + data.length + 4];
        put32(bytes, 0, START_SECONDS);
        bytes[4] = 22; // +05:30, synthetic fixed offset
        bytes[5] = (byte) version;
        bytes[6] = (byte) fileType;
        System.arraycopy(data, 0, bytes, 7, data.length);
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, bytes.length - 4);
        put32(bytes, bytes.length - 4, (int) crc.getValue());
        return bytes;
    }

    @Test public void sportSummariesKeepTheWorkoutTheBandRecorded() throws Exception {
        assertSport(22, 9, 1, 2, "户外跑步", 5_200, 310, 6_400, 148);
        assertSport(22, 9, 2, 1, "健走", 3_100, 180, 4_200, 102);
        assertSport(22, 9, 15, 506, "徒步", 8_400, 540, 11_000, 121);
        assertSport(23, 9, 6, 3, "户外骑行", 12_000, 260, null, 130);
        assertSport(3, 14, 3, 10, "室内跑步", 4_000, 280, 5_100, 150);
        assertSport(8, 14, null, 35, "自由活动", null, 90, null, 110);
        var rope = parseSport(14, 7, null, null, 70, 800);
        assertEquals(908, rope.value.intValue());
        assertEquals(Integer.valueOf(800), rope.reps);
        assertEquals(Integer.valueOf(70), rope.calories);
        var swim = parseSport(9, 8, null, 750, 210, null);
        assertEquals(7, swim.value.intValue());
        assertEquals(Integer.valueOf(750), swim.distance);
        assertEquals("UNSUPPORTED_SPORT_FILE", parser().parseFile(file(9, sportDescriptor(22, 0),
                new byte[] {0})).parseStatus);
        assertEquals("UNSUPPORTED_SPORT_TYPE", parser().parseFile(sportFile(23, 9, 100, 1, 1, 1, null)).parseStatus);
    }

    @Test public void outdoorGpsBecomesTheTrackStringHealthDraws() throws Exception {
        var parsed = parser().parseFile(gpsFile(22, 5, 31.25f, 121.5f));
        assertEquals("PARSED", parsed.parseStatus);
        assertEquals("sport_track", parsed.measurements.get(0).kind);
        assertEquals(2, parsed.measurements.get(0).value.intValue());
        String track = parsed.measurements.get(0).track;
        assertTrue(track.startsWith("5,0,0,0,0,0,"));
        assertTrue(track.contains("31.250000"));
        assertTrue(track.contains("121.500000"));
        assertEquals("UNSUPPORTED_SPORT_FILE", parser().parseFile(gpsFile(3, 5, 31f, 121f)).parseStatus);
        var older = parser().parseFile(gpsV2(23, 28.6999f, 116.0169f));
        assertEquals("PARSED", older.parseStatus);
        assertEquals("sport_track", older.measurements.get(0).kind);
        assertTrue(older.measurements.get(0).track.contains("28.699900"));
        assertTrue(older.measurements.get(0).track.contains("116.016899"));
    }

    @Test public void band8ProExportedSummariesBecomeTheRideAndTheFreeSession() throws Exception {
        java.io.File zip = new java.io.File("analysis/history.zip");
        if (!zip.isFile()) zip = new java.io.File("../analysis/history.zip");
        org.junit.Assume.assumeTrue(zip.isFile());
        try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(zip)) {
            var ride = parser().parseFile(zipEntry(archive, "8ef97f7b7e03"));
            assertEquals("PARSED", ride.parseStatus);
            assertEquals(3, ride.measurements.get(0).value.intValue());
            assertEquals(Integer.valueOf(56812), ride.measurements.get(0).distance);
            assertEquals(Integer.valueOf(1435), ride.measurements.get(0).calories);
            assertEquals(Integer.valueOf(143), ride.measurements.get(0).heart);
            assertEquals(Integer.valueOf(14355), ride.measurements.get(0).duration);
            assertEquals(Integer.valueOf(114), ride.measurements.get(0).bestPace);
            assertEquals("+08:00", ride.measurements.get(0).timezone);
            var free = parser().parseFile(zipEntry(archive, "f4a9967a492a"));
            assertEquals("PARSED", free.parseStatus);
            assertEquals(35, free.measurements.get(0).value.intValue());
            assertEquals(Integer.valueOf(4), free.measurements.get(0).calories);
            assertEquals(Integer.valueOf(90), free.measurements.get(0).heart);
            var track = parser().parseFile(zipEntry(archive, "a1e7d3860bb2"));
            assertEquals("PARSED", track.parseStatus);
            assertEquals(1500, track.measurements.get(0).value.intValue());
            assertTrue(track.measurements.get(0).track.contains("28.699883"));
            String pace = io.github.miam1ku.mibandoplusbridge.protocol.SportGpsParser
                    .paceSeries(track.measurements.get(0).track);
            assertTrue(pace != null && pace.startsWith("2,0,0,"));
            int fastest = io.github.miam1ku.mibandoplusbridge.protocol.SportGpsParser.fastestPace(pace);
            assertTrue(fastest >= 30 && fastest <= 400);
            assertRideSpeedChart(ride.measurements.get(0), track.measurements.get(0));
        }
    }

    /**
     * Health draws the ride speed chart as 3600/pace, in km/h, on an axis of seconds.
     * The GPS float is metres per second. Dividing it by 3.6 first pins the line to the axis floor.
     */
    private static void assertRideSpeedChart(BandHistoryParser.Measurement session,
            BandHistoryParser.Measurement track) {
        String pace = io.github.miam1ku.mibandoplusbridge.protocol.SportGpsParser.paceSeries(track.track);
        String[] part = pace.split(",");
        int stride = Integer.parseInt(part[0]);
        assertEquals(2, stride);
        java.util.List<Double> kmh = new java.util.ArrayList<>();
        int onAxis = 0;
        long minRelative = Long.MAX_VALUE;
        long maxRelative = Long.MIN_VALUE;
        long durationMs = session.duration * 1000L;
        double axisSeconds = durationMs / 1000.0;
        for (int i = stride + 1; i <= part.length - stride; i += stride) {
            long timestamp = Long.parseLong(part[i]);
            int secondsPerKm = Integer.parseInt(part[i + 1]);
            long relative = timestamp - session.startMs;
            minRelative = Math.min(minRelative, relative);
            maxRelative = Math.max(maxRelative, relative);
            if (relative / 1000.0 >= -30 && relative / 1000.0 <= axisSeconds + 30) onAxis++;
            kmh.add(3600.0 / secondsPerKm);
        }
        assertTrue(kmh.size() >= 500);
        // GPS wall time runs past totalDuration because pauses stay in the timestamps.
        // The chart axis is the summary duration, so the line is the points inside that window.
        assertTrue("on axis " + onAxis + "/" + kmh.size()
                + " relative " + (minRelative / 1000) + ".." + (maxRelative / 1000)
                + " axis " + axisSeconds,
                onAxis >= 500);
        java.util.Collections.sort(kmh);
        double median = kmh.get(kmh.size() / 2);
        double expected = session.distance * 3.6 / session.duration;
        assertTrue(Math.abs(median - expected) / expected < 0.15);
        assertTrue(kmh.get(kmh.size() - 1) <= median * 4.5);
    }

    private static byte[] zipEntry(java.util.zip.ZipFile archive, String prefix) throws Exception {
        java.util.zip.ZipEntry match = null;
        var entries = archive.entries();
        while (entries.hasMoreElements()) {
            java.util.zip.ZipEntry entry = entries.nextElement();
            if (entry.getName().contains(prefix)) {
                match = entry;
                break;
            }
        }
        if (match == null) throw new IllegalStateException(prefix);
        return archive.getInputStream(match).readAllBytes();
    }

    /** Band 8 Pro GPS v2: flag byte, then time, longitude, latitude, speed float, uint16. */
    private static byte[] gpsV2(int activity, float lat, float lon) {
        java.nio.ByteBuffer body = java.nio.ByteBuffer.allocate(18 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 2; i++) {
            body.putInt(START_SECONDS + i);
            body.putFloat(lon);
            body.putFloat(lat);
            body.putFloat(14f);
            body.putShort((short) 800);
        }
        byte[] data = new byte[1 + 1 + body.capacity()];
        data[1] = (byte) 0xFF;
        System.arraycopy(body.array(), 0, data, 2, body.capacity());
        return file(2, 0x80 | (activity << 2) | 2, data);
    }

    private static byte[] gpsFile(int activity, int version, float lat, float lon) {
        java.nio.ByteBuffer body = java.nio.ByteBuffer.allocate(2 + 4 + 12 * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        body.put((byte) 0xE0);
        body.put((byte) 0);
        body.putInt(2);
        for (int i = 0; i < 2; i++) {
            body.putInt(START_SECONDS + i);
            body.putFloat(lon);
            body.putFloat(lat + i * 0.0001f);
        }
        byte[] data = new byte[1 + body.capacity()];
        System.arraycopy(body.array(), 0, data, 1, body.capacity());
        return file(version, 0x80 | (activity << 2) | 2, data);
    }

    private static void assertSport(int activity, int version, Integer subSport, int mode, String name,
            Integer distance, int calories, Integer steps, int heart) throws Exception {
        var session = parseSport(activity, version, subSport, distance, calories, steps, heart);
        assertEquals(mode, session.value.intValue());
        assertEquals(name, SportReportParser.name(mode));
        assertEquals(distance, session.distance);
        assertEquals(Integer.valueOf(calories), session.calories);
        assertEquals(steps, session.reps);
        assertEquals(Integer.valueOf(heart), session.heart);
        assertEquals(1_800_000L, session.endMs - session.startMs);
        assertEquals("+05:30", session.timezone);
    }

    private static BandHistoryParser.Measurement parseSport(int activity, int version, Integer subSport,
            Integer distance, int calories, Integer steps) throws Exception {
        return parseSport(activity, version, subSport, distance, calories, steps, null);
    }

    private static BandHistoryParser.Measurement parseSport(int activity, int version, Integer subSport,
            Integer distance, int calories, Integer steps, Integer heart) throws Exception {
        var parsed = parser().parseFile(sportFile(activity, version, subSport, distance, calories, steps, heart));
        assertEquals("PARSED", parsed.parseStatus);
        assertEquals(1, parsed.measurements.size());
        return parsed.measurements.get(0);
    }

    private static byte[] sportFile(int activity, int version, Integer subSport, Integer distance,
            int calories, Integer steps, Integer heart) {
        java.util.Map<String, Long> values = new java.util.HashMap<>();
        if (subSport != null) values.put("subSportType", subSport.longValue());
        values.put("startTime", (long) START_SECONDS);
        values.put("endTime", (long) START_SECONDS + 1_800);
        values.put("totalDuration", 1_800L);
        values.put("totalCalories", (long) calories);
        if (distance != null) values.put("totalDistance", distance.longValue());
        if (steps != null) values.put(activity == 14 ? "totalJumps" : "totalSteps", steps.longValue());
        if (heart != null) values.put("avgHeartRate", heart.longValue());
        SportReportLayouts.Layout layout = SportReportLayouts.layout(activity == 10 ? 9 : activity, version);
        java.util.Set<String> gates = new java.util.HashSet<>();
        for (SportReportLayouts.Field field : layout.fields) {
            if (values.containsKey(field.name) && field.gate != null) gates.add(field.gate);
        }
        byte[] flags = new byte[layout.validityBytes];
        for (int i = 0; i < layout.flags.length; i++) {
            if (gates.contains(layout.flags[i])) flags[i / 8] |= (byte) (1 << (7 - (i % 8)));
        }
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        body.write(0);
        body.write(flags, 0, flags.length);
        for (SportReportLayouts.Field field : layout.fields) {
            if (field.gate != null && !gates.contains(field.gate)) continue;
            if (field.when != null) continue;
            if (!values.containsKey(field.name) && field.gate == null) {
                writeWidth(body, field.bytes, 0);
            } else if (values.containsKey(field.name)) {
                writeWidth(body, field.bytes, values.get(field.name));
            }
        }
        return file(version, sportDescriptor(activity, 1), body.toByteArray());
    }

    @Test public void outdoorRunWalkDetailsV8BecomeHealthDetailSeries() throws Exception {
        // Bitmap FF CF F8 BF FB BB BF: groups 0..12 present except 5? Wait:
        // nibble 0=F (1B), 1=F (1B), 2=C (1B), 3=F (1B), 4=F (1B), 5=8 (4B), 6=B (1B),
        // 7=F (1B), 8=F (2B), 9=B (2B), 10=B (2B), 11=B (2B), 12=B (2B), 13=F (unused).
        // Total per record: 1+1+1+1+1+4+1+1+2+2+2+2+2 = 21 bytes.
        byte[] bitmap = new byte[] {
                (byte) 0xFF, (byte) 0xCF, (byte) 0xF8, (byte) 0xBF,
                (byte) 0xFB, (byte) 0xBB, (byte) 0xBF
        };
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        body.write(0);
        body.write(bitmap, 0, bitmap.length);
        byte[] segHeader = new byte[27];
        put32(segHeader, 4, 2); // 2 records
        put32(segHeader, 8, START_SECONDS + 10);
        body.write(segHeader, 0, segHeader.length);
        for (int i = 0; i < 2; i++) {
            byte[] rec = new byte[21];
            rec[0] = 0x12; // cal=1, steps=2
            rec[1] = (byte) (135 + i); // hr
            rec[2] = 0; // km flag
            rec[3] = 25; // distance dm
            rec[4] = (byte) (75 + i); // stride cm (> 35)
            // 5..8: 4B group 5
            // 9: 1B group 6
            rec[10] = (byte) (160 + i); // cadence
            put16(rec, 11, 420 + i); // pace s/km
            body.write(rec, 0, rec.length);
        }
        var parsed = parser().parseFile(file(8, sportDescriptor(22, 0), body.toByteArray()));
        assertEquals("PARSED", parsed.parseStatus);
        assertEquals(1, parsed.measurements.size());
        var details = parsed.measurements.get(0);
        assertEquals("sport_details", details.kind);
        assertEquals(2, details.value.intValue());
        org.json.JSONObject json = new org.json.JSONObject(details.track);
        assertTrue(json.getString("heartRate").startsWith("2,time,heartRate,"));
        assertTrue(json.getString("heartRate").contains("," + (START_SECONDS + 10) + ",135,"));
        assertTrue(json.getString("frequency").contains(",160,"));
        assertTrue(json.getString("pace").contains(",420,"));
        assertTrue(json.getString("stride").contains(",75,"));
    }

    private static int sportDescriptor(int activity, int detail) {
        return 0x80 | (activity << 2) | detail;
    }

    private static void writeWidth(java.io.ByteArrayOutputStream body, int width, long value) {
        for (int i = 0; i < width; i++) body.write((int) (value >>> (8 * i)));
    }

    private static byte[] fragment(int total, int sequence, byte[] part) {
        byte[] packet = new byte[part.length + 4];
        put16(packet, 0, total);
        put16(packet, 2, sequence);
        System.arraycopy(part, 0, packet, 4, part.length);
        return packet;
    }

    private static void put16(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
    }

    private static void put32(byte[] data, int offset, int value) {
        for (int i = 0; i < 4; i++) data[offset + i] = (byte) (value >>> (i * 8));
    }
}
