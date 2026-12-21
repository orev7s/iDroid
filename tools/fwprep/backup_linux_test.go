// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"golang.org/x/sys/unix"
)

func TestExchangeBackup(t *testing.T) {
	home := t.TempDir()
	root := filepath.Join(home, "root")
	saved := filepath.Join(home, "iphone-backup/saved")
	live := filepath.Join(root, "private/var")
	other := filepath.Join(saved, "data")
	write := func(name, value string) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(name), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(name, []byte(value), 0600); err != nil {
			t.Fatal(err)
		}
	}
	write(filepath.Join(root, "System/Library/CoreServices/SystemVersion.plist"), `<plist version="1.0"><dict><key>ProductBuildVersion</key><string>A</string></dict></plist>`)
	const cache = "com.apple.MobileGestalt.plist"
	caches := []string{
		"mobile/Library/Caches/" + cache,
		"containers/Shared/SystemGroup/test-group/Library/Caches/" + cache,
	}
	checkCaches := func(dir string, present bool) {
		t.Helper()
		for _, rel := range caches {
			_, err := os.Lstat(filepath.Join(dir, rel))
			if (present && err != nil) || (!present && !os.IsNotExist(err)) {
				t.Fatalf("cache %s in %s: %v (want present=%v)", rel, dir, err, present)
			}
		}
	}
	for _, dir := range []string{live, other} {
		id, err := generateDeviceIdentity()
		if err != nil {
			t.Fatal(err)
		}
		write(filepath.Join(dir, "db/idroid/device-identity"), string(id.marshal()))
		write(filepath.Join(dir, "mobile/marker"), dir)
		for _, rel := range caches {
			write(filepath.Join(dir, rel), "old display answers")
		}
	}
	check := func(dir, want string) {
		t.Helper()
		got, err := os.ReadFile(filepath.Join(dir, "mobile/marker"))
		if err != nil || string(got) != want {
			t.Fatalf("marker in %q: %q, %v", dir, got, err)
		}
	}
	write(filepath.Join(saved, "build"), "B")
	if exchangeBackup(root) == nil {
		t.Fatal("exchanged different builds")
	}
	check(live, live)
	checkCaches(other, true)
	write(filepath.Join(saved, "build"), "A")
	if err := exchangeBackup(root); err != nil {
		t.Fatal(err)
	}
	check(live, other)
	check(other, live)
	checkCaches(live, false)
	checkCaches(other, true)
	// The restored system could have rebuilt its caches before undo.
	for _, rel := range caches {
		write(filepath.Join(live, rel), "new display answers")
	}
	if err := exchangeBackup(root); err != nil {
		t.Fatal(err)
	}
	check(live, live)
	check(other, other)
	checkCaches(live, false)
	checkCaches(other, true)
	if os.Geteuid() != 0 {
		// Cannot remove a regular cache from a read-only directory. Leave
		// the current phone active and let the caller retry.
		dir, err := os.Open(filepath.Dir(filepath.Join(other, caches[0])))
		if err != nil {
			t.Fatal(err)
		}
		defer dir.Close()
		if err := dir.Chmod(0500); err != nil {
			t.Fatal(err)
		}
		err = exchangeBackup(root)
		if e := dir.Chmod(0700); e != nil {
			t.Fatal(e)
		}
		if err == nil {
			t.Fatal("activated a tree with an undeletable cache")
		}
		check(live, live)
		check(other, other)
	}
	write(filepath.Join(other, "db/idroid/device-identity"), "")
	if exchangeBackup(root) == nil {
		t.Fatal("accepted missing identity")
	}
	check(live, live)
}

func TestBackupWriterCheck(t *testing.T) {
	home := t.TempDir()
	root := filepath.Join(home, "root")
	live := filepath.Join(root, "private/var")
	saved := filepath.Join(home, "iphone-backup/saved/data")
	for _, dir := range []string{live, saved} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
	}
	doc := filepath.Join(live, "document")
	if err := os.WriteFile(doc, []byte("original"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupIdle(root, true); err != nil {
		t.Fatal(err)
	}
	// Renaming a document doesn't hide a writer. The volume check starts at
	// the actual tree, not the path the document originally had.
	fd, err := unix.Open(doc, unix.O_RDWR|unix.O_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	twin, dupErr := unix.Dup(fd)
	closeErr := unix.Close(fd)
	if dupErr != nil {
		t.Fatal(dupErr)
	}
	if closeErr != nil {
		t.Fatal(closeErr)
	}
	defer func() {
		if twin >= 0 {
			_ = unix.Close(twin)
		}
	}()
	if err := os.Rename(doc, doc+".renamed"); err != nil {
		t.Fatal(err)
	}
	doc += ".renamed"
	if err := checkBackupIdle(root, false); !errors.Is(err, errBackupWriterOpen) || backupExitCode(err) != 22 {
		t.Fatal(err)
	}
	if err := unix.Ftruncate(twin, 3); err != nil {
		t.Fatal(err)
	}
	buf, err := os.ReadFile(doc)
	if err != nil || string(buf) != "ori" {
		t.Fatalf("in-place truncate: %q %v", buf, err)
	}
	mapping, err := unix.Mmap(twin, 0, 3, unix.PROT_WRITE|unix.PROT_READ, unix.MAP_SHARED)
	if err != nil {
		t.Fatal(err)
	}
	defer func() {
		if mapping != nil {
			_ = unix.Munmap(mapping)
		}
	}()
	if err := unix.Close(twin); err != nil {
		t.Fatal(err)
	}
	twin = -1
	if err := checkBackupIdle(root, false); !errors.Is(err, errBackupWriterOpen) {
		t.Fatal(err)
	}
	if err := unix.Munmap(mapping); err != nil {
		t.Fatal(err)
	}
	mapping = nil
	if err := checkBackupIdle(root, true); err != nil {
		t.Fatal(err)
	}
	other, err := os.OpenFile(filepath.Join(saved, "document"), os.O_RDWR|os.O_CREATE, 0600)
	if err != nil {
		t.Fatal(err)
	}
	defer other.Close()
	// No read traverses this symlink into the inactive copy, where the writer
	// is immaterial for export but must veto switching back to that copy.
	if err := os.Symlink(other.Name(), filepath.Join(live, "link")); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupIdle(root, false); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupIdle(root, true); !errors.Is(err, errBackupWriterOpen) {
		t.Fatal(err)
	}
	if err := other.Close(); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupIdle(root, true); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(saved, saved+".missing"); err != nil {
		t.Fatal(err)
	}
	if err := checkBackupIdle(root, true); err == nil || backupExitCode(err) == 22 {
		t.Fatal(err)
	}
}
