#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-012A Hardware Burst Verification on Samsung Galaxy M36 5G (SM-M366B).
# Two-pass fail-closed multimodal vision workflow (zero-hint order: DeepSeek -> Qwen -> Gemini):
#   Pass 1: ./scripts/burst_task_012a_sm_m366b.sh
#           (Runs pre-flight static gate, optional RUN_CUMULATIVE_BURSTS=1, Display 0 + 4 canonical VDs,
#            Gate E cleanup, and exits non-zero with VISION_PENDING: until VISION_REVIEW_JSON exists.)
#   Pass 2: Inspect all 9 PNGs in $SHOT_DIR, populate $VISION_REVIEW_JSON, then run:
#           ./scripts/burst_task_012a_sm_m366b.sh --verify-vision


REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${OUT_DIR:-$REPO_ROOT/build/burst_task_012a_sm_m366b}"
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
    echo "VISION_PENDING: Inspect all 9 PNGs in $SHOT_DIR (DeepSeek -> Qwen -> Gemini zero-hint order), write $VISION_REVIEW_JSON, then run '$0 --verify-vision'"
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
    "d0_audio_reactive",
    "d0_motion_track",
    "d0_subject_matte",
    "d0_stage3d_glb",
    "vd_compact_font13",
    "vd_landscape",
    "vd_foldable",
    "vd_tablet",
]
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


# Optional Cumulative Regression Burst Hook (runs P0-INT + 011A/011B/011C when present)
for prev_burst in \
  "$REPO_ROOT/scripts/burst_p0_int_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011a_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011b_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011c_sm_m366b.sh"; do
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
MEDIA_DIR="/sdcard/Movies/KinetixTask012A"
GLB_REMOTE="/sdcard/Android/data/$PKG/files/task012a_cube.glb"
ASSERT_LOG="$OUT_DIR/assertions.txt"
: > "$ASSERT_LOG"
TELEMETRY_JSONL="$OUT_DIR/telemetry.jsonl"
: > "$TELEMETRY_JSONL"
log_assert() { echo "$1" | tee -a "$ASSERT_LOG"; }


PHONE=""
SCRCPY_PID=""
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
    local ORPHAN_TMP=0 orphan_out=""
    if orphan_out="$(adb -s "$PHONE" shell "run-as \"$PKG\" sh -c 'find cache files/models files/mattes -name \"*.tmp\" 2>/dev/null || true'" 2>&1 | tr -d '\r')"; then
      ORPHAN_TMP="$(printf '%s\n' "$orphan_out" | grep -c '\.tmp$' || true)"
    fi
    if [ "${ORPHAN_TMP:-0}" -ne 0 ]; then
      log_assert "GATE_E_FAIL: orphan *.tmp count=$ORPHAN_TMP"
      rc=1
    fi


    adb -s "$PHONE" shell "rm -rf $MEDIA_DIR $GLB_REMOTE /sdcard/Android/data/$PKG/files/proxies /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4 /data/local/tmp/task012a_*" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell "run-as $PKG sh -c 'rm -rf cache/peaks cache/*.tmp files/models files/mattes'" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true


    local pending_total=0 pending_err=0 base_uri col q_out q_cnt
    for base_uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      col="${base_uri}?includePending=1"
      if q_out="$(adb -s "$PHONE" shell "content query --uri '$col' --projection _id:is_pending --where \"is_pending=1 AND (relative_path LIKE '%Kinetix%' OR _display_name LIKE 'kinetix-%' OR _display_name LIKE 'beat_120bpm%')\"" 2>&1 | tr -d '\r')"; then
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


generate_fixtures() {
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=1280x720:rate=60:duration=30" \
    -f lavfi -i "aevalsrc='0.8*sin(2*PI*110*t)*exp(-18*mod(t,0.5))':s=48000:d=30" \
    -c:v libx264 -pix_fmt yuv420p -g 30 \
    -c:a aac -b:a 128k "$FIXTURE_LOCAL/beat_120bpm_720p60.mp4"


  python3 - "$FIXTURE_LOCAL/task012a_cube.glb" <<'PY'
import json
import struct
import sys


out_path = sys.argv[1]
verts = struct.pack("<9f", 0.0, 0.5, 0.0, -0.5, -0.5, 0.0, 0.5, -0.5, 0.0)
indices = struct.pack("<3H", 0, 1, 2) + b"\x00\x00"
bin_data = verts + indices
while len(bin_data) % 4 != 0:
    bin_data += b"\x00"


gltf = {
    "asset": {"version": "2.0"},
    "scene": 0,
    "scenes": [{"nodes": [0]}],
    "nodes": [{"mesh": 0}],
    "meshes": [{"primitives": [{"attributes": {"POSITION": 0}, "indices": 1}]}],
    "buffers": [{"byteLength": len(bin_data)}],
    "bufferViews": [
        {"buffer": 0, "byteOffset": 0, "byteLength": len(verts)},
        {"buffer": 0, "byteOffset": len(verts), "byteLength": 6},
    ],
    "accessors": [
        {"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3", "min": [-0.5, -0.5, 0.0], "max": [0.5, 0.5, 0.0]},
        {"bufferView": 1, "componentType": 5123, "count": 3, "type": "SCALAR"},
    ],
}
json_bytes = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
while len(json_bytes) % 4 != 0:
    json_bytes += b" "


total_len = 12 + 8 + len(json_bytes) + 8 + len(bin_data)
header = struct.pack("<3I", 0x46546C67, 2, total_len)
json_chunk = struct.pack("<2I", len(json_bytes), 0x4E4F534A) + json_bytes
bin_chunk = struct.pack("<2I", len(bin_data), 0x004E4942) + bin_data
with open(out_path, "wb") as fh:
    fh.write(header + json_chunk + bin_chunk)
PY


  adb -s "$PHONE" shell "mkdir -p '$MEDIA_DIR' '/sdcard/Android/data/$PKG/files'"
  adb -s "$PHONE" push "$FIXTURE_LOCAL/beat_120bpm_720p60.mp4" "$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null
  adb -s "$PHONE" push "$FIXTURE_LOCAL/task012a_cube.glb" "$GLB_REMOTE" >/dev/null
  if ! adb -s "$PHONE" shell content call --uri content://media/external/file \
    --method scan_file --arg "$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null 2>&1; then
    adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
      -d "file://$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null 2>&1 || true
  fi


  BEAT_URI=""
  for _ in $(seq 1 15); do
    local query
    query="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    BEAT_URI="$(python3 - "beat_120bpm_720p60.mp4" "$query" <<'PY'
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
    )" && break
    sleep 1
  done
  test -n "$BEAT_URI" || { log_assert "FIXTURE_URI_MISSING"; exit 1; }
  TRACKED_URIS+=("$BEAT_URI")

  ffmpeg -y -hide_banner -loglevel error -f lavfi -i "color=c=0x101010:size=1280x720:rate=30:duration=30" -f lavfi -i "aevalsrc='0.8*sin(2*PI*110*t)*exp(-18*mod(t,0.5))':s=48000:d=30" -vf "drawbox=x='460+200*sin(2*PI*t/6)':y=230:w=360:h=260:color=white:t=fill,drawbox=x=550:y=500:w=180:h=120:color=red:t=fill" -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k "$FIXTURE_LOCAL/subject_centered_720p.mp4"
  adb -s "$PHONE" push "$FIXTURE_LOCAL/subject_centered_720p.mp4" "$MEDIA_DIR/subject_centered_720p.mp4" >/dev/null
  if ! adb -s "$PHONE" shell content call --uri content://media/external/file \
    --method scan_file --arg "$MEDIA_DIR/subject_centered_720p.mp4" >/dev/null 2>&1; then
    adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
      -d "file://$MEDIA_DIR/subject_centered_720p.mp4" >/dev/null 2>&1 || true
  fi


  SUBJECT_URI=""
  for _ in $(seq 1 15); do
    local query
    query="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    SUBJECT_URI="$(python3 - "subject_centered_720p.mp4" "$query" <<'PY'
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
    )" && break
    sleep 1
  done
  test -n "$SUBJECT_URI" || { log_assert "FIXTURE_URI_MISSING subject=subject_centered_720p.mp4"; exit 1; }
  TRACKED_URIS+=("$SUBJECT_URI")
  log_assert "FIXTURES_READY uri=$BEAT_URI subject=$SUBJECT_URI glb=$GLB_REMOTE"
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


wait_for_v1_imported_display0() {
  local timeout_s="${1:-30}"
  for _ in $(seq 1 "$timeout_s"); do
    local line
    line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | tr -d '\r' | grep "latched=true" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      local frames
      frames="$(printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p')"
      if [ "${frames:-0}" -ge 2 ]; then
        log_assert "V1_IMPORTED_READY frames=$frames"
        return 0
      fi
    fi
    sleep 1
  done
  log_assert "V1_IMPORTED_TIMEOUT"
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
  adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$LOG_DIR/gfxinfo_${tag}.txt"
  pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !seen {print $3; seen=1}' | tr -d '\r')"


  python3 - "$LOG_DIR/logcat_${tag}.txt" "$LOG_DIR/gfxinfo_${tag}.txt" "$pid_start" "$pid_end" "$tag" "$start_frames" "${pss_kb:-0}" "$TELEMETRY_JSONL" <<'PY'
import json
import re
import statistics
import sys


log_path, gfx_path, pid_start, pid_end, tag, start_frames, pss_kb, telemetry_jsonl = (
    sys.argv[1], sys.argv[2], sys.argv[3].strip(), sys.argv[4].strip(),
    sys.argv[5], int(sys.argv[6]), int(sys.argv[7]), sys.argv[8],
)
assert pid_start and pid_end and pid_start == pid_end, f"[{tag}] PID unstable: {pid_start} -> {pid_end}"
pid = pid_start
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()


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
assert not freezes, f"[{tag}] framestats freezes >= 33.0 ms: {[round(x, 2) for x in freezes[:5]]}"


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
with open(telemetry_jsonl, "a", encoding="utf-8") as tf:
    tf.write(json.dumps({
        "event": "steady_playback",
        "tag": tag,
        "pid": pid,
        "frames_start": start_frames,
        "frames_end": max(frames),
        "med_fps": round(med_fps, 2),
        "freezes": 0,
        "recomp": 0,
        "app_strict_mode_io": 0,
        "gl_errors": 0,
        "pss_mb": round(pss_mb, 1),
        "status": "PASS",
    }) + "\n")
print(f"STEADY_OK [{tag}] frames={start_frames}->{max(frames)} med_fps={med_fps:.1f} freezes=0 KinetixRecomp=0 app_strict_mode_io=0 pss_mb={pss_mb:.1f}")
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
    VD_ID="$(grep -oE '\(id=[0-9]+\)' "$LOG_DIR/scrcpy_vd.log" 2>/dev/null | head -n 1 | tr -dc '0-9' || true)"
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
  adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects shared_prefs 2>/dev/null || true" >/dev/null 2>&1 || true
  adb -s "$PHONE" shell "rm -f /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1 || true
  if [ "$font_scale" != "1.0" ]; then
    adb -s "$PHONE" shell settings put system font_scale "$font_scale"
    FONT_SCALE_DIRTY=1
  fi
  local sf_before
  sf_before="$(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r' | tr '\n' ' ' || true)"
  scrcpy -s "$PHONE" --new-display="$geom" --no-audio --no-control --max-fps=60 >"$LOG_DIR/scrcpy_vd.log" 2>&1 &
  SCRCPY_PID=$!
  wait_for_vd_ready "$geom" "$sf_before"


  local launch_args=() open_fx_sheet=0 arg_idx=0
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
    launch_args+=("${extra_args[$arg_idx]}")
    arg_idx=$((arg_idx + 1))
  done


  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W --display "$VD_ID" -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" \
    --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true \
    "${launch_args[@]+"${launch_args[@]}"}" >/dev/null
  wait_for_latched_frames 25 >/dev/null
  local launch_joined=" ${launch_args[*]-} "
  case "$launch_joined" in *" kinetix_audio_preset "*) wait_for_workflow_event "event=audio_preset" 25 ;; esac
  case "$launch_joined" in *" kinetix_import_glb "*) wait_for_workflow_event "event=glb_import ok=true" 25 ;; esac
  wait_for_render_frame_advance 15 2


  local out_png="$SHOT_DIR/${name}.png"
  local preview_png="$out_png"
  if [ "$open_fx_sheet" = "1" ] || [ "$name" = "09_vd_tablet" ]; then
    preview_png="$METRICS_DIR/${name}_preview.png"
  fi
  # Preview surface stays black until the fresh VD import's proxy settle
  # completes (~5 s on SM-M366B; D0 path already waits for PROXY_SETTLE).
  # Poll up to ~12 s for the same unchanged luma >= 8.0 assert.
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
    adb -s "$PHONE" shell am start -W --display "$VD_ID" -n "$ACTIVITY" \
      --ez kinetix_open_fx_sheet true >/dev/null
    wait_for_workflow_event "event=open_fx_sheet" 15
    sleep 0.6
    if [ "$name" = "06_vd_compact_font13" ]; then
      local swipe_i
      for swipe_i in 1 2 3 4 5; do
        adb -s "$PHONE" shell input -d "$VD_ID" swipe 160 460 160 190 650 >/dev/null
        sleep 0.35
      done
      log_assert "VD_SHEET_SCROLL_OK name=$name swipes=5"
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
    adb -s "$PHONE" shell input -d "$VD_ID" swipe 2280 780 2280 340 400 >/dev/null; sleep 0.4
    log_assert "VD_RAIL_SCROLL_OK name=$name swipes=1"
    echo "  [09_vd_tablet] right-rail scrolled to Stage3D FlowRow"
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
# Execute Burst Gates (5 Canonical Form Factors: Display 0 + 4 VDs)
# ---------------------------------------------------------------------------
generate_fixtures


# Gate 1: Physical Display 0 SM-M366B (1080x2340) + sequenced beat_detect + 10s steady playback
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true --ez kinetix_detect_beats true >/dev/null
wait_for_v1_imported_display0 30
wait_for_workflow_event "event=beat_detect" 30
F0="$(wait_for_latched_frames 25)"
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/01_d0_portrait.png"
verify_png "$SHOT_DIR/01_d0_portrait.png" 1080 2340 8.0
PROXY_SETTLED=""
for _ in $(seq 1 45); do
  if adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready"; then PROXY_SETTLED="1"; break; fi
  sleep 1
done
log_assert "PROXY_SETTLE settled=${PROXY_SETTLED:-timeout_45s}"
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true >/dev/null
sleep 1
adb -s "$PHONE" logcat -c
F0="$(wait_for_latched_frames 25)"
check_steady_playback "d0_portrait_10s" 10 "$F0"


# Gate 2: Deterministic Audio-Reactive Preset, Motion Tracking, Offline Subject Cutout & Custom .glb Stage3D
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_audio_preset "bass_pulse" >/dev/null
wait_for_workflow_event "event=audio_preset" 25
wait_for_render_frame_advance 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/02_d0_audio_reactive.png"
verify_png "$SHOT_DIR/02_d0_audio_reactive.png" 1080 2340 8.0


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true >/dev/null
wait_for_v1_imported_display0 30
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_track_motion "point" >/dev/null
wait_for_workflow_event "event=motion_track" 30
wait_for_render_frame_advance 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/03_d0_motion_track.png"
verify_png "$SHOT_DIR/03_d0_motion_track.png" 1080 2340 8.0


# Isolate app state before the subject import: kinetix_import_uri APPENDS a clip,
# so a stale playhead can key the previous beat clip instead of the subject.
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects shared_prefs 2>/dev/null || true" >/dev/null 2>&1 || true
adb -s "$PHONE" shell "rm -f /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1 || true
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --grant-read-uri-permission -d "$SUBJECT_URI" -t "video/mp4" --es kinetix_import_uri "$SUBJECT_URI" --ez kinetix_autoplay true >/dev/null
wait_for_v1_imported_display0 30
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_auto_cutout true >/dev/null
wait_for_workflow_event "event=subject_matte" 25
wait_for_render_frame_advance 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/04_d0_subject_matte.png"
verify_png "$SHOT_DIR/04_d0_subject_matte.png" 1080 2340 8.0


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_import_glb "$GLB_REMOTE" >/dev/null
wait_for_workflow_event "event=glb_import ok=true" 25
wait_for_render_frame_advance 15 2
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/05_d0_stage3d_glb.png"
verify_png "$SHOT_DIR/05_d0_stage3d_glb.png" 1080 2340 8.0


# Gate 2 Audit: PID-scoped logcat accumulated across all 4 Gate 2 operations + combined 5s steady playback
GATE2_PID="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
test -n "$GATE2_PID" || { log_assert "GATE2_OPS_AUDIT_FAIL: Could not resolve PID for $PKG"; exit 1; }
adb -s "$PHONE" logcat -d -v time --pid="$GATE2_PID" > "$OUT_DIR/logcat_d0_gate2_ops.txt"
adb -s "$PHONE" logcat -d -v time -s ActivityManager:E > "$OUT_DIR/logcat_d0_gate2_am_errors.txt"
python3 - "$OUT_DIR/logcat_d0_gate2_ops.txt" "$OUT_DIR/logcat_d0_gate2_am_errors.txt" "$GATE2_PID" "$TELEMETRY_JSONL" <<'PY'
import json
import re
import sys


log_path, am_err_path, pid, telemetry_jsonl = sys.argv[1], sys.argv[2], sys.argv[3].strip(), sys.argv[4]
assert pid, "[gate2_ops_audit] Empty PID"
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()
am_err_lines = open(am_err_path, "r", encoding="utf-8", errors="replace").read().splitlines()


pid_re = re.compile(rf"(?:\(\s*{re.escape(pid)}\)|\s{re.escape(pid)}\s)")
def is_pid(ln):
    return bool(pid_re.search(ln))


pid_lines = [ln for ln in lines if is_pid(ln)]


def count_app_strictmode_io(scoped_lines):
    sm_start = re.compile(r"StrictMode policy violation|DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
    sm_io = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
    sm_frame = re.compile(r"(?:StrictMode[^:]*:\s+|\A\s+)(?:at\s+\S+|Caused by:|Suppressed:|\.\.\.\s+\d+\s+more)", re.IGNORECASE)
    sm_tag = re.compile(r"StrictMode", re.IGNORECASE)
    blocks, cur = [], None
    for ln in scoped_lines:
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


strict_io = count_app_strictmode_io(pid_lines)


level_re = re.compile(r"(?:\s+[WE](?:\s+|/)|^[WE]/)")
err_re = re.compile(
    r"glError|GL_INVALID_|EGL_BAD_|FBO incomplete|shader compile failed|"
    r"program link failed|Filament.*error|Stage3D.*failed|frame draw/swap failed|"
    r"MediaCodec.*error|CCodec.*error",
    re.IGNORECASE,
)
gl_errs = [ln for ln in pid_lines if level_re.search(ln) and err_re.search(ln)]


fatal_re = re.compile(r"FATAL EXCEPTION", re.IGNORECASE)
anr_re = re.compile(r"ANR in\s+com\.kinetix3d\.|Application Not Responding", re.IGNORECASE)
fatal_anr = [ln for ln in pid_lines if fatal_re.search(ln)] + [ln for ln in am_err_lines if anr_re.search(ln)]


record = {
    "event": "gate2_ops_audit",
    "pid": pid,
    "log_path": log_path,
    "am_err_path": am_err_path,
    "app_strict_mode_io": len(strict_io),
    "gl_errors": len(gl_errs),
    "fatal_or_anr": len(fatal_anr),
    "status": "PASS" if (not strict_io and not gl_errs and not fatal_anr) else "FAIL",
}
with open(telemetry_jsonl, "a", encoding="utf-8") as tf:
    tf.write(json.dumps(record) + "\n")


assert not strict_io, f"[gate2_ops_audit] StrictMode disk I/O violations (com.kinetix3d.*): {[' | '.join(b[:4]) for b in strict_io[:3]]}"
assert not gl_errs, f"[gate2_ops_audit] GL/EGL/Filament/codec errors: {gl_errs[:3]}"
assert not fatal_anr, f"[gate2_ops_audit] FATAL EXCEPTION / ANR detected: {fatal_anr[:3]}"
print(f"GATE2_OPS_AUDIT_OK pid={pid} app_strict_mode_io=0 gl_errors=0 fatal_or_anr=0")
PY
log_assert "GATE2_OPS_AUDIT_PASS pid=$GATE2_PID"


F_G2="$(wait_for_latched_frames 25)"
check_steady_playback "d0_gate2_combined_5s" 5 "$F_G2"


# Gate 3: 4 Canonical Virtual Displays (Compact@1.3x w/ FX Sheet Open, Landscape 2340x1080/450, Foldable 1768x2208/420 w/ preview crop, Tablet 2560x1600/320)
capture_vd_form_factor "06_vd_compact_font13" "320x568/160"   320  568  "1.3" "--es" "kinetix_audio_preset" "bass_pulse" "--ez" "kinetix_open_fx_sheet" "true"
capture_vd_form_factor "07_vd_landscape"      "2340x1080/450" 2340 1080 "1.0" "--es" "kinetix_import_glb" "$GLB_REMOTE"
capture_vd_form_factor "08_vd_foldable"       "1768x2208/420" 1768 2208 "1.0" "--es" "kinetix_audio_preset" "highs_glow"
capture_vd_form_factor "09_vd_tablet"         "2560x1600/320" 2560 1600 "1.0" "--es" "kinetix_import_glb" "$GLB_REMOTE"


check_thermal_guard "post_burst"
log_assert "TELEMETRY_PASS: Display 0 steady playback + Gate 2 combined audit/5s steady + 4 canonical VDs verified"
cleanup_gate_e || exit $?


# Fail-closed Pass 1 exit: returns non-zero with VISION_PENDING until VISION_REVIEW_JSON is populated
run_vision_gate
