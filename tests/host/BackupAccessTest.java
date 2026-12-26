// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

public final class BackupAccessTest {
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) {
            System.err.println("FAIL: " + name);
            failed++;
        }
    }

    public static void main(String[] args) throws Exception {
        check("ordinary boot and reconnect are allowed", BackupAccess.Action.permitsBoot(null, false)
                && BackupAccess.Action.permitsBoot(null, true));
        for (BackupAccess.Action action : BackupAccess.Action.values()) {
            check(action + " cannot start a guest", !BackupAccess.Action.permitsBoot(action, false));
            check(action + " reconnect policy", BackupAccess.Action.permitsBoot(action, true)
                    == (action == BackupAccess.Action.VERIFY || action == BackupAccess.Action.DISCARD));
        }

        BackupAccess access = new BackupAccess();
        long generation = access.generation();
        for (BackupAccess.Action action : BackupAccess.Action.values()) {
            check("begin " + action, access.beginBackup(action));
            check("publish " + action, access.busy() && access.activeAction() == action);
            check("exclude writes", access.write() == null);
            check("reject overlap", !access.beginBackup(BackupAccess.Action.EXPORT));
            check("keep active action", access.activeAction() == action);
            access.endBackup();
            if (action == BackupAccess.Action.RESTORE || action == BackupAccess.Action.SWAP
                    || action == BackupAccess.Action.INSTALL) generation++;
            check("volume generation after " + action, access.generation() == generation);
            check("idle", !access.busy() && access.activeAction() == null);
        }
        check("backup starts when idle", access.beginBackup(BackupAccess.Action.EXPORT));
        check("second backup rejected", !access.beginBackup(BackupAccess.Action.EXPORT));
        check("writes rejected during backup", access.write() == null);
        access.endBackup();
        check("backup can start again", access.beginBackup(BackupAccess.Action.EXPORT));
        access.endBackup();

        BackupAccess.Writer first = access.write();
        BackupAccess.Writer second = access.write();
        check("write admitted when idle", first != null && second != null);
        check("backup waits for open writers", !access.beginBackup(BackupAccess.Action.EXPORT));
        first.close();
        first.close();  // a late close must not release the second writer
        check("double close does not unblock backup", !access.beginBackup(BackupAccess.Action.EXPORT));
        Thread callback = new Thread(second::close);
        callback.start();
        callback.join();
        check("backup starts after last writer closes", access.beginBackup(BackupAccess.Action.EXPORT));
        access.endBackup();

        try (BackupAccess.Writer opening = access.write()) {
            check("idle path lookup was admitted", opening != null);
            check("path resolution excludes backup", !access.beginBackup(BackupAccess.Action.EXPORT));
            throw new java.io.IOException("failed open");
        } catch (java.io.IOException expected) {
            check("failed open releases admission", access.beginBackup(BackupAccess.Action.EXPORT));
            access.endBackup();
        }

        long beforeDelete = access.generation();
        access.dataChanged();
        check("system deletion retires observers", access.generation() == beforeDelete + 1);
        // Model the main thread reserving a device switch or clipboard write
        // before the task is dispatched to a worker.
        BackupAccess.Writer queued = access.write();
        check("queued work excludes restore", !access.beginBackup(BackupAccess.Action.RESTORE));
        Thread finish = new Thread(queued::close);
        finish.start();
        finish.join();
        check("worker completion admits restore", access.beginBackup(BackupAccess.Action.RESTORE));
        check("no new firmware or sharing work", access.write() == null);
        access.endBackup();
        check("restore retires observers before a scan", access.generation() == beforeDelete + 2);

        long reply = access.generation();
        try (BackupAccess.Writer current = access.writeIfCurrent(reply)) {
            check("same-copy reply delivered", current != null);
            check("delivery holds the copy", !access.beginBackup(BackupAccess.Action.SWAP));
        }
        check("switch before focus returns", access.beginBackup(BackupAccess.Action.SWAP));
        check("no delivery during exchange", access.writeIfCurrent(reply) == null);
        check("offline work rejects reboot", access.awaitReboot() == null);
        access.endBackup();
        check("no old reply after exchange", access.writeIfCurrent(reply) == null);

        for (BackupAccess.Action action : new BackupAccess.Action[]{
                BackupAccess.Action.VERIFY, BackupAccess.Action.DISCARD}) {
            check("start " + action, access.beginBackup(action));
            java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.FutureTask<BackupAccess.Writer> reboot = new java.util.concurrent.FutureTask<>(() -> {
                synchronized (access) {
                    entered.countDown();
                    return access.awaitReboot();
                }
            });
            Thread worker = new Thread(reboot);
            worker.setDaemon(true);
            worker.start();
            entered.await();
            synchronized (access) {
                check("delay reboot during " + action, !reboot.isDone());
                access.endBackup();
            }
            try (BackupAccess.Writer permit = reboot.get(5, java.util.concurrent.TimeUnit.SECONDS)) {
                check("resume package reboot after " + action, permit != null);
                check("reboot reserved before wakeup", !access.beginBackup(BackupAccess.Action.SWAP));
            }
        }

        if (failed != 0) {
            System.err.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("BackupAccessTest passed");
    }
}
