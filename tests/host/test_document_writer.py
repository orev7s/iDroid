# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the Files provider's native lock against actual Linux file descriptions."""
import ctypes
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(sys.platform == "linux" and shutil.which("cc") and shutil.which("javac"),
                     "requires Linux, a compiler and JNI headers")
class DocumentWriterTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = Path(__file__).resolve().parents[2] / "app/jni/document.c"
        headers = Path(shutil.which("javac")).resolve().parents[1] / "include"
        with tempfile.TemporaryDirectory() as work:
            library = Path(work) / "document.so"
            subprocess.run(["cc", "-shared", "-fPIC", "-Wall", "-Wextra", "-Werror",
                            "-I", headers, "-I", headers / "linux", source, "-o", library], check=True)
            cls.lock = ctypes.CDLL(str(library)).Java_dev_idroid_panel_DocumentWriter_tryLock
            cls.lock.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int, ctypes.c_ubyte]
            cls.lock.restype = ctypes.c_ubyte

    def test_last_close(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "marker"
            path.write_bytes(b"before")
            with path.open("r+b") as original, \
                    open(f"/proc/self/fd/{original.fileno()}", "r+b") as probe, \
                    os.fdopen(os.dup(original.fileno()), "r+b") as duplicate:
                self.assertTrue(self.lock(None, None, original.fileno(), False))
                original.close()
                path.rename(path.with_suffix(".old"))
                path.write_bytes(b"replacement")
                self.assertFalse(self.lock(None, None, probe.fileno(), True))
                os.ftruncate(duplicate.fileno(), 3)
                self.assertEqual(path.with_suffix(".old").read_bytes(), b"bef")
                self.assertEqual(path.read_bytes(), b"replacement")
                duplicate.close()
                self.assertTrue(self.lock(None, None, probe.fileno(), True))

    def test_other_writer_and_failed_open(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "note"
            path.write_bytes(b"abc")
            with path.open("ab") as first, path.open("ab") as second, path.open("ab") as probe:
                self.assertTrue(self.lock(None, None, first.fileno(), False))
                self.assertTrue(self.lock(None, None, second.fileno(), False))
                first.close()
                self.assertFalse(self.lock(None, None, probe.fileno(), True))
                second.write(b"d")
                second.close()
                self.assertTrue(self.lock(None, None, probe.fileno(), True))
                with path.open("r+b") as blocked:
                    self.assertFalse(self.lock(None, None, blocked.fileno(), False))
                self.assertEqual(path.read_bytes(), b"abcd")
