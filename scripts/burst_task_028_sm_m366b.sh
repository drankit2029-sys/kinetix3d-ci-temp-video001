#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-028 physical hardware burst on Samsung Galaxy M36 5G (SM-M366B, SDK 37).
# Gate 0 pins Protected-5 + coreV100 + ABI + TASK-028 caps + ktlint delta. After the shared-device
# flock / resmgr lease and the DECISION-013B keyguard & thermal preflight, the phone is locked to
# portrait and three portrait-safe Compose androidTest suites run sequentially:
# Task020SmokeAndroidTest, Task022SmokeAndroidTest (2 portrait cases) and
# Task028ComposeSdk37SmokeAndroidTest - proving the Espresso.onIdle() InputManager crash is gone.
# Metrics task028/task020/task022 are pulled and validated, then thermal is re-checked and Gate E
# cleans files/task02*_out + uninstalls com.kinetix3d.ui.test. APK prebuilt on the VM.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_028_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

TEST_PKG="com.kinetix3d.ui.test"
TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
GIT_BASE="${GIT_BASE:-45e47ec}"
SUITES=(
  "com.kinetix3d.ui.Task020SmokeAndroidTest"
  "com.kinetix3d.ui.Task022SmokeAndroidTest#compactPortrait320x568,com.kinetix3d.ui.Task022SmokeAndroidTest#standardPortrait360x780"
  "com.kinetix3d.ui.Task028ComposeSdk37SmokeAndroidTest"
)
NEW_KT=(
  app/src/test/java/com/kinetix3d/studio/Task028DependencyAndManifestGuardTest.kt
  ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task028ComposeSdk37SmokeAndroidTest.kt
)

# Gate 0: Protected-5 SHA-256 pins + coreV100==14 + ABI==4 + TASK-028 integration wc -l caps.
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
PINNED = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}
CAPS = {
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task028ComposeSdk37SmokeAndroidTest.kt": 160,
    "scripts/verify_task_028_avd.sh": 450,
    "scripts/burst_task_028_sm_m366b.sh": 280,
}
for rel, exp in PINNED.items():
    act = hashlib.sha256((root / rel).read_bytes()).hexdigest()
    assert act == exp, f"Protected-5 drift in {rel}: {act} != {exp}"
schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
assert len(core_items) == 14, f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14"
rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
assert re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*4\s*;", rust_txt), "ABI != 4"
counts = {}
for rel, cap in CAPS.items():
    counts[rel] = len((root / rel).read_text(encoding="utf-8").splitlines())
    assert counts[rel] <= cap, f"Cap exceeded in {rel}: {counts[rel]} > {cap}"
pathlib.Path(sys.argv[2]).write_text(
    json.dumps({"status": "PASS", "coreV100_size": len(core_items), "abi_version": 4, "counts": counts}, indent=2) + "\n"
)
print("GATE0_STATIC_PASS")
PY

# ktlint 1.8.0 DELTA: 0 violations on new files, no increase on modified TASK-028 files.
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
[ -x "$KTLINT_BIN" ] || KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
[ -n "$KTLINT_BIN" ] && [ -x "$KTLINT_BIN" ] || { log "FAIL: Standalone ktlint-1.8.0 binary not found"; exit 1; }
kt_count() { "$KTLINT_BIN" --relative "$1" 2>/dev/null | grep -cE '^.+:[0-9]+:[0-9]+: ' || true; }
DELTA_FAIL=0
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  BASE_TMP="$ROOT_DIR/.ktlint_base_burst"; rm -rf "$BASE_TMP"; mkdir -p "$BASE_TMP"
  mapfile -t TOUCHED_KT < <(git diff --name-only "$GIT_BASE" -- '*.kt' 2>/dev/null; git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null)
  for f in "${TOUCHED_KT[@]}"; do
    H=$(kt_count "$f"); M=NEW
    if git cat-file -e "$GIT_BASE:$f" 2>/dev/null; then
      mkdir -p "$BASE_TMP/${f%/*}"; git show "$GIT_BASE:$f" > "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
      [ "$H" -le "$M" ] || DELTA_FAIL=1
    else [ "$H" -eq 0 ] || DELTA_FAIL=1; fi
  done
  rm -rf "$BASE_TMP"
else
  for f in "${NEW_KT[@]}"; do [ "$(kt_count "$f")" -eq 0 ] || DELTA_FAIL=1; done
fi
[ "$DELTA_FAIL" -eq 0 ] || { log "FAIL: ktlint delta violations vs $GIT_BASE"; exit 1; }
log "KTLINT_DELTA_PASS"

# Verify the prebuilt androidTest APK (or opt-in local build) BEFORE acquiring the device lock.
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 :ui-studio:assembleDebugAndroidTest \
    2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
test -f "$TEST_APK" || { echo "ERROR: APK_MISSING: $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }

PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"

# Shared-device flock + optional resmgr lease.
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 1800 9 || { echo "ERROR: SM-M366B lock timeout" >&2; exit 2; }
fi
SERIAL=""
LEASE_ID=""
ORIG_ACCEL=""
ORIG_ROTATION=""
GATE_E_DONE=0
restore_rotation() {
  [ -n "${SERIAL:-}" ] && [ -n "${ORIG_ACCEL:-}" ] || return 0
  for pair in "accelerometer_rotation:$ORIG_ACCEL" "user_rotation:$ORIG_ROTATION"; do
    key="${pair%%:*}"; val="${pair#*:}"
    if [ -z "$val" ] || [ "$val" = "null" ]; then
      adb -s "$SERIAL" shell settings delete system "$key" >/dev/null 2>&1 || true
    else
      adb -s "$SERIAL" shell settings put system "$key" "$val" >/dev/null 2>&1 || true
    fi
  done
}
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    restore_rotation
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task02*_out'" >/dev/null 2>&1 || true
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
    log "GATE_E_PASS: SM-M366B cleaned, $TEST_PKG uninstalled, rotation restored"
  fi
  return "$rc"
}
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM
trap gate_e_cleanup EXIT
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-028 SM-M366B Compose SDK-37 burst" 2>/dev/null || true)"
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
    echo "BLOCKED($phase): SM-M366B Display-0 asleep, empty policy, or keyguard locked - aborting" >&2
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

# Portrait lock so Task022SmokeAndroidTest#standardPortrait360x780 never clips; restored in the trap.
ORIG_ACCEL="$(adb -s "$SERIAL" shell settings get system accelerometer_rotation | tr -d '\r')"
ORIG_ROTATION="$(adb -s "$SERIAL" shell settings get system user_rotation | tr -d '\r')"
adb -s "$SERIAL" shell settings put system accelerometer_rotation 0
adb -s "$SERIAL" shell settings put system user_rotation 0
log "PORTRAIT_LOCKED (was accelerometer_rotation=${ORIG_ACCEL:-unset} user_rotation=${ORIG_ROTATION:-unset})"

PULLED_DIR="$OUT_DIR/device_metrics"
rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"

adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$TEST_APK"
adb -s "$SERIAL" logcat -c || true
for suite in "${SUITES[@]}"; do
  name="${suite%%#*}"; name="${name##*.}"
  log "Instrumenting $suite"
  adb -s "$SERIAL" shell am instrument -w \
    -e class "$suite" \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/device_${name}_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_${name}_instrument.log"
done
adb -s "$SERIAL" logcat -d > "$OUT_DIR/device_task028_logcat.txt" 2>/dev/null || true

# Deterministic pull of the pure-JSON metrics via exec-out run-as.
for m in task028 task020 task022; do
  adb -s "$SERIAL" exec-out run-as "$TEST_PKG" cat "files/${m}_out/${m}_metrics.json" > "$PULLED_DIR/${m}_metrics.json"
done

python3 - "$PULLED_DIR" "$OUT_DIR/device_smoke_verify.json" <<'PY'
import json
import pathlib
import sys

pulled = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])

def load(name):
    raw = (pulled / f"{name}_metrics.json").read_text(encoding="utf-8").strip()
    assert raw, f"{name}_metrics.json is empty (run-as cat failed?)"
    return json.loads(raw)


m28 = load("task028")
assert m28.get("status") == "PASS", f"task028 status={m28.get('status')!r}"
assert 0 < float(m28["pss_mb"]) < 380, f"task028 pss_mb={m28['pss_mb']} outside (0, 380)"
checks = list(m28.get("verified_checks") or [])
assert len(checks) >= 3, f"task028 verified_checks={len(checks)} < 3"
assert int(m28["sdk_int"]) >= 26, f"task028 sdk_int={m28['sdk_int']} < 26"
m20 = load("task020")
assert 0 < int(m20["peak_pss_kb"]) < 389120, f"task020 peak_pss_kb={m20['peak_pss_kb']}"
assert int(m20["window_width_dp"]) > 0 and int(m20["window_height_dp"]) > 0, "task020 window dp <= 0"
assert str(m20.get("form_factor") or "").strip(), "task020 form_factor empty"
m22 = load("task022")
assert 0 < int(m22["peak_pss_kb"]) < 389120, f"task022 peak_pss_kb={m22['peak_pss_kb']}"
assert m22.get("track_stack") == "V3,V2,V1,A1,A2", f"task022 track_stack={m22.get('track_stack')!r}"
ff = m22.get("form_factors_verified") or []
ff = ff.split(",") if isinstance(ff, str) else list(ff)
assert "COMPACT_PORTRAIT" in ff and "STANDARD_PORTRAIT" in ff, f"task022 form_factors_verified={ff}"
out_json.write_text(json.dumps({"status": "PASS", "task028": m28, "task020": m20, "task022": m22}, indent=2) + "\n", encoding="utf-8")
print(f"DEVICE_METRICS_VERIFY_PASS task028 pss_mb={m28['pss_mb']} checks={len(checks)} sdk_int={m28['sdk_int']} | "
      f"task020 form_factor={m20['form_factor']} | task022 form_factors={','.join(ff)}")
PY

# Post-run thermal guard (< 40.0 C) and cleanup.
check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_028_SM_M366B_PASS"
