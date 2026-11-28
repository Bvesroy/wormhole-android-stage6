# Stage 6 Device Test Results

Owner: J1 (Team J). Status: **BLOCKED — no device**. Verified 2026-11-27 (UTC).

This file records only what was actually observed. No runtime Android case has
been executed. There are **zero PASS claims** in this document.

## 1. Preflight evidence (exact output captured)

Command run by this agent from the workspace root:

```
$ adb devices
List of devices attached

```

Exit status: 0. There is no line whose second field is `device`; therefore no
device is attached and no runtime case may be claimed. Every harness in
`tests/device-integration/` begins with `adb devices` and refuses to emit PASS
when this is the output (ANDROID/CONTRACTS.md §117; see `common.sh:preflight`).

Additional environment facts captured at the same time:

```
$ adb devices -l
List of devices attached

$ ls -la ~/.android/avd/
total 8
drwxr-xr-x   3 bves  staff    96 20 Nov 20:51 .
drwxr-x---  12 bves  staff   384 21 Oct 12:52 ..
-rw-r--r--   1 bves  staff   110 21 Oct 12:52 kitkat19.ini

$ which emulator
emulator not found
not in PATH

$ echo "ANDROID_HOME=${ANDROID_HOME:-<unset>}"
ANDROID_HOME=<unset>
$ echo "ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-<unset>}"
ANDROID_SDK_ROOT=<unset>
```

`adb` itself is present: `/opt/homebrew/bin/adb`, Android Debug Bridge 1.0.41,
version 37.0.1-15733141, running on Darwin 27.0.0 (arm64). The toolchain exists;
the **device does not**.

## 2. Harness run attempt

```
$ tests/device-integration/run_all.sh
[2026-11-27T18:07:00Z] === Stage 6 device-integration master runner ===
[2026-11-27T18:07:00Z] matrix=MASTER
[2026-11-27T18:07:00Z] workspace=/Users/bves/Developer/Projects/wormhole-android-stage6
$ adb devices
List of devices attached
[2026-11-27T18:07:00Z] NO DEVICE ATTACHED — refusing to execute runtime cases.
[2026-11-27T18:07:00Z] Every runtime case MUST be recorded BLOCKED — no device.
[2026-11-27T18:07:00Z] No PASS result can be produced by this harness in this state.
```

The master runner stopped at preflight and executed no matrix. The harness is
real and runnable (`bash -n` clean for all 7 shell files); it simply has no
device to drive.

## 3. Runtime case ledger — every case BLOCKED

All 61 cases below are `BLOCKED — no device`. No case was run, so no PASS or
FAIL is asserted. The "Exact adb command" column is what the harness *would*
execute once a device exists; see `tests/device-integration/README.md` for the
full command catalogue and per-case detail strings.

### 3.1 Android version matrix (7 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| DEV-01 | Android 14 (API 34) coverage | `adb -s "$SERIAL" shell getprop ro.build.version.sdk` | BLOCKED — no device |
| DEV-02 | Android 15+ (API 35) coverage | `adb -s "$SERIAL" shell getprop ro.build.version.release` | BLOCKED — no device |
| DEV-03 | dataSync FGS type bitmask on API 34+ | `adb -s "$SERIAL" shell dumpsys activity services "$PKG"` | BLOCKED — no device |
| DEV-04 | No dataSync FGS from BOOT_COMPLETED (Android 15) | `adb -s "$SERIAL" reboot` + `adb -s "$SERIAL" shell dumpsys activity services "$PKG"` | BLOCKED — no device |
| DEV-05 | Android 15 6h/24h dataSync budget / onTimeout | `adb -s "$SERIAL" shell dumpsys activity services "$PKG"` | BLOCKED — no device |
| DEV-06 | Declared permission set; no forbidden permissions | `adb -s "$SERIAL" shell dumpsys package "$PKG"` | BLOCKED — no device |
| DEV-07 | minSdk 26 / targetSdk 35 runtime manifestation | `adb -s "$SERIAL" shell getprop ro.build.version.sdk` | BLOCKED — no device |

### 3.2 Lifecycle matrix (11 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| LC-01 | Foreground start posts ongoing notification | `adb -s "$SERIAL" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1` | BLOCKED — no device |
| LC-02 | Background via HOME keeps FGS alive | `adb -s "$SERIAL" shell input keyevent KEYCODE_HOME` | BLOCKED — no device |
| LC-03 | Screen lock keeps FGS + notification | `adb -s "$SERIAL" shell input keyevent KEYCODE_POWER` | BLOCKED — no device |
| LC-04 | Screen unlock / keyguard dismiss | `adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP`; `adb -s "$SERIAL" shell input swipe 300 1000 300 300` | BLOCKED — no device |
| LC-05 | Activity recreate reattaches coordinator | `adb -s "$SERIAL" shell am force-stop "$PKG"` + relaunch | BLOCKED — no device |
| LC-06 | Process kill mid-transfer → INTERRUPTED/RECOVERING | `adb -s "$SERIAL" shell am force-stop "$PKG"` | BLOCKED — no device |
| LC-07 | Reboot does not auto-start dataSync FGS | `adb -s "$SERIAL" reboot`; `adb -s "$SERIAL" wait-for-device` | BLOCKED — no device |
| LC-08 | Task removal (swipe away) keeps active transfer | `adb -s "$SERIAL" shell input keyevent KEYCODE_HOME` + manual swipe | BLOCKED — no device |
| LC-09 | Doze / force-idle | `adb -s "$SERIAL" shell dumpsys deviceidle force-idle` | BLOCKED — no device |
| LC-10 | 6h dataSync budget → stopSelf (Android 15) | `adb -s "$SERIAL" shell dumpsys activity services "$PKG"` | BLOCKED — no device |
| LC-11 | Notification removed exactly on stop | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |

### 3.3 Storage matrix (12 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| ST-01 | Internal storage destination (opaque content URI) | `adb -s "$SERIAL" shell am start -a android.intent.action.OPEN_DOCUMENT -t '*/*'` | BLOCKED — no device |
| ST-02 | External SD destination | SAF picker (manual) | BLOCKED — no device |
| ST-03 | `ACTION_OPEN_DOCUMENT` source stream, 64 KiB bounded buffer | `adb -s "$SERIAL" shell am start -a android.intent.action.OPEN_DOCUMENT -t '*/*'` | BLOCKED — no device |
| ST-04 | `ACTION_OPEN_DOCUMENT_TREE` persistable grant | `adb -s "$SERIAL" shell am start -a android.intent.action.OPEN_DOCUMENT_TREE` | BLOCKED — no device |
| ST-05 | `ACTION_CREATE_DOCUMENT` opaque destination | `adb -s "$SERIAL" shell am start -a android.intent.action.CREATE_DOCUMENT -t '*/*'` | BLOCKED — no device |
| ST-06 | URI permission revoke → URI_REVOKED | `adb -s "$SERIAL" shell pm revoke "$PKG" <uri-permission>` | BLOCKED — no device |
| ST-07 | Insufficient space → INSUFFICIENT_SPACE | `adb -s "$SERIAL" shell dd if=/dev/zero of=/sdcard/fill bs=1m count=N` | BLOCKED — no device |
| ST-08 | Read-only destination → STORAGE failure | SAF picker (manual) | BLOCKED — no device |
| ST-09 | `SecurityException` on revoked URI caught | `adb -s "$SERIAL" shell pm revoke "$PKG" <uri-permission>` | BLOCKED — no device |
| ST-10 | History delete never deletes user files | `adb -s "$SERIAL" shell ls <dir>` before/after | BLOCKED — no device |
| ST-11 | Safe display names; no path leak | `adb -s "$SERIAL" logcat -d -t 500` | BLOCKED — no device |
| ST-12 | No broad storage permissions declared | `adb -s "$SERIAL" shell dumpsys package "$PKG"` | BLOCKED — no device |

### 3.4 Notification matrix (11 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| NT-01 | Grant POST_NOTIFICATIONS; channels created | `adb -s "$SERIAL" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS` | BLOCKED — no device |
| NT-02 | Deny POST_NOTIFICATIONS; no crash | `adb -s "$SERIAL" shell pm revoke "$PKG" android.permission.POST_NOTIFICATIONS` | BLOCKED — no device |
| NT-03 | Progress throttled ≤5 Hz, on change only | `adb -s "$SERIAL" shell dumpsys notification --noredact` sampled | BLOCKED — no device |
| NT-04 | Cancel action stops FGS | `adb -s "$SERIAL" shell am broadcast -a <CANCEL_ACTION>` | BLOCKED — no device |
| NT-05 | Completion notification, secret-free | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |
| NT-06 | Failure notification, typed FailureCategory | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |
| NT-07 | Incoming offer ACCEPT/REJECT actions | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |
| NT-08 | Active CANCEL/OPEN actions, immutable flags | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |
| NT-09 | Action after restart | `adb -s "$SERIAL" reboot` + replay PendingIntent | BLOCKED — no device |
| NT-10 | Notification removed on stop | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |
| NT-11 | No file content/secret in text or extras | `adb -s "$SERIAL" shell dumpsys notification --noredact` | BLOCKED — no device |

### 3.5 Sharing matrix (10 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| SH-01 | `ACTION_SEND` single content stream | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM content://...` | BLOCKED — no device |
| SH-02 | `ACTION_SEND_MULTIPLE` (≤100 items) | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND_MULTIPLE -t '*/*' --eua android.intent.extra.STREAM content://...` | BLOCKED — no device |
| SH-03 | `EXTRA_TEXT` plain text | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'hello'` | BLOCKED — no device |
| SH-04 | MIME filter `*/*` + DEFAULT category | `adb -s "$SERIAL" shell dumpsys package "$PKG"` | BLOCKED — no device |
| SH-05 | Large item >4 GiB rejected | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND --eu android.intent.extra.STREAM content://<large>` | BLOCKED — no device |
| SH-06 | Revoked stream grant → URI_REVOKED | `adb -s "$SERIAL" shell pm revoke "$PKG" <uri-permission>` | BLOCKED — no device |
| SH-07 | ClipData-backed streams | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND_MULTIPLE --eua android.intent.extra.STREAM content://...` | BLOCKED — no device |
| SH-08 | No `READ_EXTERNAL_STORAGE` requested | `adb -s "$SERIAL" shell dumpsys package "$PKG"` | BLOCKED — no device |
| SH-09 | Safe display names from shared URI | `adb -s "$SERIAL" logcat -d -t 500` | BLOCKED — no device |
| SH-10 | Malformed intent fails fast | `adb -s "$SERIAL" shell am start -a android.intent.action.SEND` | BLOCKED — no device |

### 3.6 Networking matrix (10 cases)

| Case | Scenario | Exact adb command (when a device exists) | Result |
|---|---|---|---|
| NW-01 | Wi-Fi only; VALIDATED + INTERNET callback | `adb -s "$SERIAL" shell svc wifi enable`; `adb -s "$SERIAL" shell svc data disable` | BLOCKED — no device |
| NW-02 | Cellular only (physical SIM REQUIRED) | `adb -s "$SERIAL" shell svc wifi disable`; `adb -s "$SERIAL" shell svc data enable` | BLOCKED — no device |
| NW-03 | Wi-Fi→cellular handoff (physical SIM REQUIRED) | toggle `svc wifi` / `svc data` mid-transfer | BLOCKED — no device |
| NW-04 | Network loss → DEGRADED | `adb -s "$SERIAL" shell settings put global airplane_mode_on 1`; `adb -s "$SERIAL" shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true` | BLOCKED — no device |
| NW-05 | Recovery → RECOVERING/ACTIVE | `adb -s "$SERIAL" shell settings put global airplane_mode_on 0`; `adb -s "$SERIAL" shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false` | BLOCKED — no device |
| NW-06 | No polling; `registerDefaultNetworkCallback` | `adb -s "$SERIAL" shell dumpsys connectivity` | BLOCKED — no device |
| NW-07 | Transport flags; no private network details in logs | `adb -s "$SERIAL" shell dumpsys connectivity` | BLOCKED — no device |
| NW-08 | Bridge to engine recovery | requires Stage 4 engine (ENGINE_UNAVAILABLE today) | BLOCKED — no device |
| NW-09 | Airplane toggle during SAF-backed transfer | `adb -s "$SERIAL" shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true` | BLOCKED — no device |
| NW-10 | Network logs secret-free | `adb -s "$SERIAL" logcat -d -t 500` | BLOCKED — no device |

## 4. Counts

| Metric | Count |
|---|---|
| Runtime cases enumerated | 61 |
| PASS | 0 |
| FAIL | 0 |
| BLOCKED — no device | 61 |
| adb devices lines showing a device | 0 |

## 5. Physical-device caveat (emulator is insufficient)

An emulator **cannot** satisfy these cases and they must remain BLOCKED even
if an AVD is later started:

- **NW-02 cellular-only transport** — no real SIM/carrier data connection.
- **NW-03 Wi-Fi↔cellular handoff** — no real radio handoff semantics.
- Real **doze/Doze-maintenance, OEM battery optimization, lock/keyguard
  behavior, and foreground-service process-kill behavior** differ materially
  from the emulator and require a physical device.
- Real **SAF document providers** (external SD, cloud providers) and real
  carrier network callbacks likewise need hardware.

The harness detects `ro.build.product` containing `emulator`, `generic`, or
`sdk` and labels those cases `BLOCKED_EMULATOR`. The current machine has no
emulator binary and only a stale `kitkat19.ini` AVD config, so there is not even
an emulator to run today.

## 6. What is required to unblock

1. Attach a physical Android 14 (API 34) and Android 15+ (API 35) device with
   USB debugging authorized; confirm `adb devices` shows `<serial>	device`.
2. Install the app build under test (`adb -s "$SERIAL" install -r <apk>`) once
   the Stage 4/5 engines exist; today the coordinator reports
   `BLOCKED_ENGINE_UNAVAILABLE`, so end-to-end transfer cases stay BLOCKED.
3. Run `tests/device-integration/run_all.sh` and paste its per-matrix tables
   here, replacing this ledger's BLOCKED rows only where real adb evidence
   exists.
