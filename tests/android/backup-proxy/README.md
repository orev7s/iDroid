Build a standalone test APK from this manifest, `PhoneWriteFileTest.java`, and
the app's `PhoneWriteFile.java` and `BackupAccess.java`. No firmware, storage
permission or running iDroid install is needed. On an API 26+ Android system:

```sh
adb install -r backup-proxy-test.apk
adb shell am instrument -w dev.idroid.backupproxytest/dev.idroid.panel.PhoneWriteFileTest
```

Expect `PhoneWriteFileTest passed`. This tests Android's real proxy callbacks,
file contents and writer admission, then checks that a real read/write editor
can shrink its file and prevents the offline worker's Linux read lease until the
last reference closes. A lease error on the idle file means this Android build
or filesystem does not support the backup writer check. It does not test restoring or booting a guest.
