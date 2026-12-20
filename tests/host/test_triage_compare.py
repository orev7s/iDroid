# SPDX-License-Identifier: GPL-3.0-or-later
"""Host-only tests using synthetic, already-classified log events."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from triage_compare import compare_events


def crash(line, program="Example", pc="0x10", lr="0x20", **extra):
    return dict(kind="guest_crash", line=line, program=program, pc=pc, lr=lr, **extra)


class CompareTest(unittest.TestCase):
    def test_missing_side_is_zero_with_no_source_line(self):
        self.assertEqual(compare_events([], [{"kind": "reboot", "line": 2}])["kinds"], [
            {"kind": "reboot", "before": {"count": 0, "first_line": None},
             "after": {"count": 1, "first_line": 2}, "delta": 1}
        ])

    def test_equal_counts_are_not_identical_lines_or_matching_pids(self):
        left = [crash(2, pid=19), crash(8, pid=20)]
        right = [crash(10, pid=201), crash(13, pid=202)]
        row, = compare_events(iter(left), iter(right))["guest_crash_signatures"]
        self.assertEqual((row["program"], row["pc"], row["lr"]), ("Example", "0x10", "0x20"))
        self.assertEqual(row["before"], {"count": 2, "first_line": 2})
        self.assertEqual(row["after"], {"count": 2, "first_line": 10})
        self.assertEqual(row["delta"], 0)

    def test_process_pc_and_lr_all_distinguish_rows(self):
        left = [crash(4, program="/a/app")]
        right = [crash(5, program="/b/app"), crash(6, program="/a/app", lr="0x90"),
                 crash(7, program="/a/app", pc="0x90")]
        rows = compare_events(left, right)["guest_crash_signatures"]
        self.assertEqual([(r["program"], r["pc"], r["lr"], r["delta"]) for r in rows], [
            ("/a/app", "0x10", "0x20", -1), ("/a/app", "0x10", "0x90", 1),
            ("/a/app", "0x90", "0x20", 1), ("/b/app", "0x10", "0x20", 1)
        ])

    def test_incomplete_not_paired_but_real_zero_is_evidence(self):
        left = [crash(1, lr=None), crash(2, lr="0"), {"kind": "guest_crash", "line": 3}]
        right = [crash(4, lr=None)]
        result = compare_events(left, right)
        row, = result["guest_crash_signatures"]
        self.assertEqual(row["lr"], "0")
        incomplete = result["guest_crashes_without_full_signature"]
        self.assertEqual(incomplete, {
            "before": {"count": 2, "first_line": 1}, "after": {"count": 1, "first_line": 4},
            "delta": -1})
        self.assertEqual(result["kinds"][0]["delta"], -2)

    def test_rare_signature_not_truncated_and_output_order_is_stable(self):
        left = [crash(i + 1, program="p%02d" % i) for i in range(31)]
        right = [crash(1, program="p30")]
        result = compare_events(left, right)
        rows = result["guest_crash_signatures"]
        self.assertEqual(len(rows), 31)
        self.assertEqual(rows[-1]["before"], {"count": 1, "first_line": 31})
        self.assertEqual(rows[-1]["after"], {"count": 1, "first_line": 1})
        self.assertEqual(result, compare_events(iter(left), iter(right)))

    def test_empty_identical_reports(self):
        result = compare_events([], [])
        self.assertEqual(result["kinds"], [])
        self.assertEqual(result["guest_crash_signatures"], [])
        self.assertEqual(result["guest_crashes_without_full_signature"]["delta"], 0)


if __name__ == "__main__":
    unittest.main()
