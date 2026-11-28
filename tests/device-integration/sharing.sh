#!/usr/bin/env bash
# Matrix: sharing (single / multiple / text / MIME / large / revoked).
# BEGINS with `adb devices`. No device => every case BLOCKED, zero PASS.
# Drive via `adb shell am start -a android.intent.action.SEND ...` with
# `--eu android.intent.extra.STREAM content://...` and `-t <mime>`.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

if ! preflight "SHARING"; then
  out="$HARNESS_DIR/results_sharing.tsv"; : > "$out"
  for id in SH-01 SH-02 SH-03 SH-04 SH-05 SH-06 SH-07 SH-08 SH-09 SH-10; do
    emit BLOCKED "$id" "no device — adb devices showed no attached device; runtime case not executed"
  done > "$out"
  cat "$out" >&2
  summary
  exit 0
fi

out="$HARNESS_DIR/results_sharing.tsv"; : > "$out"
emit_result() { emit "$@" | tee -a "$out"; }

log "=== Sharing matrix ==="

emit_result BLOCKED_MANUAL SH-01 "ACTION_SEND single content:// stream: adb shell am start -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM content://... \$PKG/.ShareActivity"
emit_result BLOCKED_MANUAL SH-02 "ACTION_SEND_MULTIPLE: --eua android.intent.extra.STREAM content://... (2+ items); verify item count <=100"
emit_result BLOCKED_MANUAL SH-03 "EXTRA_TEXT plain text: adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'hello'"
emit_result BLOCKED_MANUAL SH-04 "MIME type filter */*: verify SEND + SEND_MULTIPLE receivers match and DEFAULT category present"
emit_result BLOCKED_MANUAL SH-05 "large item >4GiB: verify size limit reject with typed error, no OOM"
emit_result BLOCKED_MANUAL SH-06 "revoked URI grant: adb shell pm revoke \$PKG <uri-perm>; verify URI_REVOKED not crash"
emit_result BLOCKED_MANUAL SH-07 "ClipData-backed stream: verify ClipData extraction and item limit"
emit_result BLOCKED_MANUAL SH-08 "no broad READ_EXTERNAL_STORAGE: adb shell dumpsys package \$PKG"
emit_result BLOCKED_MANUAL SH-09 "safe display names only: verify no path leaked from shared URI"
emit_result BLOCKED_MANUAL SH-10 "malformed intent (missing action/type): verify fail-fast, no crash"

summary
append_results "$out"
