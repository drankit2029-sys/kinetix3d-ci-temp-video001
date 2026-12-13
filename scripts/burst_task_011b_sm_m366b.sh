#!/usr/bin/env bash
# TASK-011B SM-M366B Hardware Verification Burst Gate
# Modes:
#   Default (Pass 1): Pre-flight Cumulative Regression Gate + SM-M366B Display 0
#                     HDR10/HLG/VFR SAF import + .ptsidx proof + 10s steady playback
#                     + 4 canonical VDs + real BT.709 export + Gate E cleanup -> VISION_PENDING.
#   --verify-vision:  Offline Pass 2 validation of VISION_REVIEW_JSON against
#                     exact required PNG set, zero duplicates, sha256, obs>=20, p0==0 && p1==0.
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


OUT_DIR="${OUT_DIR:-/tmp/kinetix-task-011b-burst}"
SHOT_DIR="$OUT_DIR/screenshots"
METRICS_DIR="$OUT_DIR/metrics"
FIXTURE_LOCAL="$OUT_DIR/fixtures"
VISION_REVIEW_JSON="${VISION_REVIEW_JSON:-$OUT_DIR/VISION_REVIEW_JSON}"
mkdir -p "$SHOT_DIR" "$METRICS_DIR" "$FIXTURE_LOCAL"


REQUIRED_PNGS=(
  "01_d0_portrait_hdr10.png"
  "01b_d0_vfr_seek5s.png"
  "02_vd_compact_font13.png"
  "03_vd_landscape.png"
  "04_vd_foldable.png"
  "05_vd_tablet.png"
)


run_vision_gate() {
  echo "=== [Vision Gate] Zero-Hint Multimodal Review Verification ==="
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
        f"(inspect all {len(expected)} PNGs in {shots_dir} with zero hints, write {vpath}, "
        f"then run: bash scripts/burst_task_011b_sm_m366b.sh --verify-vision)"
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
    raise SystemExit(f"VISION_GATE_FAIL: '{name}' must be non-negative int or list (got {type(val).__name__})")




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
entries_by_name = {}
for idx, item in enumerate(raw_entries):
    if not isinstance(item, dict):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] must be an object")
    for sev in ("p0", "p1"):
        if sev in item:
            if parse_count(item[sev], f"entry[{idx}].{sev}", required=True) != 0:
                raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] reports non-zero {sev}")
    raw_file = item.get("file")
    raw_obs = item.get("observation")
    raw_sha = item.get("sha256")
    if not isinstance(raw_file, str) or not isinstance(raw_obs, str) or not isinstance(raw_sha, str):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] file/observation/sha256 must be strings")
    fname = raw_file.strip()
    obs = raw_obs.strip()
    claimed_sha = raw_sha.strip().lower()
    if not fname or len(obs) < 20 or not hex64_re.match(claimed_sha):
        raise SystemExit(f"VISION_GATE_FAIL: entry[{idx}] invalid file/observation(<20)/sha256")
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
    entries_by_name[base] = item


expected_set = set(expected)
if seen_names != expected_set:
    missing = sorted(expected_set - seen_names)
    extra = sorted(seen_names - expected_set)
    raise SystemExit(f"VISION_GATE_FAIL: exact filename set mismatch missing={missing} extra={extra}")


if p0 != 0 or p1 != 0:
    raise SystemExit(f"VISION_GATE_FAIL: non-zero severity counts p0={p0} p1={p1} p2={p2}")


with open(summary_out, "w", encoding="utf-8") as fh:
    json.dump({"p0": p0, "p1": p1, "p2": p2, "files_verified": len(expected)}, fh, indent=2)
print(f"VISION_GATE_PASS reviewed={len(expected)} sha256_verified={len(expected)} p0={p0} p1={p1} p2={p2}")
PY
}


if [ "$MODE" = "verify_vision" ]; then
  run_vision_gate
  echo "PASS: burst_task_011b_sm_m366b.sh --verify-vision certified all ${#REQUIRED_PNGS[@]} PNGs."
  exit 0
fi


# ---- Pre-Flight Cumulative Regression Gate (before acquiring device lock) ----
echo "=== [Pre-Flight] Cumulative Regression & Shader Gate ==="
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
    # Pinned c4b9e44 (post-TASK-011A) hash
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


report = {
    "status": "PASS" if not errors else "FAIL",
    "forbidden5_verified": len(FORBIDDEN_5),
    "coreV100_size": len(core_items),
    "kinetix_audio_abi_version": abi_ver,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY
python3 "$REPO_ROOT/scripts/audit_dead_wires.py"
# Expected post-TASK-011B counts: es300_checked=45, legacy_es100_count=22, violation_count=0
GLSL_ARGS=(--repo-root "$REPO_ROOT" --json-out "$METRICS_DIR/shaders.json")
if command -v glslangValidator >/dev/null 2>&1 || [ "${CI:-false}" = "true" ]; then
  GLSL_ARGS+=(--require-glslang)
fi
python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" "${GLSL_ARGS[@]}"


# ---- Re-entrant non-truncating shared-device flock guard (900 s timeout) ----
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>/tmp/sm_m366b_adb.lock
  flock -w 900 9 || { echo "FAIL: Timed out waiting for /tmp/sm_m366b_adb.lock" >&2; exit 1; }
fi


# Clear stale PNGs & prior vision review before fresh Pass 1 capture
rm -f "$SHOT_DIR"/*.png "$VISION_REVIEW_JSON"


PRIMARY_SERIAL="${PRIMARY_SERIAL:-RZCY61Z8TPD}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PKG="com.kinetix3d.studio"
ACTIVITY="${PKG}/.MainActivity"
DEBUG_APK="${KINETIX_APK:-$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
MEDIA_DIR="/sdcard/Movies/KinetixTask011B"
EXPORT_DIR="/sdcard/Movies/Kinetix3D"
ASSERT_LOG="$OUT_DIR/assertions.txt"
: > "$ASSERT_LOG"
log_assert() { echo "$1" | tee -a "$ASSERT_LOG"; }


PHONE=""
SCRCPY_PID=""
VD_ID=""
SF_VD_ID=""
FONT_SCALE_DIRTY=0
GATE_E_DONE=0
TRACKED_URIS=()
EXPORTED_REMOTE_FILES=()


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
in_kg = False
for line in policy.splitlines():
    if "KeyguardServiceDelegate" in line or "KeyguardStateMonitor" in line:
        in_kg = True
        continue
    if in_kg:
        if line and not line[0].isspace():
            in_kg = False
            continue
        if re.search(r"\b(?:showing|isShowing|mIsShowing)=true\b", line):
            raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): keyguard delegate showing=true")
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


    for uri in "${TRACKED_URIS[@]:-}"; do
      [ -n "$uri" ] && adb -s "$PHONE" shell "content delete --uri '$uri'" >/dev/null 2>&1 || true
    done
    for exp_file in "${EXPORTED_REMOTE_FILES[@]:-}"; do
      if [ -n "$exp_file" ]; then
        local exp_base
        exp_base="$(basename "$exp_file")"
        adb -s "$PHONE" shell "content delete --uri 'content://media/external/video/media' --where \"_display_name='$exp_base'\"" >/dev/null 2>&1 || true
        adb -s "$PHONE" shell "rm -f '$exp_file'" >/dev/null 2>&1 || true
      fi
    done


    adb -s "$PHONE" shell "rm -rf \
      $MEDIA_DIR \
      /sdcard/Android/data/$PKG/files/proxies \
      /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4 \
      /data/local/tmp/task011b_*" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell content call --uri content://media/external/file \
      --method scan_volume --arg external_primary >/dev/null 2>&1 || true


    local pending_total=0 pending_err=0 base_uri col q_out q_cnt
    for base_uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      col="${base_uri}?includePending=1"
      adb -s "$PHONE" shell "content delete --uri '$col' --where \"relative_path LIKE '%KinetixTask011B%' OR _display_name LIKE 'kinetix-export-%'\"" >/dev/null 2>&1 || true
    done
    for base_uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      col="${base_uri}?includePending=1"
      if q_out="$(adb -s "$PHONE" shell "content query --uri '$col' --projection _id:is_pending --where \"is_pending=1 AND (relative_path LIKE '%Kinetix3D%' OR relative_path LIKE '%KinetixTask011B%' OR _display_name LIKE 'kinetix-export-%')\"" 2>&1)"; then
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
print("GATE_E_PASS: settings restored, MediaStore pending=0, APK uninstalled")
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
check_thermal_guard "pre_flight"


MODEL="$(adb -s "$PHONE" shell getprop ro.product.model | tr -d '\r')"
SOC="$(adb -s "$PHONE" shell getprop ro.soc.model | tr -d '\r')"
SDK="$(adb -s "$PHONE" shell getprop ro.build.version.sdk | tr -d '\r')"
log_assert "DEVICE phone=$PHONE model=$MODEL soc=$SOC sdk=$SDK"


adb -s "$PHONE" uninstall "$PKG" >/dev/null 2>&1 || true
adb -s "$PHONE" install -r "$DEBUG_APK" | tee "$OUT_DIR/adb_install.log"
adb -s "$PHONE" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true


# Gate 0: Debug StrictMode Cold-Start Disk-I/O Check (app_strict_mode_io == 0 on com.kinetix3d.* frames)
check_debug_strictmode_cold_start() {
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 1
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" > "$OUT_DIR/debug_cold_start.txt"
  sleep 2
  local debug_pid
  debug_pid="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  test -n "$debug_pid" || { log_assert "STRICT_MODE_FAIL: Could not resolve debug PID for $PKG"; return 1; }
  adb -s "$PHONE" logcat -d -v time --pid="$debug_pid" > "$OUT_DIR/debug_strictmode.log"
  python3 - "$OUT_DIR/debug_strictmode.log" "$METRICS_DIR/debug_strictmode.json" << 'PY'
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


resolve_content_uri() {
  local name="$1" query uri
  for _ in $(seq 1 10); do
    query="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    uri="$(python3 - "$name" "$query" << 'PY'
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
    )" && { echo "$uri"; return 0; }
    sleep 1
  done
  return 1
}


generate_fixtures() {
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=640x360:rate=30:duration=30" \
    -f lavfi -i "sine=frequency=440:sample_rate=44100:duration=30" \
    -c:v libx265 -pix_fmt yuv420p10le -tag:v hvc1 \
    -color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc -color_range tv \
    -c:a aac -b:a 128k "$FIXTURE_LOCAL/hdr10_pq_bt2020.mp4"


  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=640x360:rate=30:duration=16" \
    -f lavfi -i "sine=frequency=523:sample_rate=48000:duration=16" \
    -c:v libx265 -pix_fmt yuv420p10le -tag:v hvc1 \
    -color_primaries bt2020 -color_trc arib-std-b67 -colorspace bt2020nc -color_range tv \
    -c:a aac -b:a 128k "$FIXTURE_LOCAL/hlg_bt2020.mp4"


  # True VFR fixture: 0..1s @ 24fps (24 frames, 41.67 ms) + 1..16s @ 60fps (16.67 ms)
  # -> first 60 samples contain 24 + 36 frames so MediaImportProbe detects isVfr=true,
  # AllIntraProxyWorker triggers for PROXY_SETTLE, and kinetix_seek_us 5000000 crosses the 1.0s VFR boundary.
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=640x360:rate=24:duration=1" \
    -f lavfi -i "testsrc2=size=640x360:rate=60:duration=15" \
    -f lavfi -i "sine=frequency=660:sample_rate=44100:duration=16" \
    -filter_complex "[0:v]settb=1/90000,setpts=N*3750[v0];[1:v]settb=1/90000,setpts=N*1500[v1];[v0][v1]concat=n=2:v=1:a=0[vout]" \
    -map "[vout]" -map 2:a \
    -fps_mode vfr -video_track_timescale 90000 \
    -c:v libx264 -bf 0 -pix_fmt yuv420p -g 24 \
    -c:a aac -b:a 128k "$FIXTURE_LOCAL/vfr_mixed_pts.mp4"


  python3 - "$FIXTURE_LOCAL/vfr_mixed_pts.mp4" << 'PY'
import subprocess, sys
out = subprocess.check_output(
    ["ffprobe", "-v", "error", "-select_streams", "v:0",
     "-show_entries", "packet=duration_time", "-of", "csv=p=0", sys.argv[1]],
    text=True,
)
all_durs = [round(float(x.strip()), 6) for x in out.splitlines() if x.strip() and x.strip() != "N/A"]
durs = sorted(set(all_durs))
first60_durs = sorted(set(all_durs[:60]))
assert len(durs) >= 2 and len(first60_durs) >= 2, (
    f"VFR fixture is not true VFR within first 60 frames: all={durs} first60={first60_durs}"
)
print(f"VFR_FIXTURE_VERIFIED distinct_durations={durs} first60_durations={first60_durs}")
PY


  adb -s "$PHONE" shell mkdir -p "$MEDIA_DIR"
  for f in hdr10_pq_bt2020.mp4 hlg_bt2020.mp4 vfr_mixed_pts.mp4; do
    adb -s "$PHONE" push "$FIXTURE_LOCAL/$f" "$MEDIA_DIR/$f" >/dev/null
    adb -s "$PHONE" shell "content call --uri content://media --method scan_file --arg '$MEDIA_DIR/$f'" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
      -d "file://$MEDIA_DIR/$f" >/dev/null 2>&1 || true
  done
  sleep 2
  HDR10_URI="$(resolve_content_uri "hdr10_pq_bt2020.mp4")"
  HLG_URI="$(resolve_content_uri "hlg_bt2020.mp4")"
  VFR_URI="$(resolve_content_uri "vfr_mixed_pts.mp4")"
  TRACKED_URIS+=("$HDR10_URI" "$HLG_URI" "$VFR_URI")
  log_assert "FIXTURES_SCANNED hdr10=$HDR10_URI hlg=$HLG_URI vfr=$VFR_URI"
}


wait_for_latched_frames() {
  local timeout_s="${1:-25}"
  local require_imported="${2:-1}"
  for _ in $(seq 1 "$timeout_s"); do
    local line frames
    if [ "$require_imported" = "1" ]; then
      # Confirm latched frame belongs to imported media (source=kinetix-import-* or *.mp4,
      # never pre-import source=none / Procedural from RenderThread.kt:658,690).
      line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null \
        | grep "latched=true" \
        | grep -E 'source=(kinetix-import-[^ ]+|[^ ]+\.mp4)(\s|$)' \
        | grep -vE 'source=(none|Procedural)(\s|$)' \
        | tail -n 1 || true)"
    else
      line="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | grep "latched=true" | tail -n 1 || true)"
    fi
    if [ -n "$line" ]; then
      frames="$(printf '%s\n' "$line" | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p')"
      echo "${frames:-0}"
      return 0
    fi
    sleep 1
  done
  log_assert "WAIT_LATCHED_TIMEOUT timeout_s=$timeout_s require_imported=$require_imported"
  return 1
}


# Bounded latch retry: a cached proxy can swap in before the first HDR10 HEVC frame,
# MediaCodecSource abandons the seek after 1.5s and (autoplay=false) parks forever.
# Re-issuing a small seek wakes the decoder; longer waits do not.
wait_for_latched_frames_retry() {
  local name="$1"
  local max_retries="${2:-2}"
  local disp_id="${3:-$VD_ID}"
  local attempt=0 frames=""
  while :; do
    if frames="$(wait_for_latched_frames 25)"; then
      if [ "$attempt" -gt 0 ]; then
        log_assert "VD_LATCH_RECOVERED name=$name attempt=$attempt"
      fi
      echo "$frames"
      return 0
    fi
    if [ "$attempt" -ge "$max_retries" ]; then
      log_assert "VD_LATCH_FAIL name=$name after $max_retries retries"
      return 1
    fi
    attempt=$((attempt + 1))
    log_assert "VD_LATCH_RETRY name=$name attempt=$attempt/$max_retries"
    if [ -n "$disp_id" ] && [ "$disp_id" != "0" ]; then
      adb -s "$PHONE" shell am start -W --display "$disp_id" -n "$ACTIVITY" --el kinetix_seek_us 1000000 >/dev/null
    else
      adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 1000000 >/dev/null
    fi
    sleep 2
  done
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


verify_png() {
  local png="$1" exp_w="$2" exp_h="$3" min_luma="${4:-8.0}"
  python3 - "$png" "$exp_w" "$exp_h" "$min_luma" << 'PY'
import os, struct, subprocess, sys
path, ew, eh, min_luma = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), float(sys.argv[4])
assert os.path.isfile(path), f"Missing PNG: {path}"
data = open(path, "rb").read()
assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Bad PNG magic: {path}"
w, h = struct.unpack(">II", data[16:24])
assert (w, h) == (ew, eh), f"PNG dims mismatch {path}: got {w}x{h}, expected {ew}x{eh}"
try:
    from PIL import Image
    im = Image.open(path).convert("L")
    hist = im.histogram()
    mean_luma = sum(i * c for i, c in enumerate(hist)) / max(sum(hist), 1)
except ImportError:
    raw = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-i", path, "-f", "rawvideo", "-pix_fmt", "gray", "-"],
    )
    assert len(raw) == ew * eh, f"ffmpeg gray fallback mismatch: {len(raw)} != {ew * eh}"
    mean_luma = sum(raw) / max(len(raw), 1)
assert mean_luma > min_luma, f"Frame too dark ({mean_luma:.2f} <= {min_luma}): {path}"
print(f"PNG_OK {os.path.basename(path)} {w}x{h} mean_luma={mean_luma:.2f}")
PY
}


check_steady_playback_invariants() {
  local tag="$1" window_s="$2" start_frames="$3"
  local pid_start pid_end
  pid_start="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$PHONE" logcat -c
  sleep "$window_s"
  pid_end="$(adb -s "$PHONE" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$PHONE" logcat -d > "$OUT_DIR/logcat_${tag}.txt"
  python3 - "$OUT_DIR/logcat_${tag}.txt" "$pid_start" "$pid_end" "$tag" "$start_frames" << 'PY'
import re, sys
log_path, pid_start, pid_end, tag, start_frames = (
    sys.argv[1], sys.argv[2].strip(), sys.argv[3].strip(), sys.argv[4], int(sys.argv[5])
)
assert pid_start and pid_end and pid_start == pid_end, f"[{tag}] PID unstable: {pid_start!r} -> {pid_end!r}"
pid = pid_start
lines = open(log_path, "r", encoding="utf-8", errors="replace").read().splitlines()
def is_our_pid(ln: str) -> bool:
    return f" {pid} " in ln or f"({pid})" in ln
frame_nums = []
for ln in lines:
    if is_our_pid(ln) and "KinetixRenderStats" in ln and "latched=true" in ln:
        m = re.search(r"frames=(\d+)", ln)
        if m:
            frame_nums.append(int(m.group(1)))
assert len(frame_nums) >= 2 and max(frame_nums) > min(frame_nums) and max(frame_nums) > start_frames, f"[{tag}] Playback stalled in window: start={start_frames} window={frame_nums}"
recomp_hits = [ln for ln in lines if is_our_pid(ln) and "KinetixRecomp" in ln]
assert not recomp_hits, f"[{tag}] Steady-state KinetixRecomp non-zero: {recomp_hits[:3]}"
level_re = re.compile(r"\s+[WE]\s+")
gl_err_re = re.compile(
    r"glError|GL_INVALID_|EGL_BAD_|FBO incomplete|shader compile failed|"
    r"program link failed|EGL .* failed|frame draw/swap failed|"
    r"queueBuffer: error|dequeueBuffer: error|MediaCodec.*error|CCodec.*error",
    re.IGNORECASE,
)
gl_hits = [ln for ln in lines if is_our_pid(ln) and level_re.search(ln) and gl_err_re.search(ln)]
assert not gl_hits, f"[{tag}] PID-scoped :W/:E GL/EGL/codec errors ({pid}): {gl_hits[:3]}"
print(f"LOGCAT_OK [{tag}] pid={pid} frames={start_frames}->{max(frame_nums)} KinetixRecomp=0 gl_errors=0")
PY
}


verify_exported_mp4() {
  local remote_mp4="$1"
  local local_mp4="$OUT_DIR/$(basename "$remote_mp4")"
  adb -s "$PHONE" pull "$remote_mp4" "$local_mp4" >/dev/null
  python3 - "$local_mp4" "$METRICS_DIR/export_bt709.json" << 'PY'
import json, os, subprocess, sys
mp4, out_json = sys.argv[1], sys.argv[2]
size_bytes = os.path.getsize(mp4)
assert size_bytes > 4096, f"Exported MP4 too small ({size_bytes} bytes): {mp4}"
streams = json.loads(
    subprocess.check_output(["ffprobe", "-v", "error", "-show_streams", "-of", "json", mp4], text=True)
).get("streams", [])
v = next((s for s in streams if s.get("codec_type") == "video"), None)
a = next((s for s in streams if s.get("codec_type") == "audio"), None)
assert v and a, f"Missing video or audio stream in {mp4}"
assert v.get("color_space") == "bt709", f"color_space={v.get('color_space')}"
assert v.get("color_primaries") == "bt709", f"color_primaries={v.get('color_primaries')}"
assert v.get("color_transfer") == "bt709", f"color_transfer={v.get('color_transfer')}"
assert v.get("color_range") == "tv", f"color_range={v.get('color_range')}"
v_dur, a_dur = float(v.get("duration", 0.0)), float(a.get("duration", 0.0))
assert v_dur > 0.5 and a_dur > 0.5, f"Invalid durations video={v_dur} audio={a_dur}"
drift_ms = abs(v_dur - a_dur) * 1000.0
assert drift_ms <= 35.0, f"Container A/V duration delta {drift_ms:.2f} ms > 35.0 ms"
raw_gray = subprocess.check_output(
    ["ffmpeg", "-v", "error", "-ss", "1.0", "-i", mp4, "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "gray", "-"]
)
mean_luma = sum(raw_gray) / max(len(raw_gray), 1)
assert mean_luma > 8.0, f"Exported video frame too dark: {mean_luma:.2f}"
metrics = {
    "file": os.path.basename(mp4),
    "bytes": size_bytes,
    "color_space": v["color_space"],
    "color_primaries": v["color_primaries"],
    "color_transfer": v["color_transfer"],
    "color_range": v["color_range"],
    "av_drift_ms": round(drift_ms, 2),
    "mean_luma": round(mean_luma, 2),
}
with open(out_json, "w", encoding="utf-8") as fh:
    json.dump(metrics, fh, indent=2)
print(f"EXPORT_VERIFIED {metrics}")
PY
}


start_vd_session() {
  local geom="$1"
  local sf_before
  sf_before="$(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r' | tr '\n' ' ' || true)"
  scrcpy -s "$PHONE" --new-display="$geom" --no-audio --no-control --max-fps=60 >"$OUT_DIR/scrcpy_vd.log" 2>&1 &
  SCRCPY_PID=$!
  VD_ID=""
  SF_VD_ID=""
  for _ in $(seq 1 24); do
    sleep 0.5
    if ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
      log_assert "VD_START_FAIL scrcpy exited prematurely geom=$geom"
      return 1
    fi
    VD_ID="$(grep -oE '\(id=[0-9]+\)' "$OUT_DIR/scrcpy_vd.log" 2>/dev/null | head -n 1 | tr -dc '0-9' || true)"
    for sf in $(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r'); do
      case " $sf_before " in *" $sf "*) ;; *) SF_VD_ID="$sf"; break ;; esac
    done
    if [ -n "$VD_ID" ] && [ "$VD_ID" != "0" ] && [ -n "$SF_VD_ID" ]; then
      return 0
    fi
  done
  log_assert "VD_START_FAIL geom=$geom"
  return 1
}


reset_isolated_gate_state() {
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects shared_prefs 2>/dev/null || true" >/dev/null 2>&1 || true
  adb -s "$PHONE" shell "rm -f /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1 || true
}


ensure_playback_active() {
  local disp_id="${1:-0}"
  if [ "$disp_id" != "0" ]; then
    adb -s "$PHONE" shell am start -W --display "$disp_id" -n "$ACTIVITY" --ez kinetix_autoplay true >/dev/null
  else
    adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_autoplay true >/dev/null
  fi
  sleep 1
  if [ "$disp_id" = "0" ]; then
    local xml_path="/data/local/tmp/task011b_ui.xml" ui_xml="" action=""
    adb -s "$PHONE" shell uiautomator dump "$xml_path" >/dev/null 2>&1 || true
    ui_xml="$(adb -s "$PHONE" shell cat "$xml_path" 2>/dev/null | tr -d '\r' || true)"
    adb -s "$PHONE" shell rm -f "$xml_path" >/dev/null 2>&1 || true
    if [ -n "$ui_xml" ]; then
      action="$(python3 - "$ui_xml" << 'PY'
import re, sys
xml = sys.argv[1]
if 'content-desc="Pause"' in xml:
    print("ACTIVE")
    sys.exit(0)
m = re.search(r'content-desc="Play"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if not m:
    m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*content-desc="Play"', xml)
if m:
    x1, y1, x2, y2 = map(int, m.groups())
    print(f"TAP {(x1 + x2) // 2} {(y1 + y2) // 2}")
    sys.exit(0)
print("UNKNOWN")
PY
      )"
      case "$action" in
        ACTIVE) ;;
        TAP\ *)
          local tx ty
          read -r _ tx ty <<< "$action"
          adb -s "$PHONE" shell input -d 0 tap "$tx" "$ty" >/dev/null 2>&1 || true
          sleep 1
          ;;
        UNKNOWN)
          log_assert "AUTOPLAY_UI_FALLBACK_UNKNOWN disp=$disp_id"
          ;;
      esac
    fi
  fi
}


capture_vd_form_factor() {
  local name="$1" geom="$2" exp_w="$3" exp_h="$4" font_scale="${5:-1.0}"
  local crop_x0="${6:-}" crop_y0="${7:-}" crop_x1="${8:-}" crop_y1="${9:-}"
  if [ -z "$crop_x0" ]; then
    case "$name" in
      *landscape*) crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.46"; crop_y1="0.60" ;;
      *foldable*)  crop_x0="0.10"; crop_y0="0.22"; crop_x1="0.48"; crop_y1="0.42" ;;
      *)           crop_x0="0.30"; crop_y0="0.20"; crop_x1="0.70"; crop_y1="0.40" ;;
    esac
  fi
  reset_isolated_gate_state
  if [ "$font_scale" != "1.0" ]; then
    adb -s "$PHONE" shell settings put system font_scale "$font_scale"
    FONT_SCALE_DIRTY=1
  fi
  start_vd_session "$geom"
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W --display "$VD_ID" -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$HDR10_URI" -t "video/mp4" \
    --es kinetix_import_uri "$HDR10_URI" --es kinetix_import_mode replace --ez kinetix_autoplay false >/dev/null
  wait_for_latched_frames_retry "$name" 2 >/dev/null
  ensure_playback_active "$VD_ID"
  sleep 2
  local f0
  f0="$(wait_for_latched_frames_retry "$name" 2)"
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
        log_assert "VD_PREVIEW_LUMA_OK name=$name attempt=$cap_attempt/3 central_mean_luma=$preview_luma"
        cap_ok=1
        break
      fi
      log_assert "VD_PREVIEW_LUMA_RETRY name=$name attempt=$cap_attempt/3 central_mean_luma=${preview_luma:-unknown} (< 8.0)"
    fi
    if [ "$cap_attempt" -lt 3 ]; then
      sleep 1.5
    fi
  done
  if [ "$cap_ok" != "1" ]; then
    log_assert "VD_CAPTURE_FAIL failed after 3 attempts name=$name central_mean_luma=${preview_luma:-unknown}"
    return 1
  fi
  adb -s "$PHONE" logcat -c
  check_steady_playback_invariants "$name" 3 "$f0"
  stop_vd_session
  reset_font_scale_if_needed
}


# ---- Execute Burst Gates ----
generate_fixtures


# Gate 1A: Display 0 HDR10 SAF import (autoplay=false -> latched -> warm autoplay=true) + 10s steady playback
reset_isolated_gate_state
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$HDR10_URI" -t "video/mp4" \
  --es kinetix_import_uri "$HDR10_URI" --es kinetix_import_mode replace --ez kinetix_autoplay false >/dev/null
wait_for_latched_frames_retry "d0_hdr10" 2 >/dev/null
ensure_playback_active 0
sleep 2
F0_HDR10="$(wait_for_latched_frames 25)"
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/01_d0_portrait_hdr10.png"
verify_png "$SHOT_DIR/01_d0_portrait_hdr10.png" 1080 2340 8.0
adb -s "$PHONE" logcat -c
check_steady_playback_invariants "d0_portrait_hdr10_10s" 10 "$F0_HDR10"


# Gate 1B: HLG SAF import (autoplay=false -> latched -> warm autoplay=true) + steady playback
reset_isolated_gate_state
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$HLG_URI" -t "video/mp4" \
  --es kinetix_import_uri "$HLG_URI" --es kinetix_import_mode replace --ez kinetix_autoplay false >/dev/null
wait_for_latched_frames 25 >/dev/null
ensure_playback_active 0
sleep 2
F0_HLG="$(wait_for_latched_frames 25)"
adb -s "$PHONE" logcat -c
check_steady_playback_invariants "d0_hlg" 3 "$F0_HLG"


# Gate 1C: VFR SAF import -> .ptsidx creation -> warm seek (5.0s) on original VFR source -> proxy settle -> warm autoplay -> steady playback
reset_isolated_gate_state
adb -s "$PHONE" shell "rm -rf '/sdcard/Android/data/$PKG/files/proxies'" >/dev/null 2>&1 || true
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$VFR_URI" -t "video/mp4" \
  --es kinetix_import_uri "$VFR_URI" --es kinetix_import_mode replace --ez kinetix_autoplay false >/dev/null
wait_for_latched_frames 25 >/dev/null
PTSIDX_FOUND=""
for _ in $(seq 1 75); do
  PTSIDX_FOUND="$(adb -s "$PHONE" shell "find /sdcard/Android/data/$PKG/files/proxies -name '*.ptsidx' -size +0c 2>/dev/null | head -n 1" | tr -d '\r' || true)"
  [ -n "$PTSIDX_FOUND" ] && break
  sleep 0.2
done
test -n "$PTSIDX_FOUND" || { log_assert "PTSIDX_MISSING"; exit 1; }
log_assert "PTSIDX_VERIFIED path=$PTSIDX_FOUND"


# Execute 5.0s VFR seek without clearing KinetixProxy logs (avoids 250ms STATS_INTERVAL_NANOS throttle & preserves proxy status)
F_PRE_SEEK="$(wait_for_latched_frames 25)"
sleep 0.35
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 5000000 >/dev/null
SEEK_OK=""
for _ in $(seq 1 50); do
  F_NOW="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | grep 'latched=true' | tail -n 1 | sed -n 's/.*frames=\([0-9][0-9]*\).*/\1/p' | tr -d '\r' || true)"
  if [ -n "$F_NOW" ] && [ "$F_NOW" -gt "$F_PRE_SEEK" ]; then
    SEEK_OK="1"
    break
  fi
  sleep 0.2
done
test -n "$SEEK_OK" || { log_assert "VFR_SEEK_STALLED pre=$F_PRE_SEEK"; exit 1; }
VFR_SEEK_SRC="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:D 2>/dev/null | grep 'latched=true' | tail -n 1 | sed -n 's/.*source=\([^ ]*\).*/\1/p' | tr -d '\r' || true)"
log_assert "VFR_SEEK_SOURCE source=${VFR_SEEK_SRC:-unknown}"
if echo "${VFR_SEEK_SRC:-}" | grep -qE '^kinetix-import-.*\.mp4$'; then
  log_assert "VFR_SEEK_ORIGIN_CONFIRMED source=$VFR_SEEK_SRC"
elif adb -s "$PHONE" logcat -d -s KinetixProxy:V 2>/dev/null | grep -qi "proxy ready" && echo "${VFR_SEEK_SRC:-}" | grep -qE '\.mp4$'; then
  log_assert "VFR_SEEK_POST_PROXY_READY source=$VFR_SEEK_SRC"
else
  log_assert "VFR_SEEK_WRONG_SOURCE got=${VFR_SEEK_SRC:-empty}"
  exit 1
fi
adb -s "$PHONE" exec-out screencap -p > "$SHOT_DIR/01b_d0_vfr_seek5s.png"
verify_png "$SHOT_DIR/01b_d0_vfr_seek5s.png" 1080 2340 8.0


# Now wait (bounded 25s) for AllIntraProxyWorker / KinetixProxy to settle before KinetixRecomp == 0 window
PROXY_SETTLED=""
for _ in $(seq 1 25); do
  if adb -s "$PHONE" logcat -d -s KinetixProxy:V KinetixProxyWorker:V 2>/dev/null | grep -qiE "proxy ready|proxy failed|disabled|reuse cached proxy" \
     || [ -n "$(adb -s "$PHONE" shell "find /sdcard/Android/data/$PKG/files/proxies -name '*.mp4' -size +0c 2>/dev/null | head -n 1" | tr -d '\r' || true)" ]; then
    PROXY_SETTLED="1"
    break
  fi
  sleep 1
done
log_assert "PROXY_SETTLE settled=${PROXY_SETTLED:-timeout_25s}"
sleep 2


adb -s "$PHONE" logcat -c
ensure_playback_active 0
F0_VFR="$(wait_for_latched_frames 25)"
sleep 1
adb -s "$PHONE" logcat -c
check_steady_playback_invariants "d0_vfr" 3 "$F0_VFR"


# Gate 2: 4 Canonical Virtual Displays with active HDR10 clip
capture_vd_form_factor "02_vd_compact_font13" "320x568/160"   320  568  "1.3"
capture_vd_form_factor "03_vd_landscape"      "2340x1080/450" 2340 1080 "1.0"
capture_vd_form_factor "04_vd_foldable"       "1768x2208/420" 1768 2208 "1.0" "0.10" "0.22" "0.48" "0.42"
capture_vd_form_factor "05_vd_tablet"         "2560x1600/320" 2560 1600 "1.0"


# Gate 3: Real HDR10 -> SDR BT.709 export verification
reset_isolated_gate_state
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$HDR10_URI" -t "video/mp4" \
  --es kinetix_import_uri "$HDR10_URI" --es kinetix_import_mode replace --ez kinetix_autoplay false >/dev/null
wait_for_latched_frames_retry "d0_export" 2 >/dev/null
sleep 3


EXPORT_START_EPOCH="$(adb -s "$PHONE" shell date +%s | tr -d '\r')"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --el kinetix_export_in_us 0 --el kinetix_export_out_us 3000000 >/dev/null


EXPORT_OUT=""
for _ in $(seq 1 90); do
  EXPORT_LOG="$(adb -s "$PHONE" logcat -d -s KinetixExport:V 2>/dev/null | tr -d '\r' || true)"
  if printf '%s\n' "$EXPORT_LOG" | grep -qiE "export failed|cancelled"; then
    printf '%s\n' "$EXPORT_LOG" > "$OUT_DIR/logcat_export_fail.txt"
    log_assert "EXPORT_FAST_FAIL: KinetixExport reported failure/cancellation (see $OUT_DIR/logcat_export_fail.txt)"
    exit 1
  fi
  if printf '%s\n' "$EXPORT_LOG" | grep -qi "done"; then
    CANDIDATE="$(adb -s "$PHONE" shell "ls -1t $EXPORT_DIR/kinetix-export-*.mp4 2>/dev/null | head -n 1" | tr -d '\r' || true)"
    if [ -n "$CANDIDATE" ]; then
      MTIME="$(adb -s "$PHONE" shell "stat -c %Y '$CANDIDATE' 2>/dev/null || echo 0" | tr -d '\r')"
      SZ1="$(adb -s "$PHONE" shell "stat -c %s '$CANDIDATE' 2>/dev/null || echo 0" | tr -d '\r')"
      if [ "${MTIME:-0}" -ge "$EXPORT_START_EPOCH" ] && [ "${SZ1:-0}" -gt 4096 ]; then
        sleep 1
        SZ2="$(adb -s "$PHONE" shell "stat -c %s '$CANDIDATE' 2>/dev/null || echo 0" | tr -d '\r')"
        if [ "$SZ1" = "$SZ2" ]; then
          EXPORT_OUT="$CANDIDATE"
          break
        fi
      fi
    fi
  fi
  sleep 1
done
test -n "$EXPORT_OUT" || { log_assert "EXPORT_FAILED: no MP4 produced within 90s"; exit 1; }
EXPORTED_REMOTE_FILES+=("$EXPORT_OUT")
verify_exported_mp4 "$EXPORT_OUT"


check_thermal_guard "post_burst"
cleanup_gate_e || exit $?


# Exits non-zero with VISION_PENDING until VISION_REVIEW_JSON is populated for Pass 2
run_vision_gate
