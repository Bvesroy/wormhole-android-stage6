#!/usr/bin/env bash
# Stage 6 device-integration harness — shared preflight and result helpers.
#
# HARD RULE (ANDROID/CONTRACTS.md §117): no Android runtime test may be claimed
# without `adb devices` evidence in ANDROID/DEVICE_TEST_RESULTS.md.
#
# Every script in this directory MUST source this file and call
# `preflight` as the FIRST action. `preflight` runs `adb devices` and refuses
# to proceed when no device is attached. It is impossible for these scripts
# to emit PASS with no device: `emit PASS` itself re-checks the device guard.

set -uo pipefail

# ---------------------------------------------------------------------------
# Paths
# ---------------------------------------------------------------------------
HARNESS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORKSPACE="$(cd "$HARNESS_DIR/../.." && pwd)"
RESULTS_FILE="${RESULTS_FILE:-$WORKSPACE/ANDROID/DEVICE_TEST_RESULTS.md}"
PKG="${PKG:-com.example.wormhole}"          # override with PKG=<app id>
APP_ACTIVITY="${APP_ACTIVITY:-${PKG}/.MainActivity}"
FGS_SERVICE="${FGS_SERVICE:-${PKG}/.foreground.TransferForegroundService}"

# ---------------------------------------------------------------------------
# Counters (reset by preflight)
# ---------------------------------------------------------------------------
CASE_TOTAL=0
CASE_PASS=0
CASE_FAIL=0
CASE_BLOCKED=0
CURRENT_MATRIX="unset"
ADB_DEVICES_OUTPUT=""
DEVICE_SERIAL=""
DEVICE_API=""

# ---------------------------------------------------------------------------
# Output helpers
# ---------------------------------------------------------------------------
log()  { printf '[%s] %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
warn() { log "WARN: $*" >&2; }
die()  { log "FATAL: $*" >&2; exit 2; }

# ---------------------------------------------------------------------------
# preflight — MUST be the first command in every harness script.
#
# 1. Verifies adb is available.
# 2. Runs `adb devices` and records its EXACT output.
# 3. Refuses to continue if no `device` line is present.
# 4. Records API level and (when possible) enforces Android 14/15+.
# ---------------------------------------------------------------------------
preflight() {
  CURRENT_MATRIX="${1:-unset}"
  log "matrix=$CURRENT_MATRIX"
  log "workspace=$WORKSPACE"
  log "results=$RESULTS_FILE"

  command -v adb >/dev/null 2>&1 || die "adb not found on PATH"

  # EXACT command required by contract, output captured verbatim.
  ADB_DEVICES_OUTPUT="$(adb devices 2>&1)"
  printf '%s\n' '$ adb devices'
  printf '%s\n' "$ADB_DEVICES_OUTPUT"
  log "captured: adb devices (exit=$?)"

  # Parse only lines whose second field is exactly 'device' (not 'offline',
  # not 'unauthorized', not the header).
  DEVICE_SERIAL="$(printf '%s\n' "$ADB_DEVICES_OUTPUT" \
    | awk 'NR>1 && $2=="device" {print $1; exit}')"

  if [[ -z "$DEVICE_SERIAL" ]]; then
    log "NO DEVICE ATTACHED — refusing to execute runtime cases."
    log "Every runtime case MUST be recorded BLOCKED — no device."
    log "No PASS result can be produced by this harness in this state."
    return 1
  fi

  log "device serial=$DEVICE_SERIAL"

  # Require Android 14 (API 34)+ for this matrix; Android 15 (API 35)+ is the
  # target and is where the dataSync BOOT_COMPLETED and 6h budget rules apply.
  DEVICE_API="$(adb -s "$DEVICE_SERIAL" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')"
  if [[ -z "$DEVICE_API" || ! "$DEVICE_API" =~ ^[0-9]+$ ]]; then
    die "could not read ro.build.version.sdk from $DEVICE_SERIAL"
  fi
  log "device API level=$DEVICE_API"
  if (( DEVICE_API < 34 )); then
    die "Android 14 (API 34)+ required; device is API $DEVICE_API"
  fi

  # Physical device check: emulator cannot exercise real cellular transport,
  # real SIM handoff, or real SMS-free carrier behavior.
  local product
  product="$(adb -s "$DEVICE_SERIAL" shell getprop ro.build.product 2>/dev/null | tr -d '\r')"
  case "$product" in
    *emulator*|*generic*|*sdk*) log "EMULATOR DETECTED ($product): cellular cases must be BLOCKED, not PASS" ;;
    *) log "physical-device candidate: ro.build.product=$product" ;;
  esac

  CASE_TOTAL=0; CASE_PASS=0; CASE_FAIL=0; CASE_BLOCKED=0
  return 0
}

# ---------------------------------------------------------------------------
# Result emission. PASS is guarded: impossible without a device.
# ---------------------------------------------------------------------------
emit() {
  local status="$1" case_id="$2" detail="$3"
  CASE_TOTAL=$((CASE_TOTAL + 1))
  case "$status" in
    PASS)
      if [[ -z "$DEVICE_SERIAL" ]]; then
        log "REFUSED: cannot emit PASS for $case_id — no device (CONTRACTS §117)" >&2
        status="BLOCKED — no device"
      else
        CASE_PASS=$((CASE_PASS + 1))
      fi
      ;;
    FAIL)
      CASE_FAIL=$((CASE_FAIL + 1))
      ;;
    BLOCKED|BLOCKED_EMULATOR|BLOCKED_ENGINE|BLOCKED_MANUAL)
      if [[ -z "$DEVICE_SERIAL" ]]; then status="BLOCKED — no device"; fi
      CASE_BLOCKED=$((CASE_BLOCKED + 1))
      ;;
    *) die "emit: unknown status '$status'" ;;
  esac
  printf '| %s | %s | %s | %s |\n' "$case_id" "$CURRENT_MATRIX" "$status" "$detail"
}

summary() {
  log "summary: total=$CASE_TOTAL pass=$CASE_PASS fail=$CASE_FAIL blocked=$CASE_BLOCKED"
  printf '\n## Summary — %s\n\n' "$CURRENT_MATRIX"
  printf -- '- total: %d\n- PASS: %d\n- FAIL: %d\n- BLOCKED: %d\n' \
    "$CASE_TOTAL" "$CASE_PASS" "$CASE_FAIL" "$CASE_BLOCKED"
}

# ---------------------------------------------------------------------------
# Common adb step primitives (all target the selected device explicitly).
# ---------------------------------------------------------------------------
adbx() { adb -s "$DEVICE_SERIAL" "$@"; }

adb_wait_for_device() { adb -s "$DEVICE_SERIAL" wait-for-device; }

adb_clear_logcat() { adbx logcat -c; }

adb_dump_logcat() { adbx logcat -d -t 500; }

adb_force_stop() { adbx shell am force-stop "$PKG"; }

adb_start_app() { adbx shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null; }

adb_home() { adbx shell input keyevent KEYCODE_HOME; }

adb_lock() { adbx shell input keyevent KEYCODE_POWER; }

adb_unlock() {
  adbx shell input keyevent KEYCODE_WAKEUP
  adbx shell input swipe 300 1000 300 300
}

adb_reboot() {
  adbx reboot
  adb -s "$DEVICE_SERIAL" wait-for-device
  # wait-for-device returns when the daemon is up, not when the system is ready.
  for i in $(seq 1 60); do
    local boot
    boot="$(adbx shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
    [[ "$boot" == "1" ]] && return 0
    sleep 2
  done
  die "device did not finish booting after reboot"
}

adb_grant() { adbx shell pm grant "$PKG" "$1"; }

adb_revoke() { adbx shell pm revoke "$PKG" "$1"; }

adb_dumpsys_package() { adbx shell dumpsys package "$PKG"; }

adb_dumpsys_fgs() { adbx shell dumpsys activity services "$PKG"; }

adb_dumpsys_notification() { adbx shell dumpsys notification --noredact; }

adb_dumpsys_connectivity() { adbx shell dumpsys connectivity; }

adb_enable_wifi() { adbx shell svc wifi enable; }

adb_disable_wifi() { adbx shell svc wifi disable; }

adb_enable_data() { adbx shell svc data enable; }

adb_disable_data() { adbx shell svc data disable; }

adb_airplane_on()  { adbx shell settings put global airplane_mode_on 1; adbx shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true; }

adb_airplane_off() { adbx shell settings put global airplane_mode_on 0; adbx shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false; }

adb_battery_unplug() { adbx shell dumpsys battery unplug; }

adb_battery_reset() { adbx shell dumpsys battery reset; }

adb_doze_enter() { adbx shell dumpsys deviceidle force-idle; }

adb_doze_exit() { adbx shell dumpsys deviceidle step; }

adb_fillex() { adbx shell dd if=/dev/zero of="$1" bs=1m count="$2"; }

adb_netstate() { adbx shell dumpsys connectivity | grep -E 'NetworkAgentInfo|NetworkInfo|Active default network' || true; }

# ---------------------------------------------------------------------------
# Doc helper: append a rendered results table to DEVICE_TEST_RESULTS.md.
# Never called from a no-device run.
# ---------------------------------------------------------------------------
append_results() {
  {
    printf '\n### %s — %s\n\n' "$CURRENT_MATRIX" "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf '| Case | Matrix | Result | Detail |\n'
    printf '|---|---|---|---|\n'
    cat "$1"
  } >> "$RESULTS_FILE"
  log "appended results to $RESULTS_FILE"
}
