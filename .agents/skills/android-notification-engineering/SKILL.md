---
name: android-notification-engineering
description: Notification channels, permissions, progress updates and safe actions
---

# Skill: android-notification-engineering

## 1. Purpose

Notification channels, permissions, progress updates and safe actions

## 2. Procedures

1. Create channels on Android 8+; request POST_NOTIFICATIONS at runtime on Android 13+.
2. Throttle progress updates (<=5 Hz) and only when percentage or bytes changed.
3. Never put filenames beyond a safe display name, secrets, or file content in notifications.
4. Make every action PendingIntent immutable; validate all intent extras defensively on receipt.
5. Verify actions after process recreation by rebuilding state from persisted transfer records.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Create channels on Android 8+; request POST_NOTIFICATIONS at runtime on Android 13+.
2. Throttle progress updates (<=5 Hz) and only when percentage or bytes changed.
3. Never put filenames beyond a safe display name, secrets, or file content in notifications.
4. Make every action PendingIntent immutable; validate all intent extras defensively on receipt.
5. Verify actions after process recreation by rebuilding state from persisted transfer records.

## 5. Completion criteria

- compile + no-secret static scan + notification-builder unit tests
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
