# Security Policy

## Scope

This Android client handles one-time Wormhole codes, local file content, and peer-to-peer transfer keys. Codes are shared by the user verbally or via QR; they must never be written to logs, analytics, crash reports, or persisted history.

## Reporting a vulnerability

Please open a private security advisory on the GitHub repository (or email the maintainer listed in the git identity) rather than a public issue. Include:

- affected component (`ui/`, `engine/`, `platform/`, `app/`);
- reproduction steps and the observed impact;
- a proof-of-concept only if it does not expose real user data.

Do not include real Wormhole codes, mailbox tokens, transit tokens, or keys in a report.

## Current boundaries

- Permissions are limited to `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS`; camera is requested only for an explicit QR scan action.
- SAF `content://` URIs stay opaque: no filesystem paths are resolved or shown in the UI.
- History records contain no secrets, keys, plaintext, or file contents.
- The mailbox session and transit crypto use the verified Stage 2 primitives; secrets are zeroized by the engine on close.

## Known security gaps

- QR camera scanning is not wired in this build; manual entry is the supported path.
- The foreground-service wake-lock ownership for long background transfers is not verified on device.
- See `UI/KNOWN_LIMITATIONS.md` and `TRANSIT/KNOWN_LIMITATIONS.md` for the full honest list.
