# SPDX-License-Identifier: GPL-3.0-or-later
"""Exercise the public triage CLI using only synthetic, checked-in records."""
import json
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
CLI = ROOT / "scripts/triage-log.sh"
FIXTURES = ROOT / "tests/host/fixtures/triage"


class ReportTest(unittest.TestCase):
    def report(self, content, filename="events"):
        with tempfile.TemporaryDirectory() as dirname:
            path = Path(dirname) / filename
            path.write_bytes(content)
            result = subprocess.run([CLI, "--json", path], check=True, capture_output=True)
            self.assertEqual(result.stderr, b"")
            self.assertEqual(content, path.read_bytes())
            return json.loads(result.stdout)

    def test_text_report(self):
        # Before the new formats, GNU and BSD uniq -c already used different count widths.
        out = subprocess.check_output([CLI, FIXTURES / "sample.txt"])
        self.assertEqual(re.sub(rb"^ +(?=[0-9]+ )", b"", out, flags=re.M),
                         (FIXTURES / "sample-report.txt").read_bytes())

    def test_sample_events(self):
        result = self.report((FIXTURES / "sample.txt").read_bytes())
        self.assertEqual(result["schema_version"], 1)
        kinds = """guest_crash guest_crash library_message library_message guest_abort
            host_sigkill guest_signal guest_signal host_signal host_exit cpu_display
            gpu_unavailable gpu_unavailable gpu_unavailable gpu_gone display_swaps
            surface_ram jetsam jetsam reboot - reboot reboot firmware_load startup_failure
            startup_failure link link reported_fault""".split()
        self.assertEqual([(r["line"], r["kind"]) for r in result["events"]],
                         [(n, kind) for n, kind in enumerate(kinds, 1) if kind != "-"])
        self.assertEqual(result["events"][1], {"line": 2, "kind": "guest_crash",
            "program": "/x/NullJump", "pc": "0", "lr": "0x1000"})

    def test_windows_line_endings_and_missing_final_newline(self):
        content = (FIXTURES / "sample.txt").read_bytes()
        expected = self.report(content)
        self.assertEqual(self.report(content.replace(b"\n", b"\r\n")), expected)
        self.assertEqual(self.report(content.rstrip(b"\n")), expected)

    def test_empty_log(self):
        self.assertEqual(self.report(b""), {"schema_version": 1, "events": []})

    def test_blank_unknown_and_unterminated_lines(self):
        self.assertEqual(self.report(b"\nunknown\nikernel: wifi link: gone",
                                     "file \u2603 [test]")["events"],
                         [{"line": 3, "kind": "link"}])

    def test_quoted_guest_name_and_missing_lr(self):
        crash = b'ikernel: guest fault (/a "quoted" (worker) pid 1): signal 9 code -1 pc 0'
        self.assertEqual(self.report(crash)["events"], [{"line": 1, "kind": "guest_crash",
            "program": '/a "quoted" (worker)', "pc": "0"}])

    def test_unknown_program_encoding_is_not_an_invented_name(self):
        crash = b"ikernel: guest fault (/bad\xff pid 1): signal 9 code -1 pc 0 lr 0"
        self.assertEqual(self.report(crash)["events"], [{"line": 1, "kind": "guest_crash",
            "pc": "0", "lr": "0"}])

    def test_multiple_observations_per_source_line(self):
        events = self.report(b"ikernel: no thread for the display's swaps; "
                             b"the window server stays on the CPU\n")["events"]
        self.assertEqual(events, [{"line": 1, "kind": "cpu_display"},
                                  {"line": 1, "kind": "display_swaps"}])

    def test_comparison_reveals_crash_below_text_tables_cutoff(self):
        def crash(name):
            return f"ikernel: guest fault ({name} pid 12): signal 11 code 1 pc 0 lr 0\n"

        with tempfile.TemporaryDirectory() as dirname:
            before, after = (Path(dirname)/name for name in ("before", "after"))
            common = "".join(crash(f"/common{i:02d}") * 2 for i in range(30))
            before.write_text(common + crash("/old"))
            after.write_text(common + crash("/new"))
            self.assertEqual(subprocess.check_output([CLI, before]),
                             subprocess.check_output([CLI, after]))
            result = json.loads(subprocess.check_output([CLI, "--compare", before, after]))
            changed = {row["program"]: row for row in result["guest_crash_signatures"]
                       if row["delta"]}
            self.assertEqual(set(changed), {"/old", "/new"})
            self.assertEqual(changed["/old"]["delta"], -1)
            self.assertEqual(changed["/old"]["before"], {"count": 1, "first_line": 61})
            self.assertEqual(changed["/new"]["delta"], 1)
            self.assertEqual(changed["/new"]["after"], {"count": 1, "first_line": 61})

    def test_both_inputs_normalize_only_one_terminal_carriage_return(self):
        # An embedded CR before CRLF is data; it is not a second terminator.
        with tempfile.TemporaryDirectory() as dirname:
            path = Path(dirname) / "same"
            path.write_bytes(b"ikernel: reboot(0x1)\r\r\n")
            result = json.loads(subprocess.check_output([CLI, "--compare", path, path]))
            self.assertEqual(result["kinds"], [])

    def test_missing_comparison_is_not_an_empty_log(self):
        with tempfile.TemporaryDirectory() as dirname:
            missing = Path(dirname) / r"missing\c-tail"
            result = subprocess.run([CLI, "--compare", FIXTURES / "sample.txt", missing],
                                    capture_output=True)
            self.assertEqual(result.stderr, f"cannot read log: {missing}\n".encode())
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, b"")

    def test_missing_input_not_a_successful_empty_report(self):
        with tempfile.TemporaryDirectory() as dirname:
            result = subprocess.run([CLI, "--json", Path(dirname)/"missing"],
                                    capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, b"")
        self.assertIn(b"cannot read log", result.stderr)
