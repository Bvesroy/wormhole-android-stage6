#!/usr/bin/env bash
# Stage 6 device-integration master runner.
#
# Executes every matrix harness in this directory in sequence. BEGINS with
# `adb devices` (via common.sh:preflight) and refuses to claim PASS if no
# device is attached. Each matrix script independently re-runs preflight.
#
# Usage:
#   tests/device-integration/run_all.sh
#   PKG=com.example.wormhole tests/device-integration/run_all.sh
#
# On a no-device host this script prints the exact adb output, marks every
# case BLOCKED — no device, and exits 0 (it did not run runtime tests — it
# truthfully reported the blocker). No PASS is emitted.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

log "=== Stage 6 device-integration master runner ==="

# FIRST ACTION: adb devices. Refuse to continue with no device.
if ! preflight "MASTER"; then
  log "No device — emitting BLOCKED record for the full matrix and stopping."
  {
    printf '\n## Runtime execution attempt — %s\n\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf 'Command: `tests/device-integration/run_all.sh`\n\n'
    printf 'Exact `adb devices` output captured at start of run:\n\n```\n%s\n```\n\n' "$ADB_DEVICES_OUTPUT"
    printf 'Result: **BLOCKED — no device**. No runtime cases executed. No PASS claimed.\n'
  } >> "$RESULTS_FILE"
  exit 0
fi

log "Device present — delegating to per-matrix harnesses."

MATRICES=(
  device_matrix.sh
  lifecycle.sh
  storage.sh
  notifications.sh
  sharing.sh
  networking.sh
)

failed=0
for m in "${MATRICES[@]}"; do
  script="$HARNESS_DIR/$m"
  if [[ ! -x "$script" ]]; then
    warn "skipping $m: not executable (run: chmod +x $script)"
    continue
  fi
  log "--- running $m ---"
  if ! "$script"; then
    warn "$m exited nonzero"
    failed=1
  fi
done

log "=== master runner complete (failed=$failed) ==="
exit "$failed"
