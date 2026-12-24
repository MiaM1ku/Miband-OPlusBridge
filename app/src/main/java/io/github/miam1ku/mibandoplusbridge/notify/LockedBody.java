// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;

/**
 * Title and text of a notification that arrives while the phone is locked.
 * The band gets both in full by default. With the switch on it gets the app name,
 * {@link #HIDDEN_TITLE} and {@link #HIDDEN}, because a chat title already names the sender.
 */
public final class LockedBody {
    public static final String PREFS = "features";
    public static final String KEY = "hideLockedBody";
    public static final String HIDDEN_TITLE = "收到一条新通知";
    public static final String HIDDEN = "内容已隐藏";

    private LockedBody() {}

    public static boolean enabled(Context context) {
        return LocalPrefs.open(context, PREFS).getBoolean(KEY, false);
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        return LocalPrefs.open(context, PREFS).edit().putBoolean(KEY, enabled).commit();
    }

    /** True when a post sent now has to leave its title and text on the phone. */
    public static boolean hide(Context context) {
        return enabled(context) && BandNotificationListener.locked(context);
    }

    public static String title(String title, boolean hide) {
        return hide ? HIDDEN_TITLE : title == null ? "" : title;
    }

    /** A post without a text reads the same as any other hidden post. */
    public static String body(String body, boolean hide) {
        return hide ? HIDDEN : body == null ? "" : body;
    }
}
