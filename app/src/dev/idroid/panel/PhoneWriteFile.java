// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;

/** The client receives a proxy, never the backing file: release belongs to the last
 * reference to the open file, not to a particular ParcelFileDescriptor wrapper. */
final class PhoneWriteFile extends ProxyFileDescriptorCallback {
    private static Handler handler;
    private final ParcelFileDescriptor backing;
    private final boolean append;
    private final Runnable saved;

    private static synchronized Handler callbacks() {
        if (handler == null) {
            HandlerThread thread = new HandlerThread("iPhone document I/O");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        return handler;
    }

    private PhoneWriteFile(ParcelFileDescriptor backing, boolean append, Runnable saved) {
        this.backing = backing;
        this.append = append;
        this.saved = saved;
    }

    static ParcelFileDescriptor open(Context c, File file, int mode, Runnable saved) throws IOException {
        ParcelFileDescriptor raw = ParcelFileDescriptor.open(file, mode);
        try {
            PhoneWriteFile callback = new PhoneWriteFile(raw, (mode & ParcelFileDescriptor.MODE_APPEND) != 0, saved);
            // Creation, truncation and append apply to the real file. Only the access
            // mode is needed to open the proxy, which supports positioned reads/writes.
            return c.getSystemService(StorageManager.class).openProxyFileDescriptor(
                    mode & ParcelFileDescriptor.MODE_READ_WRITE, callback, callbacks());
        } catch (IOException | RuntimeException e) {
            raw.close();
            throw e;
        }
    }

    @Override public long onGetSize() throws ErrnoException {
        return Os.fstat(backing.getFileDescriptor()).st_size;
    }

    @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
        int done = 0;
        try {
            while (done < size) {
                int n = Os.pread(backing.getFileDescriptor(), data, done, size - done, offset + done);
                if (n == 0) break;  // EOF
                done += n;
            }
            return done;
        } catch (InterruptedIOException e) {
            return interrupted("read", done, e);
        }
    }

    @Override public int onWrite(long offset, int size, byte[] data) throws ErrnoException {
        int done = 0;
        try {
            while (done < size) {
                int n = append ? Os.write(backing.getFileDescriptor(), data, done, size - done)
                        : Os.pwrite(backing.getFileDescriptor(), data, done, size - done, offset + done);
                if (n == 0) throw new ErrnoException("write", OsConstants.EIO);
                done += n;
            }
            return done;
        } catch (InterruptedIOException e) {
            return interrupted("write", done, e);
        }
    }

    private static int interrupted(String op, int done, InterruptedIOException e) throws ErrnoException {
        int n = done + e.bytesTransferred;
        if (n == 0) throw new ErrnoException(op, OsConstants.EINTR, e);
        return n;
    }

    @Override public void onFsync() throws ErrnoException {
        Os.fsync(backing.getFileDescriptor());
    }

    @Override public void onRelease() {
        try { backing.close(); }
        catch (IOException ignored) { }
        finally { saved.run(); }
    }
}
