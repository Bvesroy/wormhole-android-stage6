# Stage 6 Device-Integration Harness Plan

Owner: J1 (Team J). Exclusive ownership: `tests/device-integration/**` and
`ANDROID/DEVICE_TEST_RESULTS.md`.

## 0. Ground rules (non-negotiable)

1. **Every script begins with `adb devices`.** `common.sh:preflight()` runs it
   before any other adb operation and captures the exact output. Each matrix
   script and the master runner call `preflight` as their first action.
2. **No device ⇒ no PASS.** `preflight` returns 1 when `adb devices` has no line
   whose second field is exactly `device`. All runtime cases are then emitted
   as `BLOCKED — no device`. `emit PASS` double-checks `DEVICE_SERIAL` and
   downgrades to BLOCKED if empty, so PASS is structurally impossible without
   a device (ANDROID/CONTRACTS.md §117).
3. **Emulator is insufficient for cellular.** `ro.build.product` containing
   `emulator`/`generic`/`sdk` marks Wi-Fi↔cellular handoff and real cellular
   transport cases as `BLOCKED_EMULATOR`; they require a physical SIM device.
4. **The Stage 4/5 engines do not exist on disk.** Any case that would require
   a live transfer (network recovery bridging, end-to-end byte verification)
   is `BLOCKED_ENGINE` / `BLOCKED_MANUAL` and cannot be PASS even with a device.
5. **No invented results.** Only adb output actually captured is quoted.

## 1. Files

| File | Purpose |
|---|---|
| `common.sh` | preflight (`adb devices` first), device guards, adb primitives, result counters |
| `run_all.sh` | master runner; stops at preflight if no device |
| `device_matrix.sh` | Android 14 / 15+ API-level cases (DEV-01..07) |
| `lifecycle.sh` | foreground/background/lock/recreate/kill/reboot (LC-01..11) |
| `storage.sh` | internal/external/SAF doc/tree/revoke/space/read-only (ST-01..12) |
| `notifications.sh` | grant/deny/progress/cancel/completion/failure/action-after-restart (NT-01..11) |
| `sharing.sh` | single/multiple/text/MIME/large/revoked (SH-01..10) |
| `networking.sh` | Wi-Fi/cellular/handoff/loss/recovery (NW-01..10) |

Total runtime cases: **7 + 11 + 12 + 11 + 10 + 10 = 61**.

## 2. Invocation

```bash
# From workspace root
tests/device-integration/run_all.sh

# Or one matrix at a time
tests/device-integration/lifecycle.sh
PKG=com.your.app tests/device-integration/lifecycle.sh

# Optional: redirect results away from the canonical results doc (test only)
RESULTS_FILE=/tmp/probe.md tests/device-integration/run_all.sh
```

Variables: `PKG` (default `com.example.wormhole`), `APP_ACTIVITY`,
`FGS_SERVICE`, `RESULTS_FILE`.

## 3. Exact adb command catalogue

All commands target the single device selected from `adb devices` via
`adb -s "$DEVICE_SERIAL"`.

### Preflight / OS version
```bash
adb devices
adb devices -l
adb -s "$SERIAL" shell getprop ro.build.version.sdk
adb -s "$SERIAL" shell getprop ro.build.version.release
adb -s "$SERIAL" shell getprop ro.build.product
```

### Lifecycle
```bash
adb -s "$SERIAL" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1
adb -s "$SERIAL" shell input keyevent KEYCODE_HOME
adb -s "$SERIAL" shell input keyevent KEYCODE_POWER      # lock
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP     # unlock
adb -s "$SERIAL" shell input swipe 300 1000 300 300      # dismiss keyguard
adb -s "$SERIAL" shell am force-stop "$PKG"              # recreate / kill
adb -s "$SERIAL" reboot
adb -s "$SERIAL" wait-for-device
adb -s "$SERIAL" shell getprop sys.boot_completed        # poll until 1
adb -s "$SERIAL" shell dumpsys deviceidle force-idle     # Doze
adb -s "$SERIAL" shell dumpsys deviceidle step
adb -s "$SERIAL" shell dumpsys activity services "$PKG"  # FGS state
```

### Storage (SAF picker requires a human; adb only launches it)
```bash
adb -s "$SERIAL" shell am start -a android.intent.action.OPEN_DOCUMENT -t '*/*'
adb -s "$SERIAL" shell am start -a android.intent.action.OPEN_DOCUMENT_TREE
adb -s "$SERIAL" shell am start -a android.intent.action.CREATE_DOCUMENT -t '*/*'
adb -s "$SERIAL" shell pm revoke "$PKG" <uri-permission>
adb -s "$SERIAL" shell dd if=/dev/zero of=/sdcard/fill bs=1m count=N
adb -s "$SERIAL" shell dumpsys package "$PKG"
```

### Notifications
```bash
adb -s "$SERIAL" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb -s "$SERIAL" shell pm revoke "$PKG" android.permission.POST_NOTIFICATIONS
adb -s "$SERIAL" shell dumpsys notification --noredact
adb -s "$SERIAL" logcat -d -t 500
```

### Sharing
```bash
adb -s "$SERIAL" shell am start -a android.intent.action.SEND -t image/png \
  --eu android.intent.extra.STREAM content://... "$PKG/.ShareActivity"
adb -s "$SERIAL" shell am start -a android.intent.action.SEND_MULTIPLE \
  -t '*/*' --eua android.intent.extra.STREAM content://... "$PKG/.ShareActivity"
adb -s "$SERIAL" shell am start -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT 'hello' "$PKG/.ShareActivity"
```

### Networking
```bash
adb -s "$SERIAL" shell svc wifi enable
adb -s "$SERIAL" shell svc wifi disable
adb -s "$SERIAL" shell svc data enable
adb -s "$SERIAL" shell svc data disable
adb -s "$SERIAL" shell settings put global airplane_mode_on 1
adb -s "$SERIAL" shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true
adb -s "$SERIAL" shell settings put global airplane_mode_on 0
adb -s "$SERIAL" shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false
adb -s "$SERIAL" shell dumpsys connectivity
```

## 4. Case → expected observation map

| Matrix | Cases | Expected on a real device |
|---|---|---|
| Android version | DEV-01..07 | API 34/35; correct FGS type bitmask; no forbidden perms; no BOOT_COMPLETED FGS |
| Lifecycle | LC-01..11 | FGS survives background/lock; coordinator reattaches after recreate/kill; reboot does not auto-launch dataSync |
| Storage | ST-01..12 | Opaque `content://` only; persistable grants; typed URI_REVOKED / INSUFFICIENT_SPACE / STORAGE errors |
| Notifications | NT-01..11 | Two channels; ≤5 Hz progress; secret-free text/extras; cancel/completion/failure correct; actions survive restart |
| Sharing | SH-01..10 | SEND/SEND_MULTIPLE with grants; ≤100 items; ≤4 GiB/item; revoked grant → typed error |
| Networking | NW-01..10 | VALIDATED+INTERNET callback; DEGRADED on loss; RECOVERING→ACTIVE on handoff (physical SIM only) |

Each case detail string in the scripts records the concrete adb command and
the app-side observation required. Cases needing manual visual confirmation or
a non-existent engine are marked `BLOCKED_MANUAL` / `BLOCKED_ENGINE` rather than
falsely PASS.

## 5. Results template

Paste into `ANDROID/DEVICE_TEST_RESULTS.md` for each executed matrix:

```markdown
## <MATRIX> — <UTC timestamp>

Device serial: <from adb devices>
API level: <ro.build.version.sdk>
ro.build.product: <...>

Exact adb devices output at run start:

```
$ adb devices
List of devices attached
<serial>	device
```

| Case | Matrix | Result | Detail |
|---|---|---|---|
| DEV-01 | ANDROID_VERSION | PASS | ro.build.version.sdk=35 ... |
| DEV-02 | ANDROID_VERSION | BLOCKED — no device | ... |

Summary: total=7 pass=0 fail=0 blocked=7
```

When there is no device, the canonical results doc contains only the exact
`adb devices` output and the statement that every runtime case is BLOCKED —
no device. That is the state recorded today.
