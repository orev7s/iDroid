// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** A provider opens on a binder thread but learns of the final close on a callback thread.
 * Count admissions instead of holding a thread-owned lock across a descriptor. */
final class BackupAccess {
    enum Action {
        EXPORT, VERIFY, RESTORE, SWAP, DISCARD;

        boolean leavesGuestRunning() { return this == VERIFY || this == DISCARD; }

        // No operation may start a fresh guest. Verify and discard touch no active guest data.
        static boolean permitsBoot(Action active, boolean guestRunning) {
            return active == null || (guestRunning && active.leavesGuestRunning());
        }
    }

    static final BackupAccess phone = new BackupAccess();
    private boolean offline;
    private int writers;

    synchronized boolean beginBackup() {
        if (offline || writers != 0) return false;
        offline = true;
        return true;
    }

    synchronized void endBackup() { offline = false; }

    synchronized Writer write() {
        if (offline) return null;
        writers++;
        return new Writer();
    }

    final class Writer implements AutoCloseable {
        private boolean closed;

        @Override public void close() {
            synchronized (BackupAccess.this) {
                if (!closed) writers--;
                closed = true;
            }
        }
    }
}
