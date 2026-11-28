#!/usr/bin/env python3
"""Generate the 12 Stage 6 reusable engineering skills with the required four sections."""
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SKILLS = ROOT / ".agents" / "skills"

SPECS = {
 "android-native-architecture": ("Modular Kotlin/Jetpack Compose app architecture with strict dependency boundaries", [
   "Map every module to an owning directory; app depends on feature/platform/data/core, never the reverse.",
   "Expose Android capabilities through interfaces with fake implementations for JVM unit tests.",
   "Keep protocol/crypto engines free of Android imports; wrap them in platform adapters.",
   "Define the immutable public UI-facing model (states/events) before writing any Composable.",
   "Record every architecture decision as an ADR with alternatives and consequences."],
   "compile + dependency-direction check + ADR presence"),
 "android-foreground-services": ("Correct foreground-service type, permissions, lifecycle and notification for active transfers", [
   "Read current Android service-type rules for the chosen target SDK before coding (Android 14+ requires type; Android 15+ restricts dataSync).",
   "Use android:foregroundServiceType=\"specialUse\" or \"dataSync\" only with a justified, declared use case; document the choice.",
   "Start from a user-visible action; call ServiceCompat.startForeground with the correct type bitmask.",
   "Publish an ongoing notification FIRST; cancel it on stop; handle task removal according to transfer policy.",
   "Cancel the notification's PendingIntents with FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT."],
   "compile + static FGS manifest/service audit + lifecycle unit tests with Robolectric or fakes"),
 "android-storage-framework": ("SAF document/document-tree/create-document flows and stream-safe URI handling", [
   "Never convert content:// URIs to file paths; treat URIs as opaque handles.",
   "Use takePersistableUriPermission only after the user grants it; catch SecurityException on revocation.",
   "Stream via ContentResolver.openInputStream/openOutputStream with bounded buffers; never load whole files into memory.",
   "Check available space before receiving; surface read-only provider failures distinctly.",
   "Offer Downloads via MediaStore/Downloads where appropriate without requesting all-files access."],
   "compile + JVM unit tests for URI validation + documented SAF flow matrix"),
 "android-notification-engineering": ("Notification channels, permissions, progress updates and safe actions", [
   "Create channels on Android 8+; request POST_NOTIFICATIONS at runtime on Android 13+.",
   "Throttle progress updates (<=5 Hz) and only when percentage or bytes changed.",
   "Never put filenames beyond a safe display name, secrets, or file content in notifications.",
   "Make every action PendingIntent immutable; validate all intent extras defensively on receipt.",
   "Verify actions after process recreation by rebuilding state from persisted transfer records."],
   "compile + no-secret static scan + notification-builder unit tests"),
 "android-share-sheet-integration": ("ACTION_SEND / SEND_MULTIPLE intake with strict URI validation", [
   "Declare only the MIME types actually supported; keep the receiving activity exported with a permission-safe contract.",
   "Validate intent action, type, ClipData/item URIs, and flags before touching content.",
   "Do not trust supplied display names; derive safe names and reject traversal characters.",
   "Stream each URI through ContentResolver into the transfer engine with bounded buffers.",
   "Reject revoked URI grants gracefully and report a typed error."],
   "compile + intent-validation unit tests (malformed/oversized/revoked)"),
 "android-network-monitoring": ("ConnectivityManager/NetworkCallback based monitoring without polling", [
   "Register a default NetworkCallback; never poll network state on a timer.",
   "Read NetworkCapabilities for VALIDATED, NET_CAPABILITY_INTERNET, Wi-Fi/cellular/Ethernet transports.",
   "Treat availability as a hint, not proof of working Internet; defer to engine-level failures.",
   "Bridge onAvailable/onLost/onCapabilitiesChanged/link properties into engine recovery policies.",
   "Unregister callbacks in onStop/onDestroy and avoid leaking network details into logs."],
   "compile + callback fake-flow tests + no-polling static scan"),
 "android-lifecycle-management": ("Lifecycle-aware components surviving recreation, backgrounding and process death", [
   "Own long-running work in a foreground service, never in an Activity or ViewModel.",
   "Collect flows with repeatOnLifecycle(Lifecycle.State.STARTED) in Compose.",
   "Persist minimal transfer metadata often enough to reconstruct UI state after death.",
   "Report interrupted transfers explicitly; never claim a socket survived process death.",
   "Handle configuration changes, permission revocation and task removal without duplicate jobs."],
   "compile + lifecycle unit tests (fakes) + documented process-death matrix"),
 "android-persistence-engineering": ("Room schema, DAO, repositories and non-destructive history deletion", [
   "Store metadata only: no secrets, keys, plaintext or file contents.",
   "Index transfer_id, status and start_time for history search/filter.",
   "Distinguish deleting a history row from deleting a user file; never delete user files on history clear.",
   "Use atomic transactions for state transitions and idempotent upserts for progress.",
   "Provide a fake repository for JVM tests; migrate with explicit version upgrades."],
   "compile + DAO unit tests + schema/no-secret static scan"),
 "android-permission-security": ("Least-privilege Android permission and exported-component model", [
   "Request only INTERNET, POST_NOTIFICATIONS, FOREGROUND_SERVICE* and service-type permissions actually needed.",
   "Never request contacts, location, microphone, camera, accessibility or all-files access for this feature.",
   "Set android:exported explicitly on every component; keep internal services private.",
   "Use FLAG_IMMUTABLE PendingIntents and validate all external inputs at the boundary.",
   "Audit deep links, provider grants and temporary files for data leakage."],
   "compile + manifest permission diff + exported-component review"),
 "android-device-testing": ("Device/emulator verification with honest blocked-status recording", [
   "Enumerate devices with adb devices before claiming any runtime test.",
   "Test API 34/35+ on physical devices where available; emulators alone do not establish cellular behavior.",
   "Exercise lifecycle matrix: foreground/background/lock/recreate/kill/reboot.",
   "Exercise storage, notification, sharing and network transition matrices from the mission.",
   "Record every unexecuted case as outstanding; never synthesize results."],
   "adb evidence file + per-case PASS/FAIL/BLOCKED table"),
 "android-background-execution": ("Background transfer lifecycle within modern Android restrictions", [
   "Use a foreground service for active real-time transfers; WorkManager only for deferred maintenance.",
   "Account for Android 14+ FGS type rules and Android 15+ dataSync limits with documented behavior.",
   "Avoid wake locks unless measured necessary; release them on transfer completion or failure.",
   "Handle Doze and battery optimization by reporting accurate degraded states, not by bypassing OS policy.",
   "Stop the service and release sockets/streams on terminal transfer states."],
   "compile + static background-behavior audit + measured battery methodology doc"),
 "autonomous-execution-recovery": ("Resumable execution ledger discipline across interruptions", [
   "Keep one persistent ledger with task ID, agent, status, dependencies, files, tests, evidence and defects.",
   "Write ledger entries before implementation begins; update on every state change.",
   "After interruption, re-read the ledger and resume the first non-terminal task.",
   "Never upgrade a task to VERIFIED without command output evidence.",
   "Escalate blockers explicitly and continue all independent work."],
   "ledger file present + statuses match artifacts + no unverified claims"),
}

TPL = """---
name: {name}
description: {desc}
---

# Skill: {name}

## 1. Purpose

{desc}

## 2. Procedures

{proc}

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

{test}

## 5. Completion criteria

- {criteria}
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
"""

def main():
    SKILLS.mkdir(parents=True, exist_ok=True)
    for name, (desc, steps, criteria) in SPECS.items():
        d = SKILLS / name
        d.mkdir(parents=True, exist_ok=True)
        proc = "\n".join(f"{i}. {s}" for i, s in enumerate(steps, 1))
        (d / "SKILL.md").write_text(TPL.format(name=name, desc=desc, proc=proc, test=proc, criteria=criteria))
    print(f"generated {len(SPECS)} skills in {SKILLS}")

if __name__ == "__main__":
    main()
