// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayDeque;

/**
 * Resolves symlinks without relying on File.getCanonicalPath(), whose Unix implementation
 * caches canonical paths per process. A path that was canonicalized while it was a symlink
 * to another directory keeps returning that stale target after the link is replaced by a
 * real directory, which breaks containment checks on long-lived app processes.
 */
final class RealPath {
    private RealPath() { }

    static String canonical(File file) throws IOException {
        Path path = file.toPath();
        try {
            return path.toRealPath().toString();
        } catch (NoSuchFileException notYet) {
            // Resolve the closest existing ancestor and reattach the missing suffix.
        }
        Path existing = path.toAbsolutePath();
        ArrayDeque<Path> tail = new ArrayDeque<>();
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            Path name = existing.getFileName();
            if (name != null) tail.addFirst(name);
            existing = existing.getParent();
        }
        if (existing == null) return path.toAbsolutePath().normalize().toString();
        Path resolved;
        try {
            resolved = existing.toRealPath();
        } catch (IOException dangling) {
            // A dangling symlink has no real path. File.getCanonicalPath still resolves the
            // link target textually, which is enough for containment checks.
            String base = existing.toFile().getCanonicalPath();
            resolved = existing.getFileSystem().getPath(base);
        }
        for (Path name : tail) resolved = resolved.resolve(name);
        return resolved.normalize().toString();
    }
}
