// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Process-local gate. Binder calls and close callbacks can run on different threads.
 * A callback tracks its ParcelFileDescriptor, not independent duplicates of the fd.
 *
 * A backup checks firmware and installer activity and takes admission on the main
 * thread before enqueueing work. Use the same installer queue as Installer.between
 * so a pending IPA cannot change hands during a switch. Release in a finally block
 * after all worker I/O ends. Firmware publication takes its own exclusive admission.
 */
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
        notifyAll();
    }

    synchronized Writer write() {
        if (busy()) return null;
        writers++;
        return new Writer();
    }

    synchronized Writer writeIfCurrent(long expected) {
        return generation == expected ? write() : null;
    }

    // Called only by the package reboot worker, without holding Kernel's lock.
    // Recheck the boot generation in Kernel after acquiring the reservation.
    synchronized Writer awaitReboot() throws InterruptedException {
        while (active != null && active.leavesGuestRunning()) wait();
        return write();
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
