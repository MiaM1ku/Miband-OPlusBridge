// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class OHealthHookScopeTest {
    @Test public void entryPointClassifiesHealthProcesses() {
        assertTrue(EntryPoint.isMainHealthProcess("com.heytap.health"));
        assertFalse(EntryPoint.isMainHealthProcess("com.heytap.health:transport"));
        assertFalse(EntryPoint.isMainHealthProcess("com.heytap.health:SportDaemonService"));
        assertFalse(EntryPoint.isMainHealthProcess(null));

        assertTrue(EntryPoint.isTransportHealthProcess("com.heytap.health:transport"));
        assertFalse(EntryPoint.isTransportHealthProcess("com.heytap.health"));
        assertFalse(EntryPoint.isTransportHealthProcess("com.heytap.health:SportDaemonService"));

        assertTrue(EntryPoint.isSportDaemonProcess("com.heytap.health:SportDaemonService"));
        assertFalse(EntryPoint.isSportDaemonProcess("com.heytap.health"));
        assertFalse(EntryPoint.isSportDaemonProcess(null));

        assertEquals("OHEALTH_HOOKS_READY process=com.heytap.health ok=10 fail=0",
                EntryPoint.healthSummary("com.heytap.health", 10, 0));
        assertEquals("OHEALTH_HOOKS_READY process=unknown ok=1 fail=2",
                EntryPoint.healthSummary("", 1, 2));
    }

    @Test public void sleepAndHomeMetricHooksOnlyInstallInMainUiProcess() {
        assertTrue(OHealthSleepHook.shouldInstall("com.heytap.health", "com.heytap.health"));
        assertFalse(OHealthSleepHook.shouldInstall("com.heytap.health", "com.heytap.health:transport"));
        assertFalse(OHealthSleepHook.shouldInstall("com.heytap.health", "com.heytap.health:SportDaemonService"));
        assertFalse(OHealthSleepHook.shouldInstall("com.heytap.health", null));
        assertFalse(OHealthSleepHook.shouldInstall("com.heytap.mydevices", "com.heytap.health"));

        assertTrue(OHealthHomeMetricHook.shouldInstall("com.heytap.health", "com.heytap.health"));
        assertFalse(OHealthHomeMetricHook.shouldInstall("com.heytap.health", "com.heytap.health:transport"));
        assertFalse(OHealthHomeMetricHook.shouldInstall("com.heytap.health", "com.heytap.health:SportDaemonService"));
        assertFalse(OHealthHomeMetricHook.shouldInstall("com.heytap.health", null));
        assertFalse(OHealthHomeMetricHook.shouldInstall("com.heytap.mydevices", "com.heytap.health"));
    }

    @Test public void deviceHookScopesMainTransportAndOtherSubprocesses() {
        assertEquals(OHealthDeviceHook.ProcessScope.MAIN,
                OHealthDeviceHook.processScope("com.heytap.health", "com.heytap.health"));
        assertEquals(OHealthDeviceHook.ProcessScope.TRANSPORT,
                OHealthDeviceHook.processScope("com.heytap.health", "com.heytap.health:transport"));
        assertEquals(OHealthDeviceHook.ProcessScope.NONE,
                OHealthDeviceHook.processScope("com.heytap.health", "com.heytap.health:SportDaemonService"));
        assertEquals(OHealthDeviceHook.ProcessScope.NONE,
                OHealthDeviceHook.processScope("com.heytap.health", "com.heytap.health:push"));
        assertEquals(OHealthDeviceHook.ProcessScope.NONE,
                OHealthDeviceHook.processScope("com.heytap.health", null));
        assertEquals(OHealthDeviceHook.ProcessScope.NONE,
                OHealthDeviceHook.processScope("com.heytap.mydevices", "com.heytap.health"));
    }

    @Test public void sleepHookSkipsCardReloadUnlessRegistrationOrDeviceChanged() {
        assertEquals(500L, OHealthSleepHook.RELOAD_DEBOUNCE_MS);
        // Same registered band (e.g. periodic battery update) does not reload sleep history.
        assertFalse(OHealthSleepHook.shouldReloadOnCardChange(true, "miband11_a", true, "miband11_a"));
        // Unregistered staying unregistered does not reload.
        assertFalse(OHealthSleepHook.shouldReloadOnCardChange(false, "", false, ""));
        // Transitions require cache clear / reload.
        assertTrue(OHealthSleepHook.shouldReloadOnCardChange(false, "", true, "miband11_a"));
        assertTrue(OHealthSleepHook.shouldReloadOnCardChange(true, "miband11_a", false, ""));
        assertTrue(OHealthSleepHook.shouldReloadOnCardChange(true, "miband11_a", true, "miband11_b"));
        assertTrue(OHealthSleepHook.shouldReloadOnCardChange(true, null, true, "miband11_a"));
    }

    @Test public void notifyDropSkipsBinderTraceForRoutineReasonsOnly() {
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("screen"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("intercept"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("importance level=2"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("importance"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("not-forwarded"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("main_switch value=false"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("package value=false"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop("package absent"));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop(""));
        assertFalse(OHealthDeviceHook.shouldTraceNotifyDrop(null));

        assertTrue(OHealthDeviceHook.shouldTraceNotifyDrop("snapshot bean=true context=true registered=false"));
        assertTrue(OHealthDeviceHook.shouldTraceNotifyDrop("identity pkg=false key=true"));
    }

    @Test public void liveSnapshotNegativeCacheHonorsCooldownWindow() {
        assertEquals(5_000L, OHealthDeviceHook.LIVE_SNAPSHOT_MISS_COOLDOWN_MS);
        assertFalse(OHealthDeviceHook.inLiveSnapshotCooldown(0L, -1L, 5_000L));
        assertTrue(OHealthDeviceHook.inLiveSnapshotCooldown(10_000L, 10_000L, 5_000L));
        assertTrue(OHealthDeviceHook.inLiveSnapshotCooldown(14_999L, 10_000L, 5_000L));
        assertFalse(OHealthDeviceHook.inLiveSnapshotCooldown(15_000L, 10_000L, 5_000L));
        assertFalse(OHealthDeviceHook.inLiveSnapshotCooldown(9_999L, 10_000L, 5_000L));
    }

    @Test public void myDevicesPictureCacheUsesThirtySecondTtl() {
        assertEquals(30_000L, MyDevicesHook.PICTURE_CACHE_TTL_MS);
        MyDevicesHook.PictureCache cached = new MyDevicesHook.PictureCache("AA:BB:CC:DD:EE:FF", "content://img", 0L);
        assertTrue(cached.fresh(0L, MyDevicesHook.PICTURE_CACHE_TTL_MS));
        assertTrue(cached.fresh(29_999L, MyDevicesHook.PICTURE_CACHE_TTL_MS));
        assertFalse(cached.fresh(30_000L, MyDevicesHook.PICTURE_CACHE_TTL_MS));
        MyDevicesHook.invalidatePictureCache();
    }

    public static final class FakeReadOption {}

    public static final class FakeStore6117 {
        public static long g(int unit, long start, long end) { return end; }
        public static void i(FakeReadOption option) {}
        public void instanceHelper(FakeReadOption option) {}
    }

    public static final class FakeStore69 {
        public static void syncDownload(FakeReadOption option) {}
    }

    @Test public void sportDaemonSkipsCloudDownloadOnlyForTaggedLocalBridgeReads() {
        assertTrue(EntryPoint.shouldSkipLocalReadCloudSync(OHealthHealthImportHook.LOCAL_READ_TAG));
        assertFalse(EntryPoint.shouldSkipLocalReadCloudSync(null));
        assertFalse(EntryPoint.shouldSkipLocalReadCloudSync(""));
        assertFalse(EntryPoint.shouldSkipLocalReadCloudSync("family-tag-1"));

        assertEquals("i",
                EntryPoint.findSyncDownloadMethod(FakeStore6117.class, FakeReadOption.class).getName());
        assertEquals("syncDownload",
                EntryPoint.findSyncDownloadMethod(FakeStore69.class, FakeReadOption.class).getName());
    }
}
