---
name: android-storage-framework
description: SAF document/document-tree/create-document flows and stream-safe URI handling
---

# Skill: android-storage-framework

## 1. Purpose

SAF document/document-tree/create-document flows and stream-safe URI handling

## 2. Procedures

1. Never convert content:// URIs to file paths; treat URIs as opaque handles.
2. Use takePersistableUriPermission only after the user grants it; catch SecurityException on revocation.
3. Stream via ContentResolver.openInputStream/openOutputStream with bounded buffers; never load whole files into memory.
4. Check available space before receiving; surface read-only provider failures distinctly.
5. Offer Downloads via MediaStore/Downloads where appropriate without requesting all-files access.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Never convert content:// URIs to file paths; treat URIs as opaque handles.
2. Use takePersistableUriPermission only after the user grants it; catch SecurityException on revocation.
3. Stream via ContentResolver.openInputStream/openOutputStream with bounded buffers; never load whole files into memory.
4. Check available space before receiving; surface read-only provider failures distinctly.
5. Offer Downloads via MediaStore/Downloads where appropriate without requesting all-files access.

## 5. Completion criteria

- compile + JVM unit tests for URI validation + documented SAF flow matrix
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
