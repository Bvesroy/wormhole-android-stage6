---
name: android-permission-security
description: Least-privilege Android permission and exported-component model
---

# Skill: android-permission-security

## 1. Purpose

Least-privilege Android permission and exported-component model

## 2. Procedures

1. Request only INTERNET, POST_NOTIFICATIONS, FOREGROUND_SERVICE* and service-type permissions actually needed.
2. Never request contacts, location, microphone, camera, accessibility or all-files access for this feature.
3. Set android:exported explicitly on every component; keep internal services private.
4. Use FLAG_IMMUTABLE PendingIntents and validate all external inputs at the boundary.
5. Audit deep links, provider grants and temporary files for data leakage.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Request only INTERNET, POST_NOTIFICATIONS, FOREGROUND_SERVICE* and service-type permissions actually needed.
2. Never request contacts, location, microphone, camera, accessibility or all-files access for this feature.
3. Set android:exported explicitly on every component; keep internal services private.
4. Use FLAG_IMMUTABLE PendingIntents and validate all external inputs at the boundary.
5. Audit deep links, provider grants and temporary files for data leakage.

## 5. Completion criteria

- compile + manifest permission diff + exported-component review
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
