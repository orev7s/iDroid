// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import dev.idroid.panel.BackupAccess.Action;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** The installer worker owns one offline operation, independent of Settings recreation. */
final class BackupJob {
    enum Result { DONE, FAILED, CANCELLED, NO_SPACE, PENDING_SHARE, SAVED, HARD_LINK, LIMIT, EXPORT_FAILED, CREATE_FAILED, OUTPUT_FAILED, EDITORS_OPEN, EDITOR_CHECK_FAILED }
    static volatile BackupJob current;
    final Action action;
    volatile Result result;
    volatile long bytes;
    volatile boolean finishing;
    private volatile boolean cancelled;
    private volatile Process child;
    private Result failure = Result.FAILED;
    private volatile Closeable document;
    private final CancellationSignal signal = new CancellationSignal();

    private BackupJob(Action action) { this.action = action; }

    static Action activeAction() {
        BackupJob job = current;
        return job != null && job.result == null ? job.action : null;
    }

    static boolean busy() { return activeAction() != null; }

    static File folder(Context c) { return new File(c.getFilesDir(), "iphone-backup"); }
    static File saved(Context c) { return new File(folder(c), "saved"); }

    // Main thread, like the start of DownloadService.
    static boolean start(Context c, Action action, Uri uri, byte[] password) {
        if (busy() || DownloadService.running() || Installer.busy()
                || Device.current(c) != Device.PHONE || !Device.PHONE.installed(c)
                || !BackupAccess.phone.beginBackup()) {
            Arrays.fill(password, (byte) 0);
            return false;
        }
        BackupJob job = new BackupJob(action);
        current = job;
        Context app = c.getApplicationContext();
        Installer.enqueue(() -> {
            Result outcome = Result.FAILED;
            try {
                outcome = job.run(app, uri, password);
            } catch (IOException | RuntimeException e) {
                // Neither the provider URI nor guest paths belong in shared logs.
                outcome = job.failure;
            } finally {
                Arrays.fill(password, (byte) 0);
                BackupAccess.phone.endBackup();
                job.result = job.cancelled ? Result.CANCELLED : outcome;
            }
        });
        return true;
    }

    synchronized void cancel() {
        if (finishing || result != null || cancelled) return;
        cancelled = true;
        new Thread(() -> {
            signal.cancel();
            Process p = child;
            if (p != null) p.destroyForcibly();
            Closeable file = document;
            if (file != null) try { file.close(); } catch (IOException ignored) { }
        }, "cancel backup").start();
    }

    private synchronized void commit() throws IOException {
        if (cancelled) throw new IOException();
        finishing = true;
    }

    private Result run(Context c, Uri uri, byte[] password) throws IOException {
        File base = folder(c), incoming = new File(base, "incoming"), saved = saved(c);
        if (cancelled || Device.current(c) != Device.PHONE || !Device.PHONE.installed(c))
            return Result.FAILED;
        // No claimShare can race this check: shares and the entire backup run on
        // the same installer worker. Do not power down the guest needed to finish it.
        if ((action == Action.RESTORE || action == Action.SWAP)
                && new InstallJobs(c.getFilesDir()).hasPendingShares()) return Result.PENDING_SHARE;
        if (action == Action.DISCARD) {
            commit();
            // Never offer a partially deleted tree for exchange.
            if (!FirmwareInstall.deleteTree(incoming) || !saved.renameTo(incoming)) return Result.FAILED;
            return FirmwareInstall.deleteTree(incoming) ? Result.DONE : Result.FAILED;
        }
        if (!action.leavesGuestRunning()) {
            AndroidFolder.stop(Device.PHONE);
            Kernel.offline(c);
            GuestFiles.cancelAppCryptexBackfill(new File(c.getFilesDir(), "root"));
            // Start() has closed admissions, and the guest can no longer open a file.
            // Confirm all older raw editor file descriptions have actually closed.
            Result idle = checkEditors(c);
            if (idle != Result.DONE) return idle;
            failure = Result.FAILED;
        }
        if (action == Action.SWAP) {
            commit();
            return exchange(c);
        }
        if (uri == null || !"content".equals(uri.getScheme()) || IosFiles.AUTHORITY.equals(uri.getAuthority()))
            return Result.FAILED;
        boolean exporting = action == Action.EXPORT;
        ProcessBuilder command = worker(c, exporting ? "export" : action == Action.VERIFY ? "verify" : "stage");
        command.command().addAll(Arrays.asList("-archive", "-"));
        if (!exporting) {
            long limit = 1L << 40;
            if (action == Action.RESTORE) {
                if (saved.exists() || !FirmwareInstall.deleteTree(incoming) || !incoming.mkdirs())
                    return Result.FAILED;
                limit = incoming.getUsableSpace() - (256L << 20);
                if (limit <= 0) return Result.NO_SPACE;
                command.command().addAll(Arrays.asList("-parent", incoming.getPath()));
            }
            command.command().addAll(Arrays.asList("-max-bytes", Long.toString(limit)));
        }
        try {
            transfer(c, command, uri, password, exporting);
            commit();
            if (action != Action.RESTORE) return Result.DONE;
            File[] stages = incoming.listFiles();
            if (stages == null || stages.length != 1 || saved.exists()) return Result.FAILED;
            prepareVolumes(c, stages[0], true);
            if (!stages[0].renameTo(saved)) return Result.FAILED;
            return exchange(c);
        } finally {
            if (action == Action.RESTORE) FirmwareInstall.deleteTree(incoming);
        }
    }

    private Result checkEditors(Context c) throws IOException {
        if (cancelled) return Result.CANCELLED;
        ProcessBuilder check = worker(c, "check-idle");
        if (action == Action.SWAP) check.command().add("-include-saved");
        check.redirectOutput(new File("/dev/null"));
        failure = Result.EDITOR_CHECK_FAILED;
        Process p = child = check.start();
        try {
            if (cancelled) return Result.CANCELLED;
            switch (BackupInput.waitFor(p)) {
                case 0: return Result.DONE;
                case 22: return Result.EDITORS_OPEN;
                default: return Result.EDITOR_CHECK_FAILED;
            }
        } finally {
            if (p.isAlive()) { p.destroyForcibly(); BackupInput.waitFor(p); }
            child = null;
        }
    }

    private static ProcessBuilder worker(Context c, String action) {
        ProcessBuilder b = new ProcessBuilder(c.getApplicationInfo().nativeLibraryDir + "/libfwprep.so",
                "backup", action, "-root", new File(c.getFilesDir(), "root").getPath());
        b.environment().put("FWPREP_PARENT", Integer.toString(android.os.Process.myPid()));
        b.redirectError(new File("/dev/null"));
        return b;
    }

    private static long inode(File dir) throws IOException {
        try {
            android.system.StructStat st = android.system.Os.lstat(dir.getPath());
            if (!android.system.OsConstants.S_ISDIR(st.st_mode)) throw new IOException("Not a Data directory");
            return st.st_ino;
        } catch (android.system.ErrnoException e) {
            throw new IOException(e);
        }
    }

    private static long activeInode(Context c) throws IOException {
        return inode(new File(c.getFilesDir(), "root/private/var"));
    }

    static String documentSuffix(Context c) throws IOException {
        return BackupVolumes.suffix(folder(c), activeInode(c));
    }

    private static void prepareVolumes(Context c, File stage, boolean fresh) throws IOException {
        BackupVolumes.prepare(folder(c), activeInode(c), inode(new File(stage, "data")), fresh);
    }

    private Result exchange(Context c) throws IOException {
        prepareVolumes(c, saved(c), false);
        Process p = worker(c, "exchange").start();
        if (BackupInput.waitFor(p) != 0) return Result.SAVED;
        SendToAndroid.dataExchanged();
        IosFiles.rootsChanged(c);
        return Result.DONE;
    }

    private void transfer(Context c, ProcessBuilder command, Uri uri, byte[] password, boolean exporting)
            throws IOException {
        ContentResolver resolver = c.getContentResolver();
        if (exporting) {
            failure = Result.CREATE_FAILED;
            if (cancelled || !DocumentsContract.isTreeUri(uri)) throw new IOException();
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri));
            // Only open a newly created child, never a document chosen for replacement.
            uri = DocumentsContract.createDocument(resolver, parent, "application/octet-stream",
                    "iPhone-" + System.currentTimeMillis() + ".age");
            if (uri == null || uri.equals(parent)) throw new IOException();
            failure = Result.OUTPUT_FAILED;
        }
        ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, exporting ? "w" : "r", signal);
        if (fd == null) throw new IOException();
        try (ParcelFileDescriptor opened = fd) {
            document = fd;
            if (cancelled) throw new IOException();
            if (exporting) failure = Result.EXPORT_FAILED;
            Process p = child = command.start();
            try (InputStream stdout = p.getInputStream(); OutputStream stdin = p.getOutputStream()) {
                if (cancelled) throw new IOException();
                stdin.write(password);
                stdin.write('\n');
                Arrays.fill(password, (byte) 0);
                int status;
                if (exporting) {
                    stdin.close();
                    failure = Result.OUTPUT_FAILED;
                    try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                        copy(stdout, out);
                    }
                    status = BackupInput.waitFor(p);
                } else {
                    try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                        status = BackupInput.send(in, p, () -> cancelled, n -> bytes += n);
                    }
                }
                if (status != 0) {
                    if (status == 20) failure = Result.LIMIT;
                    else if (status == 21) failure = Result.HARD_LINK;
                    else if (exporting) failure = Result.EXPORT_FAILED;
                    throw new IOException();
                }
            } finally {
                if (p.isAlive()) { p.destroyForcibly(); BackupInput.waitFor(p); }
                child = null;
            }
        } finally {
            document = null;
        }
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[128 * 1024];
        int n;
        while (!cancelled && (n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
            bytes += n;
        }
        if (cancelled) throw new IOException();
    }
}
