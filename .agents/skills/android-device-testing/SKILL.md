---
name: android-device-testing
description: Device/emulator verification with honest blocked-status recording
---

# Skill: android-device-testing

## 1. Purpose

Device/emulator verification with honest blocked-status recording

## 2. Procedures

1. Enumerate devices with adb devices before claiming any runtime test.
2. Test API 34/35+ on physical devices where available; emulators alone do not establish cellular behavior.
3. Exercise lifecycle matrix: foreground/background/lock/recreate/kill/reboot.
4. Exercise storage, notification, sharing and network transition matrices from the mission.
5. Record every unexecuted case as outstanding; never synthesize results.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Enumerate devices with adb devices before claiming any runtime test.
2. Test API 34/35+ on physical devices where available; emulators alone do not establish cellular behavior.
3. Exercise lifecycle matrix: foreground/background/lock/recreate/kill/reboot.
4. Exercise storage, notification, sharing and network transition matrices from the mission.
5. Record every unexecuted case as outstanding; never synthesize results.

## 5. Completion criteria

- adb evidence file + per-case PASS/FAIL/BLOCKED table
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
