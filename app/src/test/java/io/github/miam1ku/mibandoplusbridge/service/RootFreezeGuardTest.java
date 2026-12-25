// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class RootFreezeGuardTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void guardScriptUsesBuiltinReadWithoutForksAndFifteenSecondPoll() {
        assertEquals(15L, RootFreezeGuard.POLL_SECONDS);
        String script = RootFreezeGuard.guardScript(4321, 10299);
        assertTrue(script.contains("APP_PID=4321;"));
        assertTrue(script.contains("/sys/fs/cgroup/apps/uid_10299/pid_*/cgroup.freeze"));
        assertTrue(script.contains("IFS= read -r v"));
        assertTrue(script.contains("if [ \"$v\" = 1 ];"));
        assertTrue(script.contains("sleep 15;"));
        assertFalse("Must not fork cat", script.contains("cat "));
        assertFalse("Must not fork subshells", script.contains("$("));
        assertFalse("Must not fork basename", script.contains("basename"));
        assertFalse("Must not fork dirname", script.contains("dirname"));
    }

    @Test public void healthIsGuardedWithTheBridge() {
        String script = RootFreezeGuard.guardScript(4321, 10319, 10342);
        assertTrue(script.contains("for f in /sys/fs/cgroup/apps/uid_10319/pid_*/cgroup.freeze "
                + "/sys/fs/cgroup/apps/uid_10342/pid_*/cgroup.freeze; do"));
        assertTrue(script.contains("for d in /sys/fs/cgroup/apps/uid_10319/pid_* "
                + "/sys/fs/cgroup/apps/uid_10342/pid_*; do"));
        assertTrue(script.contains("inotifyd - "));
    }

    @Test public void absentHealthLeavesOnlyTheBridge() {
        assertEquals("/sys/fs/cgroup/apps/uid_10319/pid_*", RootFreezeGuard.processDirs(10319, -1));
        assertEquals(RootFreezeGuard.guardScript(1, 10319), RootFreezeGuard.guardScript(1, 10319, -1));
    }

    @Test public void guardLoopThawsFrozenFilesAndLeavesUnfrozenAlone() throws Exception {
        File root = folder.newFolder("uid_10299");
        File unfrozen = new File(root, "pid_100/cgroup.freeze");
        File frozenNewline = new File(root, "pid_200/cgroup.freeze");
        File frozenNoNewline = new File(root, "pid_300/cgroup.freeze");
        File empty = new File(root, "pid_400/cgroup.freeze");
        for (File file : new File[] {unfrozen, frozenNewline, frozenNoNewline, empty}) {
            assertTrue(file.getParentFile().mkdirs());
        }
        Files.write(unfrozen.toPath(), "0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(frozenNewline.toPath(), "1\n".getBytes(StandardCharsets.UTF_8));
        Files.write(frozenNoNewline.toPath(), "1".getBytes(StandardCharsets.UTF_8));
        Files.write(empty.toPath(), new byte[0]);

        String onePass = RootFreezeGuard.thawPass(root.getAbsolutePath() + "/pid_*");
        assertTrue(RootFreezeGuard.guardScript(1, 10299)
                .contains(RootFreezeGuard.thawPass(RootFreezeGuard.processDirs(10299))));

        Process proc = new ProcessBuilder("/bin/sh", "-c", onePass)
                .redirectErrorStream(true)
                .start();
        String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, proc.waitFor());
        assertTrue(output.contains("thaw pid_200"));
        assertTrue(output.contains("thaw pid_300"));
        assertFalse(output.contains("pid_100"));
        assertFalse(output.contains("pid_400"));
        assertEquals("0\n", new String(Files.readAllBytes(unfrozen.toPath()), StandardCharsets.UTF_8));
        assertEquals("0\n", new String(Files.readAllBytes(frozenNewline.toPath()), StandardCharsets.UTF_8));
        assertEquals("0\n", new String(Files.readAllBytes(frozenNoNewline.toPath()), StandardCharsets.UTF_8));
        assertEquals("", new String(Files.readAllBytes(empty.toPath()), StandardCharsets.UTF_8));
    }
}
