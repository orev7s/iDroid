# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare observations from two ordered streams classified by the same triage parser."""

from dataclasses import dataclass


@dataclass
class Tally:
    count: int = 0
    first_line: int = None

    def record(self, line):
        if not self.count:
            self.first_line = line
        self.count += 1

    def evidence(self):
        return {"count": self.count, "first_line": self.first_line}


def observe(events):
    kinds, signatures = {}, {}
    incomplete = Tally()
    for event in events:
        kind, line = event["kind"], event["line"]
        if kind not in kinds:
            kinds[kind] = Tally()
        kinds[kind].record(line)
        if kind != "guest_crash":
            continue

        key = tuple(event.get(field) for field in ("program", "pc", "lr"))
        if any(field is None or field == "" for field in key):
            # A missing LR is not address zero and cannot match another missing LR.
            incomplete.record(line)
            continue
        if key not in signatures:
            signatures[key] = Tally()
        signatures[key].record(line)
    return kinds, signatures, incomplete


def difference(before, after):
    return {
        "before": before.evidence(),
        "after": after.evidence(),
        "delta": after.count - before.count,
    }


def compare_events(before, after):
    """Counts are per input, not rates. Matching addresses do not establish a cause."""
    old_kinds, old_sigs, old_partial = observe(before)
    new_kinds, new_sigs, new_partial = observe(after)
    absent = Tally()
    return {
        "schema_version": 1,
        "kinds": [
            {"kind": kind, **difference(old_kinds.get(kind, absent), new_kinds.get(kind, absent))}
            for kind in sorted(old_kinds.keys() | new_kinds.keys())
        ],
        "guest_crash_signatures": [
            {"program": key[0], "pc": key[1], "lr": key[2],
             **difference(old_sigs.get(key, absent), new_sigs.get(key, absent))}
            for key in sorted(old_sigs.keys() | new_sigs.keys())
        ],
        "guest_crashes_without_full_signature": difference(old_partial, new_partial),
    }
