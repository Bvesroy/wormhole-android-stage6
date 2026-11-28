#!/usr/bin/env bash
# Stage 7 engine interop harness: Android app (emulator) ↔ original Python client.
# TESTED_PASS only when the script prints RESULT: PASS with matching SHA-256.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-/Users/bves/.rentledger-toolchain/android-sdk}"
ADB="$SDK/platform-tools/adb"
PKG="com.wormhole.android"
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
TAG="WORMHOLE_ENGINE_TEST"
# Optional local endpoints for deterministic runs; public defaults otherwise.
MAILBOX_URL="${MAILBOX_URL:-wss://relay.magic-wormhole.io/v1}"
TRANSIT_HOST="${TRANSIT_HOST:-transit.magic-wormhole.io}"
TRANSIT_PORT="${TRANSIT_PORT:-4001}"
ENDPOINT_ARGS="-e engine_mailbox $MAILBOX_URL -e engine_transit_host $TRANSIT_HOST -e engine_transit_port $TRANSIT_PORT"
export WORMHOLE_RELAY_URL="$MAILBOX_URL"
export WORMHOLE_TRANSIT_HELPER="tcp:$TRANSIT_HOST:$TRANSIT_PORT"
if [ -x "/Users/bves/Developer/Projects/wormhole-android-beta/experiments/e1/venv/bin/wormhole" ]; then
  WORMHOLE_BIN="/Users/bves/Developer/Projects/wormhole-android-beta/experiments/e1/venv/bin/wormhole"
else
  WORMHOLE_BIN="$(command -v wormhole)"
fi
WORK="$(mktemp -d)"
LOG="$ROOT/artifacts/stage7_engine_interop.log"
mkdir -p "$(dirname "$LOG")"
exec > >(tee -a "$LOG") 2>&1

say() { echo "[$(date +%H:%M:%S)] $*"; }

say "=== Stage 7 engine interop $(date -u +%FT%TZ) ==="
"$ADB" devices | grep -q "emulator-.*device" || { echo "RESULT: BLOCKED (no emulator)"; exit 2; }

say "--- build + install ---"
(cd "$ROOT" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --console=plain -q) || { echo "RESULT: FAIL (build)"; exit 1; }
"$ADB" install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk" >/dev/null || { echo "RESULT: FAIL (install app)"; exit 1; }
"$ADB" install -r "$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk" >/dev/null || { echo "RESULT: FAIL (install test)"; exit 1; }

# Generate a deterministic payload.
python3 - "$WORK/payload.bin" <<'EOF'
import sys, hashlib
data = bytes((i * 37 + 11) % 251 for i in range(262144))
open(sys.argv[1], "wb").write(data)
print("PAYLOAD_SHA256=" + hashlib.sha256(data).hexdigest())
EOF
PAYLOAD_SHA=$(shasum -a 256 "$WORK/payload.bin" | awk '{print $1}')
say "payload sha256=$PAYLOAD_SHA"

PASS=0; FAIL=0

# ---------------------------------------------------------------- A: loopback
say "--- A: on-device loopback (real mailbox + transit) ---"
if "$ADB" shell am instrument -w -r -e class io.wormhole.android.engine.EngineInteropTest#loopbackTransferCompletesAndVerifiesHash "$RUNNER" | grep -q "OK (1 test)"; then
  say "A: PASS"; PASS=$((PASS+1))
else
  say "A: FAIL"; FAIL=$((FAIL+1))
fi

# ------------------------------------------------- B: Android sender -> Python
say "--- B: Android send -> Python receive ---"
"$ADB" logcat -c
"$ADB" shell am instrument -w -r -e external_receive true $ENDPOINT_ARGS \
  -e class io.wormhole.android.engine.EngineInteropTest#sendToExternalPythonReceiverIfCodeRequested \
  "$RUNNER" > "$WORK/instrB.log" 2>&1 &
INSTR_B=$!
CODE=""
for _ in $(seq 1 60); do
  CODE=$("$ADB" logcat -d -s "$TAG" 2>/dev/null | sed -n 's/.*CODE=\([0-9A-Za-z-]*\).*/\1/p' | tail -1)
  [ -n "$CODE" ] && break
  sleep 2
done
if [ -z "$CODE" ]; then
  say "B: FAIL (no code in logcat)"; kill $INSTR_B 2>/dev/null; FAIL=$((FAIL+1))
else
  say "B: code obtained"
  EXPECTED_SHA=$("$ADB" logcat -d -s "$TAG" 2>/dev/null | sed -n 's/.*sha256=\([0-9a-f]\{64\}\).*/\1/p' | tail -1)
  [ -n "$EXPECTED_SHA" ] || EXPECTED_SHA="$PAYLOAD_SHA"
  say "B: expected payload sha256=$EXPECTED_SHA"
  mkdir -p "$WORK/recvB"
  ( timeout 180 "$WORMHOLE_BIN" receive --accept-file -o "$WORK/recvB" "$CODE" > "$WORK/pyB.log" 2>&1 )
  PY_RC=$?
  wait $INSTR_B 2>/dev/null
  GOT=$(find "$WORK/recvB" -type f -size +0c | head -1)
  if [ $PY_RC -eq 0 ] && [ -n "$GOT" ] && [ "$(shasum -a 256 "$GOT" | awk '{print $1}')" = "$EXPECTED_SHA" ]; then
    say "B: PASS (python received, sha256 equal)"; PASS=$((PASS+1))
  else
    say "B: FAIL py_rc=$PY_RC file=${GOT:-none}"; FAIL=$((FAIL+1))
  fi
fi

# ------------------------------------------------- C: Python sender -> Android
say "--- C: Python send -> Android receive ---"
"$ADB" logcat -c
mkdir -p "$WORK/sendC"; cp "$WORK/payload.bin" "$WORK/sendC/app-payload.bin"
( cd "$WORK/sendC" && "$WORMHOLE_BIN" send --code-length=2 app-payload.bin > "$WORK/pyC.log" 2>&1 ) &
PY_SEND=$!
CODE_C=""
for _ in $(seq 1 60); do
  CODE_C=$(sed -n 's/.*[Ww]ormhole code is: \([0-9A-Za-z-]*\).*/\1/p' "$WORK/pyC.log" | tail -1)
  [ -n "$CODE_C" ] && break
  sleep 1
done
if [ -z "$CODE_C" ]; then
  say "C: FAIL (python did not print a code)"; kill $PY_SEND 2>/dev/null; FAIL=$((FAIL+1))
else
  say "C: code obtained"
  OUT=$("$ADB" shell am instrument -w -r -e code "$CODE_C" $ENDPOINT_ARGS \
    -e class io.wormhole.android.engine.EngineInteropTest#receiveFromExternalPythonSenderIfCodeProvided \
    "$RUNNER" 2>&1)
  wait $PY_SEND 2>/dev/null
  if echo "$OUT" | grep -q "OK (1 test)" && "$ADB" logcat -d -s "$TAG" | grep -q "RECEIVE_RESULT=OK"; then
    say "C: PASS"; PASS=$((PASS+1))
  else
    say "C: FAIL"; echo "$OUT" | tail -20; FAIL=$((FAIL+1))
  fi
fi

say "TOTAL PASS=$PASS FAIL=$FAIL"
if [ $FAIL -eq 0 ] && [ $PASS -ge 2 ]; then echo "RESULT: PASS"; else echo "RESULT: FAIL"; fi
rm -rf "$WORK"
