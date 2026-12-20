#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Sorts what ended or troubled guest processes in an ikernel.log by kind, most frequent first,
# so a boot's crashes are read as a table instead of a scroll:
#   scripts/triage-log.sh ikernel.log
# Kinds: guest crashes (a fault or a breakpoint: the guest's own code), aborts with a reason
# (the guest gave up and said why), library messages (uncaught exceptions, libc's abort text),
# processes ended by another guest's SIGKILL (launchd, RunningBoard: iOS's own housekeeping),
# host signal observations (the sender is unknown: Android, a vendor's process manager), faults that were only reported
# (os_fault_with_payload: often the cause of a crash that follows), and - for a screen that
# stays empty or frozen without any crash - the display and GPU's own lines, memory pressure
# (jetsam), and the links that did not come up.
mode=text
case "${1-}" in
  --json|--compare)
    # Keep a one-argument invocation with an existing, flag-shaped filename.
    if [ "$#" -ne 1 ] || [ ! -f "$1" ]; then
      mode=${1#--}
      shift
      case "$mode:$#" in
        json:1|compare:2) ;;
        *) printf 'usage: %s --json LOG | --compare BEFORE AFTER\n' "$0" >&2; exit 1 ;;
      esac
    fi ;;
  --) if [ "$#" -gt 1 ]; then shift; fi ;;
esac
set -e
L="${1:?usage: scripts/triage-log.sh ikernel.log}"
[ -f "$L" ] && [ -r "$L" ] || { printf 'cannot read log: %s\n' "$L" >&2; exit 1; }
export LC_ALL=C
section() { printf '\n== %s\n' "$1"; }
count() { sort | uniq -c | sort -rn | head -n "${1:-30}"; }

heading() { if [ "$mode" = text ]; then section "$1"; fi; }

# The selectors below are the single source of truth for both presentations.
# Text normalizes the matched line for counting. JSON emits the original line
# with its kind and line number in a single sed pass; the encoder only keeps
# selected fields. Neither paths nor input text are interpolated into a program.
selection() {
  printf '\\~%s~ {\n' "$2"
  if [ -n "${5:-}" ]; then printf '\\~%s~! {\n' "$5"; fi
  printf '=\nh\ns/^/%s /\np\ng\n' "$1"
  if [ -n "${5:-}" ]; then printf '}\n'; fi
  printf '}\n'
}

rule() {
  if [ "$mode" = text ]; then
    # Filter before running substitutions: most lines in a normal log do not match.
    if [ -n "${5:-}" ]; then
      grep -aE "$2" <"$L" | grep -avE "$5"
    else
      grep -aE "$2" <"$L"
    fi | sed -E "$3" | count "${4:-30}"
  else
    selection "$@"
  fi
}

# Guest diagnostics can quote host signals. Match the process exit record itself.
host_exit='^ikernel: pid [0-9]+ \((.*), host [0-9]+\) ended without notice: '
host_sigkill="${host_exit}(host signal 9)$"
host_signal="${host_exit}(host signal [0-9]+)$"
guest_crash='^ikernel: guest .* pid [0-9]+\): signal .* pc '
guest_abort='^ikernel: abort_with_payload'
guest_signal='^ikernel: pid [0-9]+ \((.*), host [0-9]+\) ended by pid [0-9]+ \((.*)\): (signal [0-9]+)$'
reported_fault='^ikernel: os_fault_with_payload'
cpu_display='^ikernel: .*the window server stays on the CPU$'
jetsam='^ikernel: jetsam: pid '
# Older logs have no outcome; current logs also report requests that were refused.
reboot='^ikernel: reboot\([^)]*\)( from pid [0-9]+: (restart|shut down))?$'

rules() {
  heading "guest crashes (program, signal, pc)"
  rule guest_crash "$guest_crash" 's/^ikernel: guest (fault|breakpoint \(brk\)|illegal instruction) \((.*) pid [0-9]+\): (signal [0-9]+) code -?[0-9]+ pc (0x[0-9a-f]+|0).*/\2  \3  pc \4/'

  heading "aborts with a reason (program, reason)"
  rule guest_abort "$guest_abort" 's/^ikernel: abort_with_payload \(pid [0-9]+ (.*)\) (namespace [0-9]+ code [^:]+: )/\1  \2/'

  heading "library messages (uncaught exceptions, abort text)"
  rule library_message "^  [A-Za-z0-9_.+-]+'s message: " 's/^  //' 20

  heading "ended by a guest's signal (program, sender)"
  rule guest_signal "$guest_signal" "s/$guest_signal/\\1  by \\2  \\3/"

  heading "host signal 9 (sender unknown)"
  rule host_sigkill "$host_sigkill" "s/$host_sigkill/\\1  \\2/"

  heading "other host signal observations"
  rule host_signal "$host_signal" "s/$host_signal/\\1  \\2/" 30 "$host_sigkill"

  heading "host exits without notice (program, exit status)"
  rule host_exit "${host_exit}(exit status [0-9]+)$" "s/${host_exit}(exit status [0-9]+)$/\\1  \\2/"

  heading "faults only reported (os_fault_with_payload)"
  rule reported_fault "$reported_fault" 's/^ikernel: os_fault_with_payload //' 15

  heading "display and GPU (empty or frozen screen, no crash)"
  strip='s/^ikernel: //'
  rule cpu_display "$cpu_display" "$strip" 10
  rule gpu_unavailable '^ikernel: --gpu .*(no host there|the host gave no device|not a socket)' "$strip" 10
  rule gpu_gone "^ikernel: the GPU's host at .* is gone" "$strip" 5
  rule display_swaps "^ikernel: no thread for the display's swaps" "$strip" 5
  rule surface_ram '^ikernel: IOSurface .*no surface RAM here' "$strip" 5

  heading "memory pressure (jetsam) and reboots"
  rule jetsam "$jetsam" 's/^ikernel: jetsam: //' 10
  rule reboot "$reboot" "$strip" 5

  heading "firmware and links that did not come up"
  rule firmware_load '^ikernel: cannot load .*: errno [0-9]+$' "$strip" 10
  rule startup_failure '^ikernel: (no IOKit registry at|out of memory entries|fatal:)' "$strip" 10
  rule link '^ikernel: (panel|audio|volume|torch|battery|wifi) link: ' "$strip" 10
}

if [ "$mode" != text ]; then
  # Android and desktop exports may differ only by a CR before each LF.
  # Normalize that terminator, not embedded carriage returns or Unicode text.
  selectors=$(printf 's/\r$//\n'; rules)
  if [ "$mode" = compare ]; then
    [ -f "$2" ] && [ -r "$2" ] || { printf 'cannot read log: %s\n' "$2" >&2; exit 1; }
    python3 -B "$(dirname "$0")/triage_report.py" "$selectors" "$1" "$2"
  else
    python3 -B "$(dirname "$0")/triage_report.py" "$selectors" "$1"
  fi
  exit
fi

rules
section "totals"
printf 'crashes %s  aborts %s  host SIGKILL reports %s  ended by a guest %s  reported faults %s\n' \
  "$(grep -acE "$guest_crash" <"$L" || true)" \
  "$(grep -acE "$guest_abort" <"$L" || true)" \
  "$(grep -acE "$host_sigkill" <"$L" || true)" \
  "$(grep -acE '\) ended by pid [0-9]+ \(.*\): signal [0-9]+$' <"$L" || true)" \
  "$(grep -acE "$reported_fault" <"$L" || true)"
printf 'CPU-only window server %s  jetsam %s  reboots %s\n' \
  "$(grep -acE "$cpu_display" <"$L" || true)" \
  "$(grep -acE "$jetsam" <"$L" || true)" \
  "$(grep -acE "$reboot" <"$L" || true)"
