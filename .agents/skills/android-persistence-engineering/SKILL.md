---
name: android-persistence-engineering
description: Room schema, DAO, repositories and non-destructive history deletion
---

# Skill: android-persistence-engineering

## 1. Purpose

Room schema, DAO, repositories and non-destructive history deletion

## 2. Procedures

1. Store metadata only: no secrets, keys, plaintext or file contents.
2. Index transfer_id, status and start_time for history search/filter.
3. Distinguish deleting a history row from deleting a user file; never delete user files on history clear.
4. Use atomic transactions for state transitions and idempotent upserts for progress.
5. Provide a fake repository for JVM tests; migrate with explicit version upgrades.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Store metadata only: no secrets, keys, plaintext or file contents.
2. Index transfer_id, status and start_time for history search/filter.
3. Distinguish deleting a history row from deleting a user file; never delete user files on history clear.
4. Use atomic transactions for state transitions and idempotent upserts for progress.
5. Provide a fake repository for JVM tests; migrate with explicit version upgrades.

## 5. Completion criteria

- compile + DAO unit tests + schema/no-secret static scan
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
