// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.assistant;

/**
 * Pluggable backend for Mi Band XiaoAi / AIVS voice triggers.
 *
 * <p>Phase 1 wakes the phone's voice assistant (Breeno / system assistant) on {@link #onWake}.
 * A future band-mic Opus -&gt; ASR -&gt; LLM -&gt; band-screen pipeline can implement this same
 * interface and consume {@link #onVoiceFrame} without changing transport or service wiring.</p>
 */
public interface VoiceAssistantHandler {
    enum Result { LAUNCHED, DEBOUNCED, DISABLED, UNAVAILABLE }

    record WakeEvent(int subtype, String dialogId, long timestampMs, boolean fromVoiceChannel) {}

    /** Called when the band initiates a XiaoAi session. */
    Result onWake(WakeEvent event);

    /** Called when raw voice/audio frames arrive on an SPP V2 voice channel (e.g. Opus payload). */
    void onVoiceFrame(int channel, byte[] payload);

    /** Called when the band stops or cancels the voice session, or the session times out. */
    void onStop(String dialogId, String reason);

    /** Called when the live SPP/BLE link drops so any active audio or assistant state resets cleanly. */
    void onDisconnect();
}
