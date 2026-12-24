// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BandLockedOnlyTest {
    /** Settings answer of a Band 10: wake screen off, locked only on, worn only off. */
    private static final String ANSWER = "0802100e22159a02120a080802100118022001120208001a020800";

    @Test public void readsTheSwitchFromARealSettingsAnswer() throws Exception {
        var answer = XiaomiProto.Command.parseFrom(bytes(ANSWER));
        assertEquals(Boolean.TRUE, BandLockedOnly.reported(answer));
        assertEquals(Boolean.FALSE, BandDndCommand.syncEnabled(answer));
    }

    @Test public void aChangeMadeOnTheBandArrivesAsSubtype42() {
        assertEquals(Boolean.TRUE, BandLockedOnly.reported(setting(42, 1)));
        assertEquals(Boolean.FALSE, BandLockedOnly.reported(setting(42, 2)));
    }

    @Test public void anAnswerWithoutTheSwitchReadsAsOff() {
        assertEquals(Boolean.FALSE, BandLockedOnly.reported(setting(14, 0)));
        assertEquals(Boolean.FALSE, BandLockedOnly.reported(BandDndCommand.syncWithPhone(true).toBuilder()
                .setSubtype(14).build()));
    }

    @Test public void otherPacketsLeaveTheStoredValueAlone() {
        assertNull(BandLockedOnly.reported(null));
        assertNull(BandLockedOnly.reported(setting(42, 0)));
        assertNull(BandLockedOnly.reported(BandDndCommand.syncWithPhone(true)));
        assertNull(BandLockedOnly.reported(BandDndCommand.state(true)));
        assertNull(BandLockedOnly.reported(setting(14, 1).toBuilder().setType(7).build()));
    }

    private static XiaomiProto.Command setting(int subtype, int lockedOnly) {
        return XiaomiProto.Command.newBuilder().setType(2).setSubtype(subtype)
                .setSystem(XiaomiProto.System.newBuilder().setMiscSettingSet(
                        XiaomiProto.MiscSettingSet.newBuilder().setMiscNotificationSettings(
                                XiaomiProto.MiscNotificationSettings.newBuilder().setOnlyWhenPhoneLocked(lockedOnly))))
                .build();
    }

    private static byte[] bytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
}
