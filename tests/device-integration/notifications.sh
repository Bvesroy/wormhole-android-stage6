#!/usr/bin/env bash
# Matrix: notifications (grant / deny / progress / cancel / completion / failure / action-after-restart).
# BEGINS with `adb devices`. No device => every case BLOCKED, zero PASS.
# Notification channel inspection via `adb shell dumpsys notification --noredact`.

set -uo pipefail
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

if ! preflight "NOTIFICATIONS"; then
  out="$HARNESS_DIR/results_notifications.tsv"; : > "$out"
  for id in NT-01 NT-02 NT-03 NT-04 NT-05 NT-06 NT-07 NT-08 NT-09 NT-10 NT-11; do
    emit BLOCKED "$id" "no device — adb devices showed no attached device; runtime case not executed"
  done > "$out"
  cat "$out" >&2
  summary
  exit 0
fi

out="$HARNESS_DIR/results_notifications.tsv"; : > "$out"
emit_result() { emit "$@" | tee -a "$out"; }

log "=== Notification matrix ==="

emit_result BLOCKED_MANUAL NT-01 "grant POST_NOTIFICATIONS: adb shell pm grant \$PKG android.permission.POST_NOTIFICATIONS; verify channels transfer_progress (LOW) + transfer_alerts (DEFAULT)"
emit_result BLOCKED_MANUAL NT-02 "deny POST_NOTIFICATIONS: adb shell pm revoke \$PKG android.permission.POST_NOTIFICATIONS; verify no crash and in-app status still updates"
emit_result BLOCKED_MANUAL NT-03 "progress notification throttled <=5Hz and only on change: dumpsys notification --noredact sampled over 10s"
emit_result BLOCKED_MANUAL NT-04 "cancel action: adb shell am broadcast -a <CANCEL_ACTION> ...; verify FGS stops and status CANCELLED"
emit_result BLOCKED_MANUAL NT-05 "completion notification: verify terminal state COMPLETED and notification content secret-free"
emit_result BLOCKED_MANUAL NT-06 "failure notification: verify FAILED + FailureCategory, no secrets in extras"
emit_result BLOCKED_MANUAL NT-07 "incoming offer ACCEPT/REJECT actions: verify explicit component + FLAG_IMMUTABLE|FLAG_UPDATE_CURRENT"
emit_result BLOCKED_MANUAL NT-08 "active CANCEL/OPEN actions: verify PendingIntent flags and validated extras"
emit_result BLOCKED_MANUAL NT-09 "action-after-restart: adb reboot; replay saved PendingIntent; verify no stale/invalid state crash"
emit_result BLOCKED_MANUAL NT-10 "notification removed on stop: adb shell dumpsys notification --noredact after cancel"
emit_result BLOCKED_MANUAL NT-11 "no file contents or secret in notification text/extras: dumpsys inspection"

summary
append_results "$out"
