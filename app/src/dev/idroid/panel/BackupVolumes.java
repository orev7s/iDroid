// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;

/** Host-only document namespaces for the two Data directories exchanged on the same filesystem.
 * An inode identifies the two live directories, never a permanent grant: a fresh stage always
 * receives a new namespace, even when the filesystem reuses a discarded directory's inode. */
final class BackupVolumes {
    private static final String LEGACY = "-";

    private static File record(File folder) { return new File(folder, "document-volumes"); }

    private static String namespace(File record, long inode) throws IOException {
        List<String> rows = Files.readAllLines(record.toPath(), StandardCharsets.US_ASCII);
        if (rows.size() == 2) for (String row : rows) {
            int sep = row.indexOf(' ');
            if (sep < 0 || !row.substring(0, sep).equals(Long.toString(inode))) continue;
            String id = row.substring(sep + 1);
            if (id.equals(LEGACY) || id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return id;
        }
        throw new IOException("Unknown iPhone document volume");
    }

    static String suffix(File folder, long active) throws IOException {
        File record = record(folder);
        if (Files.notExists(record.toPath(), LinkOption.NOFOLLOW_LINKS)) return "";
        String id = namespace(record, active);
        return LEGACY.equals(id) ? "" : "@" + id;
    }

    // Publish both identities before either directory can become active. A crash on
    // either side of the atomic exchange does not require a separate commit or an undo.
    static void prepare(File folder, long active, long incoming, boolean fresh) throws IOException {
        if (active == incoming) throw new IOException("Identical iPhone document volumes");
        File record = record(folder);
        boolean first = Files.notExists(record.toPath(), LinkOption.NOFOLLOW_LINKS);
        String current = first ? LEGACY : namespace(record, active);
        if (!first && !fresh) {
            namespace(record, incoming); // both sides of an earlier exchange remain known
            return;
        }
        File tmp = new File(folder, "document-volumes.new");
        String pair = active + " " + current + "\n" + incoming + " " + UUID.randomUUID() + "\n";
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(pair.getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
        Files.move(tmp.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel dir = FileChannel.open(folder.toPath(), StandardOpenOption.READ)) { dir.force(true); }
    }

    private BackupVolumes() { }
}
