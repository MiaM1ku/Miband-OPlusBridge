// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.miam1ku.mibandoplusbridge.protocol.BandAivsCommand;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public final class BandVoiceBridgeTest {

    private static final class RecordingHandler implements VoiceAssistantHandler {
        final List<WakeEvent> wakes = new ArrayList<>();
        final List<byte[]> frames = new ArrayList<>();
        final List<String> stops = new ArrayList<>();
        int disconnects;
        Result nextResult = Result.LAUNCHED;

        @Override public Result onWake(WakeEvent event) {
            wakes.add(event);
            return nextResult;
        }
        @Override public void onVoiceFrame(int channel, byte[] payload) {
            frames.add(payload);
        }
        @Override public void onStop(String dialogId, String reason) {
            stops.add(dialogId + ":" + reason);
        }
        @Override public void onDisconnect() {
            disconnects++;
        }
    }

    @Test public void disabledBridgeIgnoresWakeAndVoiceFrames() {
        RecordingHandler handler = new RecordingHandler();
        List<XiaomiProto.Command> sent = new ArrayList<>();
        AtomicLong clock = new AtomicLong(10_000L);
        BandVoiceBridge bridge = new BandVoiceBridge(() -> false, handler, sent::add, line -> {},
                clock::get, 1_500L, 8_000L);

        XiaomiProto.Command wake = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_WAKE)
                .build();
        assertEquals(VoiceAssistantHandler.Result.DISABLED, bridge.onBandCommand(wake));
        assertEquals(VoiceAssistantHandler.Result.DISABLED, bridge.onVoiceFrame(7, new byte[]{1, 2, 3}));
        assertTrue(handler.wakes.isEmpty());
        assertTrue(handler.frames.isEmpty());
        assertTrue(sent.isEmpty());
        assertEquals(BandVoiceBridge.State.IDLE, bridge.state());
    }

    @Test public void wakeLaunchesAssistantSendsCleanReplyAndDebouncesDuplicates() {
        RecordingHandler handler = new RecordingHandler();
        List<XiaomiProto.Command> sent = new ArrayList<>();
        AtomicLong clock = new AtomicLong(10_000L);
        BandVoiceBridge bridge = new BandVoiceBridge(() -> true, handler, sent::add, line -> {},
                clock::get, 1_500L, 8_000L);

        XiaomiProto.Command wake = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_WAKE)
                .setAivs(XiaomiProto.Aivs.newBuilder().setDialogId("d1"))
                .build();
        assertEquals(VoiceAssistantHandler.Result.LAUNCHED, bridge.onBandCommand(wake));
        assertEquals(BandVoiceBridge.State.ACTIVE, bridge.state());
        assertEquals(1, handler.wakes.size());
        assertEquals(2, sent.size());
        assertEquals(BandAivsCommand.SUBTYPE_TEMPLATE, sent.get(0).getSubtype());
        assertEquals(BandAivsCommand.SUBTYPE_SYNC_STATUS, sent.get(1).getSubtype());
        assertEquals(BandAivsCommand.STATE_IDLE, sent.get(1).getAivs().getAivsStatus().getState());

        // Second wake within debounce window is ignored
        clock.addAndGet(500L);
        assertEquals(VoiceAssistantHandler.Result.DEBOUNCED, bridge.onBandCommand(wake));
        assertEquals(1, handler.wakes.size());
        assertEquals(2, sent.size());

        // Stop closes session
        XiaomiProto.Command stop = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_SPEECH_STOP)
                .build();
        bridge.onBandCommand(stop);
        assertEquals(BandVoiceBridge.State.IDLE, bridge.state());
        assertEquals(List.of("d1:band_stop"), handler.stops);
    }

    @Test public void voiceChannelFrameTriggersFallbackWakeAndForwardsAudio() {
        RecordingHandler handler = new RecordingHandler();
        List<XiaomiProto.Command> sent = new ArrayList<>();
        AtomicLong clock = new AtomicLong(20_000L);
        BandVoiceBridge bridge = new BandVoiceBridge(() -> true, handler, sent::add, line -> {},
                clock::get, 1_500L, 8_000L);

        assertEquals(VoiceAssistantHandler.Result.LAUNCHED, bridge.onVoiceFrame(7, new byte[]{0x10, 0x20}));
        assertEquals(1, handler.wakes.size());
        assertTrue(handler.wakes.get(0).fromVoiceChannel());
        assertEquals(1, handler.frames.size());

        // Subsequent voice frames forward audio without re-waking
        clock.addAndGet(20L);
        assertEquals(VoiceAssistantHandler.Result.DEBOUNCED, bridge.onVoiceFrame(7, new byte[]{0x30, 0x40}));
        assertEquals(1, handler.wakes.size());
        assertEquals(2, handler.frames.size());

        // Session expires after timeout
        clock.addAndGet(9_000L);
        assertEquals(BandVoiceBridge.State.IDLE, bridge.state());
        assertEquals(List.of(":timeout"), handler.stops);
    }

    @Test public void disconnectResetsActiveSession() {
        RecordingHandler handler = new RecordingHandler();
        AtomicLong clock = new AtomicLong(50_000L);
        BandVoiceBridge bridge = new BandVoiceBridge(() -> true, handler, ignored -> {}, line -> {},
                clock::get, 1_500L, 8_000L);

        bridge.onVoiceFrame(7, new byte[]{1});
        assertEquals(BandVoiceBridge.State.ACTIVE, bridge.state());
        bridge.onDisconnect();
        assertEquals(BandVoiceBridge.State.IDLE, bridge.state());
        assertEquals(List.of(":disconnect"), handler.stops);
        assertEquals(1, handler.disconnects);
    }

    @Test public void unavailableWakeReturnsToIdleWithoutSendingReplies() {
        RecordingHandler handler = new RecordingHandler();
        handler.nextResult = VoiceAssistantHandler.Result.UNAVAILABLE;
        List<XiaomiProto.Command> sent = new ArrayList<>();
        AtomicLong clock = new AtomicLong(60_000L);
        BandVoiceBridge bridge = new BandVoiceBridge(() -> true, handler, sent::add, line -> {},
                clock::get, 1_500L, 8_000L);

        XiaomiProto.Command wake = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_WAKE)
                .setAivs(XiaomiProto.Aivs.newBuilder().setDialogId("d-unavail"))
                .build();
        assertEquals(VoiceAssistantHandler.Result.UNAVAILABLE, bridge.onBandCommand(wake));
        assertEquals(BandVoiceBridge.State.IDLE, bridge.state());
        assertTrue(sent.isEmpty());
    }

    @Test public void phoneAssistantHandlerFollowsFallbackOrder() {
        List<String> tried = new ArrayList<>();
        AtomicBoolean breeno = new AtomicBoolean(false);
        AtomicBoolean voiceCmd = new AtomicBoolean(false);
        AtomicBoolean assist = new AtomicBoolean(false);
        AtomicBoolean rootKey = new AtomicBoolean(true);

        BandVoiceBridge.PhoneLauncher launcher = new BandVoiceBridge.PhoneLauncher() {
            @Override public boolean tryBreeno() { tried.add("breeno"); return breeno.get(); }
            @Override public boolean tryVoiceCommand() { tried.add("voice_command"); return voiceCmd.get(); }
            @Override public boolean tryAssist() { tried.add("assist"); return assist.get(); }
            @Override public boolean tryRootKeyEvent() { tried.add("root_keyevent"); return rootKey.get(); }
        };
        BandVoiceBridge.PhoneAssistantHandler handler = new BandVoiceBridge.PhoneAssistantHandler(launcher, line -> {});
        VoiceAssistantHandler.WakeEvent event = new VoiceAssistantHandler.WakeEvent(1, "", 100L, false);

        assertEquals(VoiceAssistantHandler.Result.LAUNCHED, handler.onWake(event));
        assertEquals(List.of("breeno", "voice_command", "assist", "root_keyevent"), tried);

        tried.clear();
        breeno.set(true);
        assertEquals(VoiceAssistantHandler.Result.LAUNCHED, handler.onWake(event));
        assertEquals(List.of("breeno"), tried);

        tried.clear();
        breeno.set(false);
        rootKey.set(false);
        assertEquals(VoiceAssistantHandler.Result.UNAVAILABLE, handler.onWake(event));
        assertEquals(List.of("breeno", "voice_command", "assist", "root_keyevent"), tried);
    }
}
