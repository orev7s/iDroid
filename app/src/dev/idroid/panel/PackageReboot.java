// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.File;

/** A marker belongs to the guest. A panel merely observes it, possibly more than once. */
final class PackageReboot {
    static final String NAME = "reboot-request";
    private final File marker;
    private final int observer;

    private PackageReboot(File file, int generation) {
        marker = file;
        observer = generation;
    }

    static PackageReboot pending(File directory, int generation) {
        File marker = new File(directory, NAME);
        return marker.isFile() ? new PackageReboot(marker, generation) : null;
    }

    // Called with reboot admission and the boot lock. A stale worker must
    // leave the marker for the observer that reattached to the live guest.
    boolean claim(int current) {
        return observer == current && marker.delete();
    }
}
