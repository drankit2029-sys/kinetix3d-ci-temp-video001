#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-016 Physical Hardware Burst on Samsung Galaxy M36 5G (SM-M366B, 8 GB RAM).
# Enforces Gate 0 (1863732 Protected-6 + split caps), DECISION-013B-AUTONOMOUS-MERGE keyguard & thermal policy,
# Task016ExportSmokeAndroidTest on Exynos H.264 hardware encoder, ffprobe MP4/GIF proof, PSS < 380 MB, and Gate E cleanup.


ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"


OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_016_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }


# Gate 0: Protected-6 SHA-256 (1863732) + coreV100==14 + ABI==4 + Split Caps
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib, json, pathlib, re, sys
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
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt": 1500,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 1080,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareExportSession.kt": 800,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt": 350,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/ExportMuxerController.kt": 250,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/GifExporter.kt": 450,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/MedianCutQuantizer.kt": 250,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/GifLzwEncoder.kt": 250,
}
counts = {}
for rel, cap in CAPS.items():
    n = len((root / rel).read_text(encoding="utf-8").splitlines())
    counts[rel] = n
    assert n <= cap, f"Cap exceeded in {rel}: {n} > {cap}"
pathlib.Path(sys.argv[2]).write_text(json.dumps({"status": "PASS", "coreV100_size": len(core_items), "counts": counts}, indent=2) + "\n")
print("GATE0_STATIC_PASS")
PY


# Verify prebuilt androidTest APK (or opt-in local build) BEFORE acquiring device lock
TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  ./gradlew --no-daemon :engine-render:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
test -f "$TEST_APK" || { echo "ERROR: APK_MISSING: $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }


PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"


# Shared-device flock + optional resmgr lease
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 900 9 || { echo "ERROR: SM-M366B lock timeout" >&2; exit 2; }
fi
TEST_PKG="com.kinetix3d.render.test"
SERIAL=""
LEASE_ID=""
GATE_E_DONE=0
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task016 files/task016_out'" >/dev/null 2>&1 || true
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
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-016 SM-M366B export burst" 2>/dev/null || true)"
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
import re, sys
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


CLIP_A="$OUT_DIR/clip_a.mp4"
CLIP_B="$OUT_DIR/clip_b.mp4"
PULLED_DIR="$OUT_DIR/device_exports"
rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"


ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "testsrc2=size=640x360:rate=30:duration=2.0" \
  -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=2.0" \
  -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k -ac 2 "$CLIP_A"
ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "smptebars=size=640x360:rate=30:duration=2.0" \
  -f lavfi -i "sine=frequency=880:sample_rate=48000:duration=2.0" \
  -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k -ac 2 "$CLIP_B"


adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$TEST_APK"
tar -cf - -C "$OUT_DIR" clip_a.mp4 clip_b.mp4 \
  | adb -s "$SERIAL" shell -T "run-as $TEST_PKG sh -c 'rm -rf files/task016 files/task016_out && mkdir -p files/task016 files/task016_out && tar -xf - -C files/task016'"


adb -s "$SERIAL" shell am instrument -w \
  -e class com.kinetix3d.render.export.Task016ExportSmokeAndroidTest \
  "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  | tee "$OUT_DIR/device_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_instrument.log"


adb -s "$SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task016_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"


python3 - "$PULLED_DIR" "$OUT_DIR/device_export_verify.json" <<'PY'
import json, pathlib, subprocess, sys


out_dir = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


def ffprobe_streams(path: pathlib.Path):
    proc = subprocess.run(
        ["ffprobe", "-v", "error", "-print_format", "json", "-show_streams", "-show_format", str(path)],
        capture_output=True, text=True, check=True,
    )
    return json.loads(proc.stdout)


mc = ffprobe_streams(out_dir / "multiclip_transition.mp4")
mc_types = {s["codec_type"] for s in mc["streams"]}
assert {"video", "audio"}.issubset(mc_types), f"Missing A/V streams: {mc_types}"


cq = ffprobe_streams(out_dir / "cq_fallback.mp4")
cq_v = [s for s in cq["streams"] if s["codec_type"] == "video"]
assert cq_v and int(cq_v[0].get("has_b_frames", 0)) == 0, f"Unexpected B-frames: {cq_v}"


gif_bytes = (out_dir / "streaming_reused_buf.gif").read_bytes()
assert gif_bytes[:6] == b"GIF89a" and len(gif_bytes) > 64, "Invalid GIF89a output"


metrics = json.loads((out_dir / "task016_metrics.json").read_text(encoding="utf-8"))
assert int(metrics["multiclip_frames"]) >= 60
assert int(metrics["multiclip_audio_frames"]) > 0
assert int(metrics["gif_frames"]) > 0
assert int(metrics["cancel_leftovers"]) == 0
peak_pss_kb = int(metrics["peak_pss_kb"])
assert 0 < peak_pss_kb < 389120, f"PSS exceeded 380 MB budget: {peak_pss_kb} KB"


out_json.write_text(json.dumps({
    "status": "PASS",
    "peak_pss_kb": peak_pss_kb,
    "metrics": metrics,
    "mc_streams": sorted(mc_types),
}, indent=2) + "\n")
print("DEVICE_EXPORT_VERIFY_PASS")
PY


check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_016_SM_M366B_PASS"
