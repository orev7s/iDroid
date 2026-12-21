// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"testing"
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
