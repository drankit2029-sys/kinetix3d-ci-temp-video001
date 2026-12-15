#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-021 physical hardware burst on Samsung Galaxy M36 5G (SM-M366B, 8 GB RAM).
# Enforces Gate 0 (Protected-6 + coreV100 + ABI + WS-B caps), DECISION-013B-AUTONOMOUS-MERGE
# keyguard & thermal policy, Task021RenderSmokeAndroidTest + Task021AudioSmokeAndroidTest on
# Exynos hardware, in-process PSS < 380 MB and Gate E cleanup for both instrumentation packages.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_021_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

RENDER_TEST_PKG="com.kinetix3d.render.test"
MEDIA_TEST_PKG="com.kinetix3d.media.test"
RENDER_TEST_CLASS="com.kinetix3d.render.Task021RenderSmokeAndroidTest"
MEDIA_TEST_CLASS="com.kinetix3d.media.Task021AudioSmokeAndroidTest"
RENDER_TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
MEDIA_TEST_APK="$ROOT_DIR/engine-media/build/outputs/apk/androidTest/debug/engine-media-debug-androidTest.apk"

# Gate 0: Protected-6 SHA-256 pins + coreV100==14 + ABI==4 + WS-B <= 1,100 L caps.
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
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagFxPassHandlers.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagScenePassHandlers.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/ReferenceCountedFboPool.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/plan/DagRenderPlanner.kt": 1100,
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

# Verify both prebuilt androidTest APKs (or opt-in local build) BEFORE acquiring the device lock.
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  ./gradlew --no-daemon :engine-render:assembleDebugAndroidTest :engine-media:assembleDebugAndroidTest \
    2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
for apk in "$RENDER_TEST_APK" "$MEDIA_TEST_APK"; do
  test -f "$apk" || { echo "ERROR: APK_MISSING: $apk (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }
done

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
    adb -s "$SERIAL" shell "run-as $RENDER_TEST_PKG sh -c 'rm -rf files/task021_out'" >/dev/null 2>&1 || true
    adb -s "$SERIAL" shell "run-as $MEDIA_TEST_PKG sh -c 'rm -rf files/task021_out'" >/dev/null 2>&1 || true
    adb -s "$SERIAL" uninstall "$RENDER_TEST_PKG" >/dev/null 2>&1 || true
    adb -s "$SERIAL" uninstall "$MEDIA_TEST_PKG" >/dev/null 2>&1 || true
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  if [ -n "${SERIAL:-}" ]; then
    local pkg pm_out
    for pkg in "$RENDER_TEST_PKG" "$MEDIA_TEST_PKG"; do
      pm_out="$(adb -s "$SERIAL" shell pm list packages "$pkg" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${pkg}"; then
        log "GATE_E_FAIL: $pkg still installed"
        return 1
      fi
    done
    log "GATE_E_PASS: SM-M366B cleaned, $RENDER_TEST_PKG and $MEDIA_TEST_PKG uninstalled"
  fi
  return "$rc"
}
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM
trap gate_e_cleanup EXIT
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-021 SM-M366B render/audio burst" 2>/dev/null || true)"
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
log "Connected device: serial=$SERIAL model=$MODEL"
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

PULLED_DIR="$OUT_DIR/device_metrics"
rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"

adb -s "$SERIAL" uninstall "$RENDER_TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" uninstall "$MEDIA_TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$RENDER_TEST_APK"
adb -s "$SERIAL" install -r -t "$MEDIA_TEST_APK"
# The AAC .m4a fixture is generated in-test, so only the app-private output dirs are prepared.
adb -s "$SERIAL" shell run-as "$RENDER_TEST_PKG" mkdir -p files/task021_out
adb -s "$SERIAL" shell run-as "$MEDIA_TEST_PKG" mkdir -p files/task021_out

adb -s "$SERIAL" logcat -c || true
adb -s "$SERIAL" shell am instrument -w \
  -e class "$RENDER_TEST_CLASS" \
  "${RENDER_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  | tee "$OUT_DIR/device_render_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_render_instrument.log"
adb -s "$SERIAL" logcat -d > "$OUT_DIR/device_render_logcat.txt" 2>/dev/null || true

adb -s "$SERIAL" logcat -c || true
adb -s "$SERIAL" shell am instrument -w \
  -e class "$MEDIA_TEST_CLASS" \
  "${MEDIA_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  | tee "$OUT_DIR/device_audio_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_audio_instrument.log"
adb -s "$SERIAL" logcat -d > "$OUT_DIR/device_audio_logcat.txt" 2>/dev/null || true

# Deterministic pull of the pure-JSON metrics via run-as cat.
adb -s "$SERIAL" shell run-as "$RENDER_TEST_PKG" cat files/task021_out/task021_render_metrics.json \
  > "$PULLED_DIR/task021_render_metrics.json"
adb -s "$SERIAL" shell run-as "$MEDIA_TEST_PKG" cat files/task021_out/task021_audio_metrics.json \
  > "$PULLED_DIR/task021_audio_metrics.json"

python3 - "$PULLED_DIR" "$OUT_DIR/device_smoke_verify.json" \
  "$OUT_DIR/device_render_logcat.txt" "$OUT_DIR/device_audio_logcat.txt" <<'PY'
import json
import pathlib
import sys


pulled = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])
render_log_path = pathlib.Path(sys.argv[3])
audio_log_path = pathlib.Path(sys.argv[4])


def load_metrics(name):
    raw = (pulled / name).read_text(encoding="utf-8").strip()
    assert raw, f"{name} is empty (run-as cat failed?)"
    return json.loads(raw)


def marker_json(log_path, marker):
    text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.is_file() else ""
    assert marker in text, f"{marker} line missing from {log_path.name}"
    for line in text.splitlines():
        if marker not in line:
            continue
        tail = line[line.rindex(marker) + len(marker):].strip().lstrip(":").strip()
        try:
            return json.loads(tail)
        except json.JSONDecodeError:
            continue
    raise AssertionError(f"{marker} line found but no parseable JSON payload in {log_path.name}")


render = load_metrics("task021_render_metrics.json")
peak_render = int(render["peak_pss_kb"])
assert 0 < peak_render < 389120, f"render peak_pss_kb={peak_render} outside (0, 389120)"
assert int(render["gl_errors"]) == 0, f"render gl_errors={render['gl_errors']} != 0"
marker_json(render_log_path, "TASK021_RENDER_METRICS")

audio = load_metrics("task021_audio_metrics.json")
peak_audio = int(audio["peak_pss_kb"])
assert 0 < peak_audio < 389120, f"audio peak_pss_kb={peak_audio} outside (0, 389120)"
assert int(audio["errors"]) == 0, f"audio errors={audio['errors']} != 0"
marker_json(audio_log_path, "TASK021_AUDIO_METRICS")

out_json.write_text(
    json.dumps(
        {
            "status": "PASS",
            "render": {"peak_pss_kb": peak_render, "metrics": render},
            "audio": {"peak_pss_kb": peak_audio, "metrics": audio},
        },
        indent=2,
    )
    + "\n"
)
print("DEVICE_SMOKE_VERIFY_PASS")
PY

# Post-run thermal guard (< 40.0 C) and cleanup.
check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_021_SM_M366B_PASS"
