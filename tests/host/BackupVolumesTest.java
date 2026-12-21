// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class BackupVolumesTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void unknown(File folder, long inode) throws IOException {
        try { BackupVolumes.suffix(folder, inode); }
        catch (IOException expected) { return; }
        throw new AssertionError("unexpected known volume: " + inode);
    }

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("document-volumes");
        File record = home.toFile();
        Path a = Files.createDirectory(home.resolve("original"));
        Path b = Files.createDirectory(home.resolve("restored"));
        long original = (long) Files.getAttribute(a, "unix:ino");
        long incoming = (long) Files.getAttribute(b, "unix:ino");
        try {
            check(BackupVolumes.suffix(record, original).isEmpty(), "existing document IDs before restore");
            BackupVolumes.prepare(record, original, incoming, true);
            check(BackupVolumes.suffix(record, original).isEmpty(), "crash before exchange keeps original IDs");
            String restored = BackupVolumes.suffix(record, incoming);
            check(!restored.isEmpty(), "same path in different copies gets different document IDs");
            BackupVolumes.prepare(record, incoming, original, false);
            check(BackupVolumes.suffix(record, original).isEmpty(), "rollback restores original grants");
            BackupVolumes.prepare(record, original, incoming, false);
            check(restored.equals(BackupVolumes.suffix(record, incoming)), "switch back restores imported grants");

            // A discarded inactive tree's inode may be reused for another import.
            BackupVolumes.prepare(record, incoming, original, true);
            String third = BackupVolumes.suffix(record, original);
            check(!third.isEmpty() && !third.equals(restored), "fresh tree cannot inherit discarded grants");
            check(restored.equals(BackupVolumes.suffix(record, incoming)), "fresh stage doesn't change active IDs");
            unknown(record, -1);
            Files.write(home.resolve("document-volumes"), new byte[]{42});
            unknown(record, incoming);
        } finally {
            Files.deleteIfExists(home.resolve("document-volumes"));
            Files.deleteIfExists(home.resolve("document-volumes.new"));
            Files.delete(a);
            Files.delete(b);
            Files.delete(home);
        }
        System.out.println("BackupVolumesTest passed");
    }
}
