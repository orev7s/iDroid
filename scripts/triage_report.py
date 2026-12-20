# SPDX-License-Identifier: GPL-3.0-or-later
"""Render records selected by triage-log.sh; do not introduce additional selectors."""
import json
import re
import subprocess
import sys

# Only parse details after the shared selector has classified a crash. Some
# older or partial lines have no link register; missing is distinct from zero.
_CRASH = re.compile(
    rb"^ikernel: guest (?:fault|breakpoint \(brk\)|illegal instruction) "
    rb"\((.*) pid [0-9]+\): signal [0-9]+ code -?[0-9]+ pc "
    rb"(0x[0-9a-fA-F]+|0)(?=\s|$)(?: lr (0x[0-9a-fA-F]+|0)(?=\s|$))?"
)


def events(path, selectors):
    with open(path, "rb") as log, subprocess.Popen(
        ["sed", "-nE", selectors], stdin=log, stdout=subprocess.PIPE
    ) as selected:
        for number in selected.stdout:
            row = selected.stdout.readline()
            kind, sep, original = row.partition(b" ")
            if not sep:
                raise ValueError("incomplete record from triage selector")
            record = {"line": int(number), "kind": kind.decode("ascii")}
            if kind == b"guest_crash":
                match = _CRASH.match(original)
                if match:
                    program, pc, lr = match.groups()
                    record["pc"] = pc.decode("ascii")
                    try:
                        record["program"] = program.decode("utf-8")
                    except UnicodeDecodeError:
                        # Replacement characters would merge distinct byte names.
                        pass
                    if lr is not None:
                        record["lr"] = lr.decode("ascii")
            yield record
        status = selected.wait()
        if status:
            raise ValueError(f"triage selector exited with status {status}")


def write_report(records, out):
    # Stream the report so dense logs do not require a list of all events.
    out.write('{"schema_version":1,"events":[')
    prefix = ""
    for record in records:
        out.write(prefix + json.dumps(record, separators=(",", ":")))
        prefix = ","
    out.write("]}\n")


if __name__ == "__main__":
    try:
        selectors, *paths = sys.argv[1:]
        before = events(paths[0], selectors)
        if len(paths) == 1:
            write_report(before, sys.stdout)
        else:
            from triage_compare import compare_events

            comparison = compare_events(before, events(paths[1], selectors))
            print(json.dumps(comparison, separators=(",", ":")))
    except (OSError, ValueError) as exc:
        sys.exit(f"triage-log: {exc}")
