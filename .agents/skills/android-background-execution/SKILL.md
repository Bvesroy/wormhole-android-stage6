---
name: android-background-execution
description: Background transfer lifecycle within modern Android restrictions
---

# Skill: android-background-execution

## 1. Purpose

Background transfer lifecycle within modern Android restrictions

## 2. Procedures

1. Use a foreground service for active real-time transfers; WorkManager only for deferred maintenance.
2. Account for Android 14+ FGS type rules and Android 15+ dataSync limits with documented behavior.
3. Avoid wake locks unless measured necessary; release them on transfer completion or failure.
4. Handle Doze and battery optimization by reporting accurate degraded states, not by bypassing OS policy.
5. Stop the service and release sockets/streams on terminal transfer states.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Use a foreground service for active real-time transfers; WorkManager only for deferred maintenance.
2. Account for Android 14+ FGS type rules and Android 15+ dataSync limits with documented behavior.
3. Avoid wake locks unless measured necessary; release them on transfer completion or failure.
4. Handle Doze and battery optimization by reporting accurate degraded states, not by bypassing OS policy.
5. Stop the service and release sockets/streams on terminal transfer states.

## 5. Completion criteria

- compile + static background-behavior audit + measured battery methodology doc
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
