#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - parameterized physical hardware burst on Samsung Galaxy M36 5G (SM-M366B, SDK 37).
# Usage: burst_sm_m366b.sh --wave <id>
# Gate 0: origin-only remote, Protected-6 pins, coreV100, ABI, ktlint delta, shaders, both greps.
# Then the shared-device flock / resmgr lease + keyguard & thermal preflight, portrait lock,
# MegaWave041045HardwareSmokeAndroidTest, wave metrics pull/validation, thermal recheck and
# Gate E cleanup. Environment failures are recorded as ENV_BLOCKED (never faked as PASS).

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
if [ -d "$HOME/.cargo/bin" ]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

usage() { echo "usage: $0 --wave <id> [--include-ui]" >&2; }
WAVE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --wave) WAVE="${2:-}"; shift 2 || { usage; exit 1; } ;;
    --include-ui) INCLUDE_UI_SMOKE=1; shift ;;
    -h | --help) usage; exit 0 ;;
    *) echo "FAIL: unknown argument: $1" >&2; usage; exit 1 ;;
  esac
done
[ -n "$WAVE" ] || { echo "FAIL: --wave is required" >&2; usage; exit 1; }
case "$WAVE" in
  *[!0-9A-Za-z_-]*) echo "FAIL: --wave must match [0-9A-Za-z_-]+ (got '$WAVE')" >&2; exit 1 ;;
esac
WAVE_UPPER="$(printf '%s' "$WAVE" | tr 'a-z' 'A-Z')"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_sm_m366b_wave_${WAVE}}"
mkdir -p "$OUT_DIR"
WAVE_ENV="$ROOT_DIR/scripts/waves/${WAVE}.env"
if [ -f "$WAVE_ENV" ]; then
  # shellcheck disable=SC1090
  source "$WAVE_ENV"
elif [ "$WAVE" != "041_045" ]; then
  echo "FAIL: missing wave config $WAVE_ENV" >&2
  exit 1
fi
log() { echo "[$(date +%H:%M:%S)] $*"; }

# Environment block: record ENV_BLOCKED on the host, never a faked PASS.
write_env_blocked() {
  log "ENV_BLOCKED: $1"
  python3 - "$OUT_DIR/wave_metrics.json" "$1" <<'PY'
import json
import pathlib
import sys

pathlib.Path(sys.argv[1]).write_text(
    json.dumps({"status": "ENV_BLOCKED", "reason": sys.argv[2]}, indent=2) + "\n",
    encoding="utf-8",
)
print(f"WROTE_ENV_BLOCKED {sys.argv[1]}")
PY
  exit 2
}

TEST_PKG="com.kinetix3d.ui.test"
TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
SUITE="${SUITE:-com.kinetix3d.ui.MegaWave041045HardwareSmokeAndroidTest}"
HW_TEST_KT="${HW_TEST_KT:-ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045HardwareSmokeAndroidTest.kt}"
UI_TEST_KT="${UI_TEST_KT:-ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045UiSmokeAndroidTest.kt}"
UI_TEST_CLASS="${UI_TEST_CLASS:-com.kinetix3d.ui.MegaWave041045UiSmokeAndroidTest}"
DEVICE_OUT_DIR="files/wave_${WAVE}_out"
GIT_BASE="${GIT_BASE:-f63ad76}"
EXPECTED_HW_CHECKS="${EXPECTED_HW_CHECKS:-15}"
# Optional UI smoke palette: 0 keeps the 312fb3a hardware-only behavior byte-for-byte.
INCLUDE_UI_SMOKE="${INCLUDE_UI_SMOKE:-0}"
EXPECTED_UI_CHECKS="${EXPECTED_UI_CHECKS:-4}"
# Fail fast unless GIT_BASE is a real, non-placeholder commit SHA (never a template token).
case "$GIT_BASE" in
  "" | *[!0-9a-f]* | 0000000*) log "FAIL: GIT_BASE must be a valid non-placeholder commit SHA (got '$GIT_BASE')"; exit 2 ;;
esac
[ "${#GIT_BASE}" -ge 7 ] || { log "FAIL: GIT_BASE is too short to be a commit SHA: $GIT_BASE"; exit 2; }
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  git cat-file -e "${GIT_BASE}^{commit}" 2>/dev/null || { log "FAIL: GIT_BASE $GIT_BASE is not a commit in this repository"; exit 2; }
  git merge-base --is-ancestor "$GIT_BASE" HEAD 2>/dev/null || { log "FAIL: GIT_BASE $GIT_BASE is not an ancestor of HEAD"; exit 2; }
  EXTRA_REMOTES="$(git remote | grep -vx origin || true)"
  [ -z "$EXTRA_REMOTES" ] || { log "FAIL: origin must be the only git remote (found: $(printf '%s' "$EXTRA_REMOTES" | tr '\n' ' '))"; exit 2; }
  log "GIT_REMOTE_PASS: origin is the only remote"
fi

# Gate 0: Protected-6 SHA-256 pins + coreV100==14 + ABI==4.
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" "$GIT_BASE" <<'PY'
import hashlib
import json
import pathlib
import re
import subprocess
import sys

root = pathlib.Path(sys.argv[1])
git_base = sys.argv[3]
PINNED = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "b141729d26da706235973431b3b9b1b42c8f850676ccbb2784dda0b50490173b",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": (
        "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a"
    ),
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": (
        "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e"
    ),
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": (
        "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d"
    ),
    "gradle/libs.versions.toml": "e7cef92bd138ffff8354db9f6dbc78ba4db99173e7f79cbe51836c8274d4713f",
}
for rel, exp in PINNED.items():
    p = root / rel
    data = p.read_bytes() if p.is_file() else None
    if data is None and (root / ".git").exists():
        data = subprocess.run(["git", "-C", str(root), "show", f"{git_base}:{rel}"], capture_output=True).stdout or None
    assert data is not None, f"Missing pinned file: {rel}"
    act = hashlib.sha256(data).hexdigest()
    assert act == exp, f"Protected-6 drift in {rel}: {act} != {exp}"
schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
assert len(core_items) == 14, f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14"
rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
assert re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*4\s*;", rust_txt), "ABI != 4"
pathlib.Path(sys.argv[2]).write_text(
    json.dumps({"status": "PASS", "coreV100_size": len(core_items), "abi_version": 4}, indent=2) + "\n"
)
print("GATE0_STATIC_PASS")
PY

if grep -nE 'createAndroidComposeRule|createComposeRule|androidx\.compose\.ui\.test\.junit4|[Ee]spresso' "$HW_TEST_KT"; then
  log "FAIL: $HW_TEST_KT must stay free of compose test rules and UI-test framework calls"
  exit 1
fi
if grep -nE '[Ee]spresso' "$UI_TEST_KT"; then
  log "FAIL: $UI_TEST_KT must stay Espresso-free"
  exit 1
fi
log "SMOKE_SUITES_FRAMEWORK_GREPS_PASS"

# ktlint 1.8.0 DELTA: 0 violations on new files, no increase on modified wave files.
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
    elif [ -n "${BASE_SRC_DIR:-}" ] && [ -f "$BASE_SRC_DIR/$f" ]; then
      mkdir -p "$BASE_TMP/${f%/*}"; cp "$BASE_SRC_DIR/$f" "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
      [ "$H" -le "$M" ] || DELTA_FAIL=1
    else [ "$H" -eq 0 ] || DELTA_FAIL=1; fi
  done
  rm -rf "$BASE_TMP"
else
  for f in "$HW_TEST_KT" "$UI_TEST_KT"; do [ "$(kt_count "$f")" -eq 0 ] || DELTA_FAIL=1; done
fi
[ "$DELTA_FAIL" -eq 0 ] || { log "FAIL: ktlint delta violations vs $GIT_BASE"; exit 1; }
log "KTLINT_DELTA_PASS"

# Shader portability gate: 55 ES3 shaders checked, 22 legacy ES1.0, 0 violations.
SHADER_ARGS=(--repo-root "$ROOT_DIR" --json-out "$OUT_DIR/shaders.json")
if command -v glslangValidator >/dev/null 2>&1; then SHADER_ARGS+=(--require-glslang); fi
python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" "${SHADER_ARGS[@]}" | tee "$OUT_DIR/shaders.log"
python3 - "$OUT_DIR/shaders.json" <<'PY'
import json
import pathlib
import sys

report = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
assert report["status"] == "PASS", f"shader gate status={report['status']}"
assert int(report["es300_checked"]) == 55, f"es300_checked={report['es300_checked']} != 55"
assert int(report["legacy_es100_count"]) == 22, f"legacy_es100_count={report['legacy_es100_count']} != 22"
assert int(report["violation_count"]) == 0, f"shader violation_count={report['violation_count']}"
print("SHADER_GATE_OK es300_checked=55 legacy_es100_count=22 violation_count=0")
PY

# Expose the SDK NDK for the :engine-media Rust build before the optional androidTest APK build.
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1 || true)"
  [ -n "$SDK_DIR" ] || SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)"
    export ANDROID_NDK_HOME
  fi
fi

# Verify the prebuilt androidTest APK (or opt-in local build) BEFORE acquiring the device lock.
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 :ui-studio:assembleDebugAndroidTest \
    2>&1 | tee "$OUT_DIR/gradle_androidTest.log" || write_env_blocked "gradle flock/build failed for :ui-studio:assembleDebugAndroidTest"
fi
[ -f "$TEST_APK" ] || write_env_blocked "androidTest APK missing at $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)"

PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"

# Shared-device flock + optional resmgr lease.
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 1800 9 || write_env_blocked "SM-M366B shared-device lock timeout after 1800s"
fi
SERIAL=""; LEASE_ID=""; PRIOR_ACCEL=""; PRIOR_USER=""
ROTATION_LOCKED=0; GATE_E_DONE=0
restore_rotation() {
  [ "${ROTATION_LOCKED:-0}" -eq 1 ] || return 0
  [ -n "${SERIAL:-}" ] || return 0
  [[ "$PRIOR_ACCEL" =~ ^[01]$ ]] || PRIOR_ACCEL=1
  [[ "$PRIOR_USER" =~ ^[0-3]$ ]] || PRIOR_USER=0
  adb -s "$SERIAL" shell settings put system accelerometer_rotation "$PRIOR_ACCEL" >/dev/null 2>&1 || true
  adb -s "$SERIAL" shell settings put system user_rotation "$PRIOR_USER" >/dev/null 2>&1 || true
}
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    restore_rotation
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf $DEVICE_OUT_DIR'" >/dev/null 2>&1 || true
    adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true; fi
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
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "MEGA-WAVE-${WAVE} SM-M366B hardware smoke" 2>/dev/null || true)"
fi
resolve_device() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1 || write_env_blocked "ANDROID_SERIAL $ANDROID_SERIAL unreachable"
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
  write_env_blocked "SM-M366B unreachable over USB ($PRIMARY_SERIAL) and TCP/IP ($TCPIP_FALLBACK)"
}
resolve_device
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
SDK="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
log "Connected device: serial=$SERIAL model=$MODEL sdk=$SDK"
[[ "$MODEL" == "SM-M366B" ]] || write_env_blocked "unexpected device model $MODEL (expected SM-M366B)"
[[ "${SDK:-0}" -eq 37 ]] || write_env_blocked "SM-M366B SDK $SDK != 37"

# DECISION-013B-AUTONOMOUS-MERGE keyguard + Display-0 wakefulness + thermal guard (< 40.0 C).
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
    if [ "$phase" = "pre_flight" ]; then write_env_blocked "SM-M366B Display-0 asleep or keyguard locked before the burst"; fi
    exit 2
  fi
  th_out="$(adb -s "$SERIAL" shell dumpsys thermalservice 2>/dev/null | tr -d '\r' || true)"
  bat_temp="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
  if ! python3 - "$phase" "$th_out" "${bat_temp:-999}" <<'PY'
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
  then
    if [ "$phase" = "pre_flight" ]; then write_env_blocked "SM-M366B thermal/battery guard failed before the burst"; fi
    exit 2
  fi
}
check_device_preflight "pre_flight"

# Portrait lock so the hardware smoke never clips; restored in the trap only when locked.
PRIOR_ACCEL="$(adb -s "$SERIAL" shell settings get system accelerometer_rotation 2>/dev/null | tr -d '\r\n')"
PRIOR_USER="$(adb -s "$SERIAL" shell settings get system user_rotation 2>/dev/null | tr -d '\r\n')"
[[ "$PRIOR_ACCEL" =~ ^[01]$ ]] || PRIOR_ACCEL=1
[[ "$PRIOR_USER" =~ ^[0-3]$ ]] || PRIOR_USER=0
adb -s "$SERIAL" shell settings put system accelerometer_rotation 0
adb -s "$SERIAL" shell settings put system user_rotation 0
ROTATION_LOCKED=1
log "PORTRAIT_LOCKED (was accelerometer_rotation=${PRIOR_ACCEL} user_rotation=${PRIOR_USER})"

adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$TEST_APK"
adb -s "$SERIAL" logcat -c || true
if [ "$INCLUDE_UI_SMOKE" = "1" ]; then
  INSTRUMENT_LOG="$OUT_DIR/device_wave_${WAVE}_instrument.log"
  log "Instrumenting $UI_TEST_CLASS,$SUITE"
  adb -s "$SERIAL" shell am instrument -w \
    -e class "$UI_TEST_CLASS,$SUITE" \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$INSTRUMENT_LOG"
else
  INSTRUMENT_LOG="$OUT_DIR/device_MegaWaveHardwareSmoke_instrument.log"
  log "Instrumenting $SUITE"
  adb -s "$SERIAL" shell am instrument -w \
    -e class "$SUITE" \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$INSTRUMENT_LOG"
fi
grep -qE "^OK \([1-9][0-9]* tests?\)" "$INSTRUMENT_LOG"
adb -s "$SERIAL" logcat -d > "$OUT_DIR/device_wave_logcat.txt" 2>/dev/null || true

# Deterministic pull of the pure-JSON metrics via exec-out run-as.
adb -s "$SERIAL" exec-out run-as "$TEST_PKG" cat "$DEVICE_OUT_DIR/wave_metrics.json" > "$OUT_DIR/wave_metrics.json"
if [ "$INCLUDE_UI_SMOKE" = "1" ]; then
  adb -s "$SERIAL" exec-out run-as "$TEST_PKG" cat "$DEVICE_OUT_DIR/wave_ui_metrics.json" > "$OUT_DIR/wave_ui_metrics.json"
fi
python3 - "$OUT_DIR" "$OUT_DIR/device_smoke_verify.json" "$EXPECTED_HW_CHECKS" "$INCLUDE_UI_SMOKE" "$EXPECTED_UI_CHECKS" <<'PY'
import json
import pathlib
import sys

out_dir = pathlib.Path(sys.argv[1])
verify_path = pathlib.Path(sys.argv[2])
expected_hw = int(sys.argv[3])
include_ui = sys.argv[4] == "1"
expected_ui = int(sys.argv[5])


def load(name):
    raw = (out_dir / name).read_text(encoding="utf-8").strip()
    assert raw, f"{name} is empty (run-as cat failed?)"
    return json.loads(raw)


def check(m, name, expected_checks):
    checks = list(m.get("verified_checks") or [])
    assert m.get("status") == "PASS", f"{name} status={m.get('status')!r}"
    assert int(m["sdk_int"]) == 37, f"{name} sdk_int={m['sdk_int']} != 37"
    assert 0 < float(m["pss_mb"]) < 380, f"{name} pss_mb={m['pss_mb']} outside (0, 380)"
    assert len(checks) >= expected_checks, f"{name} verified_checks={len(checks)} < {expected_checks}"
    print(
        f"DEVICE_METRICS_VERIFY_PASS {name} pss_mb={m['pss_mb']} (< 380) "
        f"verified_checks={len(checks)} sdk_int={m['sdk_int']}"
    )
    return m


hw = check(load("wave_metrics.json"), "wave_metrics.json", expected_hw)
ui = check(load("wave_ui_metrics.json"), "wave_ui_metrics.json", expected_ui) if include_ui else None
verify_path.write_text(json.dumps({"status": "PASS", "wave": hw, "wave_ui": ui}, indent=2) + "\n", encoding="utf-8")
PY

# Post-run thermal guard (< 40.0 C, never overwrites the pulled metrics) and cleanup.
check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_SM_M366B_${WAVE_UPPER}_PASS"
