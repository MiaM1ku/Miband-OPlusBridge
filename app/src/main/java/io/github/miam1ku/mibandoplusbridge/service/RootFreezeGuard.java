// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * ColourOS freezes a cached process through the framework freezer: system_server writes 1 to
 * {@code /sys/fs/cgroup/apps/uid_<uid>/pid_<pid>/cgroup.freeze}. The process then stops running
 * until something touches one of its providers, which is why the live service can sit on a stale
 * foreground notice for a long time.
 *
 * <p>The per-app 「应用速冻」 page and its API ({@code IOplusHansFreezeManager.requestFrozenDelay})
 * need {@code com.oplus.permission.safe.POWER} (signature|privileged). Root does not hold it
 * either: a root call comes back through the callback as {@code onError(1)}. Writing the cgroup
 * file, however, is allowed for root, and the ROM does not put the flag back within a minute, so a
 * tiny root shell can undo each freeze a few seconds after it happens. The shell is a separate
 * process, so it keeps running while this app is frozen.</p>
 *
 * <p>「OPPO 健康」(OPPO Health) is guarded too. It receives the phone's notifications for the band, and it
 * holds no Bluetooth link of its own, so the ROM freezes it soon after the screen locks. Posts then
 * queue in binder until something else thaws it: 110 s in one measured case, and the queue emptied
 * within 5 ms of the thaw. {@code inotifyd} reports a freeze as it happens. The poll stays for new
 * processes and for a ROM without that tool.</p>
 *
 * <p>The loop exits with this process: it polls {@code kill -0 <pid>} so a service restart starts a
 * fresh guard instead of leaving an orphan behind.</p>
 */
final class RootFreezeGuard {
    static final long POLL_SECONDS = 15;
    private static final Object LOCK = new Object();
    private static boolean started;
    private static Process process;

    private RootFreezeGuard() {}

    /** One look at every process directory the globs match. Builtins only, so a pass forks nothing. */
    static String thawPass(String processDirs) {
        StringBuilder files = new StringBuilder();
        for (String dir : processDirs.split(" ")) files.append(' ').append(dir).append("/cgroup.freeze");
        return "for f in" + files + "; do "
                + "[ -f \"$f\" ] || continue; "
                + "v=; IFS= read -r v 2>/dev/null < \"$f\"; "
                + "if [ \"$v\" = 1 ]; then "
                + "p=${f%/cgroup.freeze}; "
                + "echo 0 2>/dev/null > \"$f\" && echo thaw \"${p##*/}\"; "
                + "fi; done";
    }

    static String processDirs(int... uids) {
        StringBuilder dirs = new StringBuilder();
        for (int uid : uids) {
            if (uid < android.os.Process.FIRST_APPLICATION_UID) continue;
            if (dirs.length() > 0) dirs.append(' ');
            dirs.append("/sys/fs/cgroup/apps/uid_").append(uid).append("/pid_*");
        }
        return dirs.toString();
    }

    /**
     * Thaws, then waits for the next freeze event or the poll, whichever is first. A wait that ends at
     * once (a process directory went away while it was being listed) is padded so the loop cannot spin.
     */
    static String guardScript(int pid, int... uids) {
        String dirs = processDirs(uids);
        return "APP_PID=" + pid + "; "
                + "pass() { " + thawPass(dirs) + "; }; "
                + "while kill -0 $APP_PID 2>/dev/null; do pass; "
                + "set --; for d in " + dirs + "; do "
                + "[ -f \"$d/cgroup.events\" ] && set -- \"$@\" \"$d/cgroup.events:c\"; done; "
                + "if [ $# -gt 0 ] && [ -x /system/bin/inotifyd ]; then "
                + "s=$SECONDS; "
                + "timeout " + POLL_SECONDS + " /system/bin/inotifyd - \"$@\" 2>/dev/null "
                + "| while IFS= read -r event; do pass; done; "
                + "(( SECONDS - s < 2 )) && sleep 2; "
                + "else sleep " + POLL_SECONDS + "; fi; done";
    }

    /** Health's uid, or -1 when it is not installed; {@link #processDirs} skips that value. */
    private static int healthUid(Context context) {
        try {
            return context.getPackageManager().getPackageUid("com.heytap.health", 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException absent) {
            return -1;
        }
    }

    /** Called from the service's root worker; {@code su} runs off the main thread. */
    static void start(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        int uid = app.getApplicationInfo().uid;
        int pid = android.os.Process.myPid();
        synchronized (LOCK) {
            if (started && process != null && isAlive(process)) return;
            started = true;
        }
        int health = healthUid(app);
        String script = guardScript(pid, uid, health);
        try {
            Process spawned = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true).start();
            synchronized (LOCK) { process = spawned; }
            SessionLog.line(app, "FREEZE_GUARD started uid=" + uid + " health=" + health + " pid=" + pid);
            Thread reader = new Thread(() -> {
                try (BufferedReader out = new BufferedReader(new InputStreamReader(
                        spawned.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = out.readLine()) != null) {
                        if (!line.startsWith("thaw ")) continue;
                        SessionLog.line(app, "FREEZE_GUARD " + line.trim());
                    }
                } catch (Exception ignored) {
                    // The service stopping closes the stream; nothing left to report.
                }
            }, "band-freeze-guard");
            reader.setDaemon(true);
            reader.start();
        } catch (Exception unavailable) {
            synchronized (LOCK) { started = false; process = null; }
            SessionLog.line(app, "FREEZE_GUARD unavailable "
                    + unavailable.getClass().getSimpleName());
        }
    }

    private static boolean isAlive(Process candidate) {
        try {
            candidate.exitValue();
            return false;
        } catch (IllegalThreadStateException running) {
            return true;
        }
    }
}
