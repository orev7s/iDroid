// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.nio.file.Files;
import java.nio.file.Path;

public final class PackageRebootTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("package-reboot");
        Path marker = dir.resolve(PackageReboot.NAME);
        try {
            BackupAccess access = new BackupAccess();
            for (BackupAccess.Action action : new BackupAccess.Action[]{
                    BackupAccess.Action.VERIFY, BackupAccess.Action.DISCARD}) {
                check(access.beginBackup(action));
                Files.createFile(marker);
                PackageReboot old = PackageReboot.pending(dir.toFile(), 1);
                PackageReboot replacement = PackageReboot.pending(dir.toFile(), 2);
                check(old != null && replacement != null && Files.exists(marker));
                access.endBackup();
                try (BackupAccess.Writer writer = access.awaitReboot()) {
                    check(writer != null && !old.claim(2) && Files.exists(marker));
                    check(replacement.claim(2) && !Files.exists(marker));
                    check(!replacement.claim(2) && !old.claim(2));
                }
                // A fresh boot forgets the previous request. A delayed worker
                // cannot delete the replacement guest's new marker.
                Files.createFile(marker);
                check(!replacement.claim(3) && Files.exists(marker));
                Files.delete(marker);
                check(PackageReboot.pending(dir.toFile(), 3) == null);
            }
        } finally {
            Files.deleteIfExists(marker);
            Files.delete(dir);
        }
        System.out.println("PackageRebootTest passed");
    }
}
