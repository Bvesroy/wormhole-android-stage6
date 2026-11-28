#!/usr/bin/env python3
"""Stage 6 integration lead reconciliation helpers (run after all swarm agents finish).

Responsibilities:
1. Report duplicate top-level declarations across Kotlin files (seams to reconcile).
2. Verify manifest component names resolve to on-disk classes.
3. Verify no forbidden permissions in manifest.
4. Verify required docs exist and are non-trivial.
This script never silently edits source; it prints a reconciliation plan.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parent.parent

TOPLEVEL = re.compile(
    r'^(?:data |sealed |abstract |open |inner )*(?:class|interface|object)\s+([A-Z][A-Za-z0-9_]*)',
    re.M,
)


def declarations():
    seen = {}
    for f in ROOT.rglob('*.kt'):
        if '/build/' in str(f) or '/.gradle/' in str(f):
            continue
        text = f.read_text(encoding='utf-8', errors='replace')
        package = re.search(r'^package\s+([\w.]+)', text, re.M)
        pkg = package.group(1) if package else ''
        for name in TOPLEVEL.findall(text):
            seen.setdefault((pkg, name), []).append(f.relative_to(ROOT).as_posix())
    return seen


def main():
    problems = 0
    seen = declarations()
    by_name = {}
    for (pkg, name), files in seen.items():
        by_name.setdefault(name, []).append((pkg, files))

    print('=== duplicate top-level declarations (cross-team seams) ===')
    for name, entries in sorted(by_name.items()):
        if len(entries) > 1:
            problems += 1
            print(f'  {name}:')
            for pkg, files in entries:
                print(f'    [{pkg}] {", ".join(files)}')

    print('=== manifest component resolution ===')
    manifest = ROOT / 'app/src/main/AndroidManifest.xml'
    if manifest.exists():
        text = manifest.read_text()
        for component in re.findall(r'android:name="\.([\w.]+)"', text):
            simple = component.split('.')[-1]
            matches = list(ROOT.rglob(simple + '.kt'))
            ok = bool(matches)
            print(f'  {component}: {"OK" if ok else "MISSING"} ({", ".join(str(m.relative_to(ROOT)) for m in matches) or "none"})')
            if not ok:
                problems += 1
        FORBIDDEN = ('READ_EXTERNAL_STORAGE', 'WRITE_EXTERNAL_STORAGE', 'MANAGE_EXTERNAL_STORAGE',
                     'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION', 'RECORD_AUDIO', 'CAMERA',
                     'READ_CONTACTS', 'BIND_ACCESSIBILITY_SERVICE')
        for perm in FORBIDDEN:
            if 'android.permission.' + perm in text:
                print(f'  FORBIDDEN PERMISSION PRESENT: {perm}')
                problems += 1
    else:
        print('  manifest missing')
        problems += 1

    print('=== required docs ===')
    required = ['ANDROID_ARCHITECTURE.md', 'APPLICATION_LIFECYCLE.md', 'FOREGROUND_TRANSFER_SERVICE.md',
                'STORAGE_ACCESS_FRAMEWORK.md', 'FILE_SELECTION_AND_DESTINATIONS.md',
                'NOTIFICATION_ARCHITECTURE.md', 'SHARE_SHEET_INTEGRATION.md', 'TRANSFER_COORDINATOR.md',
                'TRANSFER_PERSISTENCE.md', 'NETWORK_MONITORING.md', 'PERMISSION_MODEL.md',
                'PROCESS_DEATH_AND_RECOVERY.md', 'SECURITY_REVIEW.md', 'DEVICE_TEST_RESULTS.md',
                'PERFORMANCE_RESULTS.md', 'KNOWN_LIMITATIONS.md', 'STAGE_7_HANDOFF.md']
    for doc in required:
        p = ROOT / 'ANDROID' / doc
        lines = len(p.read_text().splitlines()) if p.exists() else 0
        status = 'OK' if lines > 20 else ('THIN' if p.exists() else 'MISSING')
        print(f'  {doc}: {status} ({lines} lines)')
        if status != 'OK':
            problems += 1

    print(f'=== total reconciliation issues: {problems} ===')
    return 0 if problems == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
