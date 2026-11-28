#!/usr/bin/env bash
# Matrix: lifecycle (foreground / background / lock / recreate / kill / reboot).
# BEGINS with `adb devices`. No device => every case BLOCKED, zero PASS.
# Exact adb commands for each case are in README.md and in emit detail strings.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

if ! preflight "LIFECYCLE"; then
  out="$HARNESS_DIR/results_lifecycle.tsv"; : > "$out"
  for id in LC-01 LC-02 LC-03 LC-04 LC-05 LC-06 LC-07 LC-08 LC-09 LC-10 LC-11; do
    emit BLOCKED "$id" "no device — adb devices showed no attached device; runtime case not executed"
  done > "$out"
  cat "$out" >&2
  summary
  exit 0
fi

out="$HARNESS_DIR/results_lifecycle.tsv"; : > "$out"
emit_result() { emit "$@" | tee -a "$out"; }

log "=== Lifecycle matrix ==="

emit_result BLOCKED_MANUAL LC-01 "foreground: adb shell monkey -p \$PKG -c android.intent.category.LAUNCHER 1; observe FGS + ongoing notification — requires app instrumented observation"
emit_result BLOCKED_MANUAL LC-02 "background (HOME): adb shell input keyevent KEYCODE_HOME; verify FGS survives 60s — requires timing + app-side state"
emit_result BLOCKED_MANUAL LC-03 "screen lock: adb shell input keyevent KEYCODE_POWER; verify FGS + notification persist"
emit_result BLOCKED_MANUAL LC-04 "screen unlock: adb shell input keyevent KEYCODE_WAKEUP; adb shell input swipe 300 1000 300 300"
emit_result BLOCKED_MANUAL LC-05 "activity recreate: adb shell am force-stop \$PKG then relaunch; verify coordinator reattaches to active transfer"
emit_result BLOCKED_MANUAL LC-06 "process kill: adb shell am force-stop \$PKG during transfer; verify status INTERRUPTED/RECOVERING after relaunch"
emit_result BLOCKED_MANUAL LC-07 "reboot: adb reboot; wait-for-device; verify NO dataSync FGS started from BOOT_COMPLETED (Android 15)"
emit_result BLOCKED_MANUAL LC-08 "task removal (swipe away): verify active transfer survives per contract §3 policy"
emit_result BLOCKED_MANUAL LC-09 "Doze: adb shell dumpsys deviceidle force-idle; verify FGS/dataSync still progresses"
emit_result BLOCKED_MANUAL LC-10 "6h dataSync budget (Android 15): onTimeout -> stopSelf; not exercised (6h wait required)"
emit_result BLOCKED_MANUAL LC-11 "notification removed exactly on stop: adb shell dumpsys notification --noredact before/after"

summary
append_results "$out"
