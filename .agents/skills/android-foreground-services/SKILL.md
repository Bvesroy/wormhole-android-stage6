---
name: android-foreground-services
description: Correct foreground-service type, permissions, lifecycle and notification for active transfers
---

# Skill: android-foreground-services

## 1. Purpose

Correct foreground-service type, permissions, lifecycle and notification for active transfers

## 2. Procedures

1. Read current Android service-type rules for the chosen target SDK before coding (Android 14+ requires type; Android 15+ restricts dataSync).
2. Use android:foregroundServiceType="specialUse" or "dataSync" only with a justified, declared use case; document the choice.
3. Start from a user-visible action; call ServiceCompat.startForeground with the correct type bitmask.
4. Publish an ongoing notification FIRST; cancel it on stop; handle task removal according to transfer policy.
5. Cancel the notification's PendingIntents with FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Read current Android service-type rules for the chosen target SDK before coding (Android 14+ requires type; Android 15+ restricts dataSync).
2. Use android:foregroundServiceType="specialUse" or "dataSync" only with a justified, declared use case; document the choice.
3. Start from a user-visible action; call ServiceCompat.startForeground with the correct type bitmask.
4. Publish an ongoing notification FIRST; cancel it on stop; handle task removal according to transfer policy.
5. Cancel the notification's PendingIntents with FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT.

## 5. Completion criteria

- compile + static FGS manifest/service audit + lifecycle unit tests with Robolectric or fakes
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
