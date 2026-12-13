#!/usr/bin/env bash
# TASK-011C SM-M366B Hardware Verification Burst Gate
# Modes:
#   Default (Pass 1): Pre-flight Cumulative Regression Gate (Forbidden-5, coreV100==14,
#                     ABI==4, audit_dead_wires.py, verify_all_shaders_glslang.py, optional
#                     RUN_CUMULATIVE_BURSTS=1 invoking burst_p0_int + 011A/011B checks)
#                     + SM-M366B Display 0 (1080x2340) SAF .wf + beat_detect + Projects +
#                     Settings Cache + Thermal Badge + Export Thermal Banner + 4 canonical VDs
#                     (320x568@1.3x, 2340x1080/450, 1768x2208/420, 2560x1600/320) + Gate 0 StrictMode io=0 +
#                     KinetixRecomp==0 + fps>=58 + 0 freezes + PSS<380MB + Gate E -> VISION_PENDING.
#   --verify-vision:  Offline Pass 2 validation of VISION_REVIEW_JSON against all 9 PNGs
#                     (exact set, zero duplicates, sha256, unique obs>=20, p0==0 && p1==0).
set -euo pipefail


MODE="burst"
for arg in "$@"; do
  case "$arg" in
    --verify-vision) MODE="verify_vision" ;;
    *) echo "FAIL: Unknown argument: $arg" >&2; exit 2 ;;
  esac
done


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "$0")/.." && pwd)}"
cd "$REPO_ROOT"


OUT_DIR="${OUT_DIR:-/tmp/kinetix-task-011c-burst}"
SHOT_DIR="$OUT_DIR/screenshots"
METRICS_DIR="$OUT_DIR/metrics"
LOG_DIR="$OUT_DIR/logs"
FIXTURE_LOCAL="$OUT_DIR/fixtures"
VISION_REVIEW_JSON="${VISION_REVIEW_JSON:-$OUT_DIR/VISION_REVIEW_JSON}"
mkdir -p "$SHOT_DIR" "$METRICS_DIR" "$LOG_DIR" "$FIXTURE_LOCAL"


REQUIRED_PNGS=(
  "01_d0_portrait_beats.png"
  "02_d0_projects.png"
  "03_d0_settings_cache.png"
  "04_d0_thermal_badge.png"
  "05_d0_export_thermal_banner.png"
  "06_vd_compact_font13.png"
  "07_vd_landscape.png"
  "08_vd_foldable.png"
  "09_vd_tablet_desktop.png"
)


run_vision_gate() {
  echo "=== [Vision Gate] Zero-Hint Multimodal Review Verification (DeepSeek -> Qwen -> Gemini) ==="
  python3 - "$VISION_REVIEW_JSON" "$SHOT_DIR" "$METRICS_DIR/vision_summary.json" "${REQUIRED_PNGS[@]}" << 'PY'
import hashlib
import json
import os
import re
import sys


vpath, shots_dir, summary_out = sys.argv[1], sys.argv[2], sys.argv[3]
expected = sys.argv[4:]


if not os.path.isfile(vpath):
    raise SystemExit(
        f"VISION_PENDING: missing {vpath} "
        f"(inspect all {len(expected)} PNGs in {shots_dir} with zero hints via DeepSeek/Qwen/Gemini, "
        f"write {vpath}, then run: bash scripts/burst_task_011c_sm_m366b.sh --verify-vision)"
    )


data = json.load(open(vpath, encoding="utf-8"))
if not isinstance(data, dict):
    raise SystemExit("VISION_GATE_FAIL: root JSON value must be an object")


def parse_count(val, name, required=True):
    if val is None:
        if required:
            raise SystemExit(f"VISION_GATE_FAIL: missing required severity field '{name}'")
        return 0
    if type(val) is bool:
        raise SystemExit(f"VISION_GATE_FAIL: '{name}' must not be a boolean ({val!r})")
    if type(val) is int:
        if val < 0:
            raise SystemExit(f"VISION_GATE_FAIL: '{name}' must be >= 0 (got {val})")
        return val
    if isinstance(val, list):
        return len(val)
    raise SystemExit(f"VISION_GATE_FAIL: '{name}' must be non-negative int or list")


raw_p0 = data["p0"] if "p0" in data else data.get("blockers")
raw_p1 = data["p1"] if "p1" in data else data.get("major")
raw_p2 = data["p2"] if "p2" in data else data.get("minor", 0)
p0 = parse_count(raw_p0, "p0/blockers", required=True)
p1 = parse_count(raw_p1, "p1/major", required=True)
p2 = parse_count(raw_p2, "p2/minor", required=False)


raw_entries = data.get("reviews") if isinstance(data.get("reviews"), list) else data.get("files")
if not isinstance(raw_entries, list) or not raw_entries:
    raise SystemExit("VISION_GATE_FAIL: missing non-empty 'reviews' or 'files' list")


hex64_re = re.compile(r"^[0-9a-f]{64}$")
shots_real = os.path.realpath(shots_dir)
seen_names = set()
seen_obs = set()
for idx, item in enumerate(raw_entries):
    if not isinstance(item, dict):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] must be an object")
    for sev in ("p0", "p1"):
        if sev in item and parse_count(item[sev], f"entry[{idx}].{sev}", required=True) != 0:
            raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] reports non-zero {sev}")
    raw_file, raw_obs, raw_sha = item.get("file"), item.get("observation"), item.get("sha256")
    if not isinstance(raw_file, str) or not isinstance(raw_obs, str) or not isinstance(raw_sha, str):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] file/observation/sha256 must be strings")
    fname, obs, claimed_sha = raw_file.strip(), raw_obs.strip(), raw_sha.strip().lower()
    if not fname or len(obs) < 20 or not hex64_re.match(claimed_sha):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] invalid file/observation(<20)/sha256")
    norm_obs = re.sub(r"\s+", " ", obs.lower())
    if norm_obs in seen_obs:
        raise SystemExit(f"VISION_GATE_FAIL: duplicate boilerplate observation for {fname}")
    seen_obs.add(norm_obs)
    fpath = fname if os.path.isabs(fname) else os.path.join(shots_dir, fname)
    canon = os.path.realpath(fpath)
    if not canon.startswith(shots_real + os.sep) or not os.path.isfile(canon):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] file missing or outside {shots_real}: {fpath}")
    base = os.path.basename(canon)
    if base in seen_names:
        raise SystemExit(f"VISION_GATE_FAIL: duplicate review entry for {base}")
    seen_names.add(base)
    if os.path.getsize(canon) <= 4096:
        raise SystemExit(f"VISION_GATE_FAIL: {base} is unexpectedly tiny on disk")
    disk_sha = hashlib.sha256(open(canon, "rb").read()).hexdigest().lower()
    if disk_sha != claimed_sha:
        raise SystemExit(f"VISION_GATE_FAIL: sha256 mismatch for {base}: claimed={claimed_sha} actual={disk_sha}")


expected_set = set(expected)
if seen_names != expected_set:
    raise SystemExit(
        f"VISION_GATE_FAIL: exact filename set mismatch missing={sorted(expected_set - seen_names)} "
        f"extra={sorted(seen_names - expected_set)}"
    )
if p0 != 0 or p1 != 0:
    raise SystemExit(f"VISION_GATE_FAIL: non-zero severity counts p0={p0} p1={p1} p2={p2}")


with open(summary_out, "w", encoding="utf-8") as fh:
    json.dump({"p0": p0, "p1": p1, "p2": p2, "files_verified": len(expected)}, fh, indent=2)
print(f"VISION_GATE_PASS reviewed={len(expected)} sha256_verified={len(expected)} p0={p0} p1={p1} p2={p2}")
PY
}


if [ "$MODE" = "verify_vision" ]; then
  run_vision_gate
  echo "PASS: burst_task_011c_sm_m366b.sh --verify-vision certified all ${#REQUIRED_PNGS[@]} PNGs."
  exit 0
fi


# ---- Pre-Flight Cumulative Regression Gate (before acquiring device lock) ----
echo "=== [Pre-Flight] Cumulative Regression & Invariant Gate ==="
python3 - "$REPO_ROOT" "$METRICS_DIR/cumulative_invariants.json" << 'PY'
import hashlib
import json
import re
import sys
from pathlib import Path


root = Path(sys.argv[1])
out_json = Path(sys.argv[2])


FORBIDDEN_5 = {
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt":
        "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt":
        "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt":
        "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "gradle/libs.versions.toml":
        "46df65a22db6bf30a37430d000157f28da95922af5f5eb16f380c3737def0788",
    "settings.gradle.kts":
        "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml":
        "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
}
errors = []
for rel, expected_sha in FORBIDDEN_5.items():
    fp = root / rel
    if not fp.is_file():
        errors.append(f"Missing Forbidden-5 file: {rel}")
        continue
    actual = hashlib.sha256(fp.read_bytes()).hexdigest().lower()
    if actual != expected_sha:
        errors.append(f"Forbidden-5 hash drift on {rel}: actual={actual} expected={expected_sha}")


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
    "forbidden5_verified": len(FORBIDDEN_5),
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


python3 "$REPO_ROOT/scripts/audit_dead_wires.py" --check-git-base main
python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" --repo-root "$REPO_ROOT" --require-glslang --json-out "$METRICS_DIR/shaders.json"


# ---- Re-entrant non-truncating shared-device flock guard (900 s timeout) ----
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>/tmp/sm_m366b_adb.lock
  flock -w 900 9 || { echo "FAIL: Timed out waiting for /tmp/sm_m366b_adb.lock" >&2; exit 1; }
fi


# Optional Cumulative Regression Burst Hook (runs P0-INT + 011A + 011B [av_drift_ms <= 35.0 & HDR/VFR .ptsidx] checks when present)
for prev_burst in \
  "$REPO_ROOT/scripts/burst_p0_int_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011a_sm_m366b.sh" \
  "$REPO_ROOT/scripts/burst_task_011b_sm_m366b.sh"; do
  if [ -f "$prev_burst" ]; then
    bash -n "$prev_burst"
    if [ "${RUN_CUMULATIVE_BURSTS:-0}" = "1" ]; then
      echo "=== [Cumulative Regression] Running $(basename "$prev_burst") ==="
      prev_log="$LOG_DIR/cumulative_$(basename "$prev_burst" .sh).log"
      set +e
      bash "$prev_burst" >"$prev_log" 2>&1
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


PRIMARY_SERIAL="${PRIMARY_SERIAL:-RZCY61Z8TPD}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PKG="com.kinetix3d.studio"
ACTIVITY="${PKG}/.MainActivity"
DEBUG_APK="${KINETIX_APK:-$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
MEDIA_DIR="/sdcard/Movies/KinetixTask011C"
ASSERT_LOG="$OUT_DIR/assertions.txt"
: > "$ASSERT_LOG"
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
  policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null || true)"
  if printf '%s\n' "$policy" | grep -qE 'mAwake=false|screenState=SCREEN_STATE_OFF'; then
    adb -s "$PHONE" shell input keyevent KEYCODE_WAKEUP
    sleep 1
    policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null || true)"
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
  th_out="$(adb -s "$PHONE" shell dumpsys thermalservice 2>/dev/null || true)"
  bat_out="$(adb -s "$PHONE" shell dumpsys battery 2>/dev/null || true)"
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
    adb -s "$PHONE" shell "rm -rf $MEDIA_DIR /sdcard/Android/data/$PKG/files/proxies /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4 /data/local/tmp/task011c_*" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell "run-as $PKG sh -c 'rm -rf cache/peaks cache/*.tmp'" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true


    local pending_total=0 pending_err=0 base_uri col q_out q_cnt
    for base_uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      col="${base_uri}?includePending=1"
      if q_out="$(adb -s "$PHONE" shell "content query --uri '$col' --projection _id:is_pending --where \"is_pending=1 AND (relative_path LIKE '%Kinetix%' OR _display_name LIKE 'kinetix-%' OR _display_name LIKE 'beat_120bpm%')\"" 2>&1)"; then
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


generate_fixture() {
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=1280x720:rate=60:duration=30" \
    -f lavfi -i "aevalsrc='0.8*sin(2*PI*110*t)*exp(-18*mod(t,0.5))':s=48000:d=30" \
    -c:v libx264 -pix_fmt yuv420p -g 30 \
    -c:a aac -b:a 128k "$FIXTURE_LOCAL/beat_120bpm_720p60.mp4"


  adb -s "$PHONE" shell mkdir -p "$MEDIA_DIR"
  adb -s "$PHONE" push "$FIXTURE_LOCAL/beat_120bpm_720p60.mp4" "$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null
  if ! adb -s "$PHONE" shell content call --uri content://media/external/file \
    --method scan_file --arg "$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null 2>&1; then
    adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
      -d "file://$MEDIA_DIR/beat_120bpm_720p60.mp4" >/dev/null 2>&1 || true
  fi
  sleep 2


  BEAT_URI=""
  for _ in $(seq 1 10); do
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
  log_assert "FIXTURE_READY uri=$BEAT_URI"
}


wait_for_latched_frames() {
  local timeout_s="${1:-25}"
  for _ in $(seq 1 "$timeout_s"); do
    local line
    line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | grep "latched=true" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p'
      return 0
    fi
    sleep 1
  done
  return 1
}


wait_for_latched_frames_retry() {
  local name="$1"
  local max_attempts="${2:-2}"
  local disp_id="${3:-$VD_ID}"
  local attempt=1 frames=""
  while [ "$attempt" -le "$max_attempts" ]; do
    if frames="$(wait_for_latched_frames 25)"; then
      if [ "$attempt" -gt 1 ]; then
        log_assert "VD_LATCH_RECOVERED name=$name attempt=$attempt/$max_attempts" >&2
      fi
      echo "$frames"
      return 0
    fi
    if [ "$attempt" -ge "$max_attempts" ]; then
      log_assert "VD_LATCH_FAIL name=$name after $max_attempts attempts" >&2
      return 1
    fi
    attempt=$((attempt + 1))
    log_assert "VD_LATCH_RETRY name=$name attempt=$attempt/$max_attempts" >&2
    if [ -n "$disp_id" ] && [ "$disp_id" != "0" ]; then
      adb -s "$PHONE" shell am start -W --display "$disp_id" -n "$ACTIVITY" --el kinetix_seek_us 1000000 >/dev/null
    else
      adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 1000000 >/dev/null
    fi
    sleep 2
  done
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
  adb -s "$PHONE" logcat -d > "$LOG_DIR/logcat_${tag}.txt"
  adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$LOG_DIR/gfxinfo_${tag}.txt"
  pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !found {print $3; found=1}' | tr -d '\r')"


  python3 - "$LOG_DIR/logcat_${tag}.txt" "$LOG_DIR/gfxinfo_${tag}.txt" "$pid_start" "$pid_end" "$tag" "$start_frames" "${pss_kb:-0}" <<'PY'
import re, statistics, sys


log_path, gfx_path, pid_start, pid_end, tag, start_frames, pss_kb = (
    sys.argv[1], sys.argv[2], sys.argv[3].strip(), sys.argv[4].strip(),
    sys.argv[5], int(sys.argv[6]), int(sys.argv[7]),
)
assert pid_start and pid_end and pid_start == pid_end, f"[{tag}] PID unstable: {pid_start} -> {pid_end}"
pid = pid_start
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()


def is_pid(ln):
    return f" {pid} " in ln or f"({pid})" in ln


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
assert len(fps_samples) >= 5, f"[{tag}] Need >= 5 fps samples, got {len(fps_samples)}"
med_fps = statistics.median(fps_samples)
assert med_fps >= 58.0, f"[{tag}] median fps {med_fps:.2f} < 58.0"
render_freezes = [x for x in render_ms_samples if x >= 33.0]
assert not render_freezes, f"[{tag}] RenderThread frameMs >= 33.0 ms: {render_freezes[:5]}"


gfx_lines = open(gfx_path, "r", encoding="utf-8", errors="replace").read().splitlines()
saw_profile_header = in_profile = False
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


assert saw_profile_header and idx_flags is not None, f"[{tag}] dumpsys gfxinfo missing PROFILEDATA"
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


level_re = re.compile(r"\s+[WE]\s+")
err_re = re.compile(
    r"glError|GL_INVALID_|EGL_BAD_|FBO incomplete|shader compile failed|"
    r"program link failed|Filament.*error|Stage3D.*failed|frame draw/swap failed|"
    r"MediaCodec.*error|CCodec.*error",
    re.IGNORECASE,
)
gl_errs = [ln for ln in lines if is_pid(ln) and level_re.search(ln) and err_re.search(ln)]
assert not gl_errs, f"[{tag}] GL/Filament/codec errors: {gl_errs[:3]}"


assert pss_kb > 0, f"[{tag}] Failed to read TOTAL PSS"
pss_mb = pss_kb / 1024.0
assert pss_mb < 380.0, f"[{tag}] Peak PSS {pss_mb:.1f} MB >= 380.0 MB"
print(f"STEADY_OK [{tag}] frames={start_frames}->{max(frames)} med_fps={med_fps:.1f} freezes=0 KinetixRecomp=0 strict_io=0 pss_mb={pss_mb:.1f}")
PY
}


wait_for_vd_ready() {
  local geom="$1" sf_before="$2"
  VD_ID=""
  SF_VD_ID=""
  for _ in $(seq 1 24); do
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


check_vd_stability() {
  local tag="$1" pid_start="$2"
  local pid_end
  pid_end="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$PHONE" logcat -d > "$LOG_DIR/logcat_${tag}.txt"
  python3 - "$LOG_DIR/logcat_${tag}.txt" "$pid_start" "$pid_end" "$tag" <<'PY'
import re, sys


log_path, pid_start, pid_end, tag = sys.argv[1], sys.argv[2].strip(), sys.argv[3].strip(), sys.argv[4]
assert pid_start and pid_end and pid_start == pid_end, f"[{tag}] VD PID unstable: {pid_start!r} -> {pid_end!r}"
pid = pid_start
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()


def is_pid(ln):
    return f" {pid} " in ln or f"({pid})" in ln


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
assert not strict_io, f"[{tag}] StrictMode disk I/O violations on VD (com.kinetix3d.*): {[' | '.join(b[:4]) for b in strict_io[:3]]}"


fatal = [ln for ln in lines if "FATAL EXCEPTION" in ln or "AndroidRuntime: Process: com.kinetix3d.studio" in ln]
assert not fatal, f"[{tag}] Fatal crash on VD: {fatal[:3]}"


level_re = re.compile(r"\s+[WE]\s+")
err_re = re.compile(
    r"glError|GL_INVALID_|EGL_BAD_|FBO incomplete|shader compile failed|"
    r"program link failed|Filament.*error|Stage3D.*failed|frame draw/swap failed|"
    r"MediaCodec.*error|CCodec.*error",
    re.IGNORECASE,
)
gl_errs = [ln for ln in lines if is_pid(ln) and level_re.search(ln) and err_re.search(ln)]
assert not gl_errs, f"[{tag}] GL/Filament/codec errors on VD: {gl_errs[:3]}"
print(f"VD_STABILITY_OK [{tag}] pid={pid} strict_io=0 gl_errs=0 fatal=0")
PY
}


capture_vd_form_factor() {
  local name="$1" geom="$2" exp_w="$3" exp_h="$4" font_scale="${5:-1.0}" extra_flag="${6:-}" extra_key="${7:-}" extra_val="${8:-}"
  local crop_x0="${9:-}" crop_y0="${10:-}" crop_x1="${11:-}" crop_y1="${12:-}"
  local extra2_flag="${13:-}" extra2_key="${14:-}" extra2_val="${15:-}"
  if [ -z "$crop_x0" ]; then
    case "$name" in
      *landscape*) crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.46"; crop_y1="0.60" ;;
      *foldable*)  crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.48"; crop_y1="0.42" ;;
      *)           crop_x0="0.30"; crop_y0="0.20"; crop_x1="0.70"; crop_y1="0.40" ;;
    esac
  fi
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  if [ "$font_scale" != "1.0" ]; then
    adb -s "$PHONE" shell settings put system font_scale "$font_scale"
    FONT_SCALE_DIRTY=1
  fi
  local sf_before
  sf_before="$(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r' | tr '\n' ' ' || true)"
  scrcpy -s "$PHONE" --new-display="$geom" --no-audio --no-control --max-fps=60 >"$LOG_DIR/scrcpy_vd.log" 2>&1 &
  SCRCPY_PID=$!
  wait_for_vd_ready "$geom" "$sf_before"


  adb -s "$PHONE" logcat -c
  local am_args=(
    -W --display "$VD_ID" -n "$ACTIVITY"
    --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4"
    --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true
  )
  if [ -n "$extra_flag" ]; then
    am_args+=("$extra_flag" "$extra_key" "$extra_val")
  fi
  if [ -n "$extra2_flag" ]; then
    am_args+=("$extra2_flag" "$extra2_key" "$extra2_val")
  fi
  adb -s "$PHONE" shell am start "${am_args[@]}" >/dev/null
  wait_for_latched_frames_retry "$name" 2 "$VD_ID" >/dev/null
  local pid_start
  pid_start="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  sleep 3
  wait_for_latched_frames_retry "$name" 2 "$VD_ID" >/dev/null
  local out_png="$SHOT_DIR/${name}.png" cap_ok=0 cap_attempt preview_luma=""
  for cap_attempt in 1 2 3; do
    if ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
      log_assert "VD_CAPTURE_FAIL scrcpy exited before capture name=$name attempt=$cap_attempt"
      return 1
    fi
    if adb -s "$PHONE" exec-out screencap -d "$SF_VD_ID" -p > "$out_png" \
      && verify_png "$out_png" "$exp_w" "$exp_h" 8.0; then
      preview_luma="$(vd_preview_mean_luma "$out_png" "$crop_x0" "$crop_y0" "$crop_x1" "$crop_y1" 2>/dev/null || true)"
      if [[ "$preview_luma" =~ ^[0-9]+(\.[0-9]+)?$ ]] \
        && awk -v v="$preview_luma" 'BEGIN{exit !(v >= 8.0)}'; then
        log_assert "VD_PREVIEW_LUMA_OK name=$name attempt=$cap_attempt/3 preview_mean_luma=$preview_luma crop=${crop_x0}..${crop_x1}x${crop_y0}..${crop_y1}"
        cap_ok=1
        break
      fi
      log_assert "VD_PREVIEW_LUMA_RETRY name=$name attempt=$cap_attempt/3 preview_mean_luma=${preview_luma:-unknown} (< 8.0)"
    fi
    if [ "$cap_attempt" -lt 3 ]; then
      sleep 1.5
    fi
  done
  if [ "$cap_ok" != "1" ]; then
    log_assert "VD_CAPTURE_FAIL failed after 3 attempts name=$name preview_mean_luma=${preview_luma:-unknown}"
    return 1
  fi
  check_vd_stability "$name" "$pid_start"
  stop_vd_session
  reset_font_scale_if_needed
}


# ---- Execute Burst Gates ----
generate_fixture


# Gate 1: Display 0 fullscreen (1080x2340) + SAF .wf pyramid + sequenced beat_detect + 10s steady playback
adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true --ez kinetix_detect_beats true >/dev/null
wait_for_latched_frames 25 >/dev/null


WF_COUNT=0
BEAT_LOG=""
for _attempt in $(seq 1 15); do
  WF_COUNT="$(adb -s "$PHONE" shell "run-as $PKG find cache/peaks -name '*.wf' -size +0c 2>/dev/null | wc -l" | tr -d ' \r' || echo "0")"
  BEAT_LOG="$(adb -s "$PHONE" logcat -d -s KinetixWorkflow:I 2>/dev/null | grep "event=beat_detect" | tail -n 1 || true)"
  if [ "${WF_COUNT:-0}" -ge 1 ] && [ -n "$BEAT_LOG" ]; then
    break
  fi
  sleep 1
done
[ "${WF_COUNT:-0}" -ge 1 ] || { log_assert "WAVEFORM_WF_MISSING"; exit 1; }
[ -n "$BEAT_LOG" ] || { log_assert "BEAT_DETECT_EVENT_MISSING"; exit 1; }
python3 - "$BEAT_LOG" <<'PY' | tee -a "$ASSERT_LOG"
import re, sys
log_line = sys.argv[1]
m_cnt = re.search(r"\bcount=(\d+)\b", log_line)
m_bpm = re.search(r"\bbpm=([0-9]+(?:\.[0-9]+)?)\b", log_line)
assert m_cnt and m_bpm, f"BEAT_DETECT_PARSE_FAIL: {log_line}"
cnt = int(m_cnt.group(1))
bpm = float(m_bpm.group(1))
assert cnt >= 40, f"BEAT_DETECT_COUNT_LOW: count={cnt} < 40 ({log_line})"
assert 110.0 <= bpm <= 130.0, f"BEAT_DETECT_BPM_OUT_OF_BOUNDS: bpm={bpm} not in [110.0, 130.0] ({log_line})"
print(f"BEAT_DETECT_VERIFIED count={cnt} bpm={bpm:.2f}")
PY
F0="$(wait_for_latched_frames 25)"
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/01_d0_portrait_beats.png"
verify_png "$SHOT_DIR/01_d0_portrait_beats.png" 1080 2340 8.0
log_assert "AUDIO_GATES_OK wf_files=$WF_COUNT beat_log=$BEAT_LOG"
PROXY_SETTLED=""
for _ in $(seq 1 45); do
  if adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready"; then
    PROXY_SETTLED="1"
    break
  fi
  sleep 1
done
log_assert "PROXY_SETTLE settled=${PROXY_SETTLED:-timeout_45s}"
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --grant-read-uri-permission -d "$BEAT_URI" -t "video/mp4" --es kinetix_import_uri "$BEAT_URI" --ez kinetix_autoplay true >/dev/null
sleep 1
adb -s "$PHONE" logcat -c
F0="$(wait_for_latched_frames_retry "d0_portrait" 2)"
check_steady_playback "d0_portrait_10s" 10 "$F0"


# Gate 2: Display 0 UI Modals (Projects .kproj.zip, Settings Proxy Cache, Thermal Badge, Export Thermal Banner)
GATE2_PID="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_open_projects true >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/02_d0_projects.png"
verify_png "$SHOT_DIR/02_d0_projects.png" 1080 2340 8.0


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_open_settings true >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/03_d0_settings_cache.png"
verify_png "$SHOT_DIR/03_d0_settings_cache.png" 1080 2340 8.0


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --es kinetix_simulate_thermal "MODERATE" >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/04_d0_thermal_badge.png"
verify_png "$SHOT_DIR/04_d0_thermal_badge.png" 1080 2340 8.0


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --es kinetix_simulate_thermal "MODERATE" --ez kinetix_open_export_sheet true >/dev/null
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/05_d0_export_thermal_banner.png"
verify_png "$SHOT_DIR/05_d0_export_thermal_banner.png" 1080 2340 8.0
check_vd_stability "d0_modals_gate2" "$GATE2_PID"


# Gate 3: 4 Canonical Virtual Displays (Compact@1.3x+Thermal, Landscape 2340x1080, Foldable 1768x2208, Tablet/Desktop 2560x1600)
capture_vd_form_factor "06_vd_compact_font13"  "320x568/160"   320  568  "1.3" "--es" "kinetix_simulate_thermal" "MODERATE"
capture_vd_form_factor "07_vd_landscape"       "2340x1080/450" 2340 1080 "1.0" "--es" "kinetix_simulate_thermal" "MODERATE"
capture_vd_form_factor "08_vd_foldable"        "1768x2208/420" 1768 2208 "1.0" "--es" "kinetix_simulate_thermal" "MODERATE" "0.10" "0.22" "0.48" "0.42"
capture_vd_form_factor "09_vd_tablet_desktop"  "2560x1600/320" 2560 1600 "1.0" "--es" "kinetix_simulate_thermal" "MODERATE" "" "" "" "" "--ei" "kinetix_side_panel_tab" "1"


check_thermal_guard "post_burst"
log_assert "TELEMETRY_PASS: Display 0 steady playback + 4 canonical VDs verified"
cleanup_gate_e || exit $?


# Exits non-zero with VISION_PENDING until VISION_REVIEW_JSON is populated for Pass 2
run_vision_gate
