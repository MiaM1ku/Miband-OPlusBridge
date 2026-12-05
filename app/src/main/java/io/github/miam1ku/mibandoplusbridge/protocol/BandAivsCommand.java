// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/**
 * Xiaomi Wear AIVS (XiaoAi voice assistant) protobuf commands on {@code Command.type = 14}
 * (wire field 16). Pure JVM codec for parsing band wake/stop/status messages and building
 * clean phone replies so the band UI exits without hanging.
 */
public final class BandAivsCommand {
    public static final int TYPE_AIVS = 14;

    public static final int SUBTYPE_SYNC_STATUS = 0;
    public static final int SUBTYPE_WAKE = 1;
    public static final int SUBTYPE_SPEECH_START = 2;
    public static final int SUBTYPE_SPEECH_STOP = 3;
    public static final int SUBTYPE_TEMPLATE = 4;
    public static final int SUBTYPE_RESULT = 5;
    public static final int SUBTYPE_ERROR = 6;

    public static final int STATE_IDLE = 0;
    public static final int STATE_LISTENING = 1;
    public static final int STATE_THINKING = 2;
    public static final int STATE_SPEAKING = 3;
    public static final int STATE_ENDED = 4;

    public enum Kind { WAKE, STOP, STATUS, UNKNOWN }

    public record Event(Kind kind, int subtype, int state, String dialogId, int serializedBytes) {}

    private BandAivsCommand() {}

    /** @return null when {@code command} is not an AIVS (type 14) command */
    public static Event parse(XiaomiProto.Command command) {
        if (command == null || command.getType() != TYPE_AIVS) return null;
        int subtype = command.hasSubtype() ? command.getSubtype() : -1;
        XiaomiProto.Aivs aivs = command.hasAivs() ? command.getAivs() : null;
        int state = aivs != null && aivs.hasAivsStatus() && aivs.getAivsStatus().hasState()
                ? aivs.getAivsStatus().getState() : -1;
        String dialogId = extractDialogId(aivs);
        int size = command.getSerializedSize();

        if (subtype == SUBTYPE_SPEECH_STOP || subtype == SUBTYPE_ERROR) {
            return new Event(Kind.STOP, subtype, state, dialogId, size);
        }
        if (aivs != null && aivs.hasAivsError()) {
            return new Event(Kind.STOP, subtype, state, dialogId, size);
        }
        if (subtype == SUBTYPE_WAKE || subtype == SUBTYPE_SPEECH_START) {
            return new Event(Kind.WAKE, subtype, state, dialogId, size);
        }
        if (aivs != null && aivs.hasRequest()) {
            return new Event(Kind.WAKE, subtype, state, dialogId, size);
        }
        if (state == STATE_LISTENING) {
            return new Event(Kind.WAKE, subtype, state, dialogId, size);
        }
        if (state == STATE_IDLE || state == STATE_ENDED) {
            return new Event(Kind.STOP, subtype, state, dialogId, size);
        }
        if (subtype == SUBTYPE_SYNC_STATUS || (aivs != null && aivs.hasAivsStatus())) {
            return new Event(Kind.STATUS, subtype, state, dialogId, size);
        }
        return new Event(Kind.UNKNOWN, subtype, state, dialogId, size);
    }

    /** Phone-to-band status reply (e.g. IDLE=0 or ENDED=4) so the band exits its listening screen. */
    public static XiaomiProto.Command statusReply(int state, String dialogId) {
        XiaomiProto.AivsStatus.Builder status = XiaomiProto.AivsStatus.newBuilder().setState(state);
        if (dialogId != null && !dialogId.isEmpty()) status.setDialogId(dialogId);
        XiaomiProto.Aivs.Builder aivs = XiaomiProto.Aivs.newBuilder()
                .setAivsStatus(status)
                .setStatus(0);
        if (dialogId != null && !dialogId.isEmpty()) aivs.setDialogId(dialogId);
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_AIVS)
                .setSubtype(SUBTYPE_SYNC_STATUS)
                .setAivs(aivs)
                .setStatus(0)
                .build();
    }

    /** Clean end-of-session status reply that returns the band to idle without hanging. */
    public static XiaomiProto.Command endSession(String dialogId) {
        return statusReply(STATE_IDLE, dialogId);
    }

    /** Phone-to-band short text template reply (e.g. confirming the phone assistant opened). */
    public static XiaomiProto.Command templateReply(String dialogId, String title, String text) {
        XiaomiProto.AivsTemplate.Builder tpl = XiaomiProto.AivsTemplate.newBuilder();
        if (title != null && !title.isEmpty()) tpl.setTitle(title);
        if (text != null && !text.isEmpty()) tpl.setText(text);
        if (dialogId != null && !dialogId.isEmpty()) tpl.setDialogId(dialogId);
        XiaomiProto.Aivs.Builder aivs = XiaomiProto.Aivs.newBuilder()
                .setTemplate(tpl)
                .setStatus(0);
        if (dialogId != null && !dialogId.isEmpty()) aivs.setDialogId(dialogId);
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_AIVS)
                .setSubtype(SUBTYPE_TEMPLATE)
                .setAivs(aivs)
                .setStatus(0)
                .build();
    }

    /** Safe, non-sensitive diagnostic summary for SessionLog. */
    public static String describe(XiaomiProto.Command command) {
        if (command == null) return "AIVS_CMD null";
        Event event = parse(command);
        if (event == null) {
            return "AIVS_CMD type=" + command.getType()
                    + " subtype=" + (command.hasSubtype() ? command.getSubtype() : -1)
                    + " bytes=" + command.getSerializedSize();
        }
        return "AIVS_CMD kind=" + event.kind()
                + " subtype=" + event.subtype()
                + " state=" + event.state()
                + " status=" + (command.hasStatus() ? command.getStatus() : -1)
                + " dialog=" + (event.dialogId().isEmpty() ? "-" : "present")
                + " bytes=" + event.serializedBytes();
    }

    private static String extractDialogId(XiaomiProto.Aivs aivs) {
        if (aivs == null) return "";
        if (aivs.hasDialogId() && !aivs.getDialogId().isEmpty()) return aivs.getDialogId();
        if (aivs.hasRequest() && aivs.getRequest().hasDialogId()) return aivs.getRequest().getDialogId();
        if (aivs.hasAivsStatus() && aivs.getAivsStatus().hasDialogId()) return aivs.getAivsStatus().getDialogId();
        if (aivs.hasAivsError() && aivs.getAivsError().hasDialogId()) return aivs.getAivsError().getDialogId();
        return "";
    }
}
