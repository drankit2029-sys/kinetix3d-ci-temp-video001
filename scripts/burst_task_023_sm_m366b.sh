#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-023 physical hardware burst on Samsung Galaxy M36 5G (SM-M366B, 8 GB RAM).
# Enforces Gate 0 (Protected-6 + coreV100 + ABI + TASK-023 :engine-render caps), the
# DECISION-013B-AUTONOMOUS-MERGE keyguard & thermal policy, runs Task023RenderSmokeAndroidTest on
# Exynos hardware (SDK 37, Espresso-free), samples in-process PSS < 380 MB, re-checks thermal and
# performs Gate E cleanup. The androidTest APK is prebuilt on the build VM before the burst.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_023_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# :engine-media builds the Rust JNI lib through cargo-ndk: make cargo and the SDK NDK discoverable
# on a bare build VM when the caller did not export them.
if ! command -v cargo >/dev/null 2>&1 && [ -x "$HOME/.cargo/bin/cargo" ]; then
  export PATH="$HOME/.cargo/bin:$PATH"
fi
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1)"
  if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)"
    export ANDROID_NDK_HOME
  fi
fi

TEST_PKG="com.kinetix3d.render.test"
TEST_CLASS="com.kinetix3d.render.Task023RenderSmokeAndroidTest"
TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
PSS_LIMIT_KB=389120 # 380 MB

# Gate 0: Protected-6 SHA-256 pins + coreV100==14 + ABI==4 + HardwareAudioEncoder <= 350 and the
# TASK-023 :engine-render/:engine-media caps.
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
PINNED = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}
for rel, exp in PINNED.items():
    act = hashlib.sha256((root / rel).read_bytes()).hexdigest()
    assert act == exp, f"Protected-6 drift in {rel}: {act} != {exp}"
schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
assert len(core_items) == 14, f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14"
rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
assert re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*4\s*;", rust_txt), "ABI != 4"
CAPS = {
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt": 350,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/AudioEncodeCodecCoordinator.kt": 95,
    "engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt": 885,
    "engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt": 910,
    "engine-render/src/main/kotlin/com/kinetix3d/render/Phase2Kernels.kt": 1315,
    "engine-media/src/main/kotlin/com/kinetix3d/media/ProxyEglTranscoder.kt": 770,
    "engine-render/src/androidTest/kotlin/com/kinetix3d/render/Task023RenderSmokeAndroidTest.kt": 180,
}
counts = {}
for rel, cap in CAPS.items():
    n = len((root / rel).read_text(encoding="utf-8").splitlines())
    counts[rel] = n
    assert n <= cap, f"Cap exceeded in {rel}: {n} > {cap}"
pathlib.Path(sys.argv[2]).write_text(
    json.dumps(
        {"status": "PASS", "coreV100_size": len(core_items), "abi_version": 4, "counts": counts},
        indent=2,
    )
    + "\n"
)
print("GATE0_STATIC_PASS")
PY

# Verify the prebuilt androidTest APK (or opt-in local build) BEFORE acquiring the device lock.
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  ./gradlew --no-daemon --max-workers=2 :engine-render:assembleDebugAndroidTest \
    2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
test -f "$TEST_APK" || { echo "ERROR: APK_MISSING: $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }

PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"

# Shared-device flock + optional resmgr lease.
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 900 9 || { echo "ERROR: SM-M366B lock timeout" >&2; exit 2; }
fi
SERIAL=""
LEASE_ID=""
GATE_E_DONE=0
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf cache/task023_render_smoke files/task023_out'" >/dev/null 2>&1 || true
    adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  if [ -n "${SERIAL:-}" ]; then
    local pm_out
    pm_out="$(adb -s "$SERIAL" shell pm list packages "$TEST_PKG" 2>/dev/null)" || {
      echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
      return 1
    }
    if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${TEST_PKG}"; then
      log "GATE_E_FAIL: $TEST_PKG still installed"
      return 1
    fi
    log "GATE_E_PASS: SM-M366B cleaned, $TEST_PKG uninstalled"
  fi
  return "$rc"
}
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM
trap gate_e_cleanup EXIT
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-023 SM-M366B render smoke burst" 2>/dev/null || true)"
fi
resolve_device() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1 || { log "FAIL: ANDROID_SERIAL unreachable"; exit 2; }
    SERIAL="$ANDROID_SERIAL"; return 0
  fi
  if adb devices | tr -d '\r' | awk -v s="$PRIMARY_SERIAL" 'NR>1 && $1==s && $2=="device" {found=1} END {exit !found}' \
     && adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
    SERIAL="$PRIMARY_SERIAL"; return 0
  fi
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  if adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1; then
    SERIAL="$TCPIP_FALLBACK"; return 0
  fi
  log "PHONE_ABSENT: Neither USB ($PRIMARY_SERIAL) nor TCP/IP ($TCPIP_FALLBACK) reachable"
  exit 2
}
resolve_device
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
SDK="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
log "Connected device: serial=$SERIAL model=$MODEL sdk=$SDK"
[[ "$MODEL" == "SM-M366B" ]] || { echo "ERROR: expected SM-M366B, got $MODEL" >&2; exit 2; }

# DECISION-013B-AUTONOMOUS-MERGE keyguard + Display-0 wakefulness + thermal guard (< 40.0 C)
check_device_preflight() {
  local phase="$1"
  local power_state window_policy th_out bat_temp
  power_state="$(adb -s "$SERIAL" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
  window_policy="$(adb -s "$SERIAL" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  if ! grep -q 'mWakefulness=Awake' <<< "$power_state" \
    || grep -qE 'Dozing|Asleep|Dreaming' <<< "$power_state" \
    || [ -z "$window_policy" ] \
    || grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<< "$window_policy"; then
    echo "BLOCKED($phase): SM-M366B Display-0 asleep, empty policy, or keyguard locked — aborting" >&2
    exit 2
  fi
  th_out="$(adb -s "$SERIAL" shell dumpsys thermalservice 2>/dev/null | tr -d '\r' || true)"
  bat_temp="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
  python3 - "$phase" "$th_out" "${bat_temp:-999}" <<'PY'
import re
import sys


phase, th, temp = sys.argv[1], sys.argv[2], int(sys.argv[3])
m_th = re.search(r"Thermal Status:\s*([A-Za-z0-9_]+)", th)
assert m_th, f"THERMAL_GUARD_FAIL({phase}): missing Thermal Status"
status = m_th.group(1).upper()
assert status in ("0", "1", "NONE", "LIGHT"), f"THERMAL_GUARD_FAIL({phase}): status={status}"
assert temp < 400, f"THERMAL_GUARD_FAIL({phase}): battery_temp={temp / 10.0:.1f}C >= 40.0C"
print(f"PREFLIGHT_PASS({phase}): Display-0=Awake keyguard=unlocked thermal={status} battery={temp / 10.0:.1f}C")
PY
}
check_device_preflight "pre_flight"

adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$TEST_APK"
adb -s "$SERIAL" shell run-as "$TEST_PKG" mkdir -p files/task023_out

# Sample instrumentation PSS while it runs (Task023RenderSmokeAndroidTest emits no metrics JSON).
sample_pss_peak() {
  local pkg="$1" bg_pid="$2" peak=0 samples=0 pid="" total
  for _ in $(seq 1 100); do
    pid="$(adb -s "$SERIAL" shell pidof "$pkg" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
    [ -n "$pid" ] && break
    kill -0 "$bg_pid" 2>/dev/null || break
    sleep 0.1
  done
  while [ -n "$pid" ]; do
    total="$(adb -s "$SERIAL" shell dumpsys meminfo "$pid" 2>/dev/null | tr -d '\r' | awk '/TOTAL PSS:/ {print $3; exit}')"
    if [ -n "$total" ]; then samples=$((samples + 1)); [ "$total" -gt "$peak" ] && peak=$total; fi
    kill -0 "$bg_pid" 2>/dev/null || break
    sleep 0.1
    pid="$(adb -s "$SERIAL" shell pidof "$pkg" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
  done
  echo "$peak $samples"
}

adb -s "$SERIAL" logcat -c || true
adb -s "$SERIAL" shell am instrument -w \
  -e class "$TEST_CLASS" \
  "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  > "$OUT_DIR/device_render_instrument.log" 2>&1 &
INSTR_PID=$!
read -r PEAK_PSS PSS_SAMPLES <<< "$(sample_pss_peak "$TEST_PKG" "$INSTR_PID")"
wait "$INSTR_PID" || true
cat "$OUT_DIR/device_render_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_render_instrument.log"
adb -s "$SERIAL" logcat -d > "$OUT_DIR/device_render_logcat.txt" 2>/dev/null || true

[ "${PSS_SAMPLES:-0}" -gt 0 ] || { log "FAIL: no PSS samples captured while Task023RenderSmokeAndroidTest ran"; exit 1; }
[ "${PEAK_PSS:-$PSS_LIMIT_KB}" -lt "$PSS_LIMIT_KB" ] || { log "FAIL: peak PSS ${PEAK_PSS} KB >= ${PSS_LIMIT_KB} KB (380 MB)"; exit 1; }
printf '{"status":"PASS","peak_pss_kb":%s,"pss_samples":%s,"pss_limit_kb":%s,"model":"%s","sdk":%s}\n' \
  "$PEAK_PSS" "$PSS_SAMPLES" "$PSS_LIMIT_KB" "$MODEL" "$SDK" > "$OUT_DIR/device_smoke_verify.json"
log "DEVICE_PSS_PASS peak_pss_kb=$PEAK_PSS (< $PSS_LIMIT_KB) samples=$PSS_SAMPLES"

# Post-run thermal guard (< 40.0 C) and cleanup.
check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_023_SM_M366B_PASS"
