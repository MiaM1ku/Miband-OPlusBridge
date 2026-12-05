// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.assistant;

import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.protocol.BandAivsCommand;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/**
 * Session state machine bridging Mi Band XiaoAi triggers to a pluggable {@link VoiceAssistantHandler}.
 *
 * <p>Debounces rapid duplicate wake packets, enforces a session timeout so stale sessions never
 * wedge the bridge, and sends a clean AIVS reply so the band UI exits its listening state.</p>
 */
public final class BandVoiceBridge {
    public static final String PREFS = "features";
    public static final String KEY = "voiceAssistantBridge";
    public static final String BREENO_PACKAGE = "com.heytap.speechassist";
    public static final String ACTION_BREENO_ACTIVATE = "heytap.intent.action.ACTIVATE_SPEECH_ASSIST";
    public static final long DEFAULT_DEBOUNCE_MS = 1_500L;
    public static final long DEFAULT_SESSION_TIMEOUT_MS = 8_000L;
    private static final String REPLY_TITLE = "语音助手";
    private static final String REPLY_TEXT = "已在手机唤起语音助手";

    public enum State { IDLE, ACTIVE }

    /** Launches the phone voice assistant; injectable for pure-JVM unit tests. */
    public interface PhoneLauncher {
        boolean tryBreeno();
        boolean tryVoiceCommand();
        boolean tryAssist();
        boolean tryRootKeyEvent();
    }

    private final BooleanSupplier enabled;
    private final VoiceAssistantHandler handler;
    private final Consumer<XiaomiProto.Command> sender;
    private final Consumer<String> log;
    private final LongSupplier clockMs;
    private final long debounceMs;
    private final long sessionTimeoutMs;

    private State state = State.IDLE;
    private String activeDialogId = "";
    private long lastWakeAtMs = Long.MIN_VALUE;
    private long sessionStartedAtMs = Long.MIN_VALUE;
    private int voiceFrameCount;

    public BandVoiceBridge(BooleanSupplier enabled, VoiceAssistantHandler handler,
                           Consumer<XiaomiProto.Command> sender, Consumer<String> log,
                           LongSupplier clockMs, long debounceMs, long sessionTimeoutMs) {
        this.enabled = Objects.requireNonNull(enabled, "enabled");
        this.handler = Objects.requireNonNull(handler, "handler");
        this.sender = sender != null ? sender : ignored -> {};
        this.log = log != null ? log : ignored -> {};
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.debounceMs = Math.max(0L, debounceMs);
        this.sessionTimeoutMs = Math.max(1_000L, sessionTimeoutMs);
    }

    public static BandVoiceBridge forService(Context context, Consumer<XiaomiProto.Command> sender) {
        Context app = context.getApplicationContext();
        Consumer<String> logger = line -> SessionLog.line(app, line);
        VoiceAssistantHandler phoneHandler = new PhoneAssistantHandler(new AndroidPhoneLauncher(app, logger), logger);
        return new BandVoiceBridge(
                () -> enabled(app),
                phoneHandler,
                sender,
                logger,
                System::currentTimeMillis,
                DEFAULT_DEBOUNCE_MS,
                DEFAULT_SESSION_TIMEOUT_MS);
    }

    public static boolean enabled(Context context) {
        return LocalPrefs.open(context, PREFS).getBoolean(KEY, false);
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        return LocalPrefs.open(context, PREFS).edit().putBoolean(KEY, enabled).commit();
    }

    public synchronized State state() {
        expireIfTimedOut(clockMs.getAsLong());
        return state;
    }

    /** Handles an incoming {@code Command.type == 14} (AIVS) protobuf command from the band. */
    public synchronized VoiceAssistantHandler.Result onBandCommand(XiaomiProto.Command command) {
        BandAivsCommand.Event event = BandAivsCommand.parse(command);
        if (event == null) return VoiceAssistantHandler.Result.UNAVAILABLE;
        log.accept(BandAivsCommand.describe(command));
        long now = clockMs.getAsLong();
        expireIfTimedOut(now);

        return switch (event.kind()) {
            case WAKE -> triggerWake(event.subtype(), event.dialogId(), now, false);
            case STOP -> {
                stopSession(event.dialogId(), "band_stop");
                yield VoiceAssistantHandler.Result.DISABLED;
            }
            case STATUS, UNKNOWN -> VoiceAssistantHandler.Result.DISABLED;
        };
    }

    /**
     * Handles an incoming raw voice/audio channel frame (SPP V2 channels 7/10 or unknown voice
     * channel). Always forwards to {@link VoiceAssistantHandler#onVoiceFrame} when enabled; if
     * the band started streaming voice audio without an explicit AIVS protobuf wake packet,
     * falls back to triggering a wake once (debounced).
     */
    public synchronized VoiceAssistantHandler.Result onVoiceFrame(int channel, byte[] payload) {
        long now = clockMs.getAsLong();
        expireIfTimedOut(now);
        if (!enabled.getAsBoolean()) {
            return VoiceAssistantHandler.Result.DISABLED;
        }
        voiceFrameCount++;
        VoiceAssistantHandler.Result result = VoiceAssistantHandler.Result.DEBOUNCED;
        if (state == State.IDLE) {
            result = triggerWake(-1, "", now, true);
        }
        handler.onVoiceFrame(channel, payload == null ? new byte[0] : payload.clone());
        return result;
    }

    public synchronized void onDisconnect() {
        if (state == State.ACTIVE) {
            String dialog = activeDialogId;
            state = State.IDLE;
            activeDialogId = "";
            voiceFrameCount = 0;
            handler.onStop(dialog, "disconnect");
        }
        handler.onDisconnect();
    }

    private VoiceAssistantHandler.Result triggerWake(int subtype, String dialogId, long now,
                                                     boolean fromVoiceChannel) {
        if (!enabled.getAsBoolean()) {
            log.accept("VOICE_BRIDGE wake ignored reason=disabled");
            return VoiceAssistantHandler.Result.DISABLED;
        }
        if (lastWakeAtMs != Long.MIN_VALUE && now - lastWakeAtMs < debounceMs) {
            log.accept("VOICE_BRIDGE wake debounced deltaMs=" + (now - lastWakeAtMs));
            return VoiceAssistantHandler.Result.DEBOUNCED;
        }
        lastWakeAtMs = now;
        sessionStartedAtMs = now;
        activeDialogId = dialogId == null ? "" : dialogId;
        state = State.ACTIVE;
        voiceFrameCount = 0;

        VoiceAssistantHandler.Result result = handler.onWake(
                new VoiceAssistantHandler.WakeEvent(subtype, activeDialogId, now, fromVoiceChannel));
        log.accept("VOICE_BRIDGE wake result=" + result + " source="
                + (fromVoiceChannel ? "channel" : "proto:" + subtype));
        if (result == VoiceAssistantHandler.Result.LAUNCHED) {
            sendCleanReply(activeDialogId);
        } else {
            state = State.IDLE;
            activeDialogId = "";
            voiceFrameCount = 0;
        }
        return result;
    }

    private void sendCleanReply(String dialogId) {
        try {
            sender.accept(BandAivsCommand.templateReply(dialogId, REPLY_TITLE, REPLY_TEXT));
            sender.accept(BandAivsCommand.endSession(dialogId));
        } catch (RuntimeException ignored) {
            log.accept("VOICE_BRIDGE reply send skipped");
        }
    }

    private void stopSession(String dialogId, String reason) {
        if (state == State.IDLE) return;
        String effectiveDialog = (dialogId == null || dialogId.isEmpty()) ? activeDialogId : dialogId;
        int frames = voiceFrameCount;
        state = State.IDLE;
        activeDialogId = "";
        voiceFrameCount = 0;
        log.accept("VOICE_BRIDGE stop reason=" + reason + " frames=" + frames);
        handler.onStop(effectiveDialog, reason);
    }

    private void expireIfTimedOut(long now) {
        if (state == State.ACTIVE && sessionStartedAtMs != Long.MIN_VALUE
                && now - sessionStartedAtMs >= sessionTimeoutMs) {
            stopSession(activeDialogId, "timeout");
        }
    }

    /** Default Phase 1 handler: wakes Breeno -> ACTION_VOICE_COMMAND -> ACTION_ASSIST -> root keyevent. */
    public static final class PhoneAssistantHandler implements VoiceAssistantHandler {
        private final PhoneLauncher launcher;
        private final Consumer<String> log;

        public PhoneAssistantHandler(PhoneLauncher launcher, Consumer<String> log) {
            this.launcher = Objects.requireNonNull(launcher, "launcher");
            this.log = log != null ? log : ignored -> {};
        }

        @Override public Result onWake(WakeEvent event) {
            if (launcher.tryBreeno()) {
                log.accept("VOICE_ASSISTANT launched via=breeno");
                return Result.LAUNCHED;
            }
            if (launcher.tryVoiceCommand()) {
                log.accept("VOICE_ASSISTANT launched via=voice_command");
                return Result.LAUNCHED;
            }
            if (launcher.tryAssist()) {
                log.accept("VOICE_ASSISTANT launched via=assist");
                return Result.LAUNCHED;
            }
            if (launcher.tryRootKeyEvent()) {
                log.accept("VOICE_ASSISTANT launched via=root_keyevent");
                return Result.LAUNCHED;
            }
            log.accept("VOICE_ASSISTANT launch unavailable");
            return Result.UNAVAILABLE;
        }

        @Override public void onVoiceFrame(int channel, byte[] payload) {
            // Phase 1 uses the phone microphone; future Phase 2 handler decodes Opus frames here.
        }

        @Override public void onStop(String dialogId, String reason) {
            // Phone assistant manages its own lifecycle once launched.
        }

        @Override public void onDisconnect() {
            // No persistent audio stream held in Phase 1.
        }
    }

    /** Android implementation of {@link PhoneLauncher} for ColorOS / AOSP + optional KernelSU root. */
    static final class AndroidPhoneLauncher implements PhoneLauncher {
        private final Context context;
        private final Consumer<String> log;

        AndroidPhoneLauncher(Context context, Consumer<String> log) {
            this.context = context.getApplicationContext();
            this.log = log;
        }

        @Override public boolean tryBreeno() {
            Intent activate = new Intent(ACTION_BREENO_ACTIVATE)
                    .setPackage(BREENO_PACKAGE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (tryStartActivity(activate)) return true;
            try {
                Intent launch = context.getPackageManager().getLaunchIntentForPackage(BREENO_PACKAGE);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    return tryStartActivity(launch);
                }
            } catch (RuntimeException ignored) { }
            return false;
        }

        @Override public boolean tryVoiceCommand() {
            return tryStartActivity(new Intent(Intent.ACTION_VOICE_COMMAND)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @Override public boolean tryAssist() {
            return tryStartActivity(new Intent(Intent.ACTION_ASSIST)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @Override public boolean tryRootKeyEvent() {
            Process process = null;
            try {
                process = new ProcessBuilder("su", "-c",
                        "input keyevent " + KeyEvent.KEYCODE_VOICE_ASSIST).start();
                boolean finished = process.waitFor(4, TimeUnit.SECONDS);
                return finished && process.exitValue() == 0;
            } catch (Exception ignored) {
                log.accept("VOICE_ASSISTANT root keyevent skipped");
                return false;
            } finally {
                if (process != null) process.destroy();
            }
        }

        private boolean tryStartActivity(Intent intent) {
            try {
                if (intent.resolveActivity(context.getPackageManager()) == null) return false;
                context.startActivity(intent);
                return true;
            } catch (RuntimeException ignored) {
                return false;
            }
        }
    }
}
