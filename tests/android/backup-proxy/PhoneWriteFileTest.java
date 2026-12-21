// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A standalone instrumentation fixture; no installed iPhone or access to any user files. */
public final class PhoneWriteFileTest extends Instrumentation {
    @Override public void onCreate(Bundle options) {
        super.onCreate(options);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        int status = Activity.RESULT_CANCELED;
        File temp = null;
        try {
            temp = File.createTempFile("editor", ".txt", getTargetContext().getCacheDir());
            Files.write(temp.toPath(), new byte[]{8, 7, 6, 5});
            // Failed proxy setup is an unsuccessful open, not a completed save.
            java.io.IOException expected = new java.io.IOException("proxy unavailable");
            try {
                PhoneWriteFile.open((mode, cb, handler) -> { throw expected; }, temp,
                        ParcelFileDescriptor.parseMode("rwt"), () -> { throw new AssertionError("false save"); });
                throw new AssertionError("failed proxy accepted");
            } catch (java.io.IOException failure) {
                if (failure != expected) throw failure;
            }
            if (!Arrays.equals(Files.readAllBytes(temp.toPath()), new byte[]{8, 7, 6, 5}))
                throw new AssertionError("failed proxy truncated the original");
            BackupAccess access = new BackupAccess();
            CountDownLatch released = new CountDownLatch(1);
            BackupAccess.Writer writer = access.write();
            try (ParcelFileDescriptor editor = PhoneWriteFile.open(getTargetContext(), temp,
                    ParcelFileDescriptor.parseMode("rwt"), () -> { writer.close(); released.countDown(); });
                 ParcelFileDescriptor copy = ParcelFileDescriptor.dup(editor.getFileDescriptor())) {
                editor.close(); // another reference is still editing this same open file
                byte[] patch = {9, 2}, actual = new byte[2];
                if (Os.pwrite(copy.getFileDescriptor(), patch, 0, 2, 0) != 2
                        || Os.pread(copy.getFileDescriptor(), actual, 0, 2, 0) != 2
                        || !Arrays.equals(patch, actual)) throw new AssertionError("positioned I/O");
                Os.fsync(copy.getFileDescriptor());
                if (access.beginBackup()) throw new AssertionError("released before editor finished");
            }
            if (!released.await(5, TimeUnit.SECONDS) || !access.beginBackup())
                throw new AssertionError("final close did not release writer");
            access.endBackup();
            if (!Arrays.equals(Files.readAllBytes(temp.toPath()), new byte[]{9, 2}))
                throw new AssertionError("truncation or persisted data");
            CountDownLatch appended = new CountDownLatch(1);
            try (ParcelFileDescriptor append = PhoneWriteFile.open(getTargetContext(), temp,
                    ParcelFileDescriptor.parseMode("wa"), appended::countDown)) {
                Os.write(append.getFileDescriptor(), new byte[]{3}, 0, 1);
            }
            if (!appended.await(5, TimeUnit.SECONDS)
                    || !Arrays.equals(Files.readAllBytes(temp.toPath()), new byte[]{9, 2, 3}))
                throw new AssertionError("append");
            report.putString("stream", "PhoneWriteFileTest passed\n");
            status = Activity.RESULT_OK;
        } catch (Throwable e) {
            report.putString("stream", e.toString() + "\n");
        } finally {
            if (temp != null) temp.delete();
            finish(status, report);
        }
    }
}
