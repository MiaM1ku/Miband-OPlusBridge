// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public final class LocalPrefsFileTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @After public void tearDown() {
        LocalPrefs.clearCacheForTest();
    }

    @Test public void readsAFileLargerThanTheOld32KibCap() throws Exception {
        JSONObject json = new JSONObject();
        json.put("mode", "NATIVE");
        json.put("pad", "x".repeat(40_000));
        java.io.File file = folder.newFile("ownership.json");
        assertTrue(LocalPrefs.writeJson(file, json));
        assertTrue(file.length() > 32_768);
        LocalPrefs.Stored stored = LocalPrefs.readStored(file);
        assertTrue(stored.present);
        assertEquals("NATIVE", stored.json.getString("mode"));
        assertEquals(40_000, stored.json.getString("pad").length());
    }

    @Test public void keepsABrokenFileFromLookingMissing() throws Exception {
        java.io.File file = folder.newFile("ownership.json");
        Files.write(file.toPath(), "{".getBytes(StandardCharsets.UTF_8));
        LocalPrefs.Stored stored = LocalPrefs.readStored(file);
        assertTrue(stored.present);
        assertEquals(0, stored.json.length());
        assertEquals("{", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void treatsAMissingFileAsAbsent() {
        LocalPrefs.Stored stored = LocalPrefs.readStored(new java.io.File(folder.getRoot(), "absent.json"));
        assertFalse(stored.present);
    }

    @Test public void cachesParsedSnapshotAcrossReadsAndUpdatesOnCommit() throws Exception {
        Context context = testContext(folder.getRoot());
        LocalPrefs prefs = LocalPrefs.open(context, "band-state");
        LocalPrefs.Editor editor = prefs.edit().putInt("battery", 80).putString("mode", "NATIVE");
        assertTrue(editor.commit());
        // Mutating a previously committed Editor must not mutate the cached snapshot.
        editor.putInt("battery", 11);

        File file = new File(folder.getRoot(), "band-state.json");
        LocalPrefs.Stored first = LocalPrefs.readStored(file);
        LocalPrefs.Stored second = LocalPrefs.readStored(file);
        assertSame("expected in-memory cache hit to reuse JSON snapshot", first.json, second.json);
        assertEquals(80, first.json.getInt("battery"));
        assertEquals(80, prefs.getInt("battery", -1));

        // Same-length commit in the same millisecond still publishes the new snapshot immediately.
        assertTrue(prefs.edit().putInt("battery", 81).commit());
        LocalPrefs.Stored third = LocalPrefs.readStored(file);
        assertNotSame(first.json, third.json);
        assertEquals(81, third.json.getInt("battery"));
        assertEquals(81, LocalPrefs.open(context, "band-state").getInt("battery", -1));
    }

    @Test public void invalidatesCacheOnExternalModificationAndDeletion() throws Exception {
        File file = folder.newFile("external.json");
        assertTrue(LocalPrefs.writeJson(file, new JSONObject().put("v", "aa")));
        LocalPrefs.Stored initial = LocalPrefs.readStored(file);
        assertEquals("aa", initial.json.getString("v"));

        // External write changing length invalidates cache.
        Files.write(file.toPath(), "{\"v\":\"longer-value\"}".getBytes(StandardCharsets.UTF_8));
        LocalPrefs.Stored changedLength = LocalPrefs.readStored(file);
        assertNotSame(initial.json, changedLength.json);
        assertEquals("longer-value", changedLength.json.getString("v"));

        // External write keeping exact length with bumped lastModified also invalidates cache.
        long bumped = file.lastModified() + 5_000L;
        Files.write(file.toPath(), "{\"v\":\"other-values\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(file.setLastModified(bumped));
        LocalPrefs.Stored changedTime = LocalPrefs.readStored(file);
        assertNotSame(changedLength.json, changedTime.json);
        assertEquals("other-values", changedTime.json.getString("v"));

        // External deletion removes the cached entry and reports absent.
        assertTrue(file.delete());
        LocalPrefs.Stored deleted = LocalPrefs.readStored(file);
        assertFalse(deleted.present);
    }

    @Test public void concurrentCommitsStayConsistentWithoutTempFileRaces() throws Exception {
        Context context = testContext(folder.getRoot());
        assertTrue(LocalPrefs.open(context, "concurrent").edit().putInt("seq", 0).commit());
        int threads = 8;
        int iterations = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int worker = t;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    for (int i = 0; i < iterations; i++) {
                        LocalPrefs open = LocalPrefs.open(context, "concurrent");
                        assertTrue(open.edit().putInt("worker", worker).putInt("seq", i).commit());
                        assertTrue(LocalPrefs.open(context, "concurrent").has("seq"));
                    }
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) future.get();
        } finally {
            pool.shutdownNow();
        }

        File file = new File(folder.getRoot(), "concurrent.json");
        LocalPrefs.clearCacheForTest();
        LocalPrefs.Stored persisted = LocalPrefs.readStored(file);
        assertTrue(persisted.present);
        assertTrue(persisted.json.has("worker"));
        assertTrue(persisted.json.has("seq"));
        String[] leftovers = folder.getRoot().list((dir, name) -> name.endsWith(".tmp"));
        assertEquals(0, leftovers == null ? 0 : leftovers.length);
    }

    private static Context testContext(File root) {
        return new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return root; }
            @Override public File getDataDir() { return root; }
        };
    }
}
