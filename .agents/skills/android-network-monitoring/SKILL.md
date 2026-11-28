---
name: android-network-monitoring
description: ConnectivityManager/NetworkCallback based monitoring without polling
---

# Skill: android-network-monitoring

## 1. Purpose

ConnectivityManager/NetworkCallback based monitoring without polling

## 2. Procedures

1. Register a default NetworkCallback; never poll network state on a timer.
2. Read NetworkCapabilities for VALIDATED, NET_CAPABILITY_INTERNET, Wi-Fi/cellular/Ethernet transports.
3. Treat availability as a hint, not proof of working Internet; defer to engine-level failures.
4. Bridge onAvailable/onLost/onCapabilitiesChanged/link properties into engine recovery policies.
5. Unregister callbacks in onStop/onDestroy and avoid leaking network details into logs.

## 3. Evidence requirements

- Cite exact file paths and line numbers for every implemented behavior.
- Attach command output (compile/test/adb/static scan) for every claimed verification.
- Record failures and BLOCKED cases verbatim; never fabricate results.
- Record the Android API level / device model whenever OS behavior is asserted.

## 4. Testing instructions

1. Register a default NetworkCallback; never poll network state on a timer.
2. Read NetworkCapabilities for VALIDATED, NET_CAPABILITY_INTERNET, Wi-Fi/cellular/Ethernet transports.
3. Treat availability as a hint, not proof of working Internet; defer to engine-level failures.
4. Bridge onAvailable/onLost/onCapabilitiesChanged/link properties into engine recovery policies.
5. Unregister callbacks in onStop/onDestroy and avoid leaking network details into logs.

## 5. Completion criteria

- compile + callback fake-flow tests + no-polling static scan
- All required artifacts exist and contain real implementation or honest blocker records.
- No completion claim without the evidence required in section 3.
