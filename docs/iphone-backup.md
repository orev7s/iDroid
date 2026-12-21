# Testing offline iPhone Data backups

This experimental fwprep workflow copies a stopped guest's `private/var`, including its installation identity, into a passphrase-encrypted archive. It does not activate a restore or back up the rest of the firmware. Keep the original installation. A successful file round trip does not establish that the restored guest can boot or unlock its Keychain.

Use a disposable guest on a private Linux filesystem with user extended attributes. Shut down the guest and keep all boot, installation and preparation jobs stopped until the command exits. The CLI has no interlock with Android. Do not select an untrusted guest root or use bind mounts in it. The Android app does not expose these commands yet.

## Host exercise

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

Export creates a new file exclusively. Verification reads the entire stream and checks the firmware build, paths, entry types and byte budget. Stage repeats those checks and prints the new private directory on success. Its `data/` child contains **decrypted** personal files. Protect it and remove it after testing. No command replaces a live volume. A normal error removes partial output. A killed process or power loss can leave an incomplete archive or staging directory, so never use leftover files as a recovery source.

## Format and limits

The age passphrase recipient encrypts a streaming PAX tar. Its first entry, `idroid-data-v1`, holds the firmware build. Entries under `data` include regular files, directories, hard links and guest symbolic links. Absolute guest links are preserved as text. Never follow them on the host. The walker skips Unix sockets and fails on unsupported special files. Guest metadata is carried in Linux `user.*` attributes on files and directories. Host UID and GID are not restored. Directory owner access is retained. The reader limits total entries to one million and cumulative member names to 128 MiB.

Use a strong, unique passphrase. The CLI reads one line from standard input. It never accepts a passphrase argument. There is no recovery for a lost passphrase. Only restore archives from a trusted source. The build identifier is a compatibility check, not proof of origin.
