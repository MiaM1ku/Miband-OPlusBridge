// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Air quality for a place whose OHealth weather comes without one.
 * Runs inside OHealth next to its location fix, so the position never reaches the bridge.
 * An answer is reused for an hour and a failure for ten minutes, so the 30-minute weather poll
 * asks each service at most once an hour. A fresh lookup skips that memory once, for the first
 * request after the user changes the air quality settings, and refills it. Requests and answers
 * are never logged: a WAQI address carries the user's token.
 */
public final class AirQualityClient {
    /** {@code credit} names the agencies behind a station reading; null where the source needs none. */
    public record Reading(int index, String source, String credit) {}

    public interface Download {
        String get(String url) throws IOException;
    }

    static final long FRESH_MS = 60 * 60_000L;
    static final long RETRY_MS = 10 * 60_000L;
    private static final int REMEMBERED = 4;
    private static final int TIMEOUT_MS = 4_000;
    private static final int MAX_BODY = 64 * 1024;

    private record Entry(Reading reading, long atMs) {}

    private final Download download;
    private final LongSupplier clock;
    private final LinkedHashMap<String, Entry> recent = new LinkedHashMap<>();

    /** {@code clock} is a monotonic millisecond clock, such as {@code SystemClock::elapsedRealtime}. */
    public AirQualityClient(Download download, LongSupplier clock) {
        this.download = download;
        this.clock = clock;
    }

    /** The parsed reading, or null when the service has none or cannot be reached. */
    public Reading fetch(String url, Function<String, Reading> parse) {
        return fetch(url, parse, false);
    }

    /** {@code fresh} asks the service even when an answer or a failure is still remembered. */
    public synchronized Reading fetch(String url, Function<String, Reading> parse, boolean fresh) {
        if (url == null) return null;
        long now = clock.getAsLong();
        Entry entry = fresh ? null : recent.get(url);
        if (entry != null && now - entry.atMs() >= 0
                && now - entry.atMs() < (entry.reading() == null ? RETRY_MS : FRESH_MS)) return entry.reading();
        Reading reading;
        try {
            reading = parse.apply(download.get(url));
        } catch (Exception unavailable) {
            reading = null;
        }
        recent.remove(url);
        recent.put(url, new Entry(reading, now));
        for (Iterator<String> oldest = recent.keySet().iterator(); recent.size() > REMEMBERED; ) {
            oldest.next();
            oldest.remove();
        }
        return reading;
    }

    /** Plain HTTPS GET: no cookies, no cache, no redirects. */
    public static String download(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("AIR_QUALITY_HTTP_" + code);
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] chunk = new byte[4096];
                for (int read; (read = in.read(chunk)) != -1; ) {
                    if (body.size() + read > MAX_BODY) throw new IOException("AIR_QUALITY_BODY_TOO_LARGE");
                    body.write(chunk, 0, read);
                }
                return body.toString(StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    /** Both services give a US-style index that can pass 500; the band's field stops there. */
    static Integer index(Object value) {
        double index;
        if (value instanceof Number number) index = number.doubleValue();
        else if (value instanceof String text && text.matches("\\d{1,4}(\\.\\d+)?")) index = Double.parseDouble(text);
        else return null;
        if (!Double.isFinite(index) || index < 0) return null;
        return (int) Math.min(500, Math.round(index));
    }
}
