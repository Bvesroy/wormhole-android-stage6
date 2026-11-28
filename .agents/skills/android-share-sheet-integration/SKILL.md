---
name: android-share-sheet-integration
description: ACTION_SEND / SEND_MULTIPLE intake with strict URI validation
---

# Skill: android-share-sheet-integration

## 1. Purpose

ACTION_SEND / SEND_MULTIPLE intake with strict URI validation

## 2. Procedures

1. Declare only the MIME types actually supported; keep the receiving activity exported with a permission-safe contract.
2. Validate intent action, type, ClipData/item URIs, and flags before touching content.
3. Do not trust supplied display names; derive safe names and reject traversal characters.
4. Stream each URI through ContentResolver into the transfer engine with bounded buffers.
5. Reject revoked URI grants gracefully and report a typed error.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Declare only the MIME types actually supported; keep the receiving activity exported with a permission-safe contract.
2. Validate intent action, type, ClipData/item URIs, and flags before touching content.
3. Do not trust supplied display names; derive safe names and reject traversal characters.
4. Stream each URI through ContentResolver into the transfer engine with bounded buffers.
5. Reject revoked URI grants gracefully and report a typed error.

## 5. Completion criteria

- compile + intent-validation unit tests (malformed/oversized/revoked)
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
