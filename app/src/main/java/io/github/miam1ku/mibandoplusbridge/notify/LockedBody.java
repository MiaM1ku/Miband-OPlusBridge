// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;

/**
 * Text of a notification that arrives while the phone is locked.
 * The band gets the full text by default. With the switch on it gets the title and {@link #HIDDEN}.
 */
public final class LockedBody {
    public static final String PREFS = "features";
    public static final String KEY = "hideLockedBody";
    public static final String HIDDEN = "内容已隐藏";

    private LockedBody() {}

    public static boolean enabled(Context context) {
        return LocalPrefs.open(context, PREFS).getBoolean(KEY, false);
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        return LocalPrefs.open(context, PREFS).edit().putBoolean(KEY, enabled).commit();
    }

    /** True when a post sent now has to leave its text on the phone. */
    public static boolean hide(Context context) {
        return enabled(context) && BandNotificationListener.locked(context);
    }

    /** A post that never had a text stays empty, so the band does not claim something was hidden. */
    public static String shown(String body, boolean hide) {
        if (body == null || body.isBlank()) return "";
        return hide ? HIDDEN : body;
    }
}
