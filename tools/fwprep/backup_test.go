// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestBackupOutsideGuest(t *testing.T) {
	base := t.TempDir()
	guest := filepath.Join(base, "guest")
	if err := os.MkdirAll(filepath.Join(guest, "private/var"), 0700); err != nil {
		t.Fatal(err)
	}
	alias := filepath.Join(base, "alias")
	if err := os.Symlink(filepath.Join(guest, "private/var"), alias); err != nil {
		t.Fatal(err)
	}
	if err := outsideGuest(guest, base); err != nil {
		t.Fatal(err)
	}
	for _, dir := range []string{guest, filepath.Join(guest, "private"), alias} {
		if outsideGuest(guest, dir) == nil {
			t.Fatalf("allowed output in %s", dir)
		}
	}
}

func TestBackupNoOverwrite(t *testing.T) {
	base := t.TempDir()
	guest := filepath.Join(base, "guest")
	sys := filepath.Join(guest, "System/Library/CoreServices")
	for _, dir := range []string{sys, filepath.Join(guest, "private/var")} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
	}
	version := []byte(`<plist version="1.0"><dict><key>ProductBuildVersion</key><string>24B156</string></dict></plist>`)
	if err := os.WriteFile(filepath.Join(sys, "SystemVersion.plist"), version, 0600); err != nil {
		t.Fatal(err)
	}
	archive := filepath.Join(base, "saved.age")
	if err := os.WriteFile(archive, []byte("original"), 0600); err != nil {
		t.Fatal(err)
	}
	err := runBackup("export", guest, archive, "", 0, strings.NewReader("test\n"))
	if !os.IsExist(err) {
		t.Fatalf("expected existing file error, got %v", err)
	}
	got, err := os.ReadFile(archive)
	if err != nil || string(got) != "original" {
		t.Fatal("existing backup changed")
	}
}
