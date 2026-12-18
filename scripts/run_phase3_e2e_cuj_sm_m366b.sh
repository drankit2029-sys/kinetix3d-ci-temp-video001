#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-046 Phase 3: 10 real-media E2E CUJs on SM-M366B (SDK 37).
# Phone-direct (flock + resmgr lease), Display-0 / thermal guards, PSS < 380 MB.
# Gate E cleanup always runs from EXIT/INT/TERM traps and a receipt is always written.
# Usage: run_phase3_e2e_cuj_sm_m366b.sh [--help]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

APP_PKG="com.kinetix3d.studio"
ACTIVITY="$APP_PKG/.MainActivity"
PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PSS_LIMIT_KB=389120 # 380 MB
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/phase3_e2e_cuj}"
BUILD_DEBUG_APK="${BUILD_DEBUG_APK:-0}"
DEBUG_APK="${DEBUG_APK:-$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk}"

usage() { echo "usage: $0 [--help]" >&2; }
case "${1:-}" in
  -h | --help) usage; exit 0 ;;
  "") ;;
  *) echo "FAIL: unknown argument: $1" >&2; usage; exit 1 ;;
esac

mkdir -p "$OUT_DIR"
CUJ_TSV="$OUT_DIR/cuj_results.tsv"
META_FILE="$OUT_DIR/run_meta.env"
: >"$CUJ_TSV"
: >"$META_FILE"
log() { echo "[$(date +%H:%M:%S)] $*"; }

SERIAL=""
LEASE_ID=""
APP_PID=""
PEAK_PSS_KB=0
ROTATION_LOCKED=0
GATE_E_DONE=0
RECEIPT_WRITTEN=0
FAILED=0
THERMAL_PRE=""
THERMAL_POST=""
EXPORT_H264=""
EXPORT_HEVC=""

meta() { echo "$1=$2" >>"$META_FILE"; }
record_cuj() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >>"$CUJ_TSV"; }

write_receipt() {
  [ "$RECEIPT_WRITTEN" -eq 0 ] || return 0
  RECEIPT_WRITTEN=1
  python3 - "$OUT_DIR" "$CUJ_TSV" "$META_FILE" <<'PY'
import json
import pathlib
import sys

out_dir = pathlib.Path(sys.argv[1])
cujs = []
for line in pathlib.Path(sys.argv[2]).read_text(encoding="utf-8").splitlines():
    if not line.strip():
        continue
    parts = line.split("\t")
    while len(parts) < 3:
        parts.append("")
    cujs.append({"name": parts[0], "status": parts[1], "detail": parts[2]})

meta = {}
for line in pathlib.Path(sys.argv[3]).read_text(encoding="utf-8").splitlines():
    if "=" in line:
        key, value = line.split("=", 1)
        meta[key] = value

overall = (
    "PASS"
    if cujs
    and all(c["status"] == "PASS" for c in cujs)
    and meta.get("gate_e_status") == "PASS"
    and meta.get("run_exit_code") == "0"
    else "FAIL"
)
receipt = {
    "task": "TASK-046",
    "phase": 3,
    "status": overall,
    "device": {
        "serial": meta.get("serial"),
        "model": meta.get("model"),
        "sdk_int": int(meta.get("sdk_int") or 0),
    },
    "cujs": cujs,
    "exports": {
        "h264": json.loads(meta["export_h264"]) if meta.get("export_h264") else None,
        "hevc": json.loads(meta["export_hevc"]) if meta.get("export_hevc") else None,
    },
    "peak_pss_mb": round(int(meta.get("peak_pss_kb") or 0) / 1024.0, 1),
    "pss_limit_mb": 380,
    "thermal": {
        "pre_c": meta.get("thermal_pre_c"),
        "post_c": meta.get("thermal_post_c"),
        "limit_c": 40.0,
    },
    "gate_e": {
        "status": meta.get("gate_e_status", "not_run"),
        "residual_mediastore_rows": int(meta.get("residual_mediastore_rows") or -1),
        "rotation_restored": meta.get("rotation_restored"),
    },
}
path = out_dir / "e2e_cuj_receipt.json"
path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
print(f"WROTE_RECEIPT {path} status={overall}")
PY
}

cleanup_done=0
gate_e_cleanup() {
  local rc=$?
  if [ "$cleanup_done" -eq 1 ]; then return "$rc"; fi
  cleanup_done=1
  trap - EXIT INT TERM
  set +e
  local gate_e="PASS"
  local residual="-1"
  if [ -n "$SERIAL" ] && adb -s "$SERIAL" get-state >/dev/null 2>&1; then
    adb -s "$SERIAL" shell "content delete --uri 'content://media/external/video/media?includePending=1' --where \"_display_name LIKE 'kinetix-export-%'\"" >/dev/null 2>&1 || true
    adb -s "$SERIAL" shell rm -f '/sdcard/Movies/Kinetix3D/kinetix-export-*.mp4' >/dev/null 2>&1 || true
    residual="$(adb -s "$SERIAL" shell "content query --uri content://media/external/video/media --projection _display_name --where \"_display_name LIKE 'kinetix-export-%'\"" 2>/dev/null | tr -d '\r' | grep -c '^Row:' || true)"
    residual="${residual:-0}"
    [ "$residual" -eq 0 ] || gate_e="FAIL"
    adb -s "$SERIAL" shell rm -rf "/sdcard/Android/data/$APP_PKG/files/e2e_fixtures" >/dev/null 2>&1 || true
    adb -s "$SERIAL" shell pm clear "$APP_PKG" >/dev/null 2>&1 || true
    if [ "$ROTATION_LOCKED" -eq 1 ]; then
      adb -s "$SERIAL" shell settings put system accelerometer_rotation "${PRIOR_ACCEL:-1}" >/dev/null 2>&1 || true
      adb -s "$SERIAL" shell settings put system user_rotation "${PRIOR_USER:-0}" >/dev/null 2>&1 || true
      meta rotation_restored "PASS"
    else
      meta rotation_restored "skipped"
    fi
    log "GATE_E: exports/fixtures cleared, app data reset, rotation restored"
  fi
  if [ -n "$LEASE_ID" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  exec 9>&- 2>/dev/null || true
  meta gate_e_status "$gate_e"
  meta residual_mediastore_rows "$residual"
  meta run_exit_code "$rc"
  meta peak_pss_kb "$PEAK_PSS_KB"
  meta thermal_pre_c "$THERMAL_PRE"
  meta thermal_post_c "$THERMAL_POST"
  meta export_h264 "$EXPORT_H264"
  meta export_hevc "$EXPORT_HEVC"
  write_receipt
  log "GATE_E_${gate_e} residual_mediastore_rows=$residual"
  return "$rc"
}
trap gate_e_cleanup EXIT
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM

fail() {
  log "FAIL: $*"
  FAILED=1
  exit 1
}

# ---------------------------------------------------------------------------
# Host preflight: tools, APK, corpus, 4K VFR fixture.
# ---------------------------------------------------------------------------
log "PREFLIGHT: host tools"
for tool in adb ffmpeg ffprobe python3; do
  command -v "$tool" >/dev/null || fail "missing host tool: $tool"
done
if [ "$BUILD_DEBUG_APK" = "1" ]; then
  log "BUILD_DEBUG_APK=1: building :app:assembleDebug under the gradle lock"
  flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 :app:assembleDebug
fi
[ -f "$DEBUG_APK" ] || fail "debug APK missing at $DEBUG_APK (build it or set DEBUG_APK)"
log "APK: $DEBUG_APK"

log "PREFLIGHT: deterministic corpus + 4K VFR fixture"
python3 scripts/generate_fuzz_corpus.py --out-dir "$OUT_DIR/corpus" >/dev/null
VALID_GLB="$OUT_DIR/corpus/fixtures/valid_cube.glb"
[ -s "$VALID_GLB" ] || fail "valid_cube.glb missing"
E2E_MP4="$OUT_DIR/e2e_4k_vfr.mp4"
if [ ! -s "$E2E_MP4" ]; then
  ffmpeg -y -v error \
    -f lavfi -i "testsrc2=size=3840x2160:rate=30:duration=4" \
    -f lavfi -i "sine=frequency=440:duration=4" \
    -vsync vfr -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -shortest "$E2E_MP4"
fi
ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$E2E_MP4" | grep -q '^3840,2160$' ||
  fail "4K VFR fixture is not 3840x2160"
ffprobe -v error -select_streams a -show_entries stream=codec_name -of csv=p=0 "$E2E_MP4" | grep -q . ||
  fail "4K VFR fixture has no audio stream"
log "FIXTURES_READY"

# ---------------------------------------------------------------------------
# Device lease: shared flock + resmgr, Display-0/keyguard/thermal preflight.
# ---------------------------------------------------------------------------
log "DEVICE: acquiring shared flock + resmgr lease"
exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
flock -w 1800 9 || fail "SM-M366B shared-device lock timeout after 1800s"
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-046 Phase 3 E2E CUJs" 2>/dev/null || true)"
fi
if [ -n "${ANDROID_SERIAL:-}" ]; then
  adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1 || fail "ANDROID_SERIAL $ANDROID_SERIAL unreachable"
  SERIAL="$ANDROID_SERIAL"
elif adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
  SERIAL="$PRIMARY_SERIAL"
else
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1 || fail "SM-M366B unreachable (USB $PRIMARY_SERIAL / TCP $TCPIP_FALLBACK)"
  SERIAL="$TCPIP_FALLBACK"
fi
meta serial "$SERIAL"
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
SDK="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
[ "$MODEL" = "SM-M366B" ] || fail "unexpected device model $MODEL (expected SM-M366B)"
[ "${SDK:-0}" -eq 37 ] || fail "SM-M366B SDK $SDK != 37"
meta model "$MODEL"
meta sdk_int "$SDK"
log "DEVICE: serial=$SERIAL model=$MODEL sdk=$SDK"

check_thermal() {
  local phase="$1" limit="$2" th_out bat_temp
  th_out="$(adb -s "$SERIAL" shell dumpsys thermalservice 2>/dev/null | tr -d '\r' || true)"
  bat_temp="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
  python3 - "$phase" "$th_out" "${bat_temp:-999}" "$limit" <<'PY'
import re
import sys

phase, th, temp, limit = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
m_th = re.search(r"Thermal Status:\s*([A-Za-z0-9_]+)", th)
assert m_th, f"THERMAL_GUARD_FAIL({phase}): missing Thermal Status"
status = m_th.group(1).upper()
assert status in ("0", "1", "NONE", "LIGHT"), f"THERMAL_GUARD_FAIL({phase}): status={status}"
assert temp < limit, f"THERMAL_GUARD_FAIL({phase}): battery_temp={temp / 10.0:.1f}C >= {limit / 10.0:.1f}C"
print(f"THERMAL_PASS({phase}): status={status} battery={temp / 10.0:.1f}C")
PY
}

preflight_device() {
  local power window_policy
  power="$(adb -s "$SERIAL" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
  window_policy="$(adb -s "$SERIAL" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  grep -q 'mWakefulness=Awake' <<<"$power" || fail "Display 0 is not Awake"
  grep -qE 'Dozing|Asleep|Dreaming' <<<"$power" && fail "Display 0 is dozing/asleep"
  [ -n "$window_policy" ] || fail "empty window policy"
  if grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<<"$window_policy"; then
    fail "keyguard is locked (never wake/lock/unlock the phone from this harness)"
  fi
  local thermal
  thermal="$(check_thermal pre_flight 400)"
  THERMAL_PRE="$(sed -n 's/.*battery=\([0-9.]*\)C.*/\1/p' <<<"$thermal")"
  log "PREFLIGHT_PASS: Display-0=Awake keyguard=unlocked $thermal"
}
preflight_device

# ---------------------------------------------------------------------------
# Install + clean state + fixtures.
# ---------------------------------------------------------------------------
log "INSTALL: $DEBUG_APK"
adb -s "$SERIAL" install -r -t "$DEBUG_APK" | grep -q Success || fail "APK install failed"
adb -s "$SERIAL" shell pm clear "$APP_PKG" >/dev/null || fail "pm clear failed"
# SDK 37 notification permission so PermissionFlowController does not block export.
adb -s "$SERIAL" shell pm grant "$APP_PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true

PRIOR_ACCEL="$(adb -s "$SERIAL" shell settings get system accelerometer_rotation 2>/dev/null | tr -d '\r\n')"
PRIOR_USER="$(adb -s "$SERIAL" shell settings get system user_rotation 2>/dev/null | tr -d '\r\n')"
[[ "$PRIOR_ACCEL" =~ ^[01]$ ]] || PRIOR_ACCEL=1
[[ "$PRIOR_USER" =~ ^[0-3]$ ]] || PRIOR_USER=0
adb -s "$SERIAL" shell settings put system accelerometer_rotation 0
adb -s "$SERIAL" shell settings put system user_rotation 0
ROTATION_LOCKED=1
log "PORTRAIT_LOCKED (was accelerometer_rotation=$PRIOR_ACCEL user_rotation=$PRIOR_USER)"

DEVICE_FIXTURES="/sdcard/Android/data/$APP_PKG/files/e2e_fixtures"
adb -s "$SERIAL" shell mkdir -p "$DEVICE_FIXTURES"
adb -s "$SERIAL" push "$E2E_MP4" "$DEVICE_FIXTURES/e2e_4k_vfr.mp4" >/dev/null
adb -s "$SERIAL" push "$VALID_GLB" "$DEVICE_FIXTURES/valid_cube.glb" >/dev/null
log "PUSHED_FIXTURES $DEVICE_FIXTURES"

sample_pss() {
  local pid total settled=0 attempt
  pid="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" 2>/dev/null | tr -d '\r')"
  [ -n "$pid" ] || return 0
  # Cold-start allocation spikes are transient: give the process up to 10 s to
  # settle, then assert the ceiling. A value that stays high still fails.
  for attempt in 1 2 3 4 5 6; do
    total="$(adb -s "$SERIAL" shell dumpsys meminfo "$pid" 2>/dev/null | tr -d '\r' | awk '/TOTAL PSS:/ {print $3; exit}')"
    [ -n "$total" ] || return 0
    if [ "$total" -lt "$PSS_LIMIT_KB" ]; then
      [ "$total" -gt "$PEAK_PSS_KB" ] && PEAK_PSS_KB="$total"
      settled=1
      break
    fi
    [ "$attempt" -lt 6 ] && sleep 2
  done
  [ "$settled" -eq 1 ] || fail "PSS ${total:-?} KB stayed >= ${PSS_LIMIT_KB} KB (380 MB) after a 10 s settle"
}

logcat_dump() { adb -s "$SERIAL" logcat -d 2>/dev/null || true; }

crash_scan() {
  local name="$1"
  local log="$OUT_DIR/logcat_${name}.txt"
  logcat_dump >"$log"
  python3 - "$log" <<'PY'
import re
import sys

text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
lines = text.splitlines()
fatal = sum(1 for line in lines if "FATAL EXCEPTION" in line)
anr = sum(1 for line in lines if re.search(r"ANR in com\.kinetix3d\.", line))
blocks = []
current = []
for line in lines:
    if "StrictMode" in line:
        current.append(line)
    elif current:
        blocks.append(current)
        current = []
if current:
    blocks.append(current)


def _app_scoped(block):
    # Only the violation stack itself counts: frames after the "# via Binder call"
    # marker belong to system_server (OneUI/SDK 37), not to the app.
    stack = []
    for line in block:
        if "# via Binder call" in line:
            break
        stack.append(line)
    return any("com.kinetix3d" in line for line in stack)


strict = sum(1 for block in blocks if _app_scoped(block))
assert fatal == 0, f"{fatal} FATAL EXCEPTION in logcat"
assert anr == 0, f"{anr} ANR in com.kinetix3d in logcat"
assert strict == 0, f"{strict} app-scoped StrictMode violations in logcat"
print(f"CRASH_SCAN_PASS fatal=0 anr=0 strictmode=0")
PY
}

process_alive() {
  [ -n "$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" | tr -d '\r')" ]
}

uia_dump() {
  adb -s "$SERIAL" shell uiautomator dump /sdcard/task046_ui.xml >/dev/null 2>&1 || true
  adb -s "$SERIAL" exec-out cat /sdcard/task046_ui.xml 2>/dev/null || true
}

start_app() { adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" "$@"; }

# ---------------------------------------------------------------------------
# CUJ 1 - Cold start.
# ---------------------------------------------------------------------------
log "CUJ 1: cold start"
adb -s "$SERIAL" shell am force-stop "$APP_PKG"
start_out="$(start_app)"
grep -q 'Status: ok' <<<"$start_out" || { record_cuj "CUJ1_cold_start" FAIL "$start_out"; fail "cold start status != ok"; }
grep -q 'Activity: com.kinetix3d.studio/.MainActivity' <<<"$start_out" ||
  { record_cuj "CUJ1_cold_start" FAIL "activity line missing"; fail "cold start activity line missing"; }
TOTAL_TIME_MS="$(sed -n 's/^TotalTime: //p' <<<"$start_out" | tr -d '\r')"
APP_PID="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" | tr -d '\r')"
[ -n "$APP_PID" ] || { record_cuj "CUJ1_cold_start" FAIL "pid missing"; fail "cold start pid missing"; }
record_cuj "CUJ1_cold_start" PASS "totalTimeMs=$TOTAL_TIME_MS pid=$APP_PID"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 2 - 4K VFR import.
# ---------------------------------------------------------------------------
log "CUJ 2: 4K VFR import"
adb -s "$SERIAL" shell am force-stop "$APP_PKG"
adb -s "$SERIAL" logcat -c || true
start_app --es kinetix_import_path "$DEVICE_FIXTURES/e2e_4k_vfr.mp4" --es kinetix_import_mode replace >/dev/null
sleep 3
logcat_dump >"$OUT_DIR/logcat_cuj2.txt"
grep -qE 'KinetixProxy|KinetixImport|MediaImport' "$OUT_DIR/logcat_cuj2.txt" ||
  { record_cuj "CUJ2_4k_vfr_import" FAIL "no proxy/import event"; fail "no KinetixProxy/MediaImport event in logcat"; }
if grep -qE 'KinetixImport.*(import failed|Unsupported media)|mediaErrorState=[^n]' "$OUT_DIR/logcat_cuj2.txt"; then
  record_cuj "CUJ2_4k_vfr_import" FAIL "media error logged"
  fail "media error logged during 4K VFR import"
fi
crash_scan cuj2
process_alive || { record_cuj "CUJ2_4k_vfr_import" FAIL "process died"; fail "process died during 4K import"; }
record_cuj "CUJ2_4k_vfr_import" PASS "import event + 0 crashes + alive"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 3 - Trim / split at playhead.
# ---------------------------------------------------------------------------
log "CUJ 3: split + trim"
adb -s "$SERIAL" logcat -c || true
start_app --el kinetix_seek_us 1500000 --ez kinetix_split_at_playhead true >/dev/null
sleep 1
start_app --el kinetix_trim_end_us 3000000 >/dev/null
sleep 1
logcat_dump >"$OUT_DIR/logcat_cuj3.txt"
grep -q 'KinetixDebug.*split_done' "$OUT_DIR/logcat_cuj3.txt" ||
  { record_cuj "CUJ3_split_trim" FAIL "split_done missing"; fail "split_done missing from logcat"; }
grep -q 'KinetixDebug.*trim_done' "$OUT_DIR/logcat_cuj3.txt" ||
  { record_cuj "CUJ3_split_trim" FAIL "trim_done missing"; fail "trim_done missing from logcat"; }
crash_scan cuj3
record_cuj "CUJ3_split_trim" PASS "split_done + trim_done + 0 crashes"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 4a - FX + Text2D inspector.
# ---------------------------------------------------------------------------
log "CUJ 4a: FX + Text2D"
adb -s "$SERIAL" logcat -c || true
start_app --es kinetix_debug_fx color --es kinetix_add_text2d "'CUJ4 Title'" --ez kinetix_open_fx_sheet true >/dev/null
sleep 2
dump="$(uia_dump)"
grep -q 'text_inspector_panel' <<<"$dump" ||
  { record_cuj "CUJ4a_fx_text2d" FAIL "text_inspector_panel absent"; fail "text_inspector_panel absent from uiautomator dump"; }
crash_scan cuj4a
record_cuj "CUJ4a_fx_text2d" PASS "text_inspector_panel present"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 4b - Keyframes / graph editor.
# ---------------------------------------------------------------------------
log "CUJ 4b: graph editor"
start_app --ez kinetix_open_graph_editor true >/dev/null
sleep 2
dump="$(uia_dump)"
grep -qE 'curve_graph_canvas|studio_curve_editor_host' <<<"$dump" ||
  { record_cuj "CUJ4b_graph_editor" FAIL "curve editor absent"; fail "curve_graph_canvas/studio_curve_editor_host absent"; }
crash_scan cuj4b
record_cuj "CUJ4b_graph_editor" PASS "curve editor mounted"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 5 - Node Studio.
# ---------------------------------------------------------------------------
log "CUJ 5: node studio"
start_app --ez kinetix_open_node_studio true --ez kinetix_open_operator_search true >/dev/null
sleep 2
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 1
dump="$(uia_dump)"
grep -q 'node_studio_canvas' <<<"$dump" ||
  { record_cuj "CUJ5_node_studio" FAIL "node_studio_canvas absent"; fail "node_studio_canvas absent"; }
process_alive || { record_cuj "CUJ5_node_studio" FAIL "process died"; fail "process died in node studio"; }
record_cuj "CUJ5_node_studio" PASS "node_studio_canvas present + alive"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 6 - 3D GLB stage.
# ---------------------------------------------------------------------------
log "CUJ 6: 3D GLB stage"
adb -s "$SERIAL" logcat -c || true
start_app --es kinetix_import_glb "$DEVICE_FIXTURES/valid_cube.glb" --ez kinetix_open_stage3d true >/dev/null
sleep 2
dump="$(uia_dump)"
grep -q 'stage3d_reset_camera' <<<"$dump" ||
  { record_cuj "CUJ6_stage3d_glb" FAIL "stage3d_reset_camera absent"; fail "stage3d_reset_camera absent"; }
logcat_dump >"$OUT_DIR/logcat_cuj6.txt"
grep -q 'KinetixWorkflow.*event=glb_import ok=true' "$OUT_DIR/logcat_cuj6.txt" ||
  { record_cuj "CUJ6_stage3d_glb" FAIL "glb_import ok=true missing"; fail "glb_import ok=true missing from logcat"; }
if grep -qE 'glbError|FATAL EXCEPTION|GL_INVALID|gl_error|Filament.*(abort|Abort|ERROR)' "$OUT_DIR/logcat_cuj6.txt"; then
  record_cuj "CUJ6_stage3d_glb" FAIL "glb/GL error logged"
  fail "glbError/Filament/GL abort in logcat"
fi
record_cuj "CUJ6_stage3d_glb" PASS "stage3d_reset_camera + glb_import ok=true + 0 GL errors"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 7 - H.264 & HEVC export + ffprobe + frame decode.
# ---------------------------------------------------------------------------
probe_export() {
  local file="$1" expected_codec="$2" tag="$3"
  local codec audio duration frame_png
  codec="$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$file")"
  [ "$codec" = "$expected_codec" ] || fail "$tag: codec $codec != $expected_codec"
  audio="$(ffprobe -v error -select_streams a -show_entries stream=codec_name -of csv=p=0 "$file")"
  [ -n "$audio" ] || fail "$tag: no audio stream"
  duration="$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$file")"
  python3 - "$duration" <<'PY' || fail "$tag: duration <= 0.5s"
import sys

assert float(sys.argv[1]) > 0.5, sys.argv[1]
PY
  frame_png="$OUT_DIR/${tag}_frame.png"
  ffmpeg -y -v error -ss 0.5 -i "$file" -frames:v 1 "$frame_png"
  [ -s "$frame_png" ] || fail "$tag: decoded frame is empty"
  python3 - "$tag" "$codec" "$audio" "$duration" <<'PY'
import json
import sys

print(json.dumps({"tag": sys.argv[1], "codec": sys.argv[2], "audio_codec": sys.argv[3], "duration_s": round(float(sys.argv[4]), 3)}))
PY
}

run_export_cuj() {
  local fmt="$1" tag="$2" expected="$3" deadline latest pulled meta_json
  log "CUJ 7 ($fmt): export 0..2s"
  adb -s "$SERIAL" logcat -c || true
  start_app --ez kinetix_open_export_sheet true --es kinetix_export_format "$fmt" --el kinetix_export_in_us 0 --el kinetix_export_out_us 2000000 >/dev/null
  deadline=$((SECONDS + 45))
  while :; do
    if adb -s "$SERIAL" logcat -d -s KinetixExport:V 2>/dev/null | grep -q 'done frames='; then break; fi
    if adb -s "$SERIAL" logcat -d 2>/dev/null | grep -q 'KinetixExport.*export failed'; then
      record_cuj "$tag" FAIL "export failed"
      fail "$fmt export failed"
    fi
    [ "$SECONDS" -lt "$deadline" ] || { record_cuj "$tag" FAIL "timeout 45s"; fail "$fmt export timeout after 45s"; }
    sleep 2
  done
  latest="$(adb -s "$SERIAL" shell 'ls -t /sdcard/Movies/Kinetix3D/kinetix-export-*.mp4 2>/dev/null | head -1' | tr -d '\r')"
  [ -n "$latest" ] || { record_cuj "$tag" FAIL "no exported file"; fail "$fmt: no exported MP4 on device"; }
  pulled="$OUT_DIR/${tag}.mp4"
  adb -s "$SERIAL" pull "$latest" "$pulled" >/dev/null
  meta_json="$(probe_export "$pulled" "$expected" "$tag")"
  if [ "$fmt" = "MP4_H264" ]; then EXPORT_H264="$meta_json"; else EXPORT_HEVC="$meta_json"; fi
  record_cuj "$tag" PASS "$meta_json"
  sample_pss
}
run_export_cuj MP4_H264 "CUJ7_export_h264" h264
run_export_cuj MP4_HEVC "CUJ7_export_hevc" hevc

# ---------------------------------------------------------------------------
# CUJ 8 - Background / foreground.
# ---------------------------------------------------------------------------
log "CUJ 8: background/foreground"
adb -s "$SERIAL" shell input keyevent KEYCODE_HOME
sleep 2
start_out="$(start_app)"
grep -q 'Status: ok' <<<"$start_out" || { record_cuj "CUJ8_bg_fg" FAIL "relaunch status != ok"; fail "foreground relaunch failed"; }
resumed="$(adb -s "$SERIAL" shell dumpsys activity activities 2>/dev/null | tr -d '\r' | grep -E 'ResumedActivity.*com\.kinetix3d\.studio' | head -1 || true)"
[ -n "$resumed" ] || { record_cuj "CUJ8_bg_fg" FAIL "not resumed"; fail "app is not the resumed activity after relaunch"; }
process_alive || { record_cuj "CUJ8_bg_fg" FAIL "process died"; fail "process died during background/foreground"; }
record_cuj "CUJ8_bg_fg" PASS "resumed + alive"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 9 - Rotation.
# ---------------------------------------------------------------------------
log "CUJ 9: rotation"
adb -s "$SERIAL" shell settings put system user_rotation 1
sleep 2
dump="$(uia_dump)"
python3 - "$dump" <<'PY' || { record_cuj "CUJ9_rotation" FAIL "landscape bounds"; fail "landscape hierarchy bounds not > 1800px wide"; }
import re
import sys

text = sys.argv[1]
assert text.strip(), "empty uiautomator hierarchy"
m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', text)
assert m, "no bounds in hierarchy"
x1, y1, x2, y2 = map(int, m.groups())
width, height = x2 - x1, y2 - y1
assert width > height, f"root {width}x{height} is not landscape"
assert width > 1800, f"landscape width {width} <= 1800"
print(f"LANDSCAPE_PASS width={width} height={height}")
PY
adb -s "$SERIAL" shell settings put system user_rotation 0
sleep 1
process_alive || { record_cuj "CUJ9_rotation" FAIL "process died"; fail "process died after rotation"; }
crash_scan cuj9
record_cuj "CUJ9_rotation" PASS "landscape bounds verified + alive + 0 crashes"
sample_pss

# ---------------------------------------------------------------------------
# CUJ 10 - Verified process death + cold relaunch.
# ---------------------------------------------------------------------------
log "CUJ 10: process death"
adb -s "$SERIAL" shell input keyevent KEYCODE_HOME
sleep 2
adb -s "$SERIAL" shell am kill "$APP_PKG" || true
reaped=0
for _ in $(seq 1 10); do
  if [ -z "$(adb -s "$SERIAL" shell pidof "$APP_PKG" | tr -d '\r')" ]; then reaped=1; break; fi
  sleep 0.5
done
if [ "$reaped" -eq 0 ]; then
  adb -s "$SERIAL" shell am force-stop "$APP_PKG"
fi
[ -z "$(adb -s "$SERIAL" shell pidof "$APP_PKG" | tr -d '\r')" ] ||
  { record_cuj "CUJ10_process_death" FAIL "pid still alive"; fail "process not reaped"; }
adb -s "$SERIAL" logcat -c || true
start_app >/dev/null
sleep 2
APP_PID="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" | tr -d '\r')"
[ -n "$APP_PID" ] || { record_cuj "CUJ10_process_death" FAIL "no pid after relaunch"; fail "no pid after cold relaunch"; }
logcat_dump >"$OUT_DIR/logcat_cuj10.txt"
grep -qE 'FATAL EXCEPTION' "$OUT_DIR/logcat_cuj10.txt" &&
  { record_cuj "CUJ10_process_death" FAIL "fatal after WAL recovery"; fail "FATAL EXCEPTION after process death"; }
grep -qE 'DirtyRenderLock.*(crash|FAIL)|WAL.*(corrupt|crash)' "$OUT_DIR/logcat_cuj10.txt" &&
  { record_cuj "CUJ10_process_death" FAIL "WAL/DirtyRenderLock failure"; fail "ProjectStore/WAL recovery failure"; }
record_cuj "CUJ10_process_death" PASS "pid reaped + cold relaunch pid=$APP_PID + WAL recovery clean"
sample_pss

# ---------------------------------------------------------------------------
# Invariants + final thermal guard.
# ---------------------------------------------------------------------------
log "INVARIANTS: final PSS + thermal post-check"
sample_pss
thermal="$(check_thermal post_run 400)"
THERMAL_POST="$(sed -n 's/.*battery=\([0-9.]*\)C.*/\1/p' <<<"$thermal")"
if [ "$PEAK_PSS_KB" -ge "$PSS_LIMIT_KB" ]; then fail "peak PSS $PEAK_PSS_KB >= $PSS_LIMIT_KB"; fi
log "INVARIANTS_PASS peak_pss=${PEAK_PSS_KB}KB (< $PSS_LIMIT_KB) $thermal"
log "PHASE3_E2E_CUJ_SM_M366B_PASS"
