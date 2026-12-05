// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.LocationFix;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public final class WorkoutGpsBridgeTest {
    private static final class FakeTimeout {
        final long delayMs;
        final Runnable task;
        boolean cancelled;

        FakeTimeout(long delayMs, Runnable task) {
            this.delayMs = delayMs;
            this.task = task;
        }

        void fire() {
            if (!cancelled) task.run();
        }
    }

    private static final class FakeHost implements WorkoutGpsBridge.Host {
        WorkoutGpsBridge.Access access = WorkoutGpsBridge.Access.READY;
        boolean startGpsResult = true;
        int startGpsCount;
        int stopGpsCount;
        int workoutFinishedCount;
        boolean lastFinishedHadFiles;
        boolean manualLocationCompletion;
        final List<XiaomiProto.Command> sent = new ArrayList<>();
        final List<CompletableFuture<Void>> pendingLocationFutures = new ArrayList<>();
        final List<FakeTimeout> timeouts = new ArrayList<>();
        final List<String> logs = new ArrayList<>();

        @Override public WorkoutGpsBridge.Access checkAccess() {
            return access;
        }

        @Override public boolean startGps() {
            startGpsCount++;
            return startGpsResult;
        }

        @Override public void stopGps() {
            stopGpsCount++;
        }

        @Override public CompletionStage<Void> sendCommand(XiaomiProto.Command command) {
            sent.add(command);
            if (manualLocationCompletion && command.getSubtype() == BandWorkoutCommand.SUBTYPE_LOCATION) {
                CompletableFuture<Void> future = new CompletableFuture<>();
                pendingLocationFutures.add(future);
                return future;
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override public Runnable scheduleTimeout(long delayMs, Runnable task) {
            FakeTimeout timeout = new FakeTimeout(delayMs, task);
            timeouts.add(timeout);
            return () -> timeout.cancelled = true;
        }

        @Override public void onWorkoutFinished(boolean hasActivityFiles) {
            workoutFinishedCount++;
            lastFinishedHadFiles = hasActivityFiles;
        }

        @Override public void log(String message) {
            logs.add(message);
        }
    }

    private static XiaomiProto.Command openWatch(int sport) {
        return XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(30)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutOpenWatch(XiaomiProto.WorkoutOpenWatch.newBuilder()
                                .setSport(sport).setUnknown2(2)))
                .build();
    }

    private static XiaomiProto.Command statusWatch(int sport, int status) {
        return XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(26)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setWorkoutStatusWatch(XiaomiProto.WorkoutStatusWatch.newBuilder()
                                .setSport(sport).setStatus(status)))
                .build();
    }

    private static LocationFix validFix(long timeMs, double lat, double lon) {
        return new LocationFix(timeMs, lat, lon, 12.0, 2.5f, 90.0f, 5.0f, 8.0f);
    }

    @Test public void fullWorkoutLifecycleAndSecondWorkoutInSameSession() {
        FakeHost host = new FakeHost();
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host, 15_000L);

        // 1. Open outdoor run -> starts GPS and arms pre-start timeout
        assertTrue(bridge.onCommand(openWatch(1)));
        assertTrue(bridge.isGpsStarted());
        assertFalse(bridge.isGpsFixAcquired());
        assertFalse(bridge.isWorkoutStarted());
        assertEquals(1, host.startGpsCount);
        assertEquals(1, host.timeouts.size());
        assertEquals(0, host.sent.size());

        // 2. First valid fix -> replies (0,2,2), does not stream WorkoutLocation before STARTED
        bridge.onLocation(validFix(1_750_000_001_000L, 31.2304, 121.4737));
        assertTrue(bridge.isGpsFixAcquired());
        assertEquals(1, host.sent.size());
        assertEquals(30, host.sent.get(0).getSubtype());
        assertEquals(0, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(2, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown3());

        // 3. Band re-sends WorkoutOpenWatch while fix already acquired -> re-replies (0,2,2)
        assertTrue(bridge.onCommand(openWatch(1)));
        assertEquals(1, host.startGpsCount);
        assertEquals(2, host.sent.size());
        assertEquals(30, host.sent.get(1).getSubtype());
        assertTrue(host.timeouts.get(0).cancelled);
        assertEquals(2, host.timeouts.size());

        // 4. WORKOUT_STARTED cancels pre-start timeout and enables 1 Hz location streaming
        assertTrue(bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_STARTED)));
        assertTrue(bridge.isWorkoutStarted());
        assertFalse(bridge.isWorkoutPaused());
        assertTrue(host.timeouts.get(1).cancelled);

        // Even if timeout callback somehow fires late, GPS stays active
        host.timeouts.get(1).task.run();
        assertTrue(bridge.isGpsStarted());

        bridge.onLocation(validFix(1_750_000_002_000L, 31.2305, 121.4738));
        assertEquals(3, host.sent.size());
        assertEquals(48, host.sent.get(2).getSubtype());

        // 5. PAUSED keeps GPS warm, skips WorkoutLocation streaming
        assertTrue(bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_PAUSED)));
        assertTrue(bridge.isGpsStarted());
        assertTrue(bridge.isWorkoutStarted());
        assertTrue(bridge.isWorkoutPaused());
        assertEquals(0, host.stopGpsCount);
        bridge.onLocation(validFix(1_750_000_003_000L, 31.2306, 121.4739));
        assertEquals(3, host.sent.size());

        // 6. RESUMED resumes WorkoutLocation streaming
        assertTrue(bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_RESUMED)));
        assertFalse(bridge.isWorkoutPaused());
        bridge.onLocation(validFix(1_750_000_004_000L, 31.2307, 121.4740));
        assertEquals(4, host.sent.size());
        assertEquals(48, host.sent.get(3).getSubtype());

        // 7. FINISHED resets workoutStarted=false and stops GPS
        assertTrue(bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_FINISHED)));
        assertFalse(bridge.isGpsStarted());
        assertFalse(bridge.isGpsFixAcquired());
        assertFalse(bridge.isWorkoutStarted());
        assertFalse(bridge.isWorkoutPaused());
        assertEquals(1, host.stopGpsCount);
        assertEquals(1, host.workoutFinishedCount);

        // 8. Second workout in the same session works cleanly (including pre-start timeout!)
        assertTrue(bridge.onCommand(openWatch(6)));
        assertTrue(bridge.isGpsStarted());
        assertFalse(bridge.isWorkoutStarted());
        assertEquals(2, host.startGpsCount);
        assertEquals(3, host.timeouts.size());
        assertFalse(host.timeouts.get(2).cancelled);

        // Logs must never contain raw coordinates
        for (String line : host.logs) {
            assertFalse("raw lat leaked: " + line, line.contains("31.23"));
            assertFalse("raw lon leaked: " + line, line.contains("121.47"));
        }
    }

    @Test public void preStartTimeoutStopsGpsIfWorkoutNeverStarts() {
        FakeHost host = new FakeHost();
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host, 15_000L);

        assertTrue(bridge.onCommand(openWatch(2)));
        assertTrue(bridge.isGpsStarted());
        assertEquals(1, host.timeouts.size());

        host.timeouts.get(0).fire();
        assertFalse(bridge.isGpsStarted());
        assertFalse(bridge.isWorkoutStarted());
        assertEquals(1, host.stopGpsCount);
    }

    @Test public void permissionAndProviderGatingRepliesCorrectCodes() {
        FakeHost host = new FakeHost();
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host);

        host.access = WorkoutGpsBridge.Access.UNAVAILABLE;
        assertTrue(bridge.onCommand(openWatch(1)));
        assertFalse(bridge.isGpsStarted());
        assertEquals(0, host.startGpsCount);
        assertEquals(1, host.sent.size());
        assertEquals(3, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(10, host.sent.get(0).getHealth().getWorkoutOpenReply().getUnknown3());

        host.access = WorkoutGpsBridge.Access.NO_BACKGROUND_PERMISSION;
        assertTrue(bridge.onCommand(openWatch(1)));
        assertFalse(bridge.isGpsStarted());
        assertEquals(0, host.startGpsCount);
        assertEquals(2, host.sent.size());
        assertEquals(5, host.sent.get(1).getHealth().getWorkoutOpenReply().getUnknown1());
        assertEquals(2, host.sent.get(1).getHealth().getWorkoutOpenReply().getUnknown2());
        assertEquals(10, host.sent.get(1).getHealth().getWorkoutOpenReply().getUnknown3());

        host.access = WorkoutGpsBridge.Access.READY;
        host.startGpsResult = false;
        assertTrue(bridge.onCommand(openWatch(1)));
        assertFalse(bridge.isGpsStarted());
        assertEquals(1, host.startGpsCount);
        assertEquals(3, host.sent.size());
        assertEquals(3, host.sent.get(2).getHealth().getWorkoutOpenReply().getUnknown1());
    }

    @Test public void saaSyntheticSport810IsIgnored() {
        FakeHost host = new FakeHost();
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host);

        assertFalse(bridge.onCommand(openWatch(810)));
        assertFalse(bridge.onCommand(statusWatch(810, BandWorkoutCommand.STATUS_STARTED)));
        assertFalse(bridge.isGpsStarted());
        assertEquals(0, host.startGpsCount);
        assertEquals(0, host.sent.size());
    }

    @Test public void singleInFlightBackpressureDropsStaleFixesUntilCompletion() {
        FakeHost host = new FakeHost();
        host.manualLocationCompletion = true;
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host);

        bridge.onCommand(openWatch(1));
        bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_STARTED));

        // Fix 1 acquires GPS + sends first WorkoutLocation (in flight)
        bridge.onLocation(validFix(1_750_000_001_000L, 31.2304, 121.4737));
        assertTrue(bridge.isLocationInFlight());
        assertEquals(1, host.pendingLocationFutures.size());

        // Fix 2 arrives while Fix 1 is still in flight -> dropped
        bridge.onLocation(validFix(1_750_000_002_000L, 31.2305, 121.4738));
        assertEquals(1, host.pendingLocationFutures.size());

        // Invalid fix does nothing
        bridge.onLocation(new LocationFix(1_750_000_003_000L, 0.0, 0.0, 0, 0, 0, 5, 5));
        assertEquals(1, host.pendingLocationFutures.size());

        // Completing Fix 1 (even with failure) clears backpressure for Fix 3
        host.pendingLocationFutures.get(0).completeExceptionally(new RuntimeException("timeout"));
        assertFalse(bridge.isLocationInFlight());

        bridge.onLocation(validFix(1_750_000_004_000L, 31.2306, 121.4739));
        assertTrue(bridge.isLocationInFlight());
        assertEquals(2, host.pendingLocationFutures.size());
    }

    @Test public void disconnectAndSettingsChangeCleanUpGps() {
        FakeHost host = new FakeHost();
        WorkoutGpsBridge bridge = new WorkoutGpsBridge(host);

        bridge.onCommand(openWatch(1));
        bridge.onCommand(statusWatch(1, BandWorkoutCommand.STATUS_STARTED));
        assertTrue(bridge.isGpsStarted());
        assertTrue(bridge.isWorkoutStarted());

        bridge.onDisconnected();
        assertFalse(bridge.isGpsStarted());
        assertFalse(bridge.isWorkoutStarted());
        assertEquals(1, host.stopGpsCount);

        // Settings disabled while GPS active stops session
        bridge.onCommand(openWatch(1));
        assertTrue(bridge.isGpsStarted());
        host.access = WorkoutGpsBridge.Access.UNAVAILABLE;
        bridge.onSettingsChanged();
        assertFalse(bridge.isGpsStarted());
        assertEquals(2, host.stopGpsCount);
    }

    @Test public void noticeStateTracksLocationForegroundTypeAndRollsBackOnThrow() {
        var state = new BandLiveService.NoticeState();
        AtomicInteger posts = new AtomicInteger();

        state.update("手环已连接", false, () -> { }, offered -> posts.incrementAndGet());
        assertEquals(1, posts.get());

        // Same title + same location flag -> no-op
        state.update("手环已连接", false, () -> { }, offered -> posts.incrementAndGet());
        assertEquals(1, posts.get());

        // Failed upgrade throws before committing locationShown, so retry still runs
        try {
            state.update("手环已连接", true, () -> { }, offered -> {
                posts.incrementAndGet();
                throw new SecurityException("denied");
            });
        } catch (SecurityException expected) { }
        assertEquals(2, posts.get());

        // Successful upgrade commits locationShown = true
        state.update("手环已连接", true, () -> { }, offered -> posts.incrementAndGet());
        assertEquals(3, posts.get());

        // Downgrade posts again
        state.update("手环已连接", false, () -> { }, offered -> posts.incrementAndGet());
        assertEquals(4, posts.get());
    }
}
