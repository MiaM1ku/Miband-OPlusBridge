// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Decodes Xiaomi outdoor run/walk detail records (sport flag set, detail type 0, v5/v8)
 * into OPPO Health {@code OneTimeSport.data} time series (heart rate, cadence, pace, stride).
 */
public final class SportDetailsParser {
    private static final int MAX_POINTS = 1500;
    private static final int[] RUN_WALK_GROUP_BYTES = {1, 1, 1, 1, 1, 4, 1, 1, 2, 2, 2, 2, 2};
    private static final int GROUP_HR = 1;
    private static final int GROUP_STEP_LENGTH = 4;
    private static final int GROUP_CADENCE = 7;
    private static final int GROUP_PACE = 8;
    private static final int STEP_LENGTH_FLOOR_CM = 35;

    private SportDetailsParser() {}

    public static Details parse(byte[] bytes) {
        if (bytes == null || bytes.length < 16) throw unsupported();
        int descriptor = bytes[6] & 0xff;
        if ((descriptor & 0x80) == 0 || (descriptor & 3) != 0) throw unsupported();
        int activity = (descriptor & 0x7f) >>> 2;
        if (activity != 22) throw unsupported();
        int version = bytes[5] & 0xff;
        if (version != 5 && version != 8) throw unsupported();
        int bitmapSize = version == 5 ? 5 : 7;
        int groupCount = version == 5 ? 9 : RUN_WALK_GROUP_BYTES.length;
        int segmentHeaderSize = version == 5 ? 17 : 27;
        if (bytes.length < 8 + bitmapSize + 4) throw unsupported();

        int recordSize = 0;
        for (int group = 0; group < groupCount; group++) {
            if ((nibble(bytes, 8, group) & 8) != 0) {
                recordSize += RUN_WALK_GROUP_BYTES[group];
            }
        }
        if (recordSize == 0) throw unsupported();

        int end = bytes.length - 4;
        int cursor = 8 + bitmapSize;
        List<long[]> points = new ArrayList<>();
        while (cursor < end) {
            if (cursor > end - segmentHeaderSize) throw unsupported();
            int count = leInt(bytes, cursor + 4);
            long ts = Integer.toUnsignedLong(leInt(bytes, cursor + 8));
            cursor += segmentHeaderSize;
            if (count < 0 || (long) count * recordSize > end - cursor) throw unsupported();
            for (int i = 0; i < count; i++) {
                long pointTs = ts++;
                int hr = 0;
                int cadence = 0;
                int pace = 0;
                int stride = 0;
                for (int group = 0; group < groupCount; group++) {
                    if ((nibble(bytes, 8, group) & 8) == 0) continue;
                    int width = RUN_WALK_GROUP_BYTES[group];
                    int value = readUnsigned(bytes, cursor, width);
                    cursor += width;
                    if (group == GROUP_HR && value >= 30 && value <= 250) {
                        hr = value;
                    } else if (group == GROUP_STEP_LENGTH && value > STEP_LENGTH_FLOOR_CM && value <= 250) {
                        stride = value;
                    } else if (group == GROUP_CADENCE && value > 0 && value <= 300) {
                        cadence = value;
                    } else if (group == GROUP_PACE && value >= 30 && value <= 7200) {
                        pace = value;
                    }
                }
                if (pointTs > 0 && (hr > 0 || cadence > 0 || pace > 0 || stride > 0)) {
                    points.add(new long[] {pointTs, hr, cadence, pace, stride});
                }
            }
        }
        if (points.size() < 2) throw unsupported();

        long headerSec = Integer.toUnsignedLong(leInt(bytes, 0));
        long firstSec = points.get(0)[0];
        long lastSec = points.get(points.size() - 1)[0];
        long startMs = (headerSec > 0 ? headerSec : firstSec) * 1000L;
        long endMs = Math.max(startMs + 1000L, Math.max(lastSec, firstSec) * 1000L);

        List<long[]> kept = downsample(points);
        String payload = buildPayload(kept);
        if (payload == null) throw unsupported();
        return new Details(startMs, endMs, kept.size(), payload);
    }

    private static String buildPayload(List<long[]> points) {
        StringBuilder hr = new StringBuilder("2,time,heartRate");
        StringBuilder cadence = new StringBuilder("2,time,frequency");
        StringBuilder pace = new StringBuilder("2,time,pace");
        StringBuilder stride = new StringBuilder("2,time,stride");
        int hrCount = 0;
        int cadenceCount = 0;
        int paceCount = 0;
        int strideCount = 0;
        for (long[] point : points) {
            long ts = point[0];
            if (point[1] > 0) {
                hr.append(',').append(ts).append(',').append(point[1]);
                hrCount++;
            }
            if (point[2] > 0) {
                cadence.append(',').append(ts).append(',').append(point[2]);
                cadenceCount++;
            }
            if (point[3] > 0) {
                pace.append(',').append(ts).append(',').append(point[3]);
                paceCount++;
            }
            if (point[4] > 0) {
                stride.append(',').append(ts).append(',').append(point[4]);
                strideCount++;
            }
        }
        JSONObject json = new JSONObject();
        try {
            if (hrCount >= 2) json.put("heartRate", hr.toString());
            if (cadenceCount >= 2) json.put("frequency", cadence.toString());
            if (paceCount >= 2) json.put("pace", pace.toString());
            if (strideCount >= 2) json.put("stride", stride.toString());
        } catch (JSONException unexpected) {
            throw new IllegalStateException(unexpected);
        }
        return json.length() == 0 ? null : json.toString();
    }

    private static List<long[]> downsample(List<long[]> points) {
        if (points.size() <= MAX_POINTS) return points;
        List<long[]> kept = new ArrayList<>(MAX_POINTS);
        int last = points.size() - 1;
        for (int i = 0; i < MAX_POINTS; i++) {
            kept.add(points.get((int) ((long) i * last / (MAX_POINTS - 1))));
        }
        return kept;
    }

    private static int nibble(byte[] bytes, int offset, int group) {
        int b = bytes[offset + group / 2] & 0xff;
        return (group % 2 == 0 ? b >>> 4 : b) & 0x0f;
    }

    private static int readUnsigned(byte[] bytes, int offset, int width) {
        int value = 0;
        for (int i = 0; i < width; i++) {
            value |= (bytes[offset + i] & 0xff) << (8 * i);
        }
        return value;
    }

    private static int leInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16)
                | ((bytes[offset + 3] & 0xff) << 24);
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("UNSUPPORTED_SPORT_FILE");
    }

    public static final class Details {
        public final long startMs;
        public final long endMs;
        public final int points;
        public final String payload;

        Details(long startMs, long endMs, int points, String payload) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.points = points;
            this.payload = payload;
        }
    }
}
