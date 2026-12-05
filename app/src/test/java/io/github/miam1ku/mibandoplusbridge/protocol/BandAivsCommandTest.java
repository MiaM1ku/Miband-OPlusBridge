// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public final class BandAivsCommandTest {

    @Test public void ignoresNonAivsCommands() {
        XiaomiProto.Command sys = XiaomiProto.Command.newBuilder().setType(2).setSubtype(17).build();
        assertNull(BandAivsCommand.parse(sys));
        assertNull(BandAivsCommand.parse(null));
    }

    @Test public void parsesWakeFromSubtypeRequestAndListeningState() {
        XiaomiProto.Command wakeBySubtype = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_WAKE)
                .setAivs(XiaomiProto.Aivs.newBuilder().setDialogId("dlg-1"))
                .build();
        BandAivsCommand.Event e1 = BandAivsCommand.parse(wakeBySubtype);
        assertNotNull(e1);
        assertEquals(BandAivsCommand.Kind.WAKE, e1.kind());
        assertEquals("dlg-1", e1.dialogId());

        XiaomiProto.Command wakeByRequest = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(99)
                .setAivs(XiaomiProto.Aivs.newBuilder()
                        .setRequest(XiaomiProto.AivsRequest.newBuilder().setDialogId("dlg-2").setTriggerType(0)))
                .build();
        BandAivsCommand.Event e2 = BandAivsCommand.parse(wakeByRequest);
        assertNotNull(e2);
        assertEquals(BandAivsCommand.Kind.WAKE, e2.kind());
        assertEquals("dlg-2", e2.dialogId());

        XiaomiProto.Command wakeByState = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_SYNC_STATUS)
                .setAivs(XiaomiProto.Aivs.newBuilder()
                        .setAivsStatus(XiaomiProto.AivsStatus.newBuilder()
                                .setState(BandAivsCommand.STATE_LISTENING)
                                .setDialogId("dlg-3")))
                .build();
        BandAivsCommand.Event e3 = BandAivsCommand.parse(wakeByState);
        assertNotNull(e3);
        assertEquals(BandAivsCommand.Kind.WAKE, e3.kind());
        assertEquals(BandAivsCommand.STATE_LISTENING, e3.state());
        assertEquals("dlg-3", e3.dialogId());
    }

    @Test public void parsesStopFromSubtypeErrorOrIdleState() {
        XiaomiProto.Command stopSubtype = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_SPEECH_STOP)
                .build();
        assertEquals(BandAivsCommand.Kind.STOP, BandAivsCommand.parse(stopSubtype).kind());

        XiaomiProto.Command stopIdle = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_SYNC_STATUS)
                .setAivs(XiaomiProto.Aivs.newBuilder()
                        .setAivsStatus(XiaomiProto.AivsStatus.newBuilder().setState(BandAivsCommand.STATE_IDLE)))
                .build();
        assertEquals(BandAivsCommand.Kind.STOP, BandAivsCommand.parse(stopIdle).kind());

        XiaomiProto.Command stopError = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(0)
                .setAivs(XiaomiProto.Aivs.newBuilder()
                        .setAivsError(XiaomiProto.AivsError.newBuilder().setCode(1).setDialogId("err-1")))
                .build();
        BandAivsCommand.Event err = BandAivsCommand.parse(stopError);
        assertEquals(BandAivsCommand.Kind.STOP, err.kind());
        assertEquals("err-1", err.dialogId());
    }

    @Test public void buildsCleanTemplateAndEndSessionReplies() throws Exception {
        XiaomiProto.Command tpl = BandAivsCommand.templateReply("dlg-9", "语音助手", "已在手机唤起语音助手");
        XiaomiProto.Command roundTripTpl = XiaomiProto.Command.parseFrom(tpl.toByteArray());
        assertEquals(BandAivsCommand.TYPE_AIVS, roundTripTpl.getType());
        assertEquals(BandAivsCommand.SUBTYPE_TEMPLATE, roundTripTpl.getSubtype());
        assertEquals(0, roundTripTpl.getStatus());
        assertEquals("dlg-9", roundTripTpl.getAivs().getDialogId());
        assertEquals("已在手机唤起语音助手", roundTripTpl.getAivs().getTemplate().getText());

        XiaomiProto.Command end = BandAivsCommand.endSession("dlg-9");
        XiaomiProto.Command roundTripEnd = XiaomiProto.Command.parseFrom(end.toByteArray());
        assertEquals(BandAivsCommand.TYPE_AIVS, roundTripEnd.getType());
        assertEquals(BandAivsCommand.SUBTYPE_SYNC_STATUS, roundTripEnd.getSubtype());
        assertEquals(BandAivsCommand.STATE_IDLE, roundTripEnd.getAivs().getAivsStatus().getState());
        assertEquals("dlg-9", roundTripEnd.getAivs().getAivsStatus().getDialogId());
    }

    @Test public void describeOmitsDialogIdText() {
        XiaomiProto.Command cmd = XiaomiProto.Command.newBuilder()
                .setType(BandAivsCommand.TYPE_AIVS)
                .setSubtype(BandAivsCommand.SUBTYPE_WAKE)
                .setAivs(XiaomiProto.Aivs.newBuilder().setDialogId("secret-dialog-id"))
                .build();
        String summary = BandAivsCommand.describe(cmd);
        assertTrue(summary.contains("kind=WAKE"));
        assertTrue(summary.contains("dialog=present"));
        assertTrue(!summary.contains("secret-dialog-id"));
    }
}
