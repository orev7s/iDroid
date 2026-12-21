# Testing iPhone backup and restore

Use a disposable iPhone installation. Save your work and keep an independent copy of anything important. The archive covers the guest’s `private/var`, including its installation identity. It excludes firmware, Android settings and files in external shared folders. Keychain items tied to the original iDroid installation cannot be recovered from this archive alone on a fresh installation. Rolling back on the same installation does not replace that installation-specific state, but recovery of individual items is untested. A file round trip alone does not establish bootability.

## Android test on a matching build

Use a separate test phone or Android user profile for an APK signed with a different key. **Do not uninstall your existing app to install a test APK.** Android can erase the only copy of your guest data when you uninstall.

1. Prepare and boot an iPhone. Create a test document, save a photo, change a preference and install a disposable app. Record the phone model, Android version, iDroid commit and iOS build.
2. Open **Settings → Device → Backup and restore**. Choose **Create backup**, select a writable folder outside iDroid (a subfolder of Downloads works when Android blocks the Downloads root) and enter a unique passphrase twice. This shuts down the guest. Keep Settings open until completion. Record the archive size and time. Each export creates a new timestamped file in the chosen folder. To check that an older backup is safe, keep the first verified archive, cancel a second export in the same folder and verify the first again. Discard only the incomplete new file, if one was created.
3. Choose **Verify backup**. A wrong passphrase or a truncated copy must fail. The original archive with the correct passphrase should pass. Verification checks archive integrity and build compatibility. It does not test the destination filesystem, available space or bootability.
4. Boot again, edit the document and save it. Close any Android file managers using the guest. Cancel a restore during the transfer and confirm the edit survives. Then restore the trusted original. Allow space for both copies and extra filesystem overhead. Only a completed stage can be exchanged with the active volume.
5. Boot twice. Check the original document, photo, preference and installed app. Record any login or Keychain failures. Choose **Switch data** and check the edited document again. The switch is reversible. Both directories stay on the device until you delete one.
6. Only after confirming the active copy, try **Delete saved data**. This deletes the inactive copy. Deleting the iPhone system itself removes both local copies. Keep the encrypted archive outside the app.
7. For a reinstall test, use another disposable instance with the same iOS build, prepare the firmware and boot once to establish a valid installation identity. Restore the archive and repeat the boot and content checks. Keep the original instance intact.

Android Files document links belong to the Data copy where they were granted. A link is unavailable while another copy is active; switching back makes it usable again. Select a document in the restored copy to share that copy.

The app queues work with the installer. Restore and switch require a filesystem supporting atomic directory exchange. An interrupted exchange leaves both directories in place. If Settings shows saved data after an interruption, inspect the active guest before switching or deleting anything. Staging uses a separate incoming directory that the next restore clears. Never import someone else’s archive.

## Host exercise

The host export, verify and stage commands never activate a restored volume. Use a disposable guest on a private Linux filesystem with user extended attributes. Shut down the guest and keep all boot, installation and preparation jobs stopped until the command exits. The CLI has no interlock with Android. Do not select an untrusted guest root or use bind mounts in it.

Build with `scripts/build-fwprep.sh host`. In Bash, point `guest` at a prepared root containing `System/Library/CoreServices/SystemVersion.plist` and `private/var`. Keep the output directory outside that root. The following example permits up to 32 GiB of logical file content. Allow additional space for filesystem overhead, metadata and the encrypted archive. Sparse files expand to their logical size.

```bash
guest=/path/to/offline/root
work=$(mktemp -d)
budget=34359738368
read -r -s -p 'Backup passphrase: ' password
printf '\n'
run_backup() {
    printf '%s\n' "$password" | build/host/fwprep backup "$@" \
        -root "$guest" -archive "$work/iphone.age"
}
run_backup export &&
    run_backup verify -max-bytes "$budget" &&
    run_backup stage -parent "$work" -max-bytes "$budget"
unset password
```

Export creates a new file exclusively. Verification reads the entire stream and checks the firmware build, paths, entry types and byte budget. Stage repeats those checks and prints the new private directory on success. Its `data/` child contains **decrypted** personal files. Protect it and remove it after testing. The Android worker separately invokes an offline exchange for activation. A normal error removes partial output. A killed process or power loss can leave an incomplete archive or staging directory, so never use leftover files as a recovery source.

## Format and limits

The age passphrase recipient encrypts a streaming PAX tar. Its first entry, `idroid-data-v1`, holds the firmware build. Entries under `data` include regular files, directories, hard links and guest symbolic links. Absolute guest links are preserved as text. Never follow them on the host. An archive made on a host that supports hard links can verify on a device that forbids creating them. Restore then stops before switching data rather than silently replacing the links with independent files. The walker skips Unix sockets and named pipes (including the installer and clipboard wakeups) and fails on unsupported special files. Guest metadata is carried in Linux `user.*` attributes on files and directories. Host UID and GID are not restored. Directory owner access is retained. The reader limits total entries to one million and cumulative member names to 128 MiB.

Use a strong, unique passphrase. The CLI reads one line from standard input. It never accepts a passphrase argument. There is no recovery for a lost passphrase. Only restore archives from a trusted source. The build identifier is a compatibility check, not proof of origin.
