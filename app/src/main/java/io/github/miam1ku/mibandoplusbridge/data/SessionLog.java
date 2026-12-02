// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Local session trace. A line carries the event name. Tokens, MAC addresses, nonces, and ciphertext stay in the caller. */
public final class SessionLog {
    static final String START_MARK = "--- module start ";
    static final int KEPT_STARTS = 3;
    static final long MAX_BYTES = 256 * 1024;
    static final long TRIM_TARGET_BYTES = 192 * 1024;
    private static final String TRIMMED_LINE = "… earlier lines trimmed\n";
    private static final Object LOCK = new Object();
    private static boolean started;

    private SessionLog() {}

    /** One marker per process. Older module starts beyond the newest three are deleted. */
    public static void start(Context context) {
        if (context == null || started) return;
        started = true;
        synchronized (LOCK) {
            try {
                File file = logFile(context);
                String existing = file.isFile()
                        ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
                if (!existing.isBlank() && !existing.contains(START_MARK)) {
                    existing = START_MARK + "legacy ---\n" + existing;
                }
                String next = retain(existing + START_MARK + Instant.now() + " ---\n");
                Files.write(file.toPath(), next.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
        }
    }

    /** Drops MAC-shaped addresses and control characters before a line is stored. */
    public static String redact(String value) {
        if (value == null || value.isBlank()) return "";
        String clean = value.replaceAll("(?i)[0-9a-f]{2}([:-][0-9a-f]{2}){5}", "mac")
                .replaceAll("[\\p{Cntrl}]+", " ").trim();
        return clean.length() > 160 ? clean.substring(0, 160) : clean;
    }

    public static void line(Context context, String message) {
        if (context == null || message == null || message.isBlank()) return;
        String row = Instant.now() + " " + message.replace('\n', ' ').replace('\r', ' ') + "\n";
        byte[] bytes = row.getBytes(StandardCharsets.UTF_8);
        synchronized (LOCK) {
            try {
                File file = logFile(context);
                if (file.length() + bytes.length > MAX_BYTES) {
                    String existing = file.isFile()
                            ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
                    String kept = retain(existing + row, TRIM_TARGET_BYTES);
                    try (FileOutputStream out = new FileOutputStream(file, false)) {
                        out.write(kept.getBytes(StandardCharsets.UTF_8));
                    }
                    return;
                }
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(bytes);
                }
            } catch (IOException ignored) { }
        }
    }

    private static final String BUNDLE = "band-debug";
    private static final int CAPTURE_FILES = 3;
    private static final long CAPTURE_BYTES = 24L * 1024 * 1024;
    /** A band log above this stays in the device-log screen; the debug zip must still send over QQ. */
    static final long DEVICE_LOG_BYTES = 48L * 1024 * 1024;

    /**
     * One archive for analysis: the session trace, the checked transport profile, and the
     * newest protocol captures. The captures are the band frames the debug window recorded.
     */
    public static File export(Context context) throws IOException {
        return export(context, null, "SKIPPED");
    }

    /**
     * @param deviceLog the band's own log bundle pulled for this export, or null
     * @param deviceLogNote a short code that says how the pull ended, written into the README
     */
    public static File export(Context context, File deviceLog, String deviceLogNote) throws IOException {
        File dir = new File(context.getCacheDir(), "debug");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("DEBUG_LOG_UNAVAILABLE");
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
                .withZone(ZoneId.systemDefault()).format(Instant.now());
        File out = new File(dir, BUNDLE + "-" + stamp + ".zip");
        StringBuilder text = new StringBuilder();
        text.append("miband-oplusbridge debug\n");
        File live = new File(context.getNoBackupFilesDir(), "live-status.txt");
        if (live.isFile() && live.length() < 512) {
            text.append("live-status ").append(new String(Files.readAllBytes(live.toPath()), StandardCharsets.UTF_8).trim()).append('\n');
        }
        File log = logFile(context);
        if (log.isFile()) text.append(new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8));
        byte[] trace = retain(text.toString()).getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(out))) {
            put(zip, "band-debug.txt", trace);
            put(zip, "transport-observation.json",
                    transport(context).getBytes(StandardCharsets.UTF_8));
            List<File> captures = pickCaptures(captureFiles(context), CAPTURE_FILES, CAPTURE_BYTES);
            String deviceLogEntry = deviceLogEntry(deviceLog);
            String note = deviceLogEntry != null ? "OK"
                    : deviceLog != null && deviceLog.isFile() ? "TOO_LARGE" : deviceLogNote;
            put(zip, "README.txt", readme(!captures.isEmpty(), deviceLogEntry, note)
                    .getBytes(StandardCharsets.UTF_8));
            for (File capture : captures) {
                put(zip, "captures/" + capture.getName(), capture);
            }
            if (deviceLogEntry != null) put(zip, deviceLogEntry, deviceLog);
        } catch (IOException failed) {
            out.delete();
            throw failed;
        }
        File[] stale = dir.listFiles((parent, name) -> name.startsWith(BUNDLE + "-") && name.endsWith(".zip"));
        if (stale != null) {
            for (File bundle : stale) {
                if (!bundle.equals(out)) bundle.delete();
            }
        }
        return out;
    }

    private static String transport(Context context) {
        org.json.JSONObject observation = TransportObservation.read(context);
        try {
            return observation.toString(2);
        } catch (org.json.JSONException invalid) {
            return observation.toString();
        }
    }

    /** Newest captures first, bounded by both count and total bytes. */
    static List<File> pickCaptures(File[] files, int maxFiles, long maxBytes) {
        if (files == null || files.length == 0 || maxFiles < 1 || maxBytes <= 0) return List.of();
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        sorted.sort(Comparator.comparingLong(File::lastModified).reversed());
        List<File> picked = new ArrayList<>();
        long total = 0;
        for (File file : sorted) {
            if (picked.size() >= maxFiles) break;
            long size = file.length();
            if (size <= 0 || total + size > maxBytes) continue;
            picked.add(file);
            total += size;
        }
        return picked;
    }

    private static File[] captureFiles(Context context) {
        File directory = new File(context.getNoBackupFilesDir(), "protocol-captures");
        return directory.listFiles((parent, name) -> name.startsWith("capture-") && name.endsWith(".jsonl"));
    }

    /** Zip path for the band log, or null when it is missing, empty, or too large to attach. */
    static String deviceLogEntry(File deviceLog) {
        if (deviceLog == null || !deviceLog.isFile()) return null;
        long size = deviceLog.length();
        if (size <= 0 || size > DEVICE_LOG_BYTES) return null;
        String name = deviceLog.getName().replaceAll("[^A-Za-z0-9._-]", "_");
        return "device-log/" + (name.isEmpty() ? "band-log.bin" : name);
    }

    static String readme(boolean hasCaptures, String deviceLogEntry, String deviceLogNote) {
        return "miband-oplusbridge 调试包\n"
                + "band-debug.txt：会话日志（已去除 MAC 与控制字符）\n"
                + "transport-observation.json：最近一次连接的传输参数（SPP/GATT、鉴权分支、RFCOMM）\n"
                + (hasCaptures
                        ? "captures/*.jsonl：协议消息采集，一行一条，payloadBase64 是原始帧；\n"
                                + "  tx/rx 是方向，capturedAtMs/elapsedRealtimeNs 是宿主时间，receivedAtMs 是模块落盘时间。\n"
                        : "captures/：本包只含会话日志与传输参数；协议采集窗口产生记录后会一并附带。\n")
                + (deviceLogEntry != null
                        ? deviceLogEntry + "：导出时从手环拉取的固件日志包（原样保存）。\n"
                        : "device-log/：手环固件日志本次留空，状态 "
                                + (deviceLogNote == null || deviceLogNote.isBlank() ? "SKIPPED" : deviceLogNote)
                                + "；手环连上后重新导出即可附带。\n");
    }

    private static void put(ZipOutputStream zip, String name, byte[] content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(System.currentTimeMillis());
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private static void put(ZipOutputStream zip, String name, File source) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(source.lastModified());
        zip.putNextEntry(entry);
        try (InputStream in = new FileInputStream(source)) {
            in.transferTo(zip);
        }
        zip.closeEntry();
    }

    /** Keeps the newest {@code keep} module starts. A single start that is still too long is cut from the tail. */
    static String retain(String text) {
        return retain(text, MAX_BYTES);
    }

    static String retain(String text, long limit) {
        if (text == null || text.isEmpty() || limit <= 0) return "";
        String kept = keepLastStarts(text, KEPT_STARTS);
        byte[] raw = kept.getBytes(StandardCharsets.UTF_8);
        while (raw.length > limit && countStarts(kept) > 1) {
            kept = keepLastStarts(kept, countStarts(kept) - 1);
            raw = kept.getBytes(StandardCharsets.UTF_8);
        }
        if (raw.length <= limit) return kept;
        int maxBytes = (int) limit;
        String head = "";
        int marker = kept.indexOf(START_MARK);
        if (marker >= 0) {
            int end = kept.indexOf('\n', marker);
            head = end < 0 ? kept.substring(marker) : kept.substring(marker, end + 1);
        }
        String prefix = head + TRIMMED_LINE;
        byte[] prefixBytes = prefix.getBytes(StandardCharsets.UTF_8);
        if (prefixBytes.length > maxBytes) {
            head = "";
            prefix = TRIMMED_LINE;
            prefixBytes = prefix.getBytes(StandardCharsets.UTF_8);
        }
        if (prefixBytes.length >= maxBytes) {
            return tailUtf8(raw, maxBytes);
        }
        int tailBudget = maxBytes - prefixBytes.length;
        int from = raw.length - tailBudget;
        while (from < raw.length && (raw[from] & 0xC0) == 0x80) from++;
        int nl = -1;
        for (int i = from; i < raw.length - 1; i++) {
            if (raw[i] == '\n') {
                nl = i;
                break;
            }
        }
        if (nl >= 0) from = nl + 1;
        String tail = new String(raw, from, raw.length - from, StandardCharsets.UTF_8);
        if (!head.isEmpty() && tail.startsWith(START_MARK)) {
            return TRIMMED_LINE + tail;
        }
        return prefix + tail;
    }

    private static String tailUtf8(byte[] raw, int maxBytes) {
        int from = Math.max(0, raw.length - maxBytes);
        while (from < raw.length && (raw[from] & 0xC0) == 0x80) from++;
        return new String(raw, from, raw.length - from, StandardCharsets.UTF_8);
    }

    static String keepLastStarts(String text, int keep) {
        if (text == null || text.isEmpty() || keep < 1) return "";
        int count = countStarts(text);
        if (count <= keep) return text;
        int at = 0;
        for (int i = 0; i <= count - keep; i++) {
            at = text.indexOf(START_MARK, at);
            if (i < count - keep) at += START_MARK.length();
        }
        return at < 0 ? text : text.substring(at);
    }

    private static int countStarts(String text) {
        int count = 0;
        for (int from = 0; (from = text.indexOf(START_MARK, from)) >= 0; from += START_MARK.length()) count++;
        return count;
    }

    private static File logFile(Context context) {
        return new File(context.getNoBackupFilesDir(), "session-log.txt");
    }
}
