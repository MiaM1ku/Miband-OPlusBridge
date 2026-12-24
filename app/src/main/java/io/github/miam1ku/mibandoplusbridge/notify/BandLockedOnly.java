// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import android.os.PowerManager;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/**
 * The band's own switch that keeps notifications on the phone while the phone is in use.
 *
 * <p>The band only stores it. It cannot see whether the phone is locked, so it shows every post
 * it receives and leaves the filtering to the phone. The value comes with the subtype 14 answer
 * at the start of a link, and in subtype 42 after the user moves the switch on the band.</p>
 */
public final class BandLockedOnly {
    private static final String PREFS = "features";
    private static final String KEY = "bandLockedOnly";
    private static final int SETTINGS_ANSWER = 14;
    private static final int ON = 1;
    private static final int OFF = 2;

    private BandLockedOnly() {}

    /**
     * Null when this packet says nothing about the switch. A settings answer without a value means
     * the band has no such switch, which reads as off.
     */
    public static Boolean reported(XiaomiProto.Command command) {
        if (command == null || command.getType() != 2) return null;
        int value = command.getSystem().getMiscSettingSet().getMiscNotificationSettings().getOnlyWhenPhoneLocked();
        if (value == ON) return true;
        if (value == OFF || command.getSubtype() == SETTINGS_ANSWER) return false;
        return null;
    }

    public static boolean enabled(Context context) {
        return LocalPrefs.open(context, PREFS).getBoolean(KEY, false);
    }

    public static void store(Context context, boolean enabled) {
        LocalPrefs.open(context, PREFS).edit().putBoolean(KEY, enabled).commit();
    }

    /** True when a post sent now has to stay on the phone. */
    public static boolean blocks(Context context) {
        if (!enabled(context)) return false;
        PowerManager power = context.getSystemService(PowerManager.class);
        return NotifyAdmission.screenBlocks(false, power != null && power.isInteractive(),
                BandNotificationListener.locked(context));
    }
}
