/* Copyright (C) 2023-2024 Andreas Shimokawa, José Rebelo, LuK1337, Yoran Vulker.
 * Workout GPS wire semantics adapted from Gadgetbridge XiaomiHealthService.java at
 * commit 75f923904f8504b03fabdee0987fd1c269a92278.
 */
// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/**
 * Builders and parsers for Health (type 8) phone-assisted workout GPS commands:
 * <ul>
 *   <li>{@code WorkoutOpenWatch} / {@code WorkoutOpenReply} (type 8, subtype 30)</li>
 *   <li>{@code WorkoutStatusWatch} (type 8, subtype 26)</li>
 *   <li>{@code WorkoutLocation} (type 8, subtype 48)</li>
 * </ul>
 */
public final class BandWorkoutCommand {
    public static final int TYPE = 8;
    public static final int SUBTYPE_STATUS = 26;
    public static final int SUBTYPE_OPEN = 30;
    public static final int SUBTYPE_LOCATION = 48;

    /** Sleep-as-Android synthetic workout sport code; not an outdoor GPS workout. */
    public static final int SPORT_SAA_SYNTHETIC = 810;

    public static final int STATUS_STARTED = 0;
    public static final int STATUS_RESUMED = 1;
    public static final int STATUS_PAUSED = 2;
    public static final int STATUS_FINISHED = 3;

    public static final int REPLY_GPS_OK = 0;
    public static final int REPLY_NO_PERMISSION_OR_GPS_OFF = 3;
    public static final int REPLY_NO_BACKGROUND_PERMISSION = 5;
    public static final int REPLY_UNKNOWN2_DEFAULT = 2;
    public static final int REPLY_UNKNOWN3_OK = 2;
    public static final int REPLY_UNKNOWN3_DENIED = 10;

    public static final int LOCATION_UNKNOWN1_DEFAULT = 2;

    public record OpenRequest(int sport, int unknown2, int mode) {}

    public record StatusEvent(int timestampSec, int sport, int status, boolean hasActivityFiles) {}

    public record LocationFix(
            long timeMs,
            double latitude,
            double longitude,
            double altitude,
            float speed,
            float bearing,
            float horizontalAccuracy,
            float verticalAccuracy) {}

    private BandWorkoutCommand() {}

    /**
     * Parses a watch-originated {@code WorkoutOpenWatch} (type 8, subtype 30).
     * Returns {@code null} for unrelated commands, protocol errors, or synthetic SaA workouts ({@code sport == 810}).
     */
    public static OpenRequest parseOpenWatch(XiaomiProto.Command command) {
        if (command == null || command.getType() != TYPE
                || !command.hasSubtype() || command.getSubtype() != SUBTYPE_OPEN
                || (command.hasStatus() && command.getStatus() != 0)
                || !command.hasHealth() || !command.getHealth().hasWorkoutOpenWatch()) {
            return null;
        }
        XiaomiProto.WorkoutOpenWatch open = command.getHealth().getWorkoutOpenWatch();
        int sport = open.hasSport() ? open.getSport() : 0;
        int mode = open.hasMode() ? open.getMode() : 0;
        if (sport == SPORT_SAA_SYNTHETIC || mode == SPORT_SAA_SYNTHETIC) {
            return null;
        }
        return new OpenRequest(sport, open.hasUnknown2() ? open.getUnknown2() : 0, mode);
    }

    /**
     * Parses a watch-originated {@code WorkoutStatusWatch} (type 8, subtype 26).
     * Returns {@code null} for unrelated commands, protocol errors, unknown status values,
     * or synthetic SaA workouts ({@code sport == 810}).
     */
    public static StatusEvent parseStatusWatch(XiaomiProto.Command command) {
        if (command == null || command.getType() != TYPE
                || !command.hasSubtype() || command.getSubtype() != SUBTYPE_STATUS
                || (command.hasStatus() && command.getStatus() != 0)
                || !command.hasHealth() || !command.getHealth().hasWorkoutStatusWatch()) {
            return null;
        }
        XiaomiProto.WorkoutStatusWatch watch = command.getHealth().getWorkoutStatusWatch();
        if (!watch.hasStatus()) return null;
        int status = watch.getStatus();
        if (status < STATUS_STARTED || status > STATUS_FINISHED) return null;
        int sport = watch.hasSport() ? watch.getSport() : 0;
        if (sport == SPORT_SAA_SYNTHETIC) return null;
        boolean hasFiles = watch.hasActivityFileIds() && !watch.getActivityFileIds().isEmpty();
        return new StatusEvent(watch.hasTimestamp() ? watch.getTimestamp() : 0, sport, status, hasFiles);
    }

    /** Returns {@code true} when {@code fix} carries finite, in-range, non-null-island WGS84 coordinates. */
    public static boolean isValidFix(LocationFix fix) {
        if (fix == null || fix.timeMs() <= 0L) return false;
        double lat = fix.latitude();
        double lon = fix.longitude();
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) return false;
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return false;
        return !(lat == 0.0 && lon == 0.0);
    }

    /** Builds a {@code WorkoutOpenReply} (type 8, subtype 30) with explicit fields. */
    public static XiaomiProto.Command openReply(int unknown1, int unknown2, int unknown3) {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE)
                .setSubtype(SUBTYPE_OPEN)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutOpenReply(XiaomiProto.WorkoutOpenReply.newBuilder()
                                .setUnknown1(unknown1)
                                .setUnknown2(unknown2)
                                .setUnknown3(unknown3)))
                .build();
    }

    /** {@code (0, 2, 2)}: phone GPS fix acquired and ready. */
    public static XiaomiProto.Command openReplyGpsReady() {
        return openReply(REPLY_GPS_OK, REPLY_UNKNOWN2_DEFAULT, REPLY_UNKNOWN3_OK);
    }

    /** {@code (3, 2, 10)}: no fine location permission, GPS provider disabled, or feature off. */
    public static XiaomiProto.Command openReplyNoPermission() {
        return openReply(REPLY_NO_PERMISSION_OR_GPS_OFF, REPLY_UNKNOWN2_DEFAULT, REPLY_UNKNOWN3_DENIED);
    }

    /** {@code (5, 2, 10)}: fine location granted, but background ("allow all the time") permission missing. */
    public static XiaomiProto.Command openReplyNoBackgroundPermission() {
        return openReply(REPLY_NO_BACKGROUND_PERMISSION, REPLY_UNKNOWN2_DEFAULT, REPLY_UNKNOWN3_DENIED);
    }

    /**
     * Builds a {@code WorkoutLocation} (type 8, subtype 48) from a validated {@link LocationFix}.
     *
     * @throws IllegalArgumentException if {@link #isValidFix(LocationFix)} is {@code false}
     */
    public static XiaomiProto.Command location(LocationFix fix) {
        if (!isValidFix(fix)) {
            throw new IllegalArgumentException("WORKOUT_LOCATION_INVALID");
        }
        int timestampSec = (int) (fix.timeMs() / 1_000L);
        XiaomiProto.WorkoutLocation.Builder loc = XiaomiProto.WorkoutLocation.newBuilder()
                .setUnknown1(LOCATION_UNKNOWN1_DEFAULT)
                .setTimestamp(timestampSec)
                .setLongitude(fix.longitude())
                .setLatitude(fix.latitude())
                .setAltitude(Double.isFinite(fix.altitude()) ? fix.altitude() : 0.0)
                .setSpeed(Float.isFinite(fix.speed()) && fix.speed() >= 0f ? fix.speed() : 0f)
                .setBearing(Float.isFinite(fix.bearing()) ? fix.bearing() : 0f);
        if (Float.isFinite(fix.horizontalAccuracy()) && fix.horizontalAccuracy() >= 0f) {
            loc.setHorizontalAccuracy(fix.horizontalAccuracy());
        }
        if (Float.isFinite(fix.verticalAccuracy()) && fix.verticalAccuracy() >= 0f) {
            loc.setVerticalAccuracy(fix.verticalAccuracy());
        }
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE)
                .setSubtype(SUBTYPE_LOCATION)
                .setHealth(XiaomiProto.Health.newBuilder().setWorkoutLocation(loc))
                .build();
    }
}
