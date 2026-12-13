#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-012C Hardware Burst Verification on Samsung Galaxy M36 5G (SM-M366B).
# Two-pass fail-closed multimodal vision workflow (zero-hint order: DeepSeek -> Gemini):
#   Pass 1: ./scripts/burst_task_012c_sm_m366b.sh
#           (Runs pre-flight static gate, RUN_CUMULATIVE_BURSTS=1 across p0_int/011a/011b/011c/012a/012b,
#            Display 0 + all 6 form factors across all 3 themes, PHONE_LANDSCAPE 56/44 Horizontal Split
#            with sash drag + Timeline/FX & Color/Audio right-pane switching, Floating Frosted HUD,
#            VuBarLeaf audio mixer, PID-scoped KinetixRecomp == 0 windows, Reduce Motion, Gate E cleanup,
#            and exits non-zero with VISION_PENDING: until VISION_REVIEW_JSON exists.)
#   Pass 2: Inspect all 20 PNGs in $SHOT_DIR (DeepSeek -> Gemini zero-hint order), populate $VISION_REVIEW_JSON, then run:
#           ./scripts/burst_task_012c_sm_m366b.sh --verify-vision


REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"
OUT_DIR="${OUT_DIR:-$REPO_ROOT/build/burst_task_012c_sm_m366b}"
LOG_DIR="$OUT_DIR/logs"
SHOT_DIR="$OUT_DIR/screenshots"
METRICS_DIR="$OUT_DIR/metrics"
FIXTURE_LOCAL="$OUT_DIR/fixtures"
VISION_REVIEW_JSON="${VISION_REVIEW_JSON:-$OUT_DIR/vision_review.json}"


# ---------------------------------------------------------------------------
# Pass-2 --verify-vision EARLY EXIT (runs BEFORE flock, rm -f, or trap on_exit)
# ---------------------------------------------------------------------------
run_vision_gate() {
  if [ ! -f "$VISION_REVIEW_JSON" ]; then
    echo "VISION_PENDING: Inspect all 20 PNGs in $SHOT_DIR (DeepSeek -> Gemini zero-hint order), write $VISION_REVIEW_JSON, then run '$0 --verify-vision'"
    return 1
  fi


  python3 - "$VISION_REVIEW_JSON" "$SHOT_DIR" <<'PY'
import hashlib
import json
import os
import re
import sys


json_path, shot_dir = sys.argv[1], sys.argv[2]
assert os.path.isfile(json_path), f"VISION_REVIEW_JSON missing: {json_path}"
assert os.path.isdir(shot_dir), f"SHOT_DIR missing: {shot_dir}"


disk_pngs = sorted(
    os.path.realpath(os.path.join(shot_dir, f))
    for f in os.listdir(shot_dir)
    if f.lower().endswith(".png") and os.path.isfile(os.path.join(shot_dir, f))
)
assert disk_pngs, f"No PNG screenshots found on disk in {shot_dir}"


with open(json_path, "r", encoding="utf-8") as fh:
    data = json.load(fh)
assert isinstance(data, dict), "VISION_REVIEW_JSON root must be an object"


def require_nonneg_int(obj, key):
    assert key in obj, f"Missing integer field: {key}"
    val = obj[key]
    assert isinstance(val, int) and not isinstance(val, bool) and val >= 0, (
        f"Field {key} must be a non-negative non-bool int, got {val!r}"
    )
    return val


reviews = data.get("reviews")
assert isinstance(reviews, list) and reviews, "reviews must be a non-empty list"


parse_count = require_nonneg_int(data, "parse_count")
p0_total = require_nonneg_int(data, "p0")
p1_total = require_nonneg_int(data, "p1")
assert parse_count == len(reviews), f"parse_count={parse_count} != len(reviews)={len(reviews)}"
assert len(reviews) == len(disk_pngs), (
    f"Exact disk PNG count mismatch: reviews={len(reviews)} disk_pngs={len(disk_pngs)}"
)


required_keys = [
    "d0_portrait",
    "d0_blend_overlay",
    "d0_cut_transition",
    "d0_reverse_clip",
    "d0_freeze_frame",
    "vd_compact_font13",
    "vd_landscape",
    "vd_foldable",
    "vd_tablet",
    "audio_mixer_ducking",
    "vd_desktop",
    "vd_floating_hud",
    "vd_landscape_fx",
    "vd_landscape_audio",
    "vd_landscape_sash_180dp_fx",
    "d0_theme_obsidian_pro",
    "d0_theme_graphite_mono",
    "d0_theme_cinema_tungsten",
    "d0_theme_warm_relaunch",
    "d0_reduce_motion",
]
assert len(disk_pngs) == len(required_keys), (
    f"Expected exactly {len(required_keys)} PNGs on disk, found {len(disk_pngs)}"
)
hex64_re = re.compile(r"^[0-9a-f]{64}$")
shot_dir_real = os.path.realpath(shot_dir)
seen_paths = set()
seen_tags = set()
norm_observations = []


for idx, item in enumerate(reviews):
    assert isinstance(item, dict), f"reviews[{idx}] must be an object"
    for sev in ("p0", "p1"):
        if sev in item:
            assert require_nonneg_int(item, sev) == 0, f"reviews[{idx}].{sev} != 0"
    raw_file = item.get("file")
    raw_obs = item.get("observation")
    raw_sha = item.get("sha256")
    assert isinstance(raw_file, str) and raw_file.strip(), f"reviews[{idx}].file invalid"
    assert isinstance(raw_obs, str) and len(raw_obs.strip()) >= 20, (
        f"reviews[{idx}].observation must be string >= 20 chars"
    )
    norm_obs = " ".join(raw_obs.lower().split())
    norm_observations.append(norm_obs)
    assert isinstance(raw_sha, str) and hex64_re.match(raw_sha.strip().lower()), (
        f"reviews[{idx}].sha256 must be 64-char hex"
    )
    fname = raw_file.strip()
    fpath = fname if os.path.isabs(fname) else os.path.join(shot_dir, fname)
    assert os.path.isfile(fpath), f"Screenshot not found: {fpath}"
    canon = os.path.realpath(fpath)
    assert canon.startswith(shot_dir_real + os.sep), f"Path escapes SHOT_DIR: {canon}"
    assert canon not in seen_paths, f"Duplicate screenshot in reviews: {canon}"
    seen_paths.add(canon)
    with open(canon, "rb") as img_fh:
        actual_sha = hashlib.sha256(img_fh.read()).hexdigest().lower()
    assert actual_sha == raw_sha.strip().lower(), (
        f"SHA-256 mismatch for {fname}: claimed={raw_sha} actual={actual_sha}"
    )
    base_low = os.path.basename(canon).lower()
    for tag in required_keys:
        if tag in base_low:
            seen_tags.add(tag)


assert len(set(norm_observations)) == len(reviews), (
    f"Boilerplate/duplicate observations detected: unique={len(set(norm_observations))} != reviews={len(reviews)}"
)
assert seen_paths == set(disk_pngs), "Reviewed PNG set does not exactly match disk PNG set"
missing = [k for k in required_keys if k not in seen_tags]
assert not missing, f"Missing required screenshot tags: {missing}"
assert p0_total == 0 and p1_total == 0, f"Visual defects present: p0={p0_total} p1={p1_total}"
print(f"VISION_REVIEW_PASS parse_count={parse_count} disk_pngs={len(disk_pngs)} unique_obs={len(norm_observations)} p0=0 p1=0")
PY
}


if [ "${1:-}" = "--verify-vision" ]; then
  run_vision_gate
  exit $?
fi


mkdir -p "$LOG_DIR" "$SHOT_DIR" "$METRICS_DIR" "$FIXTURE_LOCAL"


# ---------------------------------------------------------------------------
# Pre-Flight Cumulative Static Gate (Forbidden-5 + AndroidManifest.xml SHA-256,
# coreV100==14, ABI==4, God-File Line Caps, audit_dead_wires.py,
# unconditional verify_all_shaders_glslang.py --require-glslang)
# ---------------------------------------------------------------------------
python3 - "$REPO_ROOT" "$METRICS_DIR/preflight_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


PINNED_FILES = {
    "gradle/libs.versions.toml": "46df65a22db6bf30a37430d000157f28da95922af5f5eb16f380c3737def0788",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
}


errors = []
for rel, expected in PINNED_FILES.items():
    p = root / rel
    if not p.is_file():
        errors.append(f"Missing pinned file: {rel}")
        continue
    actual = hashlib.sha256(p.read_bytes()).hexdigest()
    if actual != expected:
        errors.append(f"SHA-256 drift in {rel}: actual={actual} expected={expected}")


schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
if len(core_items) != 14:
    errors.append(f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14")


rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
m_abi = re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*(\d+)\s*;", rust_txt)
abi_ver = int(m_abi.group(1)) if m_abi else -1
if abi_ver != 4:
    errors.append(f"KINETIX_AUDIO_ABI_VERSION={abi_ver} != 4")


sd_lines = len((root / "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt").read_text(encoding="utf-8").splitlines())
dag_lines = len((root / "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt").read_text(encoding="utf-8").splitlines())
if sd_lines > 1500:
    errors.append(f"StudioDialogs.kt lines={sd_lines} > 1500")
if dag_lines > 1080:
    errors.append(f"DagRenderExecutor.kt lines={dag_lines} > 1080")


report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED_FILES),
    "coreV100_size": len(core_items),
    "kinetix_audio_abi_version": abi_ver,
    "studio_dialogs_lines": sd_lines,
    "dag_render_executor_lines": dag_lines,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY


python3 "$REPO_ROOT/scripts/audit_dead_wires.py" --repo-root "$REPO_ROOT" --check-git-base main --json-out "$OUT_DIR/dead_wires.json"
python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" --repo-root "$REPO_ROOT" --require-glslang --json-out "$METRICS_DIR/shaders.json"


# ---------------------------------------------------------------------------
# Re-entrant non-truncating shared-device flock (900 s timeout)
# ---------------------------------------------------------------------------
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>/tmp/sm_m366b_adb.lock
  flock -w 900 9 || { echo "FAIL: Timed out waiting for /tmp/sm_m366b_adb.lock" >&2; exit 1; }
fi


# Optional Cumulative Regression Burst Hook (P0-INT + 011A/011B/011C/012A)
for prev_burst in \
  "$REPO_ROOT/scripts/burst_p0_int_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011a_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011b_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011c_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_012a_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_012b_sm_m366b.sh"; do
  if [ -f "$prev_burst" ]; then
    bash -n "$prev_burst"
    if [ "${RUN_CUMULATIVE_BURSTS:-0}" = "1" ]; then
      echo "=== [Cumulative Regression] Running $(basename "$prev_burst") ==="
      prev_log="$LOG_DIR/cumulative_$(basename "$prev_burst" .sh).log"
      set +e
      env -u OUT_DIR -u VISION_REVIEW_JSON bash "$prev_burst" >"$prev_log" 2>&1
      prev_rc=$?
      set -e
      cat "$prev_log"
      if [ "$prev_rc" -ne 0 ]; then
        if grep -qE "VISION_(GATE_)?PENDING:" "$prev_log" && grep -q "GATE_E_PASS" "$prev_log" && {
          grep -q "TELEMETRY_PASS" "$prev_log" || {
            grep -q "LOGCAT_OK" "$prev_log" && grep -q "EXPORT_VERIFIED" "$prev_log" && grep -qF "THERMAL_GUARD_PASS(post_burst)" "$prev_log"
          }
        }; then
          echo "CUMULATIVE_REGRESSION_PASS1_OK: $(basename "$prev_burst") (VISION_PENDING + GATE_E_PASS + telemetry/011b sentinels)"
        else
          echo "FAIL: Cumulative regression failed in $prev_burst (rc=$prev_rc)" >&2
          exit 1
        fi
      fi
    fi
  fi
done


rm -f "$SHOT_DIR"/*.png "$VISION_REVIEW_JSON"


PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PKG="com.kinetix3d.studio"
ACTIVITY="${PKG}/.MainActivity"
DEBUG_APK="${KINETIX_APK:-$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
MEDIA_DIR="/sdcard/Movies/KinetixTask012B"
ASSERT_LOG="$OUT_DIR/assertions.txt"
: > "$ASSERT_LOG"
log_assert() { echo "$1" | tee -a "$ASSERT_LOG"; }


ui_dump_phone() {
  adb -s "$PHONE" shell uiautomator dump /data/local/tmp/task012c_ui.xml >/dev/null 2>&1 || true
  adb -s "$PHONE" shell cat /data/local/tmp/task012c_ui.xml 2>/dev/null | tr -d '\r' || true
}


tap_phone_ui_text() {
  local wanted="$1" xml coords
  xml="$(ui_dump_phone)"
  coords="$(printf '%s' "$xml" | python3 -c '
import re
import sys
import xml.etree.ElementTree as ET


wanted = sys.argv[1]
try:
    root = ET.fromstring(sys.stdin.read())
except ET.ParseError:
    sys.exit(1)
for node in root.iter("node"):
    text = node.attrib.get("text", "")
    desc = node.attrib.get("content-desc", "")
    if wanted.lower() in text.lower() or wanted.lower() in desc.lower():
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if m:
            x0, y0, x1, y1 = map(int, m.groups())
            print((x0 + x1) // 2, (y0 + y1) // 2)
            sys.exit(0)
sys.exit(1)
' "$wanted")" || { log_assert "UI_TEXT_NOT_FOUND text=$wanted"; return 1; }
  # shellcheck disable=SC2086
  adb -s "$PHONE" shell input tap $coords
  sleep 1
}


begin_recomp_window() {
  adb -s "$PHONE" logcat -c || { log_assert "RECOMP_LOGCAT_CLEAR_FAIL"; exit 1; }
}


assert_zero_recomp_window() {
  local label="$1"
  local scope_regex="${2:-scope=}"
  local cur_pid raw count
  cur_pid="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  test -n "${RECOMP_PID:-}" && test "$cur_pid" = "$RECOMP_PID" || {
    log_assert "RECOMP_PID_CHANGED label=$label expected=${RECOMP_PID:-none} actual=${cur_pid:-none}"
    exit 1
  }
  raw="$(adb -s "$PHONE" logcat -d --pid="$RECOMP_PID" -s KinetixRecomp:D)" || {
    log_assert "RECOMP_LOGCAT_READ_FAIL label=$label pid=$RECOMP_PID"
    exit 1
  }
  count="$(printf '%s\n' "$raw" | grep -cE "$scope_regex" || true)"
  test "$count" -eq 0 || {
    log_assert "RECOMP_FAIL label=$label scope=$scope_regex count=$count"
    printf '%s\n' "$raw" | grep -E "$scope_regex" >&2 || true
    exit 1
  }
  log_assert "RECOMP_PASS label=$label scope=$scope_regex count=0 pid=$RECOMP_PID"
}


PHONE=""
SCRCPY_PID=""
ANIM_SCALE_DIRTY=0
WM_SIZE_DIRTY=0
RECOMP_PID=""
VD_ID=""
SF_VD_ID=""
FONT_SCALE_DIRTY=0
ROTATION_PINNED=0
PRIOR_ACCEL_ROTATION=""
PRIOR_USER_ROTATION=""
GATE_E_DONE=0
TRACKED_URIS=()


resolve_device() {
  if adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
    PHONE="$PRIMARY_SERIAL"
    return 0
  fi
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  if adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1; then
    PHONE="$TCPIP_FALLBACK"
    return 0
  fi
  log_assert "PHONE_ABSENT: Neither USB ($PRIMARY_SERIAL) nor TCP/IP ($TCPIP_FALLBACK) reachable"
  exit 2
}


check_device_awake_unlocked() {
  local phase="${1:-check}"
  local policy=""
  policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  if printf '%s\n' "$policy" | grep -qE 'mAwake=false|screenState=SCREEN_STATE_OFF'; then
    adb -s "$PHONE" shell input keyevent KEYCODE_WAKEUP
    sleep 1
    policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  fi
  python3 - "$phase" "$policy" << 'PY'
import re, sys
phase, policy = sys.argv[1], sys.argv[2]
if not policy.strip():
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): empty dumpsys window policy")
if re.search(r"\bmAwake=false\b|\bscreenState=SCREEN_STATE_OFF\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): screen still dark after KEYCODE_WAKEUP")
if not re.search(r"\bmAwake=true\b|\bscreenState=SCREEN_STATE_ON\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): cannot confirm screen awake")
if re.search(r"\b(?:isStatusBarKeyguard|mShowingLockscreen|mDreamingLockscreen|mInputRestricted|isKeyguardLocked|keyguardShowing)=true\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): keyguard locked")
print(f"DEVICE_AWAKE_UNLOCKED_PASS({phase})")
PY
}


check_thermal_guard() {
  local phase="$1"
  local th_out bat_out
  th_out="$(adb -s "$PHONE" shell dumpsys thermalservice 2>/dev/null | tr -d '\r' || true)"
  bat_out="$(adb -s "$PHONE" shell dumpsys battery 2>/dev/null | tr -d '\r' || true)"
  python3 - "$phase" "$th_out" "$bat_out" << 'PY'
import re, sys
phase, th, bat = sys.argv[1], sys.argv[2], sys.argv[3]
m_th = re.search(r"Thermal Status:\s*([A-Za-z0-9_]+)", th)
if not m_th:
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): missing Thermal Status")
status = m_th.group(1).upper()
if status not in ("0", "1", "NONE", "LIGHT"):
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): status={status} >= MODERATE")
m_bat = re.search(r"temperature:\s*(\d+)", bat)
if not m_bat:
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): missing battery temperature")
temp = int(m_bat.group(1))
if temp >= 420:
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): battery_temp={temp} >= 420")
print(f"THERMAL_GUARD_PASS({phase}): status={status} battery_temp={temp/10.0:.1f}C")
PY
}


stop_vd_session() {
  if [ -n "$SCRCPY_PID" ]; then
    kill -TERM "$SCRCPY_PID" 2>/dev/null || true
    for _ in $(seq 1 20); do
      local st
      st="$(ps -o stat= -p "$SCRCPY_PID" 2>/dev/null | tr -d ' ' || true)"
      [ -z "$st" ] && break
      case "$st" in Z*) break ;; esac
      sleep 0.25
    done
    kill -9 "$SCRCPY_PID" 2>/dev/null || true
    wait "$SCRCPY_PID" 2>/dev/null || true
    SCRCPY_PID=""
  fi
  VD_ID=""
  SF_VD_ID=""
}


pin_portrait_rotation() {
  PRIOR_ACCEL_ROTATION="$(adb -s "$PHONE" shell settings get system accelerometer_rotation 2>/dev/null | tr -d '\r' || true)"
  PRIOR_USER_ROTATION="$(adb -s "$PHONE" shell settings get system user_rotation 2>/dev/null | tr -d '\r' || true)"
  adb -s "$PHONE" shell settings put system accelerometer_rotation 0
  adb -s "$PHONE" shell settings put system user_rotation 0
  adb -s "$PHONE" shell wm user-rotation lock 0 >/dev/null 2>&1 || true
  ROTATION_PINNED=1
  log_assert "ROTATION_PIN_LOCKED prior_accel=${PRIOR_ACCEL_ROTATION:-unset} prior_user=${PRIOR_USER_ROTATION:-unset}"
}


reset_font_scale_if_needed() {
  if [ "$FONT_SCALE_DIRTY" = "1" ]; then
    adb -s "$PHONE" shell settings put system font_scale 1.0 >/dev/null 2>&1 || true
    FONT_SCALE_DIRTY=0
  fi
}


cleanup_gate_e() {
  if [ "$GATE_E_DONE" -eq 1 ]; then
    return 0
  fi
  GATE_E_DONE=1
  local rc=0
  set +e
  reset_font_scale_if_needed
  if [ "${WM_SIZE_DIRTY:-0}" -eq 1 ]; then
    adb -s "$PHONE" shell wm size reset >/dev/null 2>&1 || rc=1
    adb -s "$PHONE" shell wm density reset >/dev/null 2>&1 || rc=1
    WM_SIZE_DIRTY=0
  fi
  if [ "${ANIM_SCALE_DIRTY:-0}" -eq 1 ]; then
    adb -s "$PHONE" shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || rc=1
    ANIM_SCALE_DIRTY=0
  fi
  stop_vd_session
  if [ -n "${PHONE:-}" ]; then
    adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || rc=1
    adb -s "$PHONE" shell "settings put system font_scale 1.0" >/dev/null 2>&1 || rc=1
    adb -s "$PHONE" shell "settings put global overlay_display_devices null" >/dev/null 2>&1 || rc=1
    adb -s "$PHONE" shell "settings put global window_animation_scale 1.0 && settings put global transition_animation_scale 1.0 && settings put global animator_duration_scale 1.0" >/dev/null 2>&1 || rc=1
    if [ "$ROTATION_PINNED" = "1" ]; then
      local restored_accel=1 restored_user=0
      adb -s "$PHONE" shell wm user-rotation free >/dev/null 2>&1 || true
      if [[ "${PRIOR_ACCEL_ROTATION:-}" =~ ^[01]$ ]]; then
        restored_accel="$PRIOR_ACCEL_ROTATION"
        adb -s "$PHONE" shell settings put system accelerometer_rotation "$restored_accel" >/dev/null 2>&1 || rc=1
      else
        adb -s "$PHONE" shell settings put system accelerometer_rotation 1 >/dev/null 2>&1 || rc=1
      fi
      if [[ "${PRIOR_USER_ROTATION:-}" =~ ^[0-3]$ ]]; then
        restored_user="$PRIOR_USER_ROTATION"
        adb -s "$PHONE" shell settings put system user_rotation "$restored_user" >/dev/null 2>&1 || rc=1
      else
        adb -s "$PHONE" shell settings put system user_rotation 0 >/dev/null 2>&1 || rc=1
      fi
      ROTATION_PINNED=0
      log_assert "ROTATION_PIN_RESTORED accel=$restored_accel user=$restored_user"
    fi


    for uri in "${TRACKED_URIS[@]:-}"; do
      [ -n "$uri" ] && adb -s "$PHONE" shell "content delete --uri '$uri'" >/dev/null 2>&1 || true
    done
    adb -s "$PHONE" shell "rm -rf $MEDIA_DIR /sdcard/Android/data/$PKG/files/proxies /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4 /data/local/tmp/task012b_*" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell "run-as $PKG sh -c 'rm -rf cache/peaks cache/*.tmp cache/kinetix-export-*.mp4 files/projects/*.tmp'" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true


    local pending_total=0 pending_err=0 base_uri col q_out q_cnt
    for base_uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      col="${base_uri}?includePending=1"
      if q_out="$(adb -s "$PHONE" shell "content query --uri '$col' --projection _id:is_pending --where \"is_pending=1 AND (relative_path LIKE '%Kinetix%' OR _display_name LIKE 'kinetix-%' OR _display_name LIKE 'clip_a_blue%' OR _display_name LIKE 'clip_b_amber%' OR _display_name LIKE 'clip_steady_30s%')\"" 2>&1 | tr -d '\r')"; then
        q_cnt="$(printf '%s\n' "$q_out" | grep -c 'is_pending=1' || true)"
        pending_total=$((pending_total + q_cnt))
      else
        pending_err=1
        log_assert "GATE_E_QUERY_FAIL col=$col out=$q_out"
      fi
    done
    if [ "$pending_err" -ne 0 ] || [ "$pending_total" -ne 0 ]; then
      log_assert "GATE_E_FAIL: MediaStore IS_PENDING=1 total=$pending_total err=$pending_err"
      rc=1
    fi


    local orphan_tmp=0 orphan_out=""
    if orphan_out="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'if [ -d files/projects ]; then find cache files/projects -name \"*.tmp\" 2>/dev/null; else find cache -name \"*.tmp\" 2>/dev/null; fi'" 2>&1 | tr -d '\r')"; then
      orphan_tmp="$(printf '%s\n' "$orphan_out" | grep -c '\.tmp$' || true)"
    fi
    if [ "${orphan_tmp:-0}" -ne 0 ]; then
      log_assert "GATE_E_FAIL: orphan *.tmp count=$orphan_tmp"
      rc=1
    fi


    adb -s "$PHONE" uninstall "$PKG" >/dev/null 2>&1 || true
    if [ -n "$(adb -s "$PHONE" shell pm path "$PKG" 2>/dev/null | tr -d '\r\n ')" ]; then
      log_assert "GATE_E_FAIL: $PKG still installed after uninstall"
      rc=1
    fi


    local fscale="" ovl="" w_sc="" t_sc="" a_sc=""
    fscale="$(adb -s "$PHONE" shell settings get system font_scale | tr -d '\r')" || rc=1
    ovl="$(adb -s "$PHONE" shell settings get global overlay_display_devices | tr -d '\r')" || rc=1
    w_sc="$(adb -s "$PHONE" shell settings get global window_animation_scale | tr -d '\r')" || rc=1
    t_sc="$(adb -s "$PHONE" shell settings get global transition_animation_scale | tr -d '\r')" || rc=1
    a_sc="$(adb -s "$PHONE" shell settings get global animator_duration_scale | tr -d '\r')" || rc=1
    python3 - "$fscale" "$ovl" "$w_sc" "$t_sc" "$a_sc" << 'PY' || rc=1
import sys
fs, ovl, ws, ts, as_ = [s.strip() for s in sys.argv[1:6]]
if not fs or abs(float(fs) - 1.0) > 1e-3:
    raise SystemExit(f"GATE_E_FAIL: font_scale={fs!r}")
if ovl not in ("null", "", "None"):
    raise SystemExit(f"GATE_E_FAIL: overlay_display_devices={ovl!r}")
for name, val in (("window", ws), ("transition", ts), ("animator", as_)):
    if not val or abs(float(val) - 1.0) > 1e-3:
        raise SystemExit(f"GATE_E_FAIL: {name}_animation_scale={val!r}")
print("GATE_E_PASS: Display 0 & settings restored, MediaStore pending=0, APK uninstalled")
PY


    if ! check_device_awake_unlocked "exit_cleanup"; then
      log_assert "GATE_E_FAIL: exit_cleanup awake/unlocked check failed"
      rc=1
    fi
  fi
  rm -rf "$FIXTURE_LOCAL"
  if pgrep -f "scrcpy.*--new-display" >/dev/null 2>&1; then
    log_assert "GATE_E_FAIL: leaked scrcpy --new-display process detected"
    rc=1
  fi
  return "$rc"
}


on_exit() {
  local exit_code=$?
  if ! cleanup_gate_e; then
    if [ "$exit_code" -eq 0 ]; then
      exit_code=1
    fi
  fi
  exit "$exit_code"
}
trap on_exit EXIT INT TERM


test -f "$DEBUG_APK" || { log_assert "APK_MISSING: $DEBUG_APK (build on ssh kinetix3d-tunnel first)"; exit 2; }
resolve_device
check_device_awake_unlocked "pre_flight"
pin_portrait_rotation
check_thermal_guard "pre_flight"


adb -s "$PHONE" uninstall "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" install -r "$DEBUG_APK" | tee "$LOG_DIR/adb_install.log"
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell pm clear "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true


# Gate 0: Debug StrictMode Cold-Start Disk-I/O Check (app_strict_mode_io == 0 on com.kinetix3d.* frames)
check_debug_strictmode_cold_start() {
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 1
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" > "$LOG_DIR/debug_cold_start.txt"
  sleep 2
  local debug_pid
  debug_pid="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  test -n "$debug_pid" || { log_assert "STRICT_MODE_FAIL: Could not resolve debug PID for $PKG"; return 1; }
  adb -s "$PHONE" logcat -d -v time --pid="$debug_pid" > "$LOG_DIR/debug_strictmode.log"
  python3 - "$LOG_DIR/debug_strictmode.log" "$METRICS_DIR/debug_strictmode.json" << 'PY'
import json
import re
import sys


lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
out_json = sys.argv[2]


start_re = re.compile(
    r"StrictMode policy violation|DiskReadViolation|DiskWriteViolation",
    re.IGNORECASE,
)
disk_io_re = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
frame_re = re.compile(
    r"(?:StrictMode[^:]*:\s+|\A\s+)(?:at\s+\S+|Caused by:|Suppressed:|\.\.\.\s+\d+\s+more)",
    re.IGNORECASE,
)
strictmode_tag_re = re.compile(r"StrictMode", re.IGNORECASE)


blocks = []
current = None
for line in lines:
    if start_re.search(line):
        if (
            current is not None
            and len(current) == 1
            and "StrictMode policy violation" in current[0]
            and disk_io_re.search(line)
            and not disk_io_re.search(current[0])
        ):
            current.append(line)
        else:
            if current is not None:
                blocks.append(current)
            current = [line]
    elif current is not None:
        if frame_re.search(line) or (strictmode_tag_re.search(line) and re.search(r":\s+\S", line)):
            current.append(line)
        else:
            blocks.append(current)
            current = None
if current is not None:
    blocks.append(current)


disk_blocks = [b for b in blocks if disk_io_re.search("\n".join(b))]
app_blocks = [b for b in disk_blocks if "com.kinetix3d." in "\n".join(b)]
framework_blocks = [b for b in disk_blocks if "com.kinetix3d." not in "\n".join(b)]


report = {
    "status": "PASS" if not app_blocks else "FAIL",
    "app_strict_mode_io": len(app_blocks),
    "framework_strict_mode_io": len(framework_blocks),
    "app_samples": ["\n".join(b[:6]) for b in app_blocks[:5]],
    "framework_samples": [b[0] for b in framework_blocks[:5]],
}
with open(out_json, "w", encoding="utf-8") as fh:
    json.dump(report, fh, indent=2)
print(
    f"DEBUG_STRICTMODE_CHECK: status={report['status']} "
    f"app_strict_mode_io={report['app_strict_mode_io']} "
    f"framework_strict_mode_io={report['framework_strict_mode_io']}"
)
assert not app_blocks, f"STRICT_MODE_IO_FAIL: app_strict_mode_io={len(app_blocks)} samples={report['app_samples']}"
PY
}
check_debug_strictmode_cold_start


resolve_phone_uri() {
  local name="$1"
  for _ in $(seq 1 15); do
    local query found
    query="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    found="$(python3 - "$name" "$query" <<'PY'
import re, sys
name, text = sys.argv[1], sys.argv[2]
for line in text.splitlines():
    if name in line:
        m = re.search(r"_id=(\d+)", line)
        if m:
            print("content://media/external/video/media/" + m.group(1))
            sys.exit(0)
sys.exit(1)
PY
    )" && { printf '%s\n' "$found"; return 0; }
    sleep 1
  done
  return 1
}


generate_fixtures() {
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "color=c=0x1e40af:s=1280x720:r=60:d=3" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=3" \
    -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k "$FIXTURE_LOCAL/clip_a_blue_720p60.mp4"


  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "color=c=0xd97706:s=1280x720:r=60:d=3" \
    -f lavfi -i "sine=frequency=660:sample_rate=48000:duration=3" \
    -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k "$FIXTURE_LOCAL/clip_b_amber_720p60.mp4"


  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "color=c=0x0284c7:s=1280x720:r=60:d=30" \
    -f lavfi -i "sine=frequency=520:sample_rate=48000:duration=30" \
    -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k "$FIXTURE_LOCAL/clip_steady_30s_720p60.mp4"


  adb -s "$PHONE" shell "mkdir -p '$MEDIA_DIR'"
  adb -s "$PHONE" push "$FIXTURE_LOCAL/clip_a_blue_720p60.mp4" "$MEDIA_DIR/clip_a_blue_720p60.mp4" >/dev/null
  adb -s "$PHONE" push "$FIXTURE_LOCAL/clip_b_amber_720p60.mp4" "$MEDIA_DIR/clip_b_amber_720p60.mp4" >/dev/null
  adb -s "$PHONE" push "$FIXTURE_LOCAL/clip_steady_30s_720p60.mp4" "$MEDIA_DIR/clip_steady_30s_720p60.mp4" >/dev/null
  for fn in clip_a_blue_720p60.mp4 clip_b_amber_720p60.mp4 clip_steady_30s_720p60.mp4; do
    if ! adb -s "$PHONE" shell content call --uri content://media/external/file \
      --method scan_file --arg "$MEDIA_DIR/$fn" >/dev/null 2>&1; then
      adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
        -d "file://$MEDIA_DIR/$fn" >/dev/null 2>&1 || true
    fi
  done
  sleep 2


  CLIP_A_URI="$(resolve_phone_uri clip_a_blue_720p60.mp4)"
  CLIP_B_URI="$(resolve_phone_uri clip_b_amber_720p60.mp4)"
  STEADY_30S_URI="$(resolve_phone_uri clip_steady_30s_720p60.mp4)"
  TRACKED_URIS+=("$CLIP_A_URI" "$CLIP_B_URI" "$STEADY_30S_URI")
  log_assert "FIXTURES_READY clip_a=$CLIP_A_URI clip_b=$CLIP_B_URI steady_30s=$STEADY_30S_URI"
}


wait_for_latched_frames() {
  local timeout_s="${1:-25}"
  for _ in $(seq 1 "$timeout_s"); do
    local line
    line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | tr -d '\r' | grep "latched=true" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p'
      return 0
    fi
    sleep 1
  done
  return 1
}


wait_for_render_frame_advance() {
  local timeout_s="${1:-15}" min_delta="${2:-2}"
  local base=0 cur=0 line
  line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | tr -d '\r' | grep "latched=true" | tail -n 1 || true)"
  if [ -n "$line" ]; then
    base="$(printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p')"
  fi
  base="${base:-0}"
  for _ in $(seq 1 "$timeout_s"); do
    sleep 1
    line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | tr -d '\r' | grep "latched=true" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      cur="$(printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p')"
      cur="${cur:-0}"
      if [ "$cur" -ge $((base + min_delta)) ]; then
        log_assert "FRAME_ADVANCE_OK frames=${base}->${cur}"
        return 0
      fi
    fi
  done
  log_assert "FRAME_ADVANCE_TIMEOUT base=${base} cur=${cur}"
  return 1
}


wait_for_workflow_event() {
  local pattern="$1" timeout_s="${2:-25}"
  local pid
  pid="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  for _ in $(seq 1 "$timeout_s"); do
    local hit
    hit="$(adb -s "$PHONE" logcat -d -s KinetixWorkflow:I KinetixDebug:I 2>/dev/null | tr -d '\r' | grep "$pattern" | tail -n 1 || true)"
    if [ -n "$hit" ]; then
      if [ -z "$pid" ] || printf '%s\n' "$hit" | grep -qE " $pid |\( *$pid\)"; then
        log_assert "WORKFLOW_EVENT_OK pattern='$pattern' pid=${pid:-any}"
        return 0
      fi
    fi
    sleep 1
  done
  log_assert "WORKFLOW_EVENT_TIMEOUT pattern='$pattern' pid=${pid:-none}"
  return 1
}


ensure_live_preview() {
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$PHONE" logcat -c >/dev/null 2>&1 || true
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --grant-read-uri-permission -d "$CLIP_A_URI" -t "video/mp4" --es kinetix_import_uri "$CLIP_A_URI" --ez kinetix_autoplay true >/dev/null
  wait_for_latched_frames 30 >/dev/null
}


wait_advance_heal() {
  local timeout_s="${1:-15}" min_delta="${2:-2}"
  if wait_for_render_frame_advance "$timeout_s" "$min_delta"; then return 0; fi
  ensure_live_preview
  wait_for_render_frame_advance "$timeout_s" "$min_delta"
}


verify_png() {
  local png="$1" exp_w="$2" exp_h="$3" min_luma="${4:-8.0}"
  python3 - "$png" "$exp_w" "$exp_h" "$min_luma" <<'PY'
import os, struct, subprocess, sys
path, ew, eh, min_luma = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), float(sys.argv[4])
assert os.path.isfile(path), f"Missing PNG: {path}"
data = open(path, "rb").read()
assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Bad PNG magic: {path}"
w, h = struct.unpack(">II", data[16:24])
assert (w, h) == (ew, eh), f"PNG dims mismatch {path}: {w}x{h} != {ew}x{eh}"
raw = subprocess.check_output(["ffmpeg", "-v", "error", "-i", path, "-f", "rawvideo", "-pix_fmt", "gray", "-"])
mean_luma = sum(raw) / max(len(raw), 1)
assert mean_luma > min_luma, f"Frame too dark ({mean_luma:.2f} <= {min_luma}): {path}"
print(f"PNG_OK {os.path.basename(path)} {w}x{h} mean_luma={mean_luma:.2f}")
PY
}


vd_preview_mean_luma() {
  local png="$1"
  local x0="${2:-0.30}" y0="${3:-0.20}" x1="${4:-0.70}" y1="${5:-0.40}"
  python3 - "$png" "$x0" "$y0" "$x1" "$y1" << 'PY'
import struct
import subprocess
import sys


path = sys.argv[1]
fx0, fy0, fx1, fy1 = map(float, sys.argv[2:6])
try:
    from PIL import Image
    img = Image.open(path).convert("RGB")
    w, h = img.size
    crop = img.crop((int(w * fx0), int(h * fy0), int(w * fx1), int(h * fy1)))
    px = list(crop.getdata())
    mean_luma = sum(0.299 * r + 0.587 * g + 0.114 * b for r, g, b in px) / max(len(px), 1)
except ImportError:
    data = open(path, "rb").read()
    w, h = struct.unpack(">II", data[16:24])
    x0, y0 = int(w * fx0), int(h * fy0)
    cw, ch = max(int(w * fx1) - x0, 1), max(int(h * fy1) - y0, 1)
    raw = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-i", path, "-vf", f"crop={cw}:{ch}:{x0}:{y0}", "-f", "rawvideo", "-pix_fmt", "gray", "-"]
    )
    mean_luma = sum(raw) / max(len(raw), 1)
print(f"{mean_luma:.2f}")
PY
}


check_steady_playback() {
  local tag="$1" window_s="$2" start_frames="$3"
  local pid_start pid_end pss_kb
  pid_start="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true
  adb -s "$PHONE" logcat -c
  sleep "$window_s"
  pid_end="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  if [ -n "$pid_start" ]; then
    adb -s "$PHONE" logcat -d -v time --pid="$pid_start" > "$LOG_DIR/logcat_${tag}.txt"
  else
    adb -s "$PHONE" logcat -d -v time > "$LOG_DIR/logcat_${tag}.txt"
  fi
  adb -s "$PHONE" logcat -d -v time -s ActivityManager:E > "$LOG_DIR/am_errors_${tag}.txt"
  adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$LOG_DIR/gfxinfo_${tag}.txt"
  pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !seen {print $3; seen=1}' | tr -d '\r')"


  python3 - "$LOG_DIR/logcat_${tag}.txt" "$LOG_DIR/am_errors_${tag}.txt" "$LOG_DIR/gfxinfo_${tag}.txt" "$pid_start" "$pid_end" "$tag" "$start_frames" "${pss_kb:-0}" <<'PY'
import re
import statistics
import sys


log_path, am_err_path, gfx_path, pid_start, pid_end, tag, start_frames, pss_kb = (
    sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4].strip(), sys.argv[5].strip(),
    sys.argv[6], int(sys.argv[7]), int(sys.argv[8]),
)
assert pid_start and pid_end and pid_start == pid_end, f"[{tag}] PID unstable: {pid_start} -> {pid_end}"
pid = pid_start
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()
am_err_text = open(am_err_path, "r", encoding="utf-8", errors="replace").read()
assert "ANR in com.kinetix3d.studio" not in am_err_text, f"[{tag}] ANR detected in ActivityManager:E"


pid_re = re.compile(rf"(?:\(\s*{re.escape(pid)}\)|\s{re.escape(pid)}\s)")
def is_pid(ln):
    return bool(pid_re.search(ln))


frames, fps_samples, render_ms_samples = [], [], []
for ln in lines:
    if is_pid(ln) and "KinetixRenderStats" in ln and "latched=true" in ln:
        fm = re.search(r"frames=(\d+)", ln)
        if fm:
            frames.append(int(fm.group(1)))
        fp = re.search(r"fps=([0-9]+(?:\.[0-9]+)?)", ln)
        if fp:
            fps_samples.append(float(fp.group(1)))
        ms = re.search(r"frameMs=([0-9]+(?:\.[0-9]+)?)", ln)
        if ms:
            render_ms_samples.append(float(ms.group(1)))


assert frames and max(frames) > start_frames, f"[{tag}] frames did not advance: {start_frames} -> {frames}"
assert len(fps_samples) >= 5, f"[{tag}] Need >= 5 KinetixRenderStats fps= samples, got {len(fps_samples)}"
assert len(render_ms_samples) >= 5, f"[{tag}] Need >= 5 KinetixRenderStats frameMs= samples, got {len(render_ms_samples)}"
med_fps = statistics.median(fps_samples)
assert med_fps >= 58.0, f"[{tag}] median KinetixRenderStats fps {med_fps:.2f} < 58.0"
render_freezes = [x for x in render_ms_samples if x >= 33.0]
assert not render_freezes, f"[{tag}] RenderThread frameMs >= 33.0 ms: {render_freezes[:5]}"


gfx_lines = open(gfx_path, "r", encoding="utf-8", errors="replace").read().splitlines()
saw_profile_header = False
in_profile = False
idx_flags = idx_intended = idx_completed = None
frame_durations_ms = []
for ln in gfx_lines:
    if ln.strip() == "---PROFILEDATA---":
        saw_profile_header = True
        in_profile = not in_profile
        continue
    if not in_profile:
        continue
    cols = [c.strip() for c in ln.rstrip(",").split(",")]
    if "Flags" in cols and "IntendedVsync" in cols and "FrameCompleted" in cols:
        idx_flags, idx_intended, idx_completed = cols.index("Flags"), cols.index("IntendedVsync"), cols.index("FrameCompleted")
        continue
    if idx_flags is not None and len(cols) > max(idx_flags, idx_intended, idx_completed):
        try:
            flags, intended, completed = int(cols[idx_flags]), int(cols[idx_intended]), int(cols[idx_completed])
        except ValueError:
            continue
        if flags == 0 and completed > intended > 0:
            frame_durations_ms.append((completed - intended) / 1_000_000.0)


assert saw_profile_header and idx_flags is not None, f"[{tag}] dumpsys gfxinfo missing ---PROFILEDATA---"
freezes = [ms for ms in frame_durations_ms if ms >= 33.0]
_sorted = sorted(frame_durations_ms)
_p95 = _sorted[min(len(_sorted) - 1, int(0.95 * len(_sorted)))] if _sorted else 0.0
assert len(freezes) <= 2 and _p95 <= 33.0, f"[{tag}] framestats relaxed gate FAIL count>33ms={len(freezes)} p95={_p95:.2f} freezes={[round(x, 2) for x in freezes[:5]]}"
print(f"FRAME_RELAXED_OK tag={tag} transient_ge33={len(freezes)} p95={_p95:.2f}")


recomp = [ln for ln in lines if is_pid(ln) and "KinetixRecomp" in ln and "scope=" in ln]
assert not recomp, f"[{tag}] KinetixRecomp scope= non-zero: {recomp[:3]}"


def count_app_strictmode_io(pid_lines):
    sm_start = re.compile(r"StrictMode policy violation|DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
    sm_io = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
    sm_frame = re.compile(r"(?:StrictMode[^:]*:\s+|\A\s+)(?:at\s+\S+|Caused by:|Suppressed:|\.\.\.\s+\d+\s+more)", re.IGNORECASE)
    sm_tag = re.compile(r"StrictMode", re.IGNORECASE)
    blocks, cur = [], None
    for ln in pid_lines:
        if sm_start.search(ln):
            if cur is not None and len(cur) == 1 and "StrictMode policy violation" in cur[0] and sm_io.search(ln) and not sm_io.search(cur[0]):
                cur.append(ln)
            else:
                if cur is not None:
                    blocks.append(cur)
                cur = [ln]
        elif cur is not None:
            if sm_frame.search(ln) or (sm_tag.search(ln) and re.search(r":\s+\S", ln)):
                cur.append(ln)
            else:
                blocks.append(cur)
                cur = None
    if cur is not None:
        blocks.append(cur)
    return [b for b in blocks if sm_io.search("\n".join(b)) and "com.kinetix3d." in "\n".join(b)]


strict_io = count_app_strictmode_io([ln for ln in lines if is_pid(ln)])
assert not strict_io, f"[{tag}] StrictMode disk I/O violations (com.kinetix3d.*): {[' | '.join(b[:4]) for b in strict_io[:3]]}"


level_re = re.compile(r"(?:\s+[WE](?:\s+|/)|^[WE]/)")
err_re = re.compile(
    r"glError|GL_INVALID_|EGL_BAD_|FBO incomplete|shader compile failed|"
    r"program link failed|Filament.*error|Stage3D.*failed|frame draw/swap failed|"
    r"MediaCodec.*error|CCodec.*error",
    re.IGNORECASE,
)
gl_errs = [ln for ln in lines if is_pid(ln) and level_re.search(ln) and err_re.search(ln)]
assert not gl_errs, f"[{tag}] GL/Filament/codec errors: {gl_errs[:3]}"


assert pss_kb > 0, f"[{tag}] Failed to read TOTAL PSS (got {pss_kb})"
pss_mb = pss_kb / 1024.0
assert pss_mb < 380.0, f"[{tag}] Peak PSS {pss_mb:.1f} MB >= 380.0 MB (budget 8 GB RAM bound)"
print(f"STEADY_OK [{tag}] frames={start_frames}->{max(frames)} med_fps={med_fps:.1f} freezes=0 KinetixRecomp=0 app_strict_mode_io=0 pss_mb={pss_mb:.1f}")
PY
}


verify_multiclip_export_mp4() {
  local export_uri=""
  for _ in $(seq 1 45); do
    local line
    line="$(adb -s "$PHONE" logcat -d -s KinetixExport:D 2>/dev/null | tr -d '\r' | grep "done frames=" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      export_uri="$(printf '%s\n' "$line" | sed -n 's/.*uri=\([^ ]*\).*/\1/p')"
      break
    fi
    sleep 1
  done
  if [ -z "$export_uri" ]; then
    log_assert "EXPORT_TIMEOUT: no KinetixExport done line"
    return 1
  fi
  TRACKED_URIS+=("$export_uri")
  local pulled="$FIXTURE_LOCAL/exported_012b.mp4"
  adb -s "$PHONE" exec-out "content read --uri '$export_uri'" > "$pulled"


  python3 - "$pulled" <<'PY'
import json
import os
import subprocess
import sys


mp4 = sys.argv[1]
assert os.path.isfile(mp4) and os.path.getsize(mp4) > 16384, f"Exported MP4 too small: {mp4}"
probe = json.loads(
    subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", mp4]
    ).decode("utf-8")
)
streams = probe.get("streams", [])
v_streams = [s for s in streams if s.get("codec_type") == "video"]
a_streams = [s for s in streams if s.get("codec_type") == "audio"]
assert v_streams, "Exported MP4 missing video stream"
assert a_streams, "Exported MP4 missing audio stream"
dur = float(probe.get("format", {}).get("duration", "0"))
assert dur >= 4.0, f"Multi-clip export duration too short ({dur:.2f}s < 4.0s)"


def mean_rgb_at(ts: float):
    raw = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-ss", str(ts), "-i", mp4, "-frames:v", "1", "-vf", "scale=64:36", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    )
    assert len(raw) == 64 * 36 * 3, f"Unexpected frame size at t={ts}"
    r = sum(raw[0::3]) / (64 * 36)
    g = sum(raw[1::3]) / (64 * 36)
    b = sum(raw[2::3]) / (64 * 36)
    return (r, g, b)


rgb_a = mean_rgb_at(0.8)
rgb_mid = mean_rgb_at(3.0)
rgb_b = mean_rgb_at(4.5)
diff_ab = sum(abs(x - y) for x, y in zip(rgb_a, rgb_b))
diff_am = sum(abs(x - y) for x, y in zip(rgb_a, rgb_mid))
diff_mb = sum(abs(x - y) for x, y in zip(rgb_mid, rgb_b))
assert diff_ab > 40.0, f"Clip A and Clip B frames indistinguishable: A={rgb_a} B={rgb_b}"
assert diff_am > 10.0 and diff_mb > 10.0, (
    f"Transition midpoint did not blend A->B: A={rgb_a} MID={rgb_mid} B={rgb_b}"
)
print(f"MULTICLIP_EXPORT_OK dur={dur:.2f}s v={len(v_streams)} a={len(a_streams)} diff_ab={diff_ab:.1f} diff_am={diff_am:.1f} diff_mb={diff_mb:.1f}")
PY
}


wait_for_vd_ready() {
  local geom="$1" sf_before="$2"
  VD_ID=""
  SF_VD_ID=""
  for _ in $(seq 1 24); do
    if [ -n "$SCRCPY_PID" ] && ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
      log_assert "VD_SCRCPY_EXITED_EARLY geom=$geom"
      return 1
    fi
    sleep 0.5
    VD_ID="$(awk 'match($0, /\(id=[0-9]+\)/) && !seen {s=substr($0, RSTART+4, RLENGTH-5); print s; seen=1}' "$LOG_DIR/scrcpy_vd.log" 2>/dev/null || true)"
    for sf in $(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r'); do
      case " $sf_before " in *" $sf "*) ;; *) SF_VD_ID="$sf"; break ;; esac
    done
    if [ -n "$VD_ID" ] && [ "$VD_ID" != "0" ] && [ -n "$SF_VD_ID" ]; then
      return 0
    fi
  done
  log_assert "VD_READY_TIMEOUT geom=$geom"
  return 1
}


capture_vd_form_factor() {
  local name="$1" geom="$2" exp_w="$3" exp_h="$4" font_scale="${5:-1.0}"
  shift 5
  local extra_args=("$@")
  local crop_x0 crop_y0 crop_x1 crop_y1
  case "$name" in
    *landscape*) crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.46"; crop_y1="0.60" ;;
    *foldable*)  crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.48"; crop_y1="0.42" ;;
    *)           crop_x0="0.30"; crop_y0="0.20"; crop_x1="0.70"; crop_y1="0.40" ;;
  esac
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects files/wal shared_prefs" >/dev/null 2>&1 || true
  if [ "$font_scale" != "1.0" ]; then
    adb -s "$PHONE" shell settings put system font_scale "$font_scale"
    FONT_SCALE_DIRTY=1
  fi
  local sf_before
  sf_before="$(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r' | tr '\n' ' ' || true)"
  scrcpy -s "$PHONE" --new-display="$geom" --no-audio --no-control --max-fps=60 >"$LOG_DIR/scrcpy_vd.log" 2>&1 &
  SCRCPY_PID=$!
  wait_for_vd_ready "$geom" "$sf_before"


  local launch_args=() open_fx_sheet=0 expand_timing_card=0 arg_idx=0
  while [ "$arg_idx" -lt "${#extra_args[@]}" ]; do
    if [ "${extra_args[$arg_idx]}" = "--ez" ] \
      && [ $((arg_idx + 2)) -lt "${#extra_args[@]}" ] \
      && [ "${extra_args[$((arg_idx + 1))]}" = "kinetix_open_fx_sheet" ]; then
      if [ "${extra_args[$((arg_idx + 2))]}" = "true" ]; then
        open_fx_sheet=1
      fi
      arg_idx=$((arg_idx + 3))
      continue
    fi
    if [ "${extra_args[$arg_idx]}" = "--ez" ] \
      && [ $((arg_idx + 2)) -lt "${#extra_args[@]}" ] \
      && [ "${extra_args[$((arg_idx + 1))]}" = "kinetix_expand_timing_card" ]; then
      if [ "${extra_args[$((arg_idx + 2))]}" = "true" ]; then
        expand_timing_card=1
      fi
      arg_idx=$((arg_idx + 3))
      continue
    fi
    launch_args+=("${extra_args[$arg_idx]}")
    arg_idx=$((arg_idx + 1))
  done


  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W --display "$VD_ID" -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
    --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true \
    "${launch_args[@]+"${launch_args[@]}"}" >/dev/null
  wait_for_latched_frames 25 >/dev/null
  local launch_joined=" ${launch_args[*]-} "
  case "$launch_joined" in *" kinetix_apply_blend_mode "*) wait_for_workflow_event "event=blend_mode" 25 ;; esac
  wait_for_render_frame_advance 15 2


  local out_png="$SHOT_DIR/${name}.png"
  local preview_png="$out_png"
  if [ "$open_fx_sheet" = "1" ] || [ "$name" = "09_vd_tablet" ]; then
    preview_png="$METRICS_DIR/${name}_preview.png"
  fi
  local cap_ok=0 cap_attempt preview_luma=""
  for cap_attempt in 1 2 3 4 5 6 7 8; do
    if ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
      log_assert "VD_CAPTURE_FAIL scrcpy exited before capture name=$name attempt=$cap_attempt"
      return 1
    fi
    if adb -s "$PHONE" exec-out screencap -d "$SF_VD_ID" -p > "$preview_png" \
      && verify_png "$preview_png" "$exp_w" "$exp_h" 8.0; then
      preview_luma="$(vd_preview_mean_luma "$preview_png" "$crop_x0" "$crop_y0" "$crop_x1" "$crop_y1" 2>/dev/null || true)"
      if [[ "$preview_luma" =~ ^[0-9]+(\.[0-9]+)?$ ]] \
        && awk -v v="$preview_luma" 'BEGIN{exit !(v >= 8.0)}'; then
        log_assert "VD_PREVIEW_LUMA_OK name=$name attempt=$cap_attempt/8 preview_mean_luma=$preview_luma crop=${crop_x0}..${crop_x1}x${crop_y0}..${crop_y1}"
        cap_ok=1
        break
      fi
      log_assert "VD_PREVIEW_LUMA_RETRY name=$name attempt=$cap_attempt/8 preview_mean_luma=${preview_luma:-unknown} (< 8.0)"
    fi
    if [ "$cap_attempt" -lt 8 ]; then
      sleep 1.5
    fi
  done
  if [ "$cap_ok" != "1" ]; then
    log_assert "VD_CAPTURE_FAIL failed after 8 attempts name=$name preview_mean_luma=${preview_luma:-unknown}"
    return 1
  fi


  if [ "$open_fx_sheet" = "1" ]; then
    local sheet_args=(--ez kinetix_open_fx_sheet true)
    if [ "$expand_timing_card" = "1" ]; then
      sheet_args+=(--ez kinetix_expand_timing_card true)
    fi
    adb -s "$PHONE" shell am start -W --display "$VD_ID" -n "$ACTIVITY" \
      "${sheet_args[@]}" >/dev/null
    wait_for_workflow_event "event=open_fx_sheet" 15
    if [ "$expand_timing_card" = "1" ]; then
      wait_for_workflow_event "event=expand_timing_card" 15
    fi
    sleep 0.6
    if [ "$name" = "06_vd_compact_font13" ]; then
      local swipe_i
      for swipe_i in 1 2 3 4 5 6; do
        adb -s "$PHONE" shell input -d "$VD_ID" swipe 160 460 160 190 650 >/dev/null
        sleep 0.35
      done
      log_assert "VD_SHEET_SCROLL_OK name=$name swipes=6 expanded=true"
    fi
    wait_for_render_frame_advance 15 2
    local sheet_ok=0 sheet_luma=""
    for cap_attempt in 1 2 3; do
      if ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
        log_assert "VD_CAPTURE_FAIL scrcpy exited before sheet capture name=$name attempt=$cap_attempt"
        return 1
      fi
      if adb -s "$PHONE" exec-out screencap -d "$SF_VD_ID" -p > "$out_png" \
        && verify_png "$out_png" "$exp_w" "$exp_h" 8.0; then
        sheet_luma="$(vd_preview_mean_luma "$out_png" "0.0" "0.0" "1.0" "1.0" 2>/dev/null || true)"
        if [[ "$sheet_luma" =~ ^[0-9]+(\.[0-9]+)?$ ]] \
          && awk -v v="$sheet_luma" 'BEGIN{exit !(v >= 8.0)}'; then
          log_assert "VD_SHEET_LUMA_OK name=$name attempt=$cap_attempt/3 sheet_mean_luma=$sheet_luma"
          sheet_ok=1
          break
        fi
        log_assert "VD_SHEET_LUMA_RETRY name=$name attempt=$cap_attempt/3 sheet_mean_luma=${sheet_luma:-unknown} (< 8.0)"
      fi
      if [ "$cap_attempt" -lt 3 ]; then
        sleep 1.5
      fi
    done
    if [ "$sheet_ok" != "1" ]; then
      log_assert "VD_SHEET_CAPTURE_FAIL failed after 3 attempts name=$name sheet_mean_luma=${sheet_luma:-unknown}"
      return 1
    fi
  elif [ "$name" = "09_vd_tablet" ]; then
    adb -s "$PHONE" shell input -d "$VD_ID" swipe 2280 780 2280 340 400 >/dev/null
    sleep 0.4
    log_assert "VD_RAIL_SCROLL_OK name=$name swipes=1"
    wait_for_render_frame_advance 15 2
    local rail_ok=0 rail_luma=""
    for cap_attempt in 1 2 3; do
      if ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
        log_assert "VD_CAPTURE_FAIL scrcpy exited before rail capture name=$name attempt=$cap_attempt"
        return 1
      fi
      if adb -s "$PHONE" exec-out screencap -d "$SF_VD_ID" -p > "$out_png" \
        && verify_png "$out_png" "$exp_w" "$exp_h" 8.0; then
        rail_luma="$(vd_preview_mean_luma "$out_png" "$crop_x0" "$crop_y0" "$crop_x1" "$crop_y1" 2>/dev/null || true)"
        if [[ "$rail_luma" =~ ^[0-9]+(\.[0-9]+)?$ ]] \
          && awk -v v="$rail_luma" 'BEGIN{exit !(v >= 8.0)}'; then
          log_assert "VD_RAIL_LUMA_OK name=$name attempt=$cap_attempt/3 preview_mean_luma=$rail_luma"
          rail_ok=1
          break
        fi
        log_assert "VD_RAIL_LUMA_RETRY name=$name attempt=$cap_attempt/3 preview_mean_luma=${rail_luma:-unknown} (< 8.0)"
      fi
      if [ "$cap_attempt" -lt 3 ]; then
        sleep 1.5
      fi
    done
    if [ "$rail_ok" != "1" ]; then
      log_assert "VD_RAIL_CAPTURE_FAIL failed after 3 attempts name=$name preview_mean_luma=${rail_luma:-unknown}"
      return 1
    fi
  fi


  local f0
  f0="$(wait_for_latched_frames 25)"
  check_steady_playback "$name" 5 "$f0"
  stop_vd_session
  reset_font_scale_if_needed
}


# ---------------------------------------------------------------------------
# Execute Burst Gates (Display 0 + 4 Canonical Virtual Displays)
# ---------------------------------------------------------------------------
generate_fixtures


# Gate 1: Physical Display 0 SM-M366B (1080x2340) + proxy settle + 10s steady playback (30s fixture prevents non-looping EOF)
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
  --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true >/dev/null
wait_for_latched_frames 25 >/dev/null
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/01_d0_portrait.png"
verify_png "$SHOT_DIR/01_d0_portrait.png" 1080 2340 8.0
PROXY_SETTLED=""
for _ in $(seq 1 45); do
  if adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready"; then
    PROXY_SETTLED="1"
    break
  fi
  sleep 1
done
log_assert "PROXY_SETTLE settled=${PROXY_SETTLED:-timeout_45s}"
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
  --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true >/dev/null
sleep 1
adb -s "$PHONE" logcat -c
F0="$(wait_for_latched_frames 25)"
check_steady_playback "d0_portrait_10s" 10 "$F0"


# Gate 1b: TASK-012C 3-theme cold-start automation + warm singleTop relaunch +
# Settings -> Appearance swatch taps + Reduce Motion + PID-scoped KinetixRecomp windows.
theme_shot_index=20
for theme_key in obsidian_pro graphite_mono cinema_tungsten; do
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
    --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true \
    --es kinetix_debug_theme "$theme_key" >/dev/null
  wait_for_latched_frames 25 >/dev/null
  adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/${theme_shot_index}_d0_theme_${theme_key}.png"
  verify_png "$SHOT_DIR/${theme_shot_index}_d0_theme_${theme_key}.png" 1080 2340 8.0
  theme_shot_index=$((theme_shot_index + 1))
done
# Warm singleTop relaunch: ComponentActivity.addOnNewIntentListener must apply the theme.
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_debug_theme "cinema_tungsten" >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/23_d0_theme_warm_relaunch.png"
verify_png "$SHOT_DIR/23_d0_theme_warm_relaunch.png" 1080 2340 8.0
# Interactive Settings -> Appearance swatches.
tap_phone_ui_text "More actions"
tap_phone_ui_text "Settings"
tap_phone_ui_text "Graphite Mono"
tap_phone_ui_text "Cinema Tungsten"
tap_phone_ui_text "Obsidian Pro"

# Reduce Motion: animator_duration_scale 0 with ANIM_SCALE_DIRTY restoration on exit/error.
ANIM_SCALE_DIRTY=1
adb -s "$PHONE" shell settings put global animator_duration_scale 0
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_autoplay true >/dev/null
wait_for_latched_frames 25 >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/24_d0_reduce_motion.png"
verify_png "$SHOT_DIR/24_d0_reduce_motion.png" 1080 2340 8.0
adb -s "$PHONE" shell settings put global animator_duration_scale 1
ANIM_SCALE_DIRTY=0

# PID-scoped KinetixRecomp == 0 windows (3 separate steady-state windows).
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
  --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true >/dev/null
wait_for_latched_frames 25 >/dev/null
for _ in $(seq 1 45); do
  if adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready"; then
    break
  fi
  sleep 1
done
sleep 1
RECOMP_PID="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$RECOMP_PID" || { log_assert "RECOMP_PID_UNRESOLVED"; exit 1; }
adb -s "$PHONE" logcat -d --pid="$RECOMP_PID" -s KinetixRecomp:D | grep -q 'scope=' || {
  log_assert "RECOMP_LIVENESS_MISSING pid=$RECOMP_PID"
  exit 1
}
# Window 1: active playback (all 3 scopes).
begin_recomp_window
sleep 3
assert_zero_recomp_window "active_playback" 'scope='
# Window 3: Audio Mixer already open + 3s active VuBarLeaf metering (all 3 scopes).
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_debug_fx "audio_mixer" >/dev/null
wait_for_workflow_event "event=audio_mixer_open" 25
sleep 2
begin_recomp_window
sleep 3
assert_zero_recomp_window "audio_mixer_vu_metering_3s" 'scope='


# Gate 2: Clean 3s+3s Project Store Reset -> Blend Mode (Overlay), Multi-Clip Append + Cross Dissolve Transition + MP4 Export Proof, Reverse & Freeze-Frame
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects files/wal shared_prefs" >/dev/null 2>&1 || true
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$CLIP_A_URI" -t "video/mp4" \
  --es kinetix_import_uri "$CLIP_A_URI" --ez kinetix_autoplay true \
  --es kinetix_apply_blend_mode "overlay" >/dev/null
wait_for_latched_frames 25 >/dev/null
wait_for_workflow_event "event=blend_mode" 25
wait_advance_heal 15 2
# Clip A is 3 s: re-seek to 0 and resume so the 02 capture is not an end-of-clip black frame.
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 0 --ez kinetix_autoplay true >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/02_d0_blend_overlay.png"
verify_png "$SHOT_DIR/02_d0_blend_overlay.png" 1080 2340 8.0


adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$CLIP_B_URI" -t "video/mp4" \
  --es kinetix_import_uri "$CLIP_B_URI" --es kinetix_import_mode "append" \
  --el kinetix_seek_us 0 --ez kinetix_autoplay true >/dev/null
wait_for_latched_frames 25 >/dev/null
for _ in $(seq 1 45); do adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready" && break; sleep 1; done
transition_ok=0
for attempt in 1 2 3 4 5; do
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_apply_transition "Cross\\ Dissolve" >/dev/null
  if wait_for_workflow_event "event=cut_transition" 8; then transition_ok=1; break; fi
  sleep 2
done
test "$transition_ok" = "1" || { log_assert "CUT_TRANSITION_RETRIES_EXHAUSTED"; exit 1; }
wait_advance_heal 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/03_d0_cut_transition.png"
verify_png "$SHOT_DIR/03_d0_cut_transition.png" 1080 2340 8.0


adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --el kinetix_export_in_us 0 --el kinetix_export_out_us 6000000 --es kinetix_export_format "MP4_H264" >/dev/null
verify_multiclip_export_mp4


# Post-export preview parks unlatched (pre-existing handoff stall): generalized fresh relaunch resets render/codec state.
ensure_live_preview


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --ez kinetix_toggle_reverse true --el kinetix_seek_us 0 --ez kinetix_autoplay true >/dev/null
wait_for_workflow_event "event=toggle_reverse" 25
wait_advance_heal 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/04_d0_reverse_clip.png"
verify_png "$SHOT_DIR/04_d0_reverse_clip.png" 1080 2340 8.0


ensure_live_preview
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --ez kinetix_insert_freeze true --el kinetix_seek_us 0 --ez kinetix_autoplay true >/dev/null
wait_for_workflow_event "event=insert_freeze" 25
wait_advance_heal 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/05_d0_freeze_frame.png"
verify_png "$SHOT_DIR/05_d0_freeze_frame.png" 1080 2340 8.0


ensure_live_preview
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --es kinetix_debug_fx "audio_mixer" >/dev/null
wait_for_workflow_event "event=audio_mixer_open" 25
sleep 0.6
mixer_ducking_visible=0
for mixer_try in 1 2 3 4; do
  adb -s "$PHONE" shell "uiautomator dump /data/local/tmp/task012b_mixer_ui.xml >/dev/null 2>&1" || true
  mixer_ui_xml="$(adb -s "$PHONE" shell cat /data/local/tmp/task012b_mixer_ui.xml 2>/dev/null | tr -d '\r' || true)"
  if python3 - "$mixer_ui_xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
raw = sys.argv[1].strip()
if not raw:
    sys.exit(1)
try:
    root = ET.fromstring(raw)
except ET.ParseError:
    sys.exit(1)
bounds_re = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
for node in root.iter("node"):
    txt = ((node.attrib.get("text") or "") + " " + (node.attrib.get("content-desc") or "")).lower()
    if "sidechain ducking" in txt or "voice trigger" in txt:
        m = bounds_re.search(node.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if y1 >= 0 and y2 <= 2340 and y2 > y1:
                sys.exit(0)
sys.exit(1)
PY
  then
    log_assert "AUDIO_MIXER_DUCKING_VISIBLE attempt=$mixer_try/4"
    mixer_ducking_visible=1
    break
  fi
  if [ "$mixer_try" -lt 4 ]; then
    adb -s "$PHONE" shell input swipe 540 1900 540 1200 450 >/dev/null
    sleep 0.35
  fi
done
if [ "$mixer_ducking_visible" != "1" ]; then
  log_assert "AUDIO_MIXER_DUCKING_NOT_VISIBLE attempts=4"
  exit 1
fi
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/10_audio_mixer_ducking.png"
verify_png "$SHOT_DIR/10_audio_mixer_ducking.png" 1080 2340 8.0


# Gate 2b: TASK-012C PHONE_LANDSCAPE Horizontal Split on Display 0 (56% Left Live Viewport |
# 44% Right Pane) with Floating Frosted HUD, right-pane Timeline/FX & Color/Audio switching,
# 180.dp sash clamp screenshot, and the KinetixStudioApp-scoped Recomp window during sash drag.
verify_png_any_orientation() {
  local path="$1" expect_luma="${2:-8.0}" dims
  dims="$(python3 - "$path" <<'PY'
import struct
import sys
from PIL import Image


p = sys.argv[1]
raw = open(p, "rb").read()
assert raw[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {p}"
w, h = struct.unpack(">II", raw[16:24])
img = Image.open(p).convert("L")
px = list(img.getdata())
luma = sum(px) / max(len(px), 1)
print(f"{w} {h} {luma:.2f}")
PY
)"
  python3 - "$dims" "$expect_luma" "$path" <<'PY'
import sys


dims, floor, path = sys.argv[1], float(sys.argv[2]), sys.argv[3]
w, h, luma = dims.split()
w, h, luma = int(w), int(h), float(luma)
assert sorted((w, h)) == [1080, 2340], f"Unexpected landscape PNG dims {w}x{h}: {path}"
assert luma >= floor, f"PNG too dark ({luma:.2f} < {floor}): {path}"
print(f"PNG_OK {path} dims={w}x{h} mean_luma={luma:.2f}")
PY
}


capture_phone_landscape_split() {
  WM_SIZE_DIRTY=1
  adb -s "$PHONE" shell wm size 2340x1080 >/dev/null
  adb -s "$PHONE" shell wm density 450 >/dev/null
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$STEADY_30S_URI" -t "video/mp4" \
    --es kinetix_import_uri "$STEADY_30S_URI" --ez kinetix_autoplay true >/dev/null
  wait_for_latched_frames 25 >/dev/null
  sleep 1
  RECOMP_PID="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
  test -n "$RECOMP_PID" || { log_assert "RECOMP_PID_UNRESOLVED"; return 1; }
  adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/12_vd_floating_hud.png"
  verify_png_any_orientation "$SHOT_DIR/12_vd_floating_hud.png" 8.0
  tap_phone_ui_text "FX & Color" || { log_assert "LANDSCAPE_FX_SEGMENT_MISSING"; return 1; }
  adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/13_vd_landscape_fx.png"
  verify_png_any_orientation "$SHOT_DIR/13_vd_landscape_fx.png" 8.0
  tap_phone_ui_text "Audio" || { log_assert "LANDSCAPE_AUDIO_SEGMENT_MISSING"; return 1; }
  adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/14_vd_landscape_audio.png"
  verify_png_any_orientation "$SHOT_DIR/14_vd_landscape_audio.png" 8.0
  tap_phone_ui_text "FX & Color" || { log_assert "LANDSCAPE_FX_SEGMENT_MISSING"; return 1; }
  sleep 1
  # Window 2: sash drag across the 48.dp corridor; KinetixStudioApp must stay strictly 0
  # (resizing rightW legitimately triggers TimelinePanel .onSizeChanged).
  begin_recomp_window
  adb -s "$PHONE" shell input swipe 1300 540 1500 540 500
  assert_zero_recomp_window "phone_landscape_sash_drag" 'scope=KinetixStudioApp'
  sleep 1
  adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/15_vd_landscape_sash_180dp_fx.png"
  verify_png_any_orientation "$SHOT_DIR/15_vd_landscape_sash_180dp_fx.png" 8.0
  adb -s "$PHONE" shell wm size reset >/dev/null
  adb -s "$PHONE" shell wm density reset >/dev/null
  WM_SIZE_DIRTY=0
}


# Gate 3: 4 Canonical Virtual Displays (Compact@1.3x w/ FX Sheet Open & Scrolled, Landscape, Foldable, Tablet)
capture_vd_form_factor "06_vd_compact_font13" "320x568/160"   320  568  "1.3" "--es" "kinetix_apply_blend_mode" "soft_light" "--ez" "kinetix_open_fx_sheet" "true" "--ez" "kinetix_expand_timing_card" "true"
capture_vd_form_factor "07_vd_landscape"      "2340x1080/450" 2340 1080 "1.0" "--es" "kinetix_apply_blend_mode" "overlay"
capture_vd_form_factor "08_vd_foldable"       "1768x2208/420" 1768 2208 "1.0" "--es" "kinetix_apply_blend_mode" "screen"
capture_vd_form_factor "09_vd_tablet"         "2560x1600/320" 2560 1600 "1.0"
capture_vd_form_factor "11_vd_desktop"        "2560x1440/160" 2560 1440 "1.0"
capture_phone_landscape_split


check_thermal_guard "post_burst"
log_assert "TELEMETRY_PASS: Display 0 steady playback + multi-clip transition export + 4 canonical VDs verified"
cleanup_gate_e || exit $?


# Fail-closed Pass 1 exit: returns non-zero with VISION_PENDING until VISION_REVIEW_JSON is populated
run_vision_gate
