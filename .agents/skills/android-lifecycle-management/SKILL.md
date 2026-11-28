---
name: android-lifecycle-management
description: Lifecycle-aware components surviving recreation, backgrounding and process death
---

# Skill: android-lifecycle-management

## 1. Purpose

Lifecycle-aware components surviving recreation, backgrounding and process death

## 2. Procedures

1. Own long-running work in a foreground service, never in an Activity or ViewModel.
2. Collect flows with repeatOnLifecycle(Lifecycle.State.STARTED) in Compose.
3. Persist minimal transfer metadata often enough to reconstruct UI state after death.
4. Report interrupted transfers explicitly; never claim a socket survived process death.
5. Handle configuration changes, permission revocation and task removal without duplicate jobs.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Own long-running work in a foreground service, never in an Activity or ViewModel.
2. Collect flows with repeatOnLifecycle(Lifecycle.State.STARTED) in Compose.
3. Persist minimal transfer metadata often enough to reconstruct UI state after death.
4. Report interrupted transfers explicitly; never claim a socket survived process death.
5. Handle configuration changes, permission revocation and task removal without duplicate jobs.

## 5. Completion criteria

- compile + lifecycle unit tests (fakes) + documented process-death matrix
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
