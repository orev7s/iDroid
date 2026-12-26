// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.function.Predicate;

/** Unpublished work can be removed independently of the two usable Data trees. */
final class BackupStorage {
    final File base, incoming, saved;

    BackupStorage(File base) {
        this.base = base;
        incoming = new File(base, "incoming");
        saved = new File(base, "saved");
    }

    boolean unfinished() {
        return Files.exists(incoming.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    // Called only on the installer queue under DISCARD admission. A retry never
    // promotes itself to a new discard, even if saved appeared since the tap.
    boolean cleanup(Predicate<File> remove) {
        return Files.isDirectory(base.toPath(), LinkOption.NOFOLLOW_LINKS)
                && remove.test(incoming) && Files.notExists(incoming.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    boolean discard(Predicate<File> remove) {
        // A crash after the rename leaves a retryable directory, never a partial
        // tree that could be offered to the user for exchange.
        return cleanup(remove) && saved.renameTo(incoming) && cleanup(remove);
    }
}
