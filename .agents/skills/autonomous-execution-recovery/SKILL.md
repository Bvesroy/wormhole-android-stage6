---
name: autonomous-execution-recovery
description: Resumable execution ledger discipline across interruptions
---

# Skill: autonomous-execution-recovery

## 1. Purpose

Resumable execution ledger discipline across interruptions

## 2. Procedures

1. Keep one persistent ledger with task ID, agent, status, dependencies, files, tests, evidence and defects.
2. Write ledger entries before implementation begins; update on every state change.
3. After interruption, re-read the ledger and resume the first non-terminal task.
4. Never upgrade a task to VERIFIED without command output evidence.
5. Escalate blockers explicitly and continue all independent work.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Keep one persistent ledger with task ID, agent, status, dependencies, files, tests, evidence and defects.
2. Write ledger entries before implementation begins; update on every state change.
3. After interruption, re-read the ledger and resume the first non-terminal task.
4. Never upgrade a task to VERIFIED without command output evidence.
5. Escalate blockers explicitly and continue all independent work.

## 5. Completion criteria

- ledger file present + statuses match artifacts + no unverified claims
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
