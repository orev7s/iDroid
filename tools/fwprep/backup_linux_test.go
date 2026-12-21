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
	for _, dir := range []string{live, other} {
		id, err := generateDeviceIdentity()
		if err != nil {
			t.Fatal(err)
		}
		write(filepath.Join(dir, "db/idroid/device-identity"), string(id.marshal()))
		write(filepath.Join(dir, "mobile/marker"), dir)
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
	write(filepath.Join(saved, "build"), "A")
	if err := exchangeBackup(root); err != nil {
		t.Fatal(err)
	}
	check(live, other)
	check(other, live)
	if err := exchangeBackup(root); err != nil {
		t.Fatal(err)
	}
	check(live, live)
	check(other, other)
	write(filepath.Join(other, "db/idroid/device-identity"), "")
	if exchangeBackup(root) == nil {
		t.Fatal("accepted missing identity")
	}
	check(live, live)
}
