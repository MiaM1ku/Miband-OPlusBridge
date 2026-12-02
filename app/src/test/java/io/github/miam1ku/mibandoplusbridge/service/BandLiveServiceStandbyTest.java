// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.notify.NotifyReplay;
import io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class BandLiveServiceStandbyTest {
    private static final Instant WHEN = Instant.parse("2026-10-01T00:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test public void heldExpiryDoesNotScheduleWhileEmpty() {
        FakeScheduler scheduler = new FakeScheduler();
        NotifyReplay replay = new NotifyReplay();
        AtomicInteger runs = new AtomicInteger();
        var expiry = new BandLiveService.HeldExpiryScheduler(
                scheduler, replay::size, runs::incrementAndGet, BandLiveService.HELD_EXPIRE_INTERVAL_MS);

        expiry.sync();
        assertFalse(expiry.isScheduled());
        assertEquals(0, scheduler.scheduledCount);
        assertEquals(0, runs.get());
    }

    @Test public void heldExpiryRunsOnDemandUntilNotifyReplayDrainsAndStops() {
        FakeScheduler scheduler = new FakeScheduler();
        NotifyReplay replay = new NotifyReplay();
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicInteger runs = new AtomicInteger();
        var expiry = new BandLiveService.HeldExpiryScheduler(
                scheduler, replay::size, () -> {
                    runs.incrementAndGet();
                    replay.expire(clock.get());
                }, BandLiveService.HELD_EXPIRE_INTERVAL_MS);

        var call = replay.add(BandNotificationCommand.incomingCall("Ada", WHEN, ZONE), clock.get());
        expiry.sync();
        assertTrue(expiry.isScheduled());
        assertEquals(1, scheduler.scheduledCount);
        assertEquals(BandLiveService.HELD_EXPIRE_INTERVAL_MS, scheduler.lastDelayMs);

        // Second notification while timer is armed does not duplicate or reset the one-shot timer.
        var note = replay.add(BandNotificationCommand.post(
                "com.example", "Example", "k1", 1, "Hi", "Body", WHEN, ZONE), clock.get() + 1_000L);
        expiry.sync();
        assertEquals(1, scheduler.scheduledCount);

        // Advance to 15s: call expires, ordinary notification still pending -> reschedules.
        clock.set(1_000L + NotifyReplay.CALL_MS);
        scheduler.runNext();
        assertTrue(call.isCompletedExceptionally());
        assertFalse(note.isDone());
        assertEquals(1, replay.size());
        assertTrue(expiry.isScheduled());
        assertEquals(2, scheduler.scheduledCount);

        // Advance past ordinary notification TTL: queue empties -> no further wakeups scheduled.
        clock.set(1_000L + 1_000L + NotifyReplay.NOTIFICATION_MS);
        scheduler.runNext();
        assertTrue(note.isCompletedExceptionally());
        assertEquals(0, replay.size());
        assertFalse(expiry.isScheduled());
        assertEquals(2, scheduler.scheduledCount);
        assertEquals(2, runs.get());
    }

    @Test public void heldExpiryCancelsWhenReplayDrainsOrDismissClearsLastItem() {
        FakeScheduler scheduler = new FakeScheduler();
        NotifyReplay replay = new NotifyReplay();
        var expiry = new BandLiveService.HeldExpiryScheduler(
                scheduler, replay::size, () -> replay.expire(0L), BandLiveService.HELD_EXPIRE_INTERVAL_MS);

        replay.add(BandNotificationCommand.post(
                "com.example", "Example", "k1", 1, "Hi", "Body", WHEN, ZONE), 0L);
        expiry.sync();
        assertTrue(expiry.isScheduled());
        FakeScheduledFuture first = scheduler.tasks.get(0);

        // Dismiss clears the only held notification -> timer cancels immediately.
        replay.add(BandNotificationCommand.dismiss("com.example", "k1", 1), 100L);
        expiry.sync();
        assertFalse(expiry.isScheduled());
        assertTrue(first.cancelled);

        // Re-enqueue then simulate replayHeld() polling all items -> timer cancels immediately.
        replay.add(BandNotificationCommand.post(
                "com.example", "Example", "k2", 2, "Hi", "Two", WHEN, ZONE), 200L);
        expiry.sync();
        assertTrue(expiry.isScheduled());
        FakeScheduledFuture second = scheduler.tasks.get(1);
        assertEquals(1, replay.poll(200L).size());
        expiry.sync();
        assertFalse(expiry.isScheduled());
        assertTrue(second.cancelled);
    }

    @Test public void heldExpiryStopPreventsSchedulingAndStaleTasksAreIgnored() {
        FakeScheduler scheduler = new FakeScheduler();
        NotifyReplay replay = new NotifyReplay();
        AtomicInteger runs = new AtomicInteger();
        var expiry = new BandLiveService.HeldExpiryScheduler(
                scheduler, replay::size, runs::incrementAndGet, BandLiveService.HELD_EXPIRE_INTERVAL_MS);

        replay.add(BandNotificationCommand.post(
                "com.example", "Example", "k1", 1, "Hi", "Body", WHEN, ZONE), 0L);
        expiry.sync();
        FakeScheduledFuture stale = scheduler.tasks.get(0);
        assertTrue(expiry.isScheduled());

        expiry.stop();
        assertTrue(stale.cancelled);
        assertFalse(expiry.isScheduled());

        // sync() while stopped must not arm a timer even if items exist.
        expiry.sync();
        assertFalse(expiry.isScheduled());
        assertEquals(1, scheduler.scheduledCount);

        // Resume arms a fresh task; if the stale task still somehow runs, it must be ignored.
        expiry.resume();
        assertTrue(expiry.isScheduled());
        assertEquals(2, scheduler.scheduledCount);
        stale.action.run();
        assertEquals(0, runs.get());
        assertTrue(expiry.isScheduled());
    }

    @Test public void noticeStateDedupesBeforeChannelCreationAndPreservesOneShotRepairAction() {
        var state = new BandLiveService.NoticeState();
        AtomicInteger channelCreates = new AtomicInteger();
        List<String> posted = new ArrayList<>();

        Runnable createChannel = channelCreates::incrementAndGet;
        // First notice creates the channel once and posts.
        state.update("正在连接手环", createChannel, offered -> posted.add("正在连接手环:" + offered));
        assertEquals(1, channelCreates.get());
        assertEquals(List.of("正在连接手环:false"), posted);

        // Duplicate notice returns early before channel creation or builder work.
        state.update("正在连接手环", createChannel, offered -> posted.add("正在连接手环:" + offered));
        assertEquals(1, channelCreates.get());
        assertEquals(1, posted.size());

        // Title change reuses the existing channel.
        state.update("手环已连接", createChannel, offered -> posted.add("手环已连接:" + offered));
        assertEquals(1, channelCreates.get());
        assertEquals(List.of("正在连接手环:false", "手环已连接:false"), posted);

        // Offering repair action posts with offered=true and consumes the one-shot flag.
        state.setBondRepairOffered(true);
        state.update("需要重新配对", createChannel, offered -> posted.add("需要重新配对:" + offered));
        assertEquals(1, channelCreates.get());
        assertEquals("需要重新配对:true", posted.get(posted.size() - 1));

        // Repeat with bondRepairOffered=true dedupes AND consumes the one-shot flag.
        state.setBondRepairOffered(true);
        state.update("需要重新配对", createChannel, offered -> posted.add("需要重新配对:" + offered));
        assertEquals(3, posted.size());

        // Next update with same title but without offering repair drops the action.
        state.update("需要重新配对", createChannel, offered -> posted.add("需要重新配对:" + offered));
        assertEquals(4, posted.size());
        assertEquals("需要重新配对:false", posted.get(posted.size() - 1));

        // Task removal invalidates title so foreground notice re-posts without recreating channel.
        String kept = state.invalidateTitleForTaskRemoved("正在连接手环");
        assertEquals("需要重新配对", kept);
        state.update(kept, createChannel, offered -> posted.add(kept + ":" + offered));
        assertEquals(1, channelCreates.get());
        assertEquals(5, posted.size());
    }

    @Test public void noticeStateTaskRemovedUsesFallbackWhenTitleBlank() {
        var state = new BandLiveService.NoticeState();
        assertEquals("正在连接手环", state.invalidateTitleForTaskRemoved("正在连接手环"));
    }

    private static final class FakeScheduler extends AbstractExecutorService implements ScheduledExecutorService {
        final List<FakeScheduledFuture> tasks = new ArrayList<>();
        int scheduledCount;
        long lastDelayMs;

        void runNext() {
            for (FakeScheduledFuture task : tasks) {
                if (!task.done) {
                    task.run();
                    return;
                }
            }
            throw new AssertionError("No pending scheduled task");
        }

        @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            scheduledCount++;
            lastDelayMs = unit.toMillis(delay);
            FakeScheduledFuture future = new FakeScheduledFuture(command);
            tasks.add(future);
            return future;
        }

        @Override public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override public ScheduledFuture<?> scheduleAtFixedRate(
                Runnable command, long initialDelay, long period, TimeUnit unit) {
            throw new UnsupportedOperationException("Periodic scheduling is forbidden");
        }

        @Override public ScheduledFuture<?> scheduleWithFixedDelay(
                Runnable command, long initialDelay, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException("Periodic scheduling is forbidden");
        }

        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
        @Override public void execute(Runnable command) { command.run(); }
    }

    private static final class FakeScheduledFuture implements ScheduledFuture<Object> {
        final Runnable action;
        boolean cancelled;
        boolean done;

        FakeScheduledFuture(Runnable action) {
            this.action = action;
        }

        void run() {
            if (done) return;
            done = true;
            action.run();
        }

        @Override public long getDelay(TimeUnit unit) { return 0; }
        @Override public int compareTo(Delayed other) { return 0; }
        @Override public boolean cancel(boolean mayInterruptIfRunning) {
            if (done) return false;
            cancelled = true;
            done = true;
            return true;
        }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public boolean isDone() { return done; }
        @Override public Object get() { return null; }
        @Override public Object get(long timeout, TimeUnit unit) { return null; }
    }
}
