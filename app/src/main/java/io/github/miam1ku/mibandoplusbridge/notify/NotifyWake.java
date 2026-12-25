// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import android.os.PowerManager;

/**
 * Keeps the CPU awake for the few steps between a phone notification and the band.
 * The lock always ends by its timeout: posts overlap, and an early release for one would cut off another.
 */
public final class NotifyWake {
    /** Longest coalescing hold plus the spacing between posts, with room for the send itself. */
    static final long HOLD_MS = NotifyCoalescer.MAX_HOLD_MS + NotifyCoalescer.POST_SPACING_MS + 1_650L;
    private static final String TAG = "OplusBandBridge:notify";
    private static PowerManager.WakeLock lock;

    private NotifyWake() {}

    /** Starts the hold, or restarts its timeout. A host that refuses the lock keeps the old timing. */
    public static synchronized void hold(Context context) {
        if (context == null) return;
        try {
            if (lock == null) {
                PowerManager power = context.getSystemService(PowerManager.class);
                if (power == null) return;
                lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
                lock.setReferenceCounted(false);
            }
            lock.acquire(HOLD_MS);
        } catch (RuntimeException refused) {
            android.util.Log.w("OplusBandBridge", "NOTIFY_WAKE_REFUSED " + refused.getClass().getSimpleName());
        }
    }
}
