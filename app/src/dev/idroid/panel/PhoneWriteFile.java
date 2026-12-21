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
import java.util.concurrent.atomic.AtomicBoolean;

/** Streaming writes use a proxy. Read/write editors need a real file for ftruncate. */
final class PhoneWriteFile extends ProxyFileDescriptorCallback {
    private static Handler handler;
    private final ParcelFileDescriptor backing;
    private final boolean append;
    private Runnable saved;  // armed only when open succeeds

    private static synchronized Handler callbacks() {
        if (handler == null) {
            HandlerThread thread = new HandlerThread("iPhone document I/O");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        return handler;
    }

    private PhoneWriteFile(ParcelFileDescriptor backing, boolean append) {
        this.backing = backing;
        this.append = append;
    }

    interface ProxyOpener {
        ParcelFileDescriptor open(int mode, ProxyFileDescriptorCallback callback, Handler handler) throws IOException;
    }

    static ParcelFileDescriptor open(Context c, File file, int mode, Runnable saved) throws IOException {
        if ((mode & ParcelFileDescriptor.MODE_READ_WRITE) == ParcelFileDescriptor.MODE_READ_WRITE)
            return openEditor(file, mode, saved);
        return open(c.getSystemService(StorageManager.class)::openProxyFileDescriptor, file, mode, saved);
    }

    private static ParcelFileDescriptor openEditor(File file, int mode, Runnable saved) throws IOException {
        // Android's proxy has no resize callback. The offline backup worker checks
        // for real writable opens; this listener still supplies the UI notification.
        AtomicBoolean ready = new AtomicBoolean();
        ParcelFileDescriptor editor = ParcelFileDescriptor.open(file,
                mode & ~ParcelFileDescriptor.MODE_TRUNCATE, callbacks(),
                error -> { if (ready.get()) saved.run(); });
        try {
            if (!OsConstants.S_ISREG(Os.fstat(editor.getFileDescriptor()).st_mode))
                throw new IOException("Not a regular document");
            if ((mode & ParcelFileDescriptor.MODE_TRUNCATE) != 0)
                Os.ftruncate(editor.getFileDescriptor(), 0);
            ready.set(true);
            return editor;
        } catch (ErrnoException | IOException e) {
            try { editor.close(); } catch (IOException close) { e.addSuppressed(close); }
            throw new IOException(e);
        }
    }

    static ParcelFileDescriptor open(ProxyOpener opener, File file, int mode, Runnable saved) throws IOException {
        // Do not discard the editor's original contents until a replacement descriptor exists.
        ParcelFileDescriptor raw = ParcelFileDescriptor.open(file, mode & ~ParcelFileDescriptor.MODE_TRUNCATE);
        PhoneWriteFile callback = new PhoneWriteFile(raw, (mode & ParcelFileDescriptor.MODE_APPEND) != 0);
        ParcelFileDescriptor proxy = null;
        try {
            proxy = opener.open(mode & ParcelFileDescriptor.MODE_READ_WRITE, callback, callbacks());
            synchronized (callback) {
                if (!raw.getFileDescriptor().valid()) throw new IOException("Proxy already released");
                if ((mode & ParcelFileDescriptor.MODE_TRUNCATE) != 0) {
                    try { Os.ftruncate(raw.getFileDescriptor(), 0); }
                    catch (ErrnoException e) { throw new IOException(e); }
                }
                callback.saved = saved;
            }
            return proxy;
        } catch (IOException | RuntimeException e) {
            // IosFiles rolls back its writer counts when open fails. A later proxy
            // release must not call saved() as well.
            if (proxy != null) try { proxy.close(); } catch (IOException close) { e.addSuppressed(close); }
            try { raw.close(); } catch (IOException close) { e.addSuppressed(close); }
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

    @Override public synchronized void onRelease() {
        try { backing.close(); }
        catch (IOException ignored) { }
        finally { if (saved != null) saved.run(); }
    }
}
