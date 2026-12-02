// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Xml;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

/**
 * Ownership state lives in a json file under no_backup.
 *
 * <p>libxposed API 102 leaves {@link Context#getSharedPreferences} in the app data directory, not at
 * {@code /data/misc/apexdata}. Modules through 1.6.8 did, and the old OFFICIAL copy is still there.
 * An empty json file is imported once from {@code shared_prefs} in the app data directory.
 * {@code RawFitnessFileStore} still opens {@code oplusband-history} directly, because that step-metric
 * flag is already in the user's SharedPreferences.</p>
 */
public final class LocalPrefs {
    private record CacheEntry(JSONObject json, long lastModified, long length) {}

    private static final ConcurrentHashMap<String, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> FILE_LOCKS = new ConcurrentHashMap<>();

    private final File file;
    private volatile JSONObject json;

    private LocalPrefs(File file, JSONObject json) {
        this.file = file;
        this.json = json;
    }

    public static LocalPrefs open(Context context, String name) {
        Context app = context.getApplicationContext();
        if (app != null) context = app;
        File file = new File(context.getNoBackupFilesDir(), name + ".json");
        Stored stored = readStored(file);
        JSONObject json = stored.json;
        if (!stored.present) {
            json = importShared(context, name);
            JSONObject disk = importXml(new File(context.getDataDir(), "shared_prefs/" + name + ".xml"));
            if (prefer(disk, json, name)) json = disk;
            if (json.length() > 0) {
                JSONObject saved = writeJsonSnapshot(file, json);
                if (saved != null) json = saved;
            }
        }
        return new LocalPrefs(file, json);
    }

    public boolean has(String key) { return json.has(key); }
    public boolean getBoolean(String key, boolean fallback) { return json.optBoolean(key, fallback); }
    public String getString(String key, String fallback) {
        JSONObject snapshot = json;
        return snapshot.has(key) ? snapshot.optString(key, fallback) : fallback;
    }
    public int getInt(String key, int fallback) { return json.optInt(key, fallback); }
    public long getLong(String key, long fallback) { return json.optLong(key, fallback); }

    public Editor edit() { return new Editor(); }

    public final class Editor {
        private final JSONObject next;
        Editor() {
            try { next = new JSONObject(json.toString()); }
            catch (Exception failed) { throw new IllegalStateException("STATE_COPY_FAILED", failed); }
        }
        public Editor putBoolean(String key, boolean value) { return put(key, value); }
        public Editor putString(String key, String value) { return put(key, value); }
        public Editor putInt(String key, int value) { return put(key, value); }
        public Editor putLong(String key, long value) { return put(key, value); }
        public Editor remove(String key) { next.remove(key); return this; }
        private Editor put(String key, Object value) {
            try { next.put(key, value); return this; }
            catch (Exception failed) { throw new IllegalStateException("STATE_WRITE_FAILED", failed); }
        }
        public boolean commit() {
            synchronized (LocalPrefs.this) {
                JSONObject published = writeJsonSnapshot(file, next);
                if (published == null) return false;
                json = published;
                return true;
            }
        }
    }

    private static boolean prefer(JSONObject disk, JSONObject current, String name) {
        if (disk.length() == 0) return false;
        if ("ownership".equals(name) && "NATIVE".equals(disk.optString("mode"))
                && !"NATIVE".equals(current.optString("mode"))) return true;
        if ("band-state".equals(name) && disk.optBoolean("registered")
                && disk.optLong("revision", 0) >= current.optLong("revision", 0)) return true;
        return current.length() == 0;
    }

    /** Present means a non-empty file is already on disk. A parse failure leaves that file in place, so open keeps it instead of the old SharedPreferences. */
    static final class Stored {
        final JSONObject json;
        final boolean present;
        Stored(JSONObject json, boolean present) {
            this.json = json;
            this.present = present;
        }
    }

    static Stored readStored(File file) {
        String key = cacheKey(file);
        if (!file.isFile()) {
            CACHE.remove(key);
            return new Stored(new JSONObject(), false);
        }
        long length = file.length();
        if (length == 0) {
            CACHE.remove(key);
            return new Stored(new JSONObject(), false);
        }
        long modified = file.lastModified();
        CacheEntry cached = CACHE.get(key);
        if (cached != null && cached.lastModified == modified && cached.length == length) {
            return new Stored(cached.json, true);
        }
        synchronized (fileLock(key)) {
            if (!file.isFile()) {
                CACHE.remove(key);
                return new Stored(new JSONObject(), false);
            }
            length = file.length();
            if (length == 0) {
                CACHE.remove(key);
                return new Stored(new JSONObject(), false);
            }
            modified = file.lastModified();
            cached = CACHE.get(key);
            if (cached != null && cached.lastModified == modified && cached.length == length) {
                return new Stored(cached.json, true);
            }
            try {
                byte[] bytes = Files.readAllBytes(file.toPath());
                if (bytes.length == 0) {
                    CACHE.remove(key);
                    return new Stored(new JSONObject(), false);
                }
                JSONObject parsed = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                if (file.lastModified() == modified && file.length() == length) {
                    CACHE.put(key, new CacheEntry(parsed, modified, length));
                } else {
                    CACHE.remove(key);
                }
                return new Stored(parsed, true);
            } catch (Exception failed) {
                CACHE.remove(key);
                note("LOCAL_PREFS_READ_FAILED " + file.getName(), failed);
                return new Stored(new JSONObject(), true);
            }
        }
    }

    static boolean writeJson(File file, JSONObject json) {
        return writeJsonSnapshot(file, json) != null;
    }

    private static JSONObject writeJsonSnapshot(File file, JSONObject json) {
        String key = cacheKey(file);
        synchronized (fileLock(key)) {
            File dir = file.getParentFile();
            if (dir != null) dir.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            try {
                String encoded = json.toString();
                JSONObject snapshot = new JSONObject(encoded);
                Files.write(tmp.toPath(), encoded.getBytes(StandardCharsets.UTF_8));
                CACHE.remove(key);
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                long length = file.length();
                if (length > 0) {
                    CACHE.put(key, new CacheEntry(snapshot, file.lastModified(), length));
                }
                return snapshot;
            } catch (Exception failed) {
                tmp.delete();
                note("LOCAL_PREFS_WRITE_FAILED " + file.getName(), failed);
                return null;
            }
        }
    }

    private static String cacheKey(File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    private static Object fileLock(String key) {
        return FILE_LOCKS.computeIfAbsent(key, ignored -> new Object());
    }

    static void clearCacheForTest() {
        CACHE.clear();
    }

    private static void note(String line, Exception failed) {
        try {
            android.util.Log.w("OplusBandBridge", line, failed);
        } catch (RuntimeException unavailable) {
            // Unit tests run without a working android.util.Log. 
        }
    }

    private static JSONObject importShared(Context context, String name) {
        JSONObject json = new JSONObject();
        try {
            SharedPreferences prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE);
            for (var entry : prefs.getAll().entrySet()) {
                if (entry.getValue() != null) json.put(entry.getKey(), entry.getValue());
            }
        } catch (Exception ignored) { }
        return json;
    }

    private static JSONObject importXml(File file) {
        JSONObject json = new JSONObject();
        if (!file.isFile()) return json;
        try (FileInputStream in = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(in, StandardCharsets.UTF_8.name());
            String type = null;
            String key = null;
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event == XmlPullParser.START_TAG) {
                    type = parser.getName();
                    key = parser.getAttributeValue(null, "name");
                    if ("boolean".equals(type) && key != null) {
                        json.put(key, Boolean.parseBoolean(parser.getAttributeValue(null, "value")));
                    } else if ("int".equals(type) && key != null) {
                        json.put(key, Integer.parseInt(parser.getAttributeValue(null, "value")));
                    } else if ("long".equals(type) && key != null) {
                        json.put(key, Long.parseLong(parser.getAttributeValue(null, "value")));
                    }
                } else if (event == XmlPullParser.TEXT && "string".equals(type) && key != null) {
                    json.put(key, parser.getText());
                } else if (event == XmlPullParser.END_TAG) {
                    type = null;
                    key = null;
                }
            }
        } catch (Exception ignored) { }
        return json;
    }
}
