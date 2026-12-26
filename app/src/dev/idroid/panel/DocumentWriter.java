// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.IOException;

/** Preserve native seek, append and truncate on the descriptor Android gives an editor.
 * The parcel's close signal can arrive before a duplicate or detached fd closes. */
final class DocumentWriter implements Runnable {
    private static native boolean tryLock(int fd, boolean exclusive);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable finished;
    private ParcelFileDescriptor probe;
    private volatile boolean armed;

    private DocumentWriter(Runnable finished) { this.finished = finished; }

    static ParcelFileDescriptor open(File file, int mode, Runnable finished) throws IOException {
        DocumentWriter watch = new DocumentWriter(finished);
        // Even a truncating open must preserve the old contents if setup fails.
        ParcelFileDescriptor out = ParcelFileDescriptor.open(file,
                mode & ~ParcelFileDescriptor.MODE_TRUNCATE, watch.main, error -> {
                    if (watch.armed) watch.run();
                });
        try {
            System.loadLibrary("idroidpanel");
            // Share the lock with other writers. An independent open, not dup(),
            // pins the same inode across renames without keeping the lock alive.
            if (!tryLock(out.getFd(), false)) throw new IOException("Document is locked");
            watch.probe = ParcelFileDescriptor.open(new File("/proc/self/fd/" + out.getFd()),
                    ParcelFileDescriptor.MODE_WRITE_ONLY);
            if ((mode & ParcelFileDescriptor.MODE_TRUNCATE) != 0)
                Os.ftruncate(out.getFileDescriptor(), 0);
            watch.armed = true;
            return out;
        } catch (ErrnoException | LinkageError e) {
            throw new IOException("Cannot monitor document writer", e);
        } finally {
            if (!watch.armed) {
                try { out.close(); }
                finally { if (watch.probe != null) watch.probe.close(); }
            }
        }
    }

    @Override public void run() {
        // Normally the first attempt succeeds. Only a still-open duplicate
        // or another holder of this inode's advisory lock needs a retry.
        if (!tryLock(probe.getFd(), true)) {
            main.postDelayed(this, 200);
            return;
        }
        try { probe.close(); } catch (IOException ignored) { }
        finished.run();
    }
}
