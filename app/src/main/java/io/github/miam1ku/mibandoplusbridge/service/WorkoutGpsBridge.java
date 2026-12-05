// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.LocationFix;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.OpenRequest;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.StatusEvent;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/**
 * Pure-JVM state machine bridging phone GPS fixes to non-GPS Mi Band models during outdoor workouts.
 *
 * <p>Lifecycle:
 * <ol>
 *   <li>Watch opens an outdoor workout and repeatedly sends {@code WorkoutOpenWatch} (8, 30).</li>
 *   <li>Phone checks feature/permission/provider access: replies {@code (3,2,10)} when unavailable,
 *       {@code (5,2,10)} when background location is missing, or starts GPS and arms a pre-start
 *       idle timeout.</li>
 *   <li>On first valid fix, phone replies {@code (0,2,2)} (and re-replies if the watch re-sends
 *       {@code WorkoutOpenWatch} while a fix is already acquired).</li>
 *   <li>On {@code WorkoutStatusWatch} (8, 26) {@code STARTED}, the pre-start timeout is cancelled
 *       (newer HyperOS firmwares stop emitting {@code WorkoutOpenWatch} once started) and valid
 *       fixes stream as {@code WorkoutLocation} (8, 48) with single-in-flight backpressure.</li>
 *   <li>On {@code PAUSED}, GPS stays warm while location streaming pauses; {@code RESUMED} resumes
 *       streaming.</li>
 *   <li>On {@code FINISHED}, disconnect, or close, all state (including {@code workoutStarted})
 *       is reset and GPS is stopped.</li>
 * </ol>
 */
public final class WorkoutGpsBridge {
    public static final long PRE_START_TIMEOUT_MS = 15_000L;

    public enum Access {
        /** Feature enabled, fine + background location granted, and GPS provider enabled. */
        READY,
        /** Feature enabled and fine location + GPS provider available, but missing background permission. */
        NO_BACKGROUND_PERMISSION,
        /** Feature off, missing fine location permission, or GPS provider missing/disabled. */
        UNAVAILABLE
    }

    public interface Host {
        Access checkAccess();
        boolean startGps();
        void stopGps();
        CompletionStage<Void> sendCommand(XiaomiProto.Command command);
        /** Schedules {@code task} after {@code delayMs} and returns a canceller runnable. */
        Runnable scheduleTimeout(long delayMs, Runnable task);
        default void onWorkoutFinished(boolean hasActivityFiles) {}
        /** Logs status/transitions only; never pass raw latitude or longitude. */
        default void log(String message) {}
    }

    private final Host host;
    private final long preStartTimeoutMs;
    private final Object lock = new Object();

    private boolean gpsStarted;
    private boolean gpsFixAcquired;
    private boolean workoutStarted;
    private boolean workoutPaused;
    private boolean locationInFlight;
    private int activeSport;
    private long sessionGen;
    private Runnable cancelPreStartTimeout;

    public WorkoutGpsBridge(Host host) {
        this(host, PRE_START_TIMEOUT_MS);
    }

    public WorkoutGpsBridge(Host host, long preStartTimeoutMs) {
        this.host = Objects.requireNonNull(host, "WORKOUT_GPS_HOST_REQUIRED");
        this.preStartTimeoutMs = preStartTimeoutMs > 0 ? preStartTimeoutMs : PRE_START_TIMEOUT_MS;
    }

    /**
     * Handles incoming Health (type 8) workout commands: subtype 30 ({@code WorkoutOpenWatch})
     * and subtype 26 ({@code WorkoutStatusWatch}).
     *
     * @return {@code true} if the command was recognized and handled
     */
    public boolean onCommand(XiaomiProto.Command command) {
        if (command == null || command.getType() != BandWorkoutCommand.TYPE || !command.hasSubtype()) {
            return false;
        }
        int subtype = command.getSubtype();
        if (subtype == BandWorkoutCommand.SUBTYPE_OPEN) {
            OpenRequest open = BandWorkoutCommand.parseOpenWatch(command);
            if (open == null) return false;
            handleOpenWatch(open);
            return true;
        }
        if (subtype == BandWorkoutCommand.SUBTYPE_STATUS) {
            StatusEvent status = BandWorkoutCommand.parseStatusWatch(command);
            if (status == null) return false;
            handleStatusWatch(status);
            return true;
        }
        return false;
    }

    /** Delivers a GPS fix from the phone's location provider. Invalid fixes are silently dropped. */
    public void onLocation(LocationFix fix) {
        if (!BandWorkoutCommand.isValidFix(fix)) return;

        boolean sendReady = false;
        boolean sendLocation = false;
        long gen;
        synchronized (lock) {
            if (!gpsStarted) return;
            if (!gpsFixAcquired) {
                gpsFixAcquired = true;
                sendReady = true;
            }
            gen = sessionGen;
            if (workoutStarted && !workoutPaused && !locationInFlight) {
                locationInFlight = true;
                sendLocation = true;
            }
        }

        if (sendReady) {
            host.log("WORKOUT_GPS_FIX_ACQUIRED");
            sendFireAndForget(BandWorkoutCommand.openReplyGpsReady());
        }
        if (sendLocation) {
            XiaomiProto.Command locCommand = BandWorkoutCommand.location(fix);
            CompletionStage<Void> stage = host.sendCommand(locCommand);
            if (stage == null) {
                clearInFlight(gen);
            } else {
                stage.whenComplete((ignored, error) -> clearInFlight(gen));
            }
        }
    }

    public void onDisconnected() {
        stopSession("DISCONNECTED");
    }

    public void close() {
        stopSession("CLOSED");
    }

    /** Stops an active GPS session if the user disabled the feature or revoked permission. */
    public void onSettingsChanged() {
        if (isGpsStarted() && host.checkAccess() != Access.READY) {
            stopSession("SETTINGS_CHANGED");
        }
    }

    public boolean isGpsStarted() {
        synchronized (lock) { return gpsStarted; }
    }

    public boolean isGpsFixAcquired() {
        synchronized (lock) { return gpsFixAcquired; }
    }

    public boolean isWorkoutStarted() {
        synchronized (lock) { return workoutStarted; }
    }

    public boolean isWorkoutPaused() {
        synchronized (lock) { return workoutPaused; }
    }

    public boolean isLocationInFlight() {
        synchronized (lock) { return locationInFlight; }
    }

    private void handleOpenWatch(OpenRequest open) {
        Access access = host.checkAccess();
        if (access == Access.UNAVAILABLE) {
            stopSession("ACCESS_UNAVAILABLE");
            host.log("WORKOUT_GPS_OPEN sport=" + open.sport() + " reply=3,2,10");
            sendFireAndForget(BandWorkoutCommand.openReplyNoPermission());
            return;
        }
        if (access == Access.NO_BACKGROUND_PERMISSION) {
            stopSession("NO_BACKGROUND_PERMISSION");
            host.log("WORKOUT_GPS_OPEN sport=" + open.sport() + " reply=5,2,10");
            sendFireAndForget(BandWorkoutCommand.openReplyNoBackgroundPermission());
            return;
        }

        boolean needStart;
        boolean needReReply = false;
        boolean needTimeout;
        long startGen;
        synchronized (lock) {
            activeSport = open.sport();
            needStart = !gpsStarted;
            startGen = sessionGen;
            if (gpsStarted && gpsFixAcquired) {
                needReReply = true;
            }
            needTimeout = !workoutStarted;
        }

        if (needStart) {
            boolean started = host.startGps();
            if (!started) {
                host.log("WORKOUT_GPS_START_FAILED sport=" + open.sport() + " reply=3,2,10");
                sendFireAndForget(BandWorkoutCommand.openReplyNoPermission());
                return;
            }
            boolean stopImmediately = false;
            synchronized (lock) {
                if (sessionGen != startGen) {
                    stopImmediately = true;
                } else {
                    gpsStarted = true;
                    gpsFixAcquired = false;
                    locationInFlight = false;
                    needTimeout = !workoutStarted;
                }
            }
            if (stopImmediately) {
                host.stopGps();
                return;
            }
            host.log("WORKOUT_GPS_STARTED sport=" + open.sport());
        } else if (needReReply) {
            sendFireAndForget(BandWorkoutCommand.openReplyGpsReady());
        }

        if (needTimeout) {
            armPreStartTimeout();
        }
    }

    private void handleStatusWatch(StatusEvent event) {
        switch (event.status()) {
            case BandWorkoutCommand.STATUS_STARTED -> {
                Runnable cancel = null;
                boolean active;
                synchronized (lock) {
                    active = gpsStarted;
                    if (gpsStarted) {
                        workoutStarted = true;
                        workoutPaused = false;
                        activeSport = event.sport();
                        cancel = cancelPreStartTimeout;
                        cancelPreStartTimeout = null;
                    }
                }
                if (cancel != null) cancel.run();
                host.log("WORKOUT_GPS_STATUS started sport=" + event.sport() + " active=" + active);
            }
            case BandWorkoutCommand.STATUS_RESUMED -> {
                Runnable cancel = null;
                synchronized (lock) {
                    if (gpsStarted) {
                        workoutStarted = true;
                        workoutPaused = false;
                        cancel = cancelPreStartTimeout;
                        cancelPreStartTimeout = null;
                    }
                }
                if (cancel != null) cancel.run();
                host.log("WORKOUT_GPS_STATUS resumed sport=" + event.sport());
            }
            case BandWorkoutCommand.STATUS_PAUSED -> {
                synchronized (lock) {
                    if (gpsStarted && workoutStarted) {
                        workoutPaused = true;
                    }
                }
                host.log("WORKOUT_GPS_STATUS paused sport=" + event.sport());
            }
            case BandWorkoutCommand.STATUS_FINISHED -> {
                stopSession("WORKOUT_FINISHED");
                host.log("WORKOUT_GPS_STATUS finished sport=" + event.sport()
                        + " files=" + event.hasActivityFiles());
                host.onWorkoutFinished(event.hasActivityFiles());
            }
            default -> { }
        }
    }

    private void armPreStartTimeout() {
        Runnable oldCancel;
        long gen;
        synchronized (lock) {
            if (!gpsStarted || workoutStarted) return;
            oldCancel = cancelPreStartTimeout;
            cancelPreStartTimeout = null;
            gen = sessionGen;
        }
        if (oldCancel != null) oldCancel.run();

        Runnable newCancel = host.scheduleTimeout(preStartTimeoutMs, () -> onPreStartTimeout(gen));
        boolean stale = false;
        synchronized (lock) {
            if (sessionGen == gen && gpsStarted && !workoutStarted) {
                cancelPreStartTimeout = newCancel;
            } else {
                stale = true;
            }
        }
        if (stale && newCancel != null) newCancel.run();
    }

    private void onPreStartTimeout(long expectedGen) {
        boolean shouldStop;
        synchronized (lock) {
            shouldStop = sessionGen == expectedGen && gpsStarted && !workoutStarted;
        }
        if (shouldStop) {
            stopSession("PRE_START_TIMEOUT");
        }
    }

    private void stopSession(String reason) {
        boolean wasGpsStarted;
        Runnable cancel;
        int sport;
        synchronized (lock) {
            wasGpsStarted = gpsStarted;
            sport = activeSport;
            cancel = cancelPreStartTimeout;
            cancelPreStartTimeout = null;
            gpsStarted = false;
            gpsFixAcquired = false;
            workoutStarted = false;
            workoutPaused = false;
            locationInFlight = false;
            activeSport = 0;
            sessionGen++;
        }
        if (cancel != null) cancel.run();
        if (wasGpsStarted) {
            host.stopGps();
            host.log("WORKOUT_GPS_STOPPED reason=" + reason + " sport=" + sport);
        }
    }

    private void clearInFlight(long expectedGen) {
        synchronized (lock) {
            if (sessionGen == expectedGen) {
                locationInFlight = false;
            }
        }
    }

    private void sendFireAndForget(XiaomiProto.Command command) {
        CompletionStage<Void> stage = host.sendCommand(command);
        if (stage != null) {
            stage.exceptionally(ignored -> null);
        }
    }
}
