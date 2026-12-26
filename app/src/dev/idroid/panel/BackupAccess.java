// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Process-local gate. Binder calls and close callbacks can run on different threads.
 * A callback tracks its ParcelFileDescriptor, not independent duplicates of the fd. */
final class BackupAccess {
    enum Action {
        EXPORT, VERIFY, RESTORE, SWAP, DISCARD, INSTALL;

        boolean leavesGuestRunning() { return this == VERIFY || this == DISCARD; }

        // No operation may start a fresh guest. Verify and discard touch no active guest data.
        static boolean permitsBoot(Action active, boolean guestRunning) {
            return active == null || (guestRunning && active.leavesGuestRunning());
        }
    }

    static final BackupAccess phone = new BackupAccess();
    private Action active;
    private long generation;
    private int writers;

    synchronized Action activeAction() { return active; }
    synchronized boolean busy() { return active != null; }

    synchronized boolean beginBackup(Action action) {
        if (action == null || busy() || writers != 0) return false;
        active = action;
        return true;
    }

    // The paths stay the same after a swap, but observers and cached file
    // sizes refer to the old inodes. Invalidate before admitting another scan,
    // even if the worker exited without reporting the outcome of an exchange.
    synchronized long generation() { return generation; }

    synchronized void dataChanged() { generation++; }

    synchronized void endBackup() {
        if (active == Action.RESTORE || active == Action.SWAP || active == Action.INSTALL) dataChanged();
        active = null;
    }

    synchronized Writer write() {
        if (busy()) return null;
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
