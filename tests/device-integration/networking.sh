#!/usr/bin/env bash
# Matrix: networking (Wi-Fi / cellular / handoff / loss / recovery).
# BEGINS with `adb devices`. No device => every case BLOCKED, zero PASS.
#
# CRITICAL CAVEAT: an emulator cannot exercise a real cellular data connection,
# real SIM, or real Wi-Fi<->LTE handoff. Those cases MUST be BLOCKED
# (BLOCKED_EMULATOR) even when an emulator is attached. Only a physical device
# with SIM and both radios can produce PASS.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

if ! preflight "NETWORKING"; then
  out="$HARNESS_DIR/results_networking.tsv"; : > "$out"
  for id in NW-01 NW-02 NW-03 NW-04 NW-05 NW-06 NW-07 NW-08 NW-09 NW-10; do
    emit BLOCKED "$id" "no device — adb devices showed no attached device; runtime case not executed"
  done > "$out"
  cat "$out" >&2
  summary
  exit 0
fi

out="$HARNESS_DIR/results_networking.tsv"; : > "$out"
emit_result() { emit "$@" | tee -a "$out"; }

product="$(adbx shell getprop ro.build.product 2>/dev/null | tr -d '\r')"
is_emulator=0
case "$product" in *emulator*|*generic*|*sdk*) is_emulator=1 ;; esac

log "=== Networking matrix (emulator=$is_emulator) ==="

emit_result BLOCKED_MANUAL NW-01 "Wi-Fi only: adb shell svc wifi enable; adb shell svc data disable; verify VALIDATED+INTERNET callback"
emit_result BLOCKED_MANUAL NW-02 "cellular only: adb shell svc wifi disable; adb shell svc data enable; verify TRANSPORT_CELLULAR callback (physical device REQUIRED)"
emit_result BLOCKED_MANUAL NW-03 "Wi-Fi->cellular handoff: toggle radios mid-transfer; verify RECOVERING then ACTIVE (physical device REQUIRED)"
emit_result BLOCKED_MANUAL NW-04 "network loss: adb shell settings put global airplane_mode_on 1; adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true; verify DEGRADED"
emit_result BLOCKED_MANUAL NW-05 "recovery: airplane off; verify callback re-registered and transfer resumes"
emit_result BLOCKED_MANUAL NW-06 "no polling: adb shell dumpsys connectivity; verify registerDefaultNetworkCallback usage (app-instrumented assertion)"
emit_result BLOCKED_MANUAL NW-07 "transport flags: verify Wi-Fi/cellular/Ethernet capability parsing, no private network details in logs"
emit_result BLOCKED_MANUAL NW-08 "bridge to engine recovery: requires Stage 4 engine (ENGINE_UNAVAILABLE today) — cannot PASS"
emit_result BLOCKED_MANUAL NW-09 "airplane toggle during SAF-backed transfer: verify no URI grant loss"
emit_result BLOCKED_MANUAL NW-10 "network logs secret-free: adb logcat -d -t 500 grep for IP/SSID/token leakage"

if (( is_emulator )); then
  warn "Emulator detected: NW-02 and NW-03 must never be PASS — cellular/handoff need a physical SIM device."
fi

summary
append_results "$out"
