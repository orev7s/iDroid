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

    public static void main(String[] args) {
        check("ordinary boot and reconnect are allowed", BackupAccess.Action.permitsBoot(null, false)
                && BackupAccess.Action.permitsBoot(null, true));
        for (BackupAccess.Action action : BackupAccess.Action.values()) {
            check(action + " cannot start a guest", !BackupAccess.Action.permitsBoot(action, false));
            check(action + " reconnect policy", BackupAccess.Action.permitsBoot(action, true)
                    == (action == BackupAccess.Action.VERIFY || action == BackupAccess.Action.DISCARD));
        }

        BackupAccess access = new BackupAccess();
        check("backup starts when idle", access.beginBackup());
        check("second backup rejected", !access.beginBackup());
        check("writes rejected during backup", access.write() == null);
        access.endBackup();
        check("backup can start again", access.beginBackup());
        access.endBackup();

        BackupAccess.Writer first = access.write();
        BackupAccess.Writer second = access.write();
        check("write admitted when idle", first != null && second != null);
        check("backup waits for open writers", !access.beginBackup());
        first.close();
        first.close();  // a late close must not release the second writer
        check("double close does not unblock backup", !access.beginBackup());
        second.close();
        check("backup starts after last writer closes", access.beginBackup());
        access.endBackup();

        if (failed != 0) {
            System.err.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("BackupAccessTest passed");
    }
}
