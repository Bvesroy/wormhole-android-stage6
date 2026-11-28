#!/usr/bin/env bash
# Matrix: storage (internal / external / SAF document / tree / revoke / space / read-only).
# BEGINS with `adb devices`. No device => every case BLOCKED, zero PASS.
# SAF grants can be driven via `adb shell am start -a android.intent.action.OPEN_DOCUMENT`
# but only a human can complete the system picker; such cases are BLOCKED_MANUAL.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

if ! preflight "STORAGE"; then
  out="$HARNESS_DIR/results_storage.tsv"; : > "$out"
  for id in ST-01 ST-02 ST-03 ST-04 ST-05 ST-06 ST-07 ST-08 ST-09 ST-10 ST-11 ST-12; do
    emit BLOCKED "$id" "no device — adb devices showed no attached device; runtime case not executed"
  done > "$out"
  cat "$out" >&2
  summary
  exit 0
fi

out="$HARNESS_DIR/results_storage.tsv"; : > "$out"
emit_result() { emit "$@" | tee -a "$out"; }

log "=== Storage matrix ==="

emit_result BLOCKED_MANUAL ST-01 "internal storage destination: adb shell am start -a android.intent.action.OPEN_DOCUMENT -t '*/*'; user picks internal; verify content:// URI only (no path)"
emit_result BLOCKED_MANUAL ST-02 "external SD destination: user picks SD card in SAF picker; verify persistable URI grant"
emit_result BLOCKED_MANUAL ST-03 "ACTION_OPEN_DOCUMENT single file source: verify ContentResolver.openInputStream + 64KiB bounded buffer"
emit_result BLOCKED_MANUAL ST-04 "ACTION_OPEN_DOCUMENT_TREE: verify takePersistableUriPermission only on user grant"
emit_result BLOCKED_MANUAL ST-05 "ACTION_CREATE_DOCUMENT: verify opaque content:// destination, no path conversion"
emit_result BLOCKED_MANUAL ST-06 "URI revocation: adb shell pm revoke \$PKG <uri-permission>; verify typed URI_REVOKED, not crash"
emit_result BLOCKED_MANUAL ST-07 "insufficient space: adb shell dd if=/dev/zero of=/sdcard/fill bs=1m count=N; verify INSUFFICIENT_SPACE"
emit_result BLOCKED_MANUAL ST-08 "read-only destination: mount ro or pick read-only doc; verify STORAGE failure category"
emit_result BLOCKED_MANUAL ST-09 "SecurityException on revoked URI: verify caught and published as URI_REVOKED"
emit_result BLOCKED_MANUAL ST-10 "history delete never deletes user files: adb shell ls before/after"
emit_result BLOCKED_MANUAL ST-11 "safe display names only: verify no filesystem path leaks into TransferProgress.displayName"
emit_result BLOCKED_MANUAL ST-12 "no READ/WRITE_EXTERNAL_STORAGE or MANAGE_EXTERNAL_STORAGE requested: adb shell dumpsys package \$PKG"

summary
append_results "$out"
