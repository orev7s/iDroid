// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"errors"
	"fmt"
	"io/fs"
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

// The panel has stopped the guest and prevents new provider opens until backup
// finishes. A raw editor fd can survive closing its wrapper or the panel process.
// Linux read leases test the inode's write count on an independent read-only fd,
// including writable mappings. They neither trust nor reserve editors' file locks.
func checkBackupIdle(root string, includeSaved bool) error {
	if filepath.Base(root) != "root" {
		return errors.New("expected the panel's root directory")
	}
	home, err := os.OpenRoot(filepath.Dir(root))
	if err != nil {
		return err
	}
	defer home.Close()
	paths := []string{"root/private/var"}
	if includeSaved {
		paths = append(paths, "iphone-backup/saved/data")
	}
	for _, name := range paths {
		// The exchange also requires actual Data directories, not symlinks.
		st, err := home.Lstat(name)
		if err != nil {
			return err
		}
		if !st.IsDir() {
			return errors.New("expected a real Data directory")
		}
		data, err := home.OpenRoot(name)
		if err != nil {
			return err
		}
		err = checkBackupWriters(data)
		if closeErr := data.Close(); err == nil {
			err = closeErr
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func checkBackupWriters(data *os.Root) error {
	return fs.WalkDir(data.FS(), ".", func(name string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if !entry.Type().IsRegular() {
			return nil
		}
		f, err := data.OpenFile(name, os.O_RDONLY|unix.O_NONBLOCK|unix.O_NOFOLLOW, 0)
		if err != nil {
			return err
		}
		defer f.Close()
		st, err := f.Stat()
		if err != nil {
			return err
		}
		if !st.Mode().IsRegular() {
			return errors.New("Data changed during the writer check")
		}
		for {
			_, err = unix.FcntlInt(f.Fd(), unix.F_SETLEASE, unix.F_RDLCK)
			if err != unix.EINTR {
				break
			}
		}
		if err == unix.EAGAIN {
			return errBackupWriterOpen
		}
		// Unknown/unavailable checks must never be treated as an idle file. Closing
		// the only probe reference releases any lease immediately.
		return err
	})
}
