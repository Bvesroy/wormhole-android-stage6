---
name: android-native-architecture
description: Modular Kotlin/Jetpack Compose app architecture with strict dependency boundaries
---

# Skill: android-native-architecture

## 1. Purpose

Modular Kotlin/Jetpack Compose app architecture with strict dependency boundaries

## 2. Procedures

1. Map every module to an owning directory; app depends on feature/platform/data/core, never the reverse.
2. Expose Android capabilities through interfaces with fake implementations for JVM unit tests.
3. Keep protocol/crypto engines free of Android imports; wrap them in platform adapters.
4. Define the immutable public UI-facing model (states/events) before writing any Composable.
5. Record every architecture decision as an ADR with alternatives and consequences.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Map every module to an owning directory; app depends on feature/platform/data/core, never the reverse.
2. Expose Android capabilities through interfaces with fake implementations for JVM unit tests.
3. Keep protocol/crypto engines free of Android imports; wrap them in platform adapters.
4. Define the immutable public UI-facing model (states/events) before writing any Composable.
5. Record every architecture decision as an ADR with alternatives and consequences.

## 5. Completion criteria

- compile + dependency-direction check + ADR presence
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
