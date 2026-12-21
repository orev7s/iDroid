// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"

	"golang.org/x/sys/unix"
)

// The panel publishes only a completed stage as iphone-backup/saved.
// Exchange keeps both trees intact even if the worker dies at the syscall.
// Never fall back to a pair of renames that can strand private/var.
func exchangeBackup(root string) error {
	home, err := os.Open(filepath.Dir(root))
	if err != nil {
		return err
	}
	defer home.Close()
	if filepath.Base(root) != "root" {
		return errors.New("expected the panel's root directory")
	}
	guest, err := os.OpenRoot(root)
	if err != nil {
		return err
	}
	defer guest.Close()
	build, err := backupBuild(guest)
	if err != nil {
		return err
	}
	saved := filepath.Join(home.Name(), "iphone-backup/saved")
	version, err := os.ReadFile(filepath.Join(saved, "build"))
	if err != nil || string(version) != build {
		return errors.New("saved Data volume build mismatch")
	}
	for _, path := range []string{root, filepath.Join(root, "private"), filepath.Join(root, "private/var"), filepath.Join(saved, "data")} {
		info, err := os.Lstat(path)
		if err != nil || !info.IsDir() {
			return errors.New("expected real Data directories")
		}
	}
	// Refuse to activate an empty or incomplete tree. Require both sides
	// to remain eligible for a subsequent undo.
	for _, name := range []string{filepath.Join(root, "private/var"), filepath.Join(saved, "data")} {
		data, err := os.OpenRoot(name)
		if err != nil {
			return err
		}
		err = checkPhoneData(data)
		data.Close()
		if err != nil {
			return err
		}
	}
	// The registry and panel's display settings stay on this host. Even for
	// the same build, do not activate cached answers from the other tree.
	if err := clearDataMobileGestaltCache(filepath.Join(saved, "data")); err != nil {
		return fmt.Errorf("clear incoming MobileGestalt cache: %w", err)
	}
	fd := int(home.Fd())
	return unix.Renameat2(fd, "root/private/var", fd, "iphone-backup/saved/data", unix.RENAME_EXCHANGE)
}

func checkPhoneData(data *os.Root) error {
	info, err := data.Lstat("mobile")
	if err != nil || !info.IsDir() {
		return errors.New("missing mobile home")
	}
	const name = "db/idroid/device-identity"
	info, err = data.Lstat(name)
	if err != nil || !info.Mode().IsRegular() || info.Size() > 4096 {
		return errors.New("missing device identity")
	}
	b, err := data.ReadFile(name)
	if err != nil {
		return err
	}
	_, err = parseDeviceIdentity(b)
	return err
}
