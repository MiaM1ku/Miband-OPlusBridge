// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.ByteString;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.LocationFix;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.OpenRequest;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.StatusEvent;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public final class BandWorkoutCommandTest {
    @Test public void openReplyVariantsEncodeExpectedFields() {
        XiaomiProto.Command ok = BandWorkoutCommand.openReplyGpsReady();
        assertEquals(8, ok.getType());
        assertEquals(30, ok.getSubtype());
        assertTrue(ok.getHealth().hasWorkoutOpenReply());
        assertEquals(0, ok.getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, ok.getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(2, ok.getHealth().getWorkoutOpenReply().getUnknown3());

        XiaomiProto.Command denied = BandWorkoutCommand.openReplyNoPermission();
        assertEquals(8, denied.getType());
        assertEquals(30, denied.getSubtype());
        assertEquals(3, denied.getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, denied.getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(10, denied.getHealth().getWorkoutOpenReply().getUnknown3());

        XiaomiProto.Command noBg = BandWorkoutCommand.openReplyNoBackgroundPermission();
        assertEquals(8, noBg.getType());
        assertEquals(30, noBg.getSubtype());
        assertEquals(5, noBg.getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, noBg.getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(10, noBg.getHealth().getWorkoutOpenReply().getUnknown3());
    }

    @Test public void locationEncodesSecondsWgs84AndOptionalAccuracies() {
        LocationFix fix = new LocationFix(
                1_750_000_123_987L,
                31.230416,
                121.473701,
                14.5,
                3.25f,
                182.5f,
                4.2f,
                6.8f);
        XiaomiProto.Command cmd = BandWorkoutCommand.location(fix);
        assertEquals(8, cmd.getType());
        assertEquals(48, cmd.getSubtype());
        assertTrue(cmd.getHealth().hasWorkoutLocation());

        XiaomiProto.WorkoutLocation loc = cmd.getHealth().getWorkoutLocation();
        assertEquals(2, loc.getUnknown1());
        assertEquals(1_750_000_123, loc.getTimestamp());
        assertEquals(121.473701, loc.getLongitude(), 1e-9);
        assertEquals(31.230416, loc.getLatitude(), 1e-9);
        assertEquals(14.5, loc.getAltitude(), 1e-9);
        assertEquals(3.25f, loc.getSpeed(), 1e-6f);
        assertEquals(182.5f, loc.getBearing(), 1e-6f);
        assertTrue(loc.hasHorizontalAccuracy());
        assertEquals(4.2f, loc.getHorizontalAccuracy(), 1e-6f);
        assertTrue(loc.hasVerticalAccuracy());
        assertEquals(6.8f, loc.getVerticalAccuracy(), 1e-6f);
    }

    @Test public void locationOmitsNonFiniteAccuraciesAndNormalizesOptionalScalars() {
        LocationFix fix = new LocationFix(
                1_750_000_000_000L,
                39.9042,
                116.4074,
                Double.NaN,
                -1.0f,
                Float.POSITIVE_INFINITY,
                Float.NaN,
                -3.0f);
        XiaomiProto.WorkoutLocation loc = BandWorkoutCommand.location(fix).getHealth().getWorkoutLocation();
        assertEquals(0.0, loc.getAltitude(), 1e-9);
        assertEquals(0f, loc.getSpeed(), 1e-6f);
        assertEquals(0f, loc.getBearing(), 1e-6f);
        assertFalse(loc.hasHorizontalAccuracy());
        assertFalse(loc.hasVerticalAccuracy());
    }

    @Test public void invalidFixesAreRejected() {
        assertFalse(BandWorkoutCommand.isValidFix(null));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(0L, 31.2, 121.4, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, 0.0, 0.0, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, Double.NaN, 121.4, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, 31.2, Double.POSITIVE_INFINITY, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, 90.1, 121.4, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, -90.1, 121.4, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, 31.2, 180.1, 0, 0, 0, 5, 5)));
        assertFalse(BandWorkoutCommand.isValidFix(new LocationFix(1_700_000_000_000L, 31.2, -180.1, 0, 0, 0, 5, 5)));
        assertThrows(IllegalArgumentException.class, () -> BandWorkoutCommand.location(
                new LocationFix(1_700_000_000_000L, 0.0, 0.0, 0, 0, 0, 5, 5)));
    }

    @Test public void parseOpenWatchAcceptsOutdoorSportsAndFiltersSaaSynthetic() {
        XiaomiProto.Command run = XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(30)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutOpenWatch(XiaomiProto.WorkoutOpenWatch.newBuilder()
                                .setSport(1).setUnknown2(2)))
                .build();
        OpenRequest parsed = BandWorkoutCommand.parseOpenWatch(run);
        assertNotNull(parsed);
        assertEquals(1, parsed.sport());
        assertEquals(2, parsed.unknown2());

        XiaomiProto.Command saa = XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(30)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutOpenWatch(XiaomiProto.WorkoutOpenWatch.newBuilder()
                                .setSport(810).setUnknown2(2).setMode(810)))
                .build();
        assertNull(BandWorkoutCommand.parseOpenWatch(saa));

        XiaomiProto.Command wrongType = run.toBuilder().setType(7).build();
        assertNull(BandWorkoutCommand.parseOpenWatch(wrongType));

        XiaomiProto.Command nonZeroStatus = run.toBuilder().setStatus(1).build();
        assertNull(BandWorkoutCommand.parseOpenWatch(nonZeroStatus));
    }

    @Test public void parseStatusWatchParsesStatesAndFiltersSaaAndInvalidStatus() {
        XiaomiProto.Command finished = XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(26)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutStatusWatch(XiaomiProto.WorkoutStatusWatch.newBuilder()
                                .setTimestamp(1_750_000_500)
                                .setSport(6)
                                .setStatus(BandWorkoutCommand.STATUS_FINISHED)
                                .setActivityFileIds(ByteString.copyFrom(new byte[]{1, 2, 3}))))
                .build();
        StatusEvent event = BandWorkoutCommand.parseStatusWatch(finished);
        assertNotNull(event);
        assertEquals(1_750_000_500, event.timestampSec());
        assertEquals(6, event.sport());
        assertEquals(BandWorkoutCommand.STATUS_FINISHED, event.status());
        assertTrue(event.hasActivityFiles());

        XiaomiProto.Command saa = XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(26)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutStatusWatch(XiaomiProto.WorkoutStatusWatch.newBuilder()
                                .setSport(810).setStatus(BandWorkoutCommand.STATUS_STARTED)))
                .build();
        assertNull(BandWorkoutCommand.parseStatusWatch(saa));

        XiaomiProto.Command badStatus = XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(26)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutStatusWatch(XiaomiProto.WorkoutStatusWatch.newBuilder()
                                .setSport(1).setStatus(99)))
                .build();
        assertNull(BandWorkoutCommand.parseStatusWatch(badStatus));
    }
}
