#!/usr/bin/env bash
set -euo pipefail


MODE="full"
if [ "$#" -gt 0 ]; then
  case "$1" in
    --verify-vision)
      MODE="verify_vision"
      shift
      ;;
    *)
      echo "Usage: $0 [--verify-vision]" >&2
      exit 2
      ;;
  esac
fi
if [ "$#" -gt 0 ]; then
  echo "Usage: $0 [--verify-vision]" >&2
  exit 2
fi


REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT"


OUT_DIR="${OUT_DIR:-/tmp/kinetix-p0-int-burst}"
VISION_REVIEW_JSON="${VISION_REVIEW_JSON:-$OUT_DIR/VISION_REVIEW_JSON}"
mkdir -p "$OUT_DIR/shots" "$OUT_DIR/exports" "$OUT_DIR/metrics" "$OUT_DIR/a7_checks"


run_vision_gate() {
  echo "=== [Scenario D] Multimodal Vision Review Gate ==="
  python3 - "$VISION_REVIEW_JSON" "$OUT_DIR/shots" "$OUT_DIR/metrics/vision_summary.json" << 'PY'
import hashlib, json, os, sys


vpath, shots_dir, summary_out = sys.argv[1], sys.argv[2], sys.argv[3]
expected = [
    "p0int_01_display0_portrait.png",
    "p0int_02_display0_mask_deck.png",
    "p0int_02b_display0_mask_ellipse_invert.png",
    "p0int_03_display0_audio_mixer.png",
    "p0int_04_display0_stage3d_cubemap.png",
    "p0int_05_display0_export_sheet.png",
    "p0int_display0_preview.png",
    "p0int_ff_compact_13x_workspace.png",
    "p0int_ff_landscape_workspace.png",
    "p0int_ff_foldable_workspace.png",
    "p0int_ff_tablet_workspace.png",
    "p0int_ff_foldable_audio_mixer.png",
]
if not os.path.isfile(vpath):
    raise SystemExit(
        f"VISION_GATE_PENDING: missing {vpath} "
        f"(perform multimodal review over all {len(expected)} PNGs, then run: "
        f"bash scripts/burst_p0_int_sm_m366b.sh --verify-vision)"
    )


data = json.load(open(vpath, encoding="utf-8"))
if not isinstance(data, dict):
    raise SystemExit("VISION_GATE_FAIL: root JSON value must be an object")


def parse_count(val, name, required=True):
    if val is None:
        if required:
            raise SystemExit(f"VISION_GATE_FAIL: missing required severity field '{name}'")
        return 0
    if isinstance(val, bool):
        raise SystemExit(f"VISION_GATE_FAIL: '{name}' must not be a boolean ({val!r})")
    if isinstance(val, int):
        if val < 0:
            raise SystemExit(f"VISION_GATE_FAIL: '{name}' must be >= 0 (got {val})")
        return val
    if isinstance(val, list):
        return len(val)
    raise SystemExit(f"VISION_GATE_FAIL: '{name}' must be a non-negative int or list (got {type(val).__name__})")


raw_p0 = data["p0"] if "p0" in data else data.get("blockers")
raw_p1 = data["p1"] if "p1" in data else data.get("major")
raw_p2 = data["p2"] if "p2" in data else data.get("minor", 0)
p0 = parse_count(raw_p0, "p0/blockers", required=True)
p1 = parse_count(raw_p1, "p1/major", required=True)
p2 = parse_count(raw_p2, "p2/minor", required=False)


disk_pngs = sorted(f for f in os.listdir(shots_dir) if f.endswith(".png"))
if set(disk_pngs) != set(expected) or len(disk_pngs) != len(expected):
    missing_disk = sorted(set(expected) - set(disk_pngs))
    extra_disk = sorted(set(disk_pngs) - set(expected))
    raise SystemExit(
        f"VISION_GATE_FAIL: disk PNG set mismatch expected={len(expected)} actual={len(disk_pngs)} "
        f"missing_on_disk={missing_disk} extra_on_disk={extra_disk}"
    )


entries_by_file = {}
duplicates = []
if isinstance(data.get("files"), list):
    raw_entries = data["files"]
    if len(raw_entries) != len(expected):
        raise SystemExit(
            f"VISION_GATE_FAIL: 'files' length {len(raw_entries)} != expected {len(expected)}"
        )
    for item in raw_entries:
        if not isinstance(item, dict) or not isinstance(item.get("file"), str) or not item["file"].strip():
            raise SystemExit(f"VISION_GATE_FAIL: invalid entry in 'files': {item!r}")
        fn = os.path.basename(item["file"].strip())
        if fn in entries_by_file:
            duplicates.append(fn)
        entries_by_file[fn] = item
elif isinstance(data.get("screenshots"), dict):
    raw_entries = data["screenshots"]
    if len(raw_entries) != len(expected):
        raise SystemExit(
            f"VISION_GATE_FAIL: 'screenshots' length {len(raw_entries)} != expected {len(expected)}"
        )
    for fn_raw, item in raw_entries.items():
        if not isinstance(item, dict):
            raise SystemExit(f"VISION_GATE_FAIL: invalid entry in 'screenshots' for {fn_raw!r}")
        fn = os.path.basename(str(fn_raw).strip())
        if fn in entries_by_file:
            duplicates.append(fn)
        entries_by_file[fn] = item
else:
    raise SystemExit("VISION_GATE_FAIL: missing 'files' list (or 'screenshots' object) with per-file observation + sha256")


extra_entries = sorted(set(entries_by_file.keys()) - set(expected))
if duplicates or extra_entries:
    raise SystemExit(
        f"VISION_GATE_FAIL: duplicates={sorted(set(duplicates))} extra_entries={extra_entries}"
    )


missing, bad_obs, bad_hash = [], [], []
for fn in expected:
    entry = entries_by_file.get(fn)
    if not isinstance(entry, dict):
        missing.append(fn)
        continue
    if not isinstance(entry.get("observation"), str) or len(entry["observation"].strip()) < 20:
        bad_obs.append(fn)
    fp = os.path.join(shots_dir, fn)
    if not os.path.isfile(fp):
        bad_hash.append(f"{fn}(missing_on_disk)")
        continue
    disk_sha = hashlib.sha256(open(fp, "rb").read()).hexdigest().lower()
    if str(entry.get("sha256", "")).strip().lower() != disk_sha:
        bad_hash.append(f"{fn}(sha256_mismatch)")


if missing or bad_obs or bad_hash or p0 != 0 or p1 != 0:
    raise SystemExit(
        f"VISION_GATE_FAIL missing={missing} bad_obs={bad_obs} bad_hash={bad_hash} "
        f"p0={p0} p1={p1} p2={p2}"
    )


with open(summary_out, "w", encoding="utf-8") as fh:
    json.dump({"p0": p0, "p1": p1, "p2": p2, "files_verified": len(expected)}, fh, indent=2)
print(f"VISION_GATE_PASS reviewed={len(expected)} sha256_verified={len(expected)} p0={p0} p1={p1} p2={p2}")
PY
}


if [ "$MODE" = "verify_vision" ]; then
  run_vision_gate
  echo "PASS: burst_p0_int_sm_m366b.sh --verify-vision certified all 12 PNGs."
  exit 0
fi


# Re-entrant shared-device flock guard (900 s timeout)
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec flock -w 900 /tmp/sm_m366b_adb.lock "$0" "$@"
fi


# Clear stale screenshots at the start of Pass 1 only, after acquiring flock (never in --verify-vision Pass 2)
rm -f "$OUT_DIR/shots/"*.png


PRIMARY_SERIAL="${PRIMARY_SERIAL:-RZCY61Z8TPD}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PKG="com.kinetix3d.studio"
ACTIVITY="${PKG}/.MainActivity"
DEBUG_APK="${KINETIX_APK:-app/build/outputs/apk/debug/app-debug.apk}"
# TASK-022 SCR-01: public Movies dir (not app-private Android/data) so MediaStore
# indexes the fixtures and the SAF import path can receive a content:// URI.
MEDIA_DIR="/sdcard/Movies/Kinetix3D_p0int"


PHONE=""
SCRCPY_PID=""
VD_ID=""
SF_VD_ID=""
EXPECTED_W=0
EXPECTED_H=0
EXPORTED_MP4=""
EXPORTED_GIF=""
GATE_E_DONE=0


resolve_device() {
  if adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
    PHONE="$PRIMARY_SERIAL"
    return 0
  fi
  echo "INFO: USB $PRIMARY_SERIAL unavailable; attempting TCP/IP fallback $TCPIP_FALLBACK"
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  if adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1; then
    PHONE="$TCPIP_FALLBACK"
    return 0
  fi
  echo "FAIL: Neither USB ($PRIMARY_SERIAL) nor TCP/IP ($TCPIP_FALLBACK) SM-M366B reachable" >&2
  exit 1
}


# Phone-Lock Standing Rule (ERRORS.md Item 13): never lock/sleep device; KEYCODE_WAKEUP only if dark, refresh dumpsys window policy, fail fast if keyguard locked
check_device_awake_unlocked() {
  local phase="${1:-check}"
  local policy="" state=""
  policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null || true)"
  if printf '%s\n' "$policy" | grep -qE 'mAwake=false|screenState=SCREEN_STATE_OFF'; then
    echo "INFO: Screen dark at ${phase}; sending KEYCODE_WAKEUP only (never power-key lock or lock-screen swipe)"
    adb -s "$PHONE" shell input keyevent KEYCODE_WAKEUP
    sleep 1
    policy="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null || true)"
  fi
  state="$(python3 - "$phase" "$policy" << 'PY'
import re, sys


phase, policy = sys.argv[1], sys.argv[2]
if not policy.strip():
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): empty dumpsys window policy output")
if re.search(r"\bmAwake=false\b|\bscreenState=SCREEN_STATE_OFF\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): device screen is still dark after KEYCODE_WAKEUP")
if not re.search(r"\bmAwake=true\b|\bscreenState=SCREEN_STATE_ON\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): could not confirm awake/screen-on state in dumpsys window policy")


# Direct keyguard lock flags in dumpsys window policy
if re.search(r"\b(?:isStatusBarKeyguard|mShowingLockscreen|mDreamingLockscreen|mInputRestricted|isKeyguardLocked|keyguardShowing)=true\b", policy):
    raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): keyguard is locked; aborting immediately (never swipe lock screen or attempt password)")


# Scoped KeyguardServiceDelegate / KeyguardStateMonitor section check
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
            raise SystemExit(f"DEVICE_LOCK_FAIL({phase}): keyguard delegate reports showing=true; aborting immediately")


print(f"DEVICE_AWAKE_UNLOCKED_PASS({phase})")
PY
)"
  echo "$state"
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
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): missing Thermal Status in dumpsys thermalservice")
status = m_th.group(1).upper()
if status not in ("0", "1", "NONE", "LIGHT"):
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): thermal status {status} >= MODERATE")
m_bat = re.search(r"temperature:\s*(\d+)", bat)
if not m_bat:
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): missing battery temperature")
temp = int(m_bat.group(1))
if temp >= 420:
    raise SystemExit(f"THERMAL_GUARD_FAIL({phase}): battery temperature {temp} >= 420 (42.0C)")
print(f"THERMAL_GUARD_PASS({phase}): status={status} battery_temp={temp/10.0:.1f}C")
PY
}


# TASK-022 SCR-01: register a pushed fixture with MediaStore and resolve its
# content:// URI. content call scan_file is the Android 10+ replacement for the
# deprecated MEDIA_SCANNER_SCAN_FILE broadcast, which stays as a fallback. The
# video table query polls because the scan is asynchronous.
register_media_uri() {
  local path="$1" id="" uri=""
  adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_file --arg "$path" >/dev/null 2>&1 \
    || adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$path" >/dev/null 2>&1 \
    || true
  for _ in $(seq 1 15); do
    id="$(adb -s "$PHONE" shell content query --uri content://media/external/video/media --projection _id --where "_data='$path'" 2>/dev/null \
      | tr -d '\r' | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' | head -n 1)"
    if [ -n "$id" ]; then
      uri="content://media/external/video/media/$id"
      echo "$uri"
      return 0
    fi
    sleep 1
  done
  echo "FAIL: MediaStore did not resolve a content URI for $path" >&2
  return 1
}


cleanup_vd() {
  if [ -n "${SCRCPY_PID:-}" ] && kill -0 "$SCRCPY_PID" 2>/dev/null; then
    kill -TERM "$SCRCPY_PID" 2>/dev/null || true
    wait "$SCRCPY_PID" 2>/dev/null || true
  fi
  SCRCPY_PID=""
  VD_ID=""
  SF_VD_ID=""
}


cleanup_gate_e() {
  if [ "$GATE_E_DONE" -eq 1 ]; then
    return 0
  fi
  GATE_E_DONE=1
  local rc=0
  cleanup_vd
  if [ -n "${PHONE:-}" ]; then
    check_device_awake_unlocked "exit_cleanup" || rc=1
    adb -s "$PHONE" shell am force-stop "$PKG" || rc=1
    adb -s "$PHONE" shell "settings put system font_scale 1.0" || rc=1
    adb -s "$PHONE" shell "settings put global overlay_display_devices null" || rc=1
    adb -s "$PHONE" shell "settings put global window_animation_scale 1.0 && settings put global transition_animation_scale 1.0 && settings put global animator_duration_scale 1.0" || rc=1
    adb -s "$PHONE" shell "rm -rf '$MEDIA_DIR' /sdcard/kinetix_ui.xml" || rc=1
    # TASK-022 SCR-01: after removing the Movies fixtures, rescan the directory so
    # MediaStore purges the stale rows, and drop SAF-import copies left in app storage.
    adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_file --arg "$MEDIA_DIR" >/dev/null 2>&1 || true
    adb -s "$PHONE" shell "rm -f /sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" || rc=1
    adb -s "$PHONE" shell "pm path $PKG >/dev/null 2>&1 && run-as $PKG sh -c 'rm -f files/kinetix-import-*.mp4 cache/kinetix-import-*.mp4'" || rc=1
    if [ -n "${EXPORTED_MP4:-}" ]; then
      adb -s "$PHONE" shell "rm -f '$EXPORTED_MP4'" || rc=1
    fi
    if [ -n "${EXPORTED_GIF:-}" ]; then
      adb -s "$PHONE" shell "rm -f '$EXPORTED_GIF'" || rc=1
    fi
    # Clean synthetic test fixtures and exports (including pending rows) from video, downloads, and images MediaStore tables
    for uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      adb -s "$PHONE" shell "content delete --uri '${uri}?includePending=1' --where \"relative_path LIKE '%KinetixP0IntTest%' OR _display_name LIKE 'kinetix-export-%'\"" >/dev/null || rc=1
    done


    # Verify zero IS_PENDING=1 MediaStore rows across video/downloads/images using ?includePending=1
    local pending_total=0 pending_n=0 pending_out="" pending_err=0
    for uri in \
      "content://media/external/video/media" \
      "content://media/external/downloads" \
      "content://media/external/images/media"; do
      if pending_out="$(adb -s "$PHONE" shell "content query --uri '${uri}?includePending=1' --projection _id --where \"is_pending=1 AND (relative_path LIKE '%Kinetix3D%' OR relative_path LIKE '%KinetixP0IntTest%' OR _display_name LIKE 'kinetix-export-%')\"" 2>/dev/null)"; then
        pending_n="$(printf '%s\n' "$pending_out" | grep -c 'Row:' || true)"
        pending_total=$((pending_total + pending_n))
      else
        echo "GATE_E_FAIL: content query failed for ${uri}?includePending=1" >&2
        pending_err=1
        rc=1
      fi
    done
    if [ "$pending_err" -ne 0 ]; then
      pending_total=-1
    elif [ "$pending_total" -ne 0 ]; then
      echo "GATE_E_FAIL: found $pending_total IS_PENDING=1 MediaStore rows" >&2
      rc=1
    fi


    # Verify zero app-private cache/kinetix-export-* orphans (guarded so teardown never aborts before gate_e.log)
    local orphan_tmp=""
    if orphan_tmp="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'ls cache/kinetix-export-* cache/export_snapshot_*.kproj.bin 2>/dev/null | wc -l'" 2>/dev/null | tr -d '\r ')"; then
      if [ -z "$orphan_tmp" ] || ! [[ "$orphan_tmp" =~ ^[0-9]+$ ]]; then
        echo "GATE_E_FAIL: non-numeric app-private export cache orphan count: '$orphan_tmp'" >&2
        orphan_tmp="-1"
        rc=1
      elif [ "$orphan_tmp" -ne 0 ]; then
        echo "GATE_E_FAIL: found $orphan_tmp app-private export cache orphans" >&2
        rc=1
      fi
    else
      echo "GATE_E_FAIL: failed to query app-private export cache orphans" >&2
      orphan_tmp="-1"
      rc=1
    fi


    # Verify clean Gate E post-conditions (guarded adb reads, real pending/orphan counts, float-tolerant 1.0 scales)
    local fscale="" ovl="" w_sc="" t_sc="" a_sc=""
    fscale="$(adb -s "$PHONE" shell settings get system font_scale 2>/dev/null | tr -d '\r')" || { rc=1; fscale=""; }
    ovl="$(adb -s "$PHONE" shell settings get global overlay_display_devices 2>/dev/null | tr -d '\r')" || { rc=1; ovl="ERR"; }
    w_sc="$(adb -s "$PHONE" shell settings get global window_animation_scale 2>/dev/null | tr -d '\r')" || { rc=1; w_sc=""; }
    t_sc="$(adb -s "$PHONE" shell settings get global transition_animation_scale 2>/dev/null | tr -d '\r')" || { rc=1; t_sc=""; }
    a_sc="$(adb -s "$PHONE" shell settings get global animator_duration_scale 2>/dev/null | tr -d '\r')" || { rc=1; a_sc=""; }
    local leaked_scrcpy="0"
    leaked_scrcpy="$(pgrep -fc "scrcpy.*--new-display" 2>/dev/null || true)"
    leaked_scrcpy="${leaked_scrcpy:-0}"
    python3 - "$fscale" "$ovl" "$w_sc" "$t_sc" "$a_sc" "$pending_total" "$orphan_tmp" "$leaked_scrcpy" << 'PY' 2>&1 | tee "$OUT_DIR/gate_e.log" || rc=1
import sys
fs, ovl, ws, ts, as_, pend_raw, orph_raw, scrcpy_raw = sys.argv[1:9]


def parse_float(name, val):
    if not val.strip():
        raise SystemExit(f"GATE_E_FAIL: {name} is empty")
    try:
        return float(val)
    except ValueError as exc:
        raise SystemExit(f"GATE_E_FAIL: {name}={val!r} is not numeric") from exc


def parse_int(name, val):
    if not val.strip():
        raise SystemExit(f"GATE_E_FAIL: {name} is empty")
    try:
        return int(val)
    except ValueError as exc:
        raise SystemExit(f"GATE_E_FAIL: {name}={val!r} is not an integer") from exc


if abs(parse_float("font_scale", fs) - 1.0) > 1e-3:
    raise SystemExit(f"GATE_E_FAIL: font_scale={fs} != 1.0")
if ovl not in ("null", "", "None"):
    raise SystemExit(f"GATE_E_FAIL: overlay_display_devices={ovl!r} != null")
for name, val in (("window_animation_scale", ws), ("transition_animation_scale", ts), ("animator_duration_scale", as_)):
    if abs(parse_float(name, val) - 1.0) > 1e-3:
        raise SystemExit(f"GATE_E_FAIL: {name}={val} != 1.0")
pending_total = parse_int("pending_total", pend_raw)
orphan_tmp = parse_int("orphan_tmp", orph_raw)
if pending_total != 0:
    raise SystemExit(f"GATE_E_FAIL: pending_total={pending_total} != 0")
if orphan_tmp != 0:
    raise SystemExit(f"GATE_E_FAIL: orphan_tmp={orphan_tmp} != 0")
leaked_scrcpy = parse_int("leaked_scrcpy", scrcpy_raw)
if leaked_scrcpy != 0:
    raise SystemExit(f"GATE_E_FAIL: leaked scrcpy --new-display count={leaked_scrcpy} != 0")
print(
    f"GATE_E_PASS: settings restored cleanly "
    f"(font_scale=1.0, overlay=null, anim_scales=1.0, pending={pending_total}, orphans={orphan_tmp}, leaked_scrcpy={leaked_scrcpy})"
)
PY
  elif pgrep -f "scrcpy.*--new-display" >/dev/null 2>&1; then
    echo "GATE_E_FAIL: leaked scrcpy --new-display process detected" | tee -a "$OUT_DIR/gate_e.log" >&2
    rc=1
  fi
  return "$rc"
}


on_exit() {
  local exit_code=$?
  if ! cleanup_gate_e; then
    echo "GATE_E_ERROR: cleanup_gate_e reported failure during exit" >&2
    if [ "$exit_code" -eq 0 ]; then
      exit_code=1
    fi
  fi
  exit "$exit_code"
}
trap on_exit EXIT


validate_png() {
  local p="$1" ew="$2" eh="$3"
  python3 - "$p" "$ew" "$eh" << 'PY'
import struct, sys
p, ew, eh = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
d = open(p, "rb").read(24)
assert len(d) == 24 and d[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG magic: {p}"
w, h = struct.unpack(">II", d[16:24])
if ew > 0 and eh > 0:
    assert (w, h) == (ew, eh), f"PNG dim mismatch {p}: {w}x{h} != {ew}x{eh}"
else:
    assert w > 0 and h > 0, f"Invalid PNG dims {p}: {w}x{h}"
PY
}


get_display0_size() {
  adb -s "$PHONE" shell wm size | awk '/Physical size:/ {print $3; exit}' | tr -d '\r'
}


capture_display0_png() {
  local out="$1"
  local sz sw sh
  sz="$(get_display0_size)"
  sw="${sz%x*}"
  sh="${sz#*x}"
  # Adaptation (SM-M366B / Android 16): `screencap -d 0` rejects the logical
  # DisplayManager id ("Display Id '0' is not valid"); the SF id is a 64-bit
  # token and the default display is the built-in panel, so omit -d here.
  adb -s "$PHONE" exec-out screencap -p > "$out"
  validate_png "$out" "$sw" "$sh"
}


start_vd_session() {
  local geom="$1" label="$2"
  cleanup_vd
  EXPECTED_W="$(echo "$geom" | cut -dx -f1)"
  EXPECTED_H="$(echo "$geom" | cut -dx -f2 | cut -d/ -f1)"
  # Enforce even VD dimensions
  if [ $((EXPECTED_W % 2)) -ne 0 ] || [ $((EXPECTED_H % 2)) -ne 0 ]; then
    echo "FAIL: Non-even VD dimensions in $geom" >&2
    return 1
  fi
  local sf_before
  sf_before="$(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r' | tr '\n' ' ' || true)"
  # Never pass --no-window; use --new-display with --no-audio --no-control
  scrcpy -s "$PHONE" --new-display="$geom" --no-audio --no-control --max-fps=60 >"$OUT_DIR/scrcpy_${label}.log" 2>&1 &
  SCRCPY_PID=$!
  for _ in $(seq 1 24); do
    sleep 0.5
    VD_ID="$(grep -oE '\(id=[0-9]+\)' "$OUT_DIR/scrcpy_${label}.log" 2>/dev/null | head -n 1 | tr -dc '0-9' || true)"
    SF_VD_ID=""
    for sf in $(adb -s "$PHONE" shell dumpsys SurfaceFlinger --display-id 2>/dev/null | awk '/scrcpy/ {print $2}' | tr -d '\r'); do
      case " $sf_before " in *" $sf "*) ;; *) SF_VD_ID="$sf"; break ;; esac
    done
    if [ -n "$VD_ID" ] && [ "$VD_ID" != "0" ] && [ -n "$SF_VD_ID" ]; then
      return 0
    fi
  done
  echo "FAIL: Could not resolve VD_ID ($VD_ID) and 64-bit SF_VD_ID ($SF_VD_ID) for $geom" >&2
  return 1
}


capture_vd_png() {
  local out="$1"
  for _ in 1 2 3; do
    rm -f "$out"
    test -n "$SF_VD_ID"
    kill -0 "$SCRCPY_PID" 2>/dev/null
    adb -s "$PHONE" exec-out screencap -d "$SF_VD_ID" -p >"$out" 2>/dev/null || true
    if validate_png "$out" "$EXPECTED_W" "$EXPECTED_H" 2>/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "FAIL: Invalid VD screenshot at $out (expected ${EXPECTED_W}x${EXPECTED_H})" >&2
  return 1
}


# VD preview-readiness pixel check: the landscape VD capture latched a black
# preview surface (transform frame only; header/timeline rendered) at capture
# moment while earlier runs captured fine. Mean luma of the central preview
# band (x 30-70%, y 20-40% of frame, inside the preview viewport in every
# canonical VD geometry) < 8 is suspect-black (verified: latched landscape
# band = 4.84 vs 39-130 for held good compact/foldable/tablet captures).
# Retry the capture (dimension validation in capture_vd_png unchanged) after
# a 1.5 s settle, up to 3 attempts; fail-closed if still suspect-black.
vd_preview_mean_luma() {
  local p="$1"
  local tag="${2:-default}"
  local x0="0.30" y0="0.20" x1="0.70" y1="0.40"
  case "$tag" in
    *landscape*) x0="0.10"; y0="0.22"; x1="0.46"; y1="0.60" ;;
    *foldable*)  x0="0.10"; y0="0.22"; x1="0.48"; y1="0.42" ;;
  esac
  python3 - "$p" "$x0" "$y0" "$x1" "$y1" << 'PY'
import sys
from PIL import Image


img = Image.open(sys.argv[1]).convert("RGB")
w, h = img.size
fx0, fy0, fx1, fy1 = map(float, sys.argv[2:6])
crop = img.crop((int(w * fx0), int(h * fy0), int(w * fx1), int(h * fy1)))
px = list(crop.getdata())
mean_luma = sum(0.299 * r + 0.587 * g + 0.114 * b for r, g, b in px) / max(len(px), 1)
print(f"{mean_luma:.2f}")
PY
}


capture_vd_png_checked() {
  local out="$1" tag="${2:-default}" attempt mean_luma=""
  for attempt in 1 2 3; do
    capture_vd_png "$out" || return 1
    if ! mean_luma="$(vd_preview_mean_luma "$out" "$tag" 2>/dev/null)" || ! [[ "$mean_luma" =~ ^[0-9]+(\.[0-9]+)?$ ]]; then
      echo "FAIL: VD preview luma check could not measure $out (attempt=$attempt/3)" >&2
      return 1
    fi
    echo "INFO: VD preview check attempt=$attempt/3 tag=$tag mean_luma=$mean_luma file=$out"
    if awk -v v="$mean_luma" 'BEGIN{exit !(v >= 8.0)}'; then
      return 0
    fi
    echo "WARN: VD preview suspect-black (central band mean_luma=$mean_luma < 8) attempt=$attempt/3 file=$out" >&2
    if [ "$attempt" -lt 3 ]; then
      sleep 1.5
    fi
  done
  echo "FAIL: VD preview still suspect-black after 3 attempts (mean_luma=${mean_luma:-unknown} < 8, attempts=3, file=$out)" >&2
  return 1
}


# Deterministic VD readiness poller (A6): verify foreground Kinetix3D activity + render/viewport/sheet mount
wait_for_vd_ready() {
  local label="$1"
  local expect_sheet="${2:-}"
  local timeout_s="${3:-15}"
  local max_iters=$((timeout_s * 2))
  local fg_out="" log_out="" render_ok=0 sheet_ok=0
  for _ in $(seq 1 "$max_iters"); do
    if [ -n "${SCRCPY_PID:-}" ] && ! kill -0 "$SCRCPY_PID" 2>/dev/null; then
      echo "FAIL: scrcpy VD process exited early while waiting for $label readiness" >&2
      return 1
    fi
    fg_out="$(adb -s "$PHONE" shell "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'" 2>/dev/null | tr -d '\r' || true)"
    if printf '%s\n' "$fg_out" | grep -q "$PKG"; then
      log_out="$(adb -s "$PHONE" logcat -d -s KinetixRenderStats:V KinetixWorkflow:V 2>/dev/null || true)"
      render_ok=0
      if printf '%s\n' "$log_out" | grep -qE "KinetixRenderStats.*(frames=|frameMs=)"; then
        render_ok=1
      fi
      if [ "$render_ok" -eq 1 ]; then
        if [ -z "$expect_sheet" ]; then
          sleep 0.5
          return 0
        fi
        sheet_ok=0
        if printf '%s\n' "$log_out" | grep -qiE "event=${expect_sheet}_open|${expect_sheet}|AudioMixer"; then
          sheet_ok=1
        fi
        if [ "$sheet_ok" -eq 1 ]; then
          sleep 0.5
          return 0
        fi
      fi
    fi
    sleep 0.5
  done
  echo "FAIL: Timed out after ${timeout_s}s waiting for VD '$label' readiness (pkg=$PKG, sheet='${expect_sheet:-none}')" >&2
  return 1
}


# Exact text / content-desc node lookup with on-screen bounds verification and optional region filter ("any"|"bottom")
find_node_bounds() {
  local query="$1"
  local region="${2:-any}"
  local allow_substring="${3:-0}"
  local xml="$OUT_DIR/ui_dump.xml"
  local sz sw sh
  sz="$(get_display0_size)"
  sw="${sz%x*}"
  sh="${sz#*x}"
  local dump_ok=0
  for _ in 1 2 3; do
    if adb -s "$PHONE" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml" > "$xml" 2>/dev/null        && grep -q '<hierarchy' "$xml" 2>/dev/null; then
      dump_ok=1
      break
    fi
    sleep 0.5
  done
  if [ "$dump_ok" -ne 1 ]; then
    echo "FAIL: uiautomator dump failed after 3 attempts" >&2
    return 1
  fi
  python3 - "$xml" "$query" "$sw" "$sh" "$region" "$allow_substring" << 'PY'
import re, sys, xml.etree.ElementTree as ET
xml_path, query, sw, sh, region, allow_sub = sys.argv[1], sys.argv[2].lower(), int(sys.argv[3]), int(sys.argv[4]), sys.argv[5], sys.argv[6] == "1"
tree = ET.parse(xml_path)
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").strip().lower()
    desc = (node.attrib.get("content-desc") or "").strip().lower()
    matched = (query == txt or query == desc) or (allow_sub and (query in txt or query in desc))
    if not matched:
        continue
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
    if region == "bottom" and cy < int(sh * 0.80):
        continue
    # Require on-screen bounds (not clipped off-screen horizontally or vertically)
    if x1 >= 0 and x2 <= sw and y1 >= 0 and y2 <= sh and (x2 - x1) >= 24 and (y2 - y1) >= 24:
        print(f"{cx} {cy}")
        sys.exit(0)
sys.exit(1)
PY
}


tap_display0_ui() {
  local query="$1"
  local region="${2:-any}"
  local allow_substring="${3:-0}"
  local xy
  xy="$(find_node_bounds "$query" "$region" "$allow_substring")"
  test -n "$xy"
  # shellcheck disable=SC2086
  adb -s "$PHONE" shell input -d 0 tap $xy
}


# Deterministic V1 import-readiness poll (Scenario A).
# The kinetix_import_uri debug import is asynchronous (StudioDebugAutomationEffect
# -> MediaImportCoordinator.importMediaFile probe on Dispatchers.IO ->
# selectAssetForPreview V1 rebind) with no readiness handshake to the harness.
# A fixed sleep raced it on a busy/cold device: capture/tap landed while the
# timeline was still empty (Import Media card up, "Procedural" preview pill, no
# V1 clip), so the lane tap hit empty track area and no selected-clip action
# row mounted. The preview pill only publishes the imported fixture name
# ("v1_base ...") after the V1 rebind applyEdit has landed, so poll the a11y
# tree for it (plus the V1 track header) instead of sleeping a fixed duration.
# Assertions are unchanged: readiness must hold within the timeout or fail.
wait_for_v1_imported_display0() {
  local timeout_s="${1:-30}"
  local xml="$OUT_DIR/ui_dump.xml"
  local deadline=$(( $(date +%s) + timeout_s ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if adb -s "$PHONE" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml" > "$xml" 2>/dev/null && grep -q '<hierarchy' "$xml" 2>/dev/null; then
      if python3 - "$xml" << 'PY'
import sys, xml.etree.ElementTree as ET
try:
    tree = ET.parse(sys.argv[1])
except Exception:
    sys.exit(1)
has_v1_header = False
imported = False
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").strip()
    if txt == "V1":
        has_v1_header = True
    # Imported-source preview pill, e.g. "v1_base · 62 fps · PROXY"; the
    # empty-timeline demo pill reads "Procedural · 0 fps · LIVE".
    if "v1_base" in txt and "Procedural" not in txt:
        imported = True
sys.exit(0 if (has_v1_header and imported) else 1)
PY
      then
        return 0
      fi
    fi
    sleep 1
  done
  echo "FAIL: Timed out after ${timeout_s}s waiting for V1 import readiness (v1_base preview pill + V1 track header)" >&2
  return 1
}


# Select the first video clip in TimelinePanel by locating the "V1" track header and tapping inside the V1 clip lane.
# Timeline clips are Canvas-drawn (TimelineStaticTracksLayer) with no per-clip
# a11y node, so the lane row is derived from the V1 track-header node (header
# rows are trackHeight tall and share the clip lane's vertical center) and the
# tap retries across the lane, re-dumping between attempts, until the
# selected-clip action row mounts. The action-row assertion is unchanged.
select_first_v1_clip_display0() {
  local xml="$OUT_DIR/ui_dump.xml"
  local sz sw sh xy attempt
  if find_node_bounds "Delete" "any" "0" >/dev/null 2>&1 || find_node_bounds "Transform" "any" "0" >/dev/null 2>&1; then
    return 0
  fi
  # Clip must actually be imported before tapping the lane (see poll above);
  # tapping an empty lane only moves the playhead and mounts nothing.
  wait_for_v1_imported_display0 30 || return 1
  sz="$(get_display0_size)"
  sw="${sz%x*}"
  sh="${sz#*x}"
  xy=""
  for attempt in 1 2 3; do
    # Refresh UI dump via find_node_bounds("V1") then tap inside the V1 clip lane to the right of the track header
    find_node_bounds "V1" "any" "0" >/dev/null
    xy="$(python3 - "$xml" "$sw" "$sh" "$attempt" << 'PY'
import re, sys, xml.etree.ElementTree as ET
xml_path, sw, sh, attempt = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
tree = ET.parse(xml_path)
v1_box = None
lane_right = None
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").strip()
    if txt not in ("V1", "VIDEO"):
        continue
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    if txt == "V1" and v1_box is None:
        v1_box = (x1, y1, x2, y2)
    if txt == "VIDEO":
        lane_right = max(lane_right or 0, x2)
if v1_box is None:
    sys.exit(1)
x1, y1, x2, y2 = v1_box
cy = (y1 + y2) // 2
# Header column right edge: the VIDEO type label sits at its right edge;
# fall back to the V1 badge right edge when it is not dumped.
lane_start = lane_right if lane_right is not None else x2
if attempt == 1:
    cx = min(sw - 40, x2 + max(120, (sw - x2) // 3))
elif attempt == 2:
    cx = min(sw - 40, lane_start + max(120, (sw - lane_start) // 2))
else:
    cx = min(sw - 40, lane_start + max(120, (sw - lane_start) // 4))
if 0 < cx < sw and 0 < cy < sh:
    print(f"{cx} {cy}")
    sys.exit(0)
sys.exit(1)
PY
)"
    test -n "$xy"
    # shellcheck disable=SC2086
    adb -s "$PHONE" shell input -d 0 tap $xy
    sleep 1
    if find_node_bounds "Delete" "any" "0" >/dev/null 2>&1 || find_node_bounds "Transform" "any" "0" >/dev/null 2>&1; then
      return 0
    fi
    echo "INFO: V1 lane tap attempt $attempt ($xy) did not mount action row yet; re-dumping and retrying across the lane" >&2
  done
  echo "FAIL: Tapping V1 clip lane ($xy) did not mount TimelinePanel selected-clip action row" >&2
  return 1
}


# Horizontally scroll the portrait TimelinePanel selected-clip action-pill row until target pill has on-screen bounds, then tap
scroll_action_row_and_tap_display0() {
  local query="$1"
  local xy sz sw sh row_y x_start x_end
  if xy="$(find_node_bounds "$query" "any" "0" 2>/dev/null)" && [ -n "$xy" ]; then
    # shellcheck disable=SC2086
    adb -s "$PHONE" shell input -d 0 tap $xy
    return 0
  fi
  sz="$(get_display0_size)"
  sw="${sz%x*}"
  sh="${sz#*x}"
  # Locate the action-pill row vertical center using a leading pill ("Delete" or "Transform")
  xy="$(find_node_bounds "Delete" "any" "0" 2>/dev/null || find_node_bounds "Transform" "any" "0")"
  test -n "$xy"
  row_y="${xy#* }"
  x_start=$((sw * 85 / 100))
  x_end=$((sw * 18 / 100))
  for _ in 1 2 3; do
    adb -s "$PHONE" shell input -d 0 swipe "$x_start" "$row_y" "$x_end" "$row_y" 250
    sleep 0.5
    if xy="$(find_node_bounds "$query" "any" "0" 2>/dev/null)" && [ -n "$xy" ]; then
      # shellcheck disable=SC2086
      adb -s "$PHONE" shell input -d 0 tap $xy
      return 0
    fi
  done
  echo "FAIL: Could not bring '$query' on-screen in TimelinePanel action row" >&2
  return 1
}


# ---- Pre-flight: Device, Thermal Guard, Install, Clean Start & Synthetic Test Fixtures ----
resolve_device
check_thermal_guard "pre_burst"


test -f "$DEBUG_APK"
adb -s "$PHONE" install -r "$DEBUG_APK"
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell pm clear "$PKG"
adb -s "$PHONE" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
check_device_awake_unlocked "pre_burst"


# Generate synthetic V1 (16:9 1280x720 with 440Hz tone) and V2 (1:1 480x480 bright pattern) clips
V1_LOCAL="$OUT_DIR/v1_base.mp4"
V2_LOCAL="$OUT_DIR/v2_overlay.mp4"
ffmpeg -y -f lavfi -i testsrc2=size=1280x720:rate=30:duration=4 \
  -f lavfi -i sine=frequency=440:sample_rate=48000:duration=4 \
  -c:v libx264 -pix_fmt yuv420p -colorspace bt709 -color_primaries bt709 -color_trc bt709 -c:a aac -b:a 128k "$V1_LOCAL" >/dev/null 2>&1
ffmpeg -y -f lavfi -i smptebars=size=480x480:rate=30:duration=3 \
  -c:v libx264 -pix_fmt yuv420p -colorspace bt709 -color_primaries bt709 -color_trc bt709 -an "$V2_LOCAL" >/dev/null 2>&1
adb -s "$PHONE" shell "mkdir -p '$MEDIA_DIR'"
adb -s "$PHONE" push "$V1_LOCAL" "$MEDIA_DIR/v1_base.mp4" >/dev/null
adb -s "$PHONE" push "$V2_LOCAL" "$MEDIA_DIR/v2_overlay.mp4" >/dev/null
V1_IMPORT_URI="$(register_media_uri "$MEDIA_DIR/v1_base.mp4")"
V2_IMPORT_URI="$(register_media_uri "$MEDIA_DIR/v2_overlay.mp4")"


# ---- Scenario A: Display 0 Native Portrait (384x832 dp) + Timeline Mask (P0-B) + Audio (P0-D AUDIO_TAB=7) ----
echo "=== [Scenario A] Cross-Track Layout, Timeline Mask & Audio Mixer (Display 0 + 4 Canonical VDs) ==="
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
  --ez kinetix_autoload_test_fixture true >/dev/null
# Deterministic readiness instead of a fixed sleep: the async debug import must
# land (v1_base pill + V1 header) before capture/selection (see poll above).
wait_for_v1_imported_display0 30
capture_display0_png "$OUT_DIR/shots/p0int_01_display0_portrait.png"


# Select the V1 clip tile first so TimelinePanel mounts the selected-clip action-pill row
select_first_v1_clip_display0


# Horizontally scroll portrait TimelinePanel action-pill row if needed, verify on-screen bounds, and tap "Timeline Mask"
scroll_action_row_and_tap_display0 "Timeline Mask"
sleep 1
capture_display0_png "$OUT_DIR/shots/p0int_02_display0_mask_deck.png"


# Exact-match "Audio" pill inside StudioBottomDock (bottom region) so it never collides with "Audio Mixer" or "Extract Audio"
tap_display0_ui "Audio" "bottom" "0"
sleep 1
capture_display0_png "$OUT_DIR/shots/p0int_03_display0_audio_mixer.png"
adb -s "$PHONE" shell input -d 0 keyevent KEYCODE_BACK
sleep 1


# 4 Canonical Wave P0 Non-Native Form Factors via scrcpy --new-display (even dims, strict 64-bit SF_VD_ID)
# Launch cleanly WITHOUT audio_mixer so StudioTopBar, StudioBottomDock, TimelinePanel, and 8-tab StudioSidePanel are unoccluded.
for entry in \
  "compact_13x:320x568/160:1.3" \
  "landscape:2340x1080/450:1.0" \
  "foldable:1768x2208/420:1.0" \
  "tablet:2560x1600/320:1.0"; do
  tag="${entry%%:*}"
  rest="${entry#*:}"
  geom="${rest%%:*}"
  fscale="${rest#*:}"
  adb -s "$PHONE" shell "settings put system font_scale $fscale"
  start_vd_session "$geom" "$tag"
  # Always force-stop singleTop MainActivity before launching onto a new VD so it never reuses Display 0
  adb -s "$PHONE" shell am force-stop "$PKG"
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start --display "$VD_ID" -W -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
    --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" >/dev/null
  wait_for_vd_ready "$tag" "" 15
  capture_vd_png_checked "$OUT_DIR/shots/p0int_ff_${tag}_workspace.png" "$tag"
  if [ "$tag" = "foldable" ]; then
    adb -s "$PHONE" shell am force-stop "$PKG"
    adb -s "$PHONE" logcat -c
    adb -s "$PHONE" shell am start --display "$VD_ID" -W -n "$ACTIVITY" \
      --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
      --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
      --es kinetix_debug_fx "audio_mixer" >/dev/null
    wait_for_vd_ready "foldable_audio_mixer" "audio_mixer" 15
    capture_vd_png_checked "$OUT_DIR/shots/p0int_ff_foldable_audio_mixer.png" "foldable"
  fi
  cleanup_vd
  if [ "$fscale" != "1.0" ]; then
    adb -s "$PHONE" shell "settings put system font_scale 1.0"
  fi
done
adb -s "$PHONE" shell "settings put system font_scale 1.0"


# ---- Mid-Burst Thermal Guard ----
check_thermal_guard "mid_burst"


# ---- Scenario B: Cross-Track V2 Overlay (C2) + Committed Polygon Mask + "color" FX + Multi-Clip WYSIWYG Export (C3) ----
echo "=== [Scenario B] V2 Overlay + Committed Rect Mask + Color FX + Multi-Clip Export Parity (C2/C3) ==="
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" logcat -c
# Launch 1: import V1 at playhead 0.0s so V2 overlay is placed at [0.0s, 3.0s)
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
  --el kinetix_seek_us 0 >/dev/null
sleep 3
# Launch 2: attach V2 overlay at [0.0s, 3.0s) (overlapping the [0.0s, 2.0s) export window)
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V2_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V2_IMPORT_URI" --es kinetix_import_mode "overlay_v2" >/dev/null
sleep 2


# A1 (P0-B CRITICAL GPU Mask Closure): Ellipse + Invert On + non-zero Feather + moved Opacity on v2_overlay.mp4
scroll_action_row_and_tap_display0 "Timeline Mask"
sleep 1
tap_display0_ui "Ellipse" "any" "0"
sleep 0.6
tap_display0_ui "Invert" "any" "1"
sleep 0.6
# Fail-closed A1 slider adjustment: scroll MaskInspectorDeck if needed, swipe clamped track bounds, and assert Feather > 0.00 & Opacity < 100%
adjust_mask_slider_display0() {
  local label="$1"
  local direction="$2"
  local xml="$OUT_DIR/ui_dump.xml"
  local sz sw sh track_coords="" x_start x_end track_y parsed_val=""
  sz="$(get_display0_size)"
  sw="${sz%x*}"
  sh="${sz#*x}"


  for attempt in 1 2 3 4; do
    adb -s "$PHONE" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml" > "$xml" 2>/dev/null || true
    if grep -q '<hierarchy' "$xml" 2>/dev/null; then
      track_coords="$(python3 - "$xml" "$label" "$sw" "$sh" "$direction" << 'PY' || true
import re, sys, xml.etree.ElementTree as ET


xml_path, label, sw, sh, direction = sys.argv[1], sys.argv[2].lower(), int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
tree = ET.parse(xml_path)
nodes = []
for node in tree.iter("node"):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 <= x1 or y2 <= y1:
        continue
    nodes.append((node, x1, y1, x2, y2))


lbl_box = None
for node, x1, y1, x2, y2 in nodes:
    txt = (node.attrib.get("text") or "").strip().lower()
    desc = (node.attrib.get("content-desc") or "").strip().lower()
    if label in txt or label in desc:
        if x1 >= 0 and x2 <= sw and y1 >= 0 and y2 <= sh:
            lbl_box = (x1, y1, x2, y2)
            break


if lbl_box is None:
    sys.exit(1)


lx1, ly1, lx2, ly2 = lbl_box
lcy = (ly1 + ly2) // 2


# First prefer explicit Mask Feather/Opacity Slider content-desc semantics, then SeekBar/Slider/ProgressBar
explicit_desc = f"mask {label} slider"
best = None
for node, x1, y1, x2, y2 in nodes:
    desc = (node.attrib.get("content-desc") or "").strip().lower()
    w, h = x2 - x1, y2 - y1
    if desc == explicit_desc and w >= 120 and h >= 12:
        best = (0, x1, y1, x2, y2)
        break


if best is None:
    for node, x1, y1, x2, y2 in nodes:
        cls = (node.attrib.get("class") or "").lower()
        desc = (node.attrib.get("content-desc") or "").lower()
        w, h = x2 - x1, y2 - y1
        if w < 120 or h < 12:
            continue
        is_slider = any(k in cls for k in ("seekbar", "slider", "progressbar")) or (label in desc and w >= 160)
        if not is_slider:
            continue
        cy = (y1 + y2) // 2
        same_row = abs(cy - lcy) <= max(48, (ly2 - ly1))
        below_row = 0 <= (y1 - ly2) <= 160
        if same_row or below_row:
            dist = abs(cy - lcy)
            if best is None or dist < best[0]:
                best = (dist, x1, y1, x2, y2)


if best is not None:
    _, tx1, ty1, tx2, ty2 = best
    ty = (ty1 + ty2) // 2
else:
    # Column-stacked Compose slider track directly below label row (DPI-scaled offset for 44.dp track center)
    tx1 = max(24, lx1)
    tx2 = min(sw - 24, max(lx2 + 240, int(sw * 0.88)))
    ty = min(sh - 24, ly2 + max(64, int(sh * 0.03)))


def clamp(v, lo, hi):
    return max(lo, min(hi, int(v)))


tw = max(40, tx2 - tx1)
if direction == "up":
    sx = clamp(tx1 + int(tw * 0.15), 0, sw - 1)
    ex = clamp(tx1 + int(tw * 0.72), 0, sw - 1)
else:
    sx = clamp(tx1 + int(tw * 0.85), 0, sw - 1)
    ex = clamp(tx1 + int(tw * 0.40), 0, sw - 1)
ty = clamp(ty, 0, sh - 1)
print(f"{sx} {ex} {ty}")
PY
)"
      if [ -n "$track_coords" ]; then
        break
      fi
    fi
    if [ "$attempt" -lt 4 ]; then
      # Scroll MaskInspectorDeck vertically to bring off-screen slider into view
      adb -s "$PHONE" shell input -d 0 swipe "$((sw / 2))" "$((sh * 84 / 100))" "$((sw / 2))" "$((sh * 58 / 100))" 250 >/dev/null
      sleep 0.5
    fi
  done


  if [ -z "$track_coords" ]; then
    echo "FAIL: A1 could not locate '$label' slider in MaskInspectorDeck after scrolling" >&2
    return 1
  fi


  read -r x_start x_end track_y <<< "$track_coords"
  # Adaptation (SM-M366B / Material3 Slider): an off-thumb swipe does not move the
  # value on this device (verified on-device: swipe from 85% track left the value at
  # 100%, while a track tap and an on-thumb drag both moved it). Tap the target
  # position instead - deterministic and equivalent to a user drag's landing point.
  : "$x_start"
  adb -s "$PHONE" shell input -d 0 tap "$x_end" "$track_y" >/dev/null
  sleep 0.6


  # Re-dump UI XML (3-attempt retry) and fail-closed assert updated slider value
  local dump_ok=0
  for _d in 1 2 3; do
    adb -s "$PHONE" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml" > "$xml" 2>/dev/null || true
    if grep -q '<hierarchy' "$xml" 2>/dev/null; then
      dump_ok=1
      break
    fi
    sleep 0.5
  done
  [ "$dump_ok" -eq 1 ] || { echo "FAIL: A1 post-swipe UI dump failed for '$label'" >&2; return 1; }
  parsed_val="$(python3 - "$xml" "$label" << 'PY'
import re, sys, xml.etree.ElementTree as ET


xml_path, label = sys.argv[1], sys.argv[2].lower()
tree = ET.parse(xml_path)
nodes = []
for node in tree.iter("node"):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    txt = (node.attrib.get("text") or "").strip()
    desc = (node.attrib.get("content-desc") or "").strip()
    nodes.append((txt, desc, x1, y1, x2, y2))


slider_desc = f"mask {label} slider"
lbl_node = None
for item in nodes:
    if item[1].lower() == slider_desc:
        continue
    if label in item[0].lower():
        lbl_node = item
        break
if lbl_node is None:
    for item in nodes:
        if label in item[0].lower() or label in item[1].lower():
            lbl_node = item
            break


if lbl_node is None:
    raise SystemExit(f"A1_SLIDER_FAIL: '{label}' label missing on post-swipe UI dump")


def extract_num(s, is_opacity):
    if is_opacity:
        m_pct = re.search(r"([0-9]+(?:\.[0-9]+)?)\s*%", s)
        if m_pct:
            return float(m_pct.group(1))
    m_num = re.search(r"([0-9]+(?:\.[0-9]+)?)", s)
    if not m_num:
        return None
    v = float(m_num.group(1))
    if is_opacity and v <= 1.0:
        return v * 100.0
    return v


is_opacity = label == "opacity"
matched_slider_only = lbl_node[1].lower() == slider_desc
val = extract_num(lbl_node[0], is_opacity)
if val is None:
    val = extract_num(lbl_node[1], is_opacity)
if val is None:
    lcy = (lbl_node[3] + lbl_node[5]) // 2
    candidates = []
    for txt, desc, x1, y1, x2, y2 in nodes:
        if (txt, desc, x1, y1, x2, y2) == lbl_node:
            continue
        cy = (y1 + y2) // 2
        same_row = abs(cy - lcy) <= 48
        above_slider = matched_slider_only and 0 <= (lbl_node[3] - y2) <= 160
        if same_row or above_slider:
            v = extract_num(txt or desc, is_opacity)
            if v is not None:
                dist = abs(x1 - lbl_node[4]) if same_row else (lbl_node[3] - y2)
                candidates.append((dist, v))
    if candidates:
        candidates.sort(key=lambda t: t[0])
        val = candidates[0][1]


if val is None:
    raise SystemExit(f"A1_SLIDER_FAIL: could not parse numeric value for '{label}' from post-swipe UI XML")
if label == "feather":
    assert val > 0.0, f"A1_SLIDER_FAIL: Feather did not move above 0.00 (got {val:.3f})"
elif label == "opacity":
    assert 0.0 < val < 100.0, f"A1_SLIDER_FAIL: Opacity must move into (0%, 100%) (got {val:.1f}%)"
print(f"{val:.3f}")
PY
)"
  test -n "$parsed_val"
  echo "$parsed_val"
}


FEATHER_VAL="$(adjust_mask_slider_display0 "Feather" "up")"
OPACITY_PCT="$(adjust_mask_slider_display0 "Opacity" "down")"
capture_display0_png "$OUT_DIR/shots/p0int_02b_display0_mask_ellipse_invert.png"
adb -s "$PHONE" logcat -d -s KinetixWorkflow:V > "$OUT_DIR/mask_workflow.log"
python3 - "$OUT_DIR/shots/p0int_02b_display0_mask_ellipse_invert.png" "$OUT_DIR/mask_workflow.log" "$FEATHER_VAL" "$OPACITY_PCT" "$OUT_DIR/metrics/mask_pixel_check.json" << 'PY'
import json, re, sys
from PIL import Image


img = Image.open(sys.argv[1]).convert("RGB")
wf_log = open(sys.argv[2], encoding="utf-8", errors="replace").read()
feather_val = float(sys.argv[3])
opacity_pct = float(sys.argv[4])
out_json = sys.argv[5]
w, h = img.size


# Derive unmasked top-left video ROI from preview_viewport_rect in KinetixWorkflow logcat (percentage fallback only if absent)
rects = re.findall(r"preview_viewport_rect x=(\d+) y=(\d+) w=(\d+) h=(\d+)", wf_log)
roi_source = "fallback_pct"
x1, y1, x2, y2 = int(w * 0.05), int(h * 0.15), int(w * 0.18), int(h * 0.22)
if rects:
    rx, ry, rw, rh = map(int, rects[-1])
    vx1, vy1 = max(0, rx), max(0, ry)
    vx2, vy2 = min(w, rx + rw), min(h, ry + rh)
    vw, vh = vx2 - vx1, vy2 - vy1
    if vw >= 64 and vh >= 64:
        # Fit 16:9 video content inside preview_viewport_rect so top/bottom letterbox bars are excluded
        target_ar = 16.0 / 9.0
        if (vw / float(vh)) > target_ar:
            cw = int(vh * target_ar)
            ch = vh
            cx1 = vx1 + (vw - cw) // 2
            cy1 = vy1
        else:
            cw = vw
            ch = int(vw / target_ar)
            cx1 = vx1
            cy1 = vy1 + (vh - ch) // 2
        x1 = cx1 + int(cw * 0.04)
        y1 = cy1 + int(ch * 0.06)
        x2 = cx1 + int(cw * 0.22)
        y2 = cy1 + int(ch * 0.28)
        roi_source = "preview_viewport_rect_16x9"


crop = img.crop((x1, y1, x2, y2))
pixels = list(crop.getdata())
mean_r = sum(p[0] for p in pixels) / len(pixels)
mean_g = sum(p[1] for p in pixels) / len(pixels)
mean_b = sum(p[2] for p in pixels) / len(pixels)
mean_rgb = (mean_r + mean_g + mean_b) / 3.0
assert feather_val > 0.0, f"A1_MASK_FAIL: Feather={feather_val} <= 0.00"
assert 0.0 < opacity_pct < 100.0, f"A1_MASK_FAIL: Opacity={opacity_pct}% not in (0%, 100%)"
assert mean_rgb > 40.0, (
    f"A1_MASK_FAIL: Ellipse+Invert On blanked unmasked viewport region to black "
    f"(meanRGB={mean_rgb:.2f} <= 40.0, rgb=[{mean_r:.1f}, {mean_g:.1f}, {mean_b:.1f}], roi={[x1, y1, x2, y2]}, source={roi_source})"
)
with open(out_json, "w", encoding="utf-8") as fh:
    json.dump(
        {
            "mean_rgb": round(mean_rgb, 2),
            "rgb": [round(mean_r, 1), round(mean_g, 1), round(mean_b, 1)],
            "roi": [x1, y1, x2, y2],
            "roi_source": roi_source,
            "feather": round(feather_val, 3),
            "opacity_pct": round(opacity_pct, 1),
        },
        fh,
        indent=2,
    )
print(
    f"A1_MASK_PASS: unmasked viewport live video verified meanRGB={mean_rgb:.2f} (> 40.0) "
    f"roi_source={roi_source} feather={feather_val:.3f} opacity={opacity_pct:.1f}%"
)
PY


# Scroll MaskInspectorDeck back to the top preset chip row before committing Rect
for _scroll_up in 1 2 3; do
  if find_node_bounds "Rect" "any" "0" >/dev/null 2>&1; then
    break
  fi
  _sz="$(get_display0_size)"
  _sw="${_sz%x*}"
  _sh="${_sz#*x}"
  adb -s "$PHONE" shell input -d 0 swipe "$((_sw / 2))" "$((_sh * 60 / 100))" "$((_sw / 2))" "$((_sh * 86 / 100))" 220 >/dev/null
  sleep 0.5
done
# Commit a real PolygonShape via Rect preset, then tap "Done" to close MaskInspectorDeck
# (preventing passive dashed mask contour overlay from skewing preview vs exported MP4)
tap_display0_ui "Rect" "any" "0"
sleep 1
tap_display0_ui "Done" "any" "0"
sleep 1


# Launch 3: apply "color" FX after overlay_v2 + mask commit and seek to t = 1.0s (matching ffmpeg -ss 1.0)
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --es kinetix_debug_fx "color" \
  --el kinetix_seek_us 1000000 >/dev/null
sleep 2
capture_display0_png "$OUT_DIR/shots/p0int_display0_preview.png"
adb -s "$PHONE" logcat -d -s KinetixWorkflow:V > "$OUT_DIR/preview_workflow.log"


# Dispatch multi-clip MP4_H264 export directly via MainActivity extras (no redundant UI tap) and poll KinetixExport for "done"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --ez kinetix_open_export_sheet true \
  --es kinetix_export_format "MP4_H264" \
  --el kinetix_export_in_us 0 \
  --el kinetix_export_out_us 2000000 >/dev/null


EXPORT_DONE=0
for _ in $(seq 1 30); do
  sleep 1
  EXP_LOG="$(adb -s "$PHONE" logcat -d -s KinetixExport:V 2>/dev/null || true)"
  if printf '%s\n' "$EXP_LOG" | grep -qiE "failed|error"; then
    echo "FAIL: KinetixExport reported failure:" >&2
    printf '%s\n' "$EXP_LOG" >&2
    exit 1
  fi
  if printf '%s\n' "$EXP_LOG" | grep -qi "done"; then
    EXPORT_DONE=1
    break
  fi
done
test "$EXPORT_DONE" -eq 1 || { echo "FAIL: Timed out waiting for KinetixExport 'done' within 30s" >&2; exit 1; }


EXPORTED_MP4="$(adb -s "$PHONE" shell "ls -t /sdcard/Movies/Kinetix3D/kinetix-export-*.mp4 2>/dev/null | head -n 1" | tr -d '\r')"
test -n "$EXPORTED_MP4"
adb -s "$PHONE" pull "$EXPORTED_MP4" "$OUT_DIR/exports/p0int_export.mp4" >/dev/null


# Validate exported MP4 streams, duration, non-silent audio RMS, and preview<->export visual parity
ffprobe -v error -show_entries stream=codec_type,codec_name,width,height -show_entries format=duration \
  -of json "$OUT_DIR/exports/p0int_export.mp4" > "$OUT_DIR/exports/ffprobe.json"
ffmpeg -v info -i "$OUT_DIR/exports/p0int_export.mp4" -af volumedetect -f null - \
  >"$OUT_DIR/exports/volumedetect.log" 2>&1 || true
ffmpeg -y -v error -ss 1.0 -i "$OUT_DIR/exports/p0int_export.mp4" -frames:v 1 \
  "$OUT_DIR/exports/export_mid.png"
validate_png "$OUT_DIR/exports/export_mid.png" 0 0


python3 - \
  "$OUT_DIR/exports/ffprobe.json" \
  "$OUT_DIR/exports/volumedetect.log" \
  "$OUT_DIR/shots/p0int_display0_preview.png" \
  "$OUT_DIR/exports/export_mid.png" \
  "$OUT_DIR/preview_workflow.log" \
  "$OUT_DIR/metrics/export_parity.json" << 'PY'
import json, math, re, sys
from collections import Counter
from PIL import Image


info = json.load(open(sys.argv[1]))
vol_log = open(sys.argv[2], encoding="utf-8", errors="replace").read()
preview_img = Image.open(sys.argv[3]).convert("RGB")
export_img = Image.open(sys.argv[4]).convert("RGB")
wf_log = open(sys.argv[5], encoding="utf-8", errors="replace").read()


streams = info.get("streams", [])
v = [s for s in streams if s.get("codec_type") == "video"]
a = [s for s in streams if s.get("codec_type") == "audio"]
dur = float(info.get("format", {}).get("duration", 0.0))
assert v and v[0].get("codec_name") == "h264", f"EXPORT_FAIL: expected H.264 video stream: {v}"
assert v[0]["width"] > v[0]["height"], f"C2_FAIL: V2 overlay mutated V1 16:9 aspect ratio: {v}"
assert a and a[0].get("codec_name") == "aac", f"EXPORT_FAIL: missing AAC audio stream: {a}"
assert dur >= 1.5, f"EXPORT_FAIL: duration {dur}s too short"


m_mean = re.search(r"mean_volume:\s*(-?[0-9.]+)\s*dB", vol_log)
m_max = re.search(r"max_volume:\s*(-?[0-9.]+)\s*dB", vol_log)
assert m_mean and m_max, f"AUDIO_FAIL: volumedetect output missing mean/max volume:\n{vol_log}"
mean_db, max_db = float(m_mean.group(1)), float(m_max.group(1))
assert mean_db > -60.0 and max_db > -40.0, f"AUDIO_FAIL: silent exported audio mean={mean_db} dBFS max={max_db} dBFS"


# Crop preview screenshot to logged preview_viewport_rect (or safe upper viewport fallback)
rects = re.findall(r"preview_viewport_rect x=(\d+) y=(\d+) w=(\d+) h=(\d+)", wf_log)
pw, ph = preview_img.size
if rects:
    rx, ry, rw, rh = map(int, rects[-1])
    x1, y1 = max(0, rx), max(0, ry)
    x2, y2 = min(pw, rx + rw), min(ph, ry + rh)
    vw, vh = x2 - x1, y2 - y1
    if vw >= 64 and vh >= 64:
        target_ar = v[0]["width"] / float(v[0]["height"])
        if (vw / float(vh)) > target_ar:
            cw, ch = int(vh * target_ar), vh
            cx1, cy1 = x1 + (vw - cw) // 2, y1
        else:
            cw, ch = vw, int(vw / target_ar)
            cx1, cy1 = x1, y1 + (vh - ch) // 2
        preview_crop = preview_img.crop((cx1, cy1, cx1 + cw, cy1 + ch))
    else:
        preview_crop = preview_img.crop((0, int(ph * 0.12), pw, int(ph * 0.42)))
else:
    preview_crop = preview_img.crop((0, int(ph * 0.12), pw, int(ph * 0.42)))


def rgb_hist_32(img):
    im = img.resize((256, 256))
    h = im.histogram()  # 768 bins (256 R + 256 G + 256 B)
    out = []
    for c in range(3):
        base = c * 256
        for b in range(32):
            out.append(float(sum(h[base + b * 8 : base + (b + 1) * 8])))
    return out


def pearson(xs, ys):
    n = len(xs)
    mx, my = sum(xs) / n, sum(ys) / n
    num = sum((x - mx) * (y - my) for x, y in zip(xs, ys))
    den = math.sqrt(sum((x - mx) ** 2 for x in xs) * sum((y - my) ** 2 for y in ys))
    return num / den if den > 0 else 0.0


hist_corr = pearson(rgb_hist_32(preview_crop), rgb_hist_32(export_img))
# A4 MAD parity (DECISION-P0INT-CLOSURE): direct pixel parity replaces the
# strict histogram-correlation gate; hist_corr above is now informational
# only (device-measured MAD 4.6 with BT.709 fixture tags).
# Bidirectional dominant-pixel-fraction gate: operationalizes the decision
# intent (MAD<=8.0 AND dominant flat-color delta<=4) in a plurality- and
# split-invariant form. Single-mode/top-K exact-color matching is brittle:
# with competing flat bars of near-equal area, the plurality winner can
# flip between preview and export even when content matches (device-
# measured preview_dom=(106, 124, 128) vs export_dom=(224, 102, 0),
# delta=128, while MAD<=8 passed), and a dominant color present in the
# other image within +/-4 can be split across near variants at ranks
# 7/9/18/24 (9.30% combined mass) so no single exact color matches it.
# Instead measure mass, not mode identity: each side's top-1 exact color
# (pd/ed on the 256x256 downscales) must retain >=50% of its own
# within-+/-4 (max-channel-delta) neighborhood mass in the other image
# and >=1% absolute mass there. A plurality flip or a split into +/-3
# variants preserves that neighborhood mass; a genuine recolor of the
# dominant region collapses the cross fraction toward 0.
preview_resized = preview_crop.resize(export_img.size)
p_bytes = preview_resized.tobytes()
e_bytes = export_img.tobytes()
mad = sum(abs(a - b) for a, b in zip(p_bytes, e_bytes)) / float(len(p_bytes))
assert mad <= 8.0, f"PARITY_FAIL: preview<->export MAD {mad:.3f} > 8.0 (A4 MAD parity gate; device-measured 4.6)"
preview256 = preview_resized.resize((256, 256))
export256 = export_img.resize((256, 256))
preview_pixels = list(preview256.getdata())
export_pixels = list(export256.getdata())
pd = Counter(preview_pixels).most_common(1)[0][0]
ed = Counter(export_pixels).most_common(1)[0][0]


def max_channel_delta(c1, c2):
    return max(abs(int(a) - int(b)) for a, b in zip(c1, c2))


def fraction_within(pixels, color):
    return sum(1 for p in pixels if max_channel_delta(p, color) <= 4) / float(len(pixels))


p_own = fraction_within(preview_pixels, pd)
p_in_e = fraction_within(export_pixels, pd)
e_own = fraction_within(export_pixels, ed)
e_in_p = fraction_within(preview_pixels, ed)
p_ratio = p_in_e / p_own if p_own > 0 else 0.0
e_ratio = e_in_p / e_own if e_own > 0 else 0.0
assert p_in_e >= 0.5 * p_own and p_in_e >= 0.01 and e_in_p >= 0.5 * e_own and e_in_p >= 0.01, (
    f"PARITY_FAIL: preview<->export dominant-pixel-fraction gate failed "
    f"(A4 parity gate; preview_dom={pd} export_dom={ed} "
    f"p_own={p_own:.4f} p_in_e={p_in_e:.4f} p_ratio={p_ratio:.3f} "
    f"e_own={e_own:.4f} e_in_p={e_in_p:.4f} e_ratio={e_ratio:.3f}; "
    f"require p_in_e>=0.5*p_own and p_in_e>=0.01 and e_in_p>=0.5*e_own and e_in_p>=0.01)"
)
with open(sys.argv[6], "w", encoding="utf-8") as fh:
    json.dump(
        {
            "video_codec": v[0]["codec_name"],
            "width": v[0]["width"],
            "height": v[0]["height"],
            "audio_codec": a[0]["codec_name"],
            "duration_s": round(dur, 3),
            "mean_volume_db": round(mean_db, 2),
            "max_volume_db": round(max_db, 2),
            "hist_corr": round(hist_corr, 4),
            "mad": round(mad, 4),
            "preview_dom": list(pd),
            "export_dom": list(ed),
            "p_own": round(p_own, 4),
            "p_in_e": round(p_in_e, 4),
            "e_own": round(e_own, 4),
            "e_in_p": round(e_in_p, 4),
            "p_ratio": round(p_ratio, 4),
            "e_ratio": round(e_ratio, 4),
        },
        fh,
        indent=2,
    )
print(
    f"EXPORT_PARITY_PASS video={v[0]['width']}x{v[0]['height']} audio={a[0]['codec_name']} "
    f"dur={dur:.2f}s mean_db={mean_db:.1f} max_db={max_db:.1f} hist_corr={hist_corr:.4f} "
    f"mad={mad:.3f} preview_dom={pd} export_dom={ed} "
    f"p_own={p_own:.4f} p_in_e={p_in_e:.4f} p_ratio={p_ratio:.3f} "
    f"e_own={e_own:.4f} e_in_p={e_in_p:.4f} e_ratio={e_ratio:.3f}"
)
PY


# ---- Scenario B2 (A5 & A6): Gate 3 Stage3D + Particles3D WBOIT + 9-Arg Cubemap, Display 0 "4K" Chip & Warm-Process GIF PSS < 64 MB ----
echo "=== [Scenario B2] Stage3D + Cubemap Reflections, Display 0 4K Chip & Warm-Process GIF PSS ==="
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
  --ez kinetix_open_stage3d true >/dev/null
sleep 3
# kinetix_open_stage3d alone does NOT open the Stage3D panel (verified: fresh
# dump has 0 Stage3D matches; the plain editor is captured): the extra only
# upserts the Stage3D/Particles nodes and shows the preview overlay. Proven
# navigation: tap bottom-dock FX, tap the "3D Stage" FX-stack row to expand
# it, then scroll the FX sheet so the STAGE 3D header + Import .glb /
# Reset Camera / CAMERA cards are on-screen. Scroll swipes start on
# non-slider anchors (Particles 3D row / Field of View label / card headers):
# swipes starting on an inspector slider track are consumed by the slider
# (verified: an 84%->58% swipe on the Transparency Mode track changed its
# value instead of scrolling), so the mask-pattern swipe is only the fallback.
B2_FX_XY="$(find_node_bounds "FX" "bottom" "0" 2>/dev/null || true)"
test -n "$B2_FX_XY" || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=fx_dock (bottom-dock 'FX' not found on-screen)" >&2; exit 1; }
# shellcheck disable=SC2086
adb -s "$PHONE" shell input -d 0 tap $B2_FX_XY || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=fx_dock_tap (adb tap '$B2_FX_XY' failed)" >&2; exit 1; }
sleep 1
B2_ROW_XY="$(find_node_bounds "3D Stage" "any" "0" 2>/dev/null || true)"
test -n "$B2_ROW_XY" || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=fx_3d_stage_row ('3D Stage' row not found in FX sheet)" >&2; exit 1; }
# shellcheck disable=SC2086
adb -s "$PHONE" shell input -d 0 tap $B2_ROW_XY || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=fx_3d_stage_row_tap (adb tap '$B2_ROW_XY' failed)" >&2; exit 1; }
sleep 1
B2_SZ="$(get_display0_size)"
B2_SW="${B2_SZ%x*}"
B2_SH="${B2_SZ#*x}"
{ [ -n "$B2_SW" ] && [ -n "$B2_SH" ]; } || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=scroll_size (could not determine Display 0 size, got '$B2_SZ')" >&2; exit 1; }
B2_STAGE3D_READY=0
for B2_SCROLL in 1 2 3 4 5 6; do
  if find_node_bounds "STAGE 3D" "any" "0" >/dev/null 2>&1 \
    && find_node_bounds "Import .glb" "any" "0" >/dev/null 2>&1 \
    && find_node_bounds "Reset Camera" "any" "0" >/dev/null 2>&1 \
    && find_node_bounds "CAMERA" "any" "0" >/dev/null 2>&1; then
    B2_STAGE3D_READY=1
    break
  fi
  B2_ANCHOR=""
  B2_ANCHOR_XY=""
  for B2_ANCHOR_NAME in "Particles 3D" "Field of View" "STAGE 3D" "Import .glb"; do
    if B2_ANCHOR_XY="$(find_node_bounds "$B2_ANCHOR_NAME" "any" "0" 2>/dev/null || true)" && [ -n "$B2_ANCHOR_XY" ]; then
      B2_ANCHOR="$B2_ANCHOR_NAME"
      break
    fi
    B2_ANCHOR_XY=""
  done
  if [ -z "$B2_ANCHOR_XY" ]; then
    B2_ANCHOR="fallback_84pct"
    B2_ANCHOR_XY="$((B2_SW / 2)) $((B2_SH * 84 / 100))"
  fi
  B2_AX="${B2_ANCHOR_XY%% *}"
  B2_AY="${B2_ANCHOR_XY#* }"
  B2_SWIPE_END_Y=$((B2_AY - B2_SH * 26 / 100))
  if [ "$B2_SWIPE_END_Y" -lt 0 ]; then
    B2_SWIPE_END_Y=0
  fi
  echo "INFO: B2 Stage3D scroll attempt $B2_SCROLL/6 anchor='$B2_ANCHOR' xy=$B2_ANCHOR_XY" >&2
  adb -s "$PHONE" shell input -d 0 swipe "$B2_AX" "$B2_AY" "$B2_AX" "$B2_SWIPE_END_Y" 300 >/dev/null
  sleep 0.8
done
test "$B2_STAGE3D_READY" -eq 1 || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=scroll (STAGE 3D / Import .glb / Reset Camera / CAMERA not all on-screen after 6 scroll attempts)" >&2; exit 1; }
# Fresh-dump verification BEFORE capture: one new dump must contain the
# STAGE 3D core nodes with on-screen bounds (PBR LIGHT RIG / AUTO-IBL are
# further down the same panel and may be below the fold at this scroll
# position, so their presence is reported, not required).
B2_VERIFY_XML="$OUT_DIR/ui_dump.xml"
B2_DUMP_OK=0
for _b2_dump in 1 2 3; do
  if adb -s "$PHONE" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml" > "$B2_VERIFY_XML" 2>/dev/null \
    && grep -q '<hierarchy' "$B2_VERIFY_XML" 2>/dev/null; then
    B2_DUMP_OK=1
    break
  fi
  sleep 0.5
done
[ "$B2_DUMP_OK" -eq 1 ] || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=verify_dump (fresh uiautomator dump failed after 3 attempts)" >&2; exit 1; }
python3 - "$B2_VERIFY_XML" "$B2_SW" "$B2_SH" << 'PY' || { echo "FAIL: B2_STAGE3D_NAV_FAIL stage=verify (STAGE 3D core nodes not present/on-screen in fresh dump)" >&2; exit 1; }
import re, sys
import xml.etree.ElementTree as ET


xml_path, sw, sh = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
tree = ET.parse(xml_path)
present = {}
onscreen = {}
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").strip()
    desc = (node.attrib.get("content-desc") or "").strip()
    for name in ("STAGE 3D", "Import .glb", "Reset Camera", "CAMERA", "PBR LIGHT RIG", "AUTO-IBL"):
        if name in (txt, desc):
            present[name] = node.attrib.get("bounds", "")
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                if x1 >= 0 and x2 <= sw and y1 >= 0 and y2 <= sh and (x2 - x1) >= 24 and (y2 - y1) >= 24:
                    onscreen[name] = node.attrib.get("bounds", "")

core = ("STAGE 3D", "Import .glb", "Reset Camera", "CAMERA")
missing = [n for n in core if n not in onscreen]
assert not missing, f"B2_STAGE3D_VERIFY_FAIL missing_on_screen={missing} present={sorted(present)}"
extra = {n: present[n] for n in ("PBR LIGHT RIG", "AUTO-IBL") if n in present}
print(f"B2_STAGE3D_VERIFY_PASS core_on_screen={ {n: onscreen[n] for n in core} } pbr_present={extra}")
PY
capture_display0_png "$OUT_DIR/shots/p0int_04_display0_stage3d_cubemap.png"
adb -s "$PHONE" logcat -d -s Filament:W KinetixDagExecutor:W KinetixTestPattern:W KinetixRenderThread:W KinetixFboPool:W KinetixEglCore:W KinetixFullscreenQuad:W KinetixQuadEs3:W AndroidRuntime:E > "$OUT_DIR/stage3d_logcat.txt"


# Open Display 0 Export sheet and verify "4K" chip is fully on-screen (unclipped)
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --ez kinetix_open_export_sheet true >/dev/null
sleep 2
find_node_bounds "4K" "any" "0" >/dev/null || { echo "FAIL: A6 Export sheet '4K' chip missing or clipped off-screen on Display 0" >&2; exit 1; }
capture_display0_png "$OUT_DIR/shots/p0int_05_display0_export_sheet.png"


# Reset Stage3D graph before GIF export so offscreen Filament 3D does not contaminate the < 64 MB GIF PSS delta
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --es kinetix_debug_fx "clean" \
  --el kinetix_seek_us 0 >/dev/null
sleep 2


# Warm-process streaming GIF export PSS delta (< 64 MB): the first export warms
# the process-scoped offscreen reader (EGL context + kernels + FBO pool); the
# asserted delta is measured on a second warm re-export in the same process,
# exactly as certified for P0-D. A single GIF export takes ~55 s on SM-M366B,
# so each poll allows 180 s.
gif_pss_kb() {
  adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ {print $3; exit}' | tr -d '\r'
}
run_gif_export_and_wait() {
  local label="$1" timeout_s="$2"
  adb -s "$PHONE" logcat -c
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
    --ez kinetix_open_export_sheet true \
    --es kinetix_export_format "GIF" \
    --el kinetix_export_in_us 0 \
    --el kinetix_export_out_us 1500000 >/dev/null
  local i cur log_line
  for i in $(seq 1 "$timeout_s"); do
    sleep 1
    cur="$(gif_pss_kb || true)"
    if [[ "$cur" =~ ^[0-9]+$ ]] && [ "$cur" -gt "${GIF_PSS_PEAK_KB:-0}" ]; then
      GIF_PSS_PEAK_KB="$cur"
    fi
    log_line="$(adb -s "$PHONE" logcat -d -s KinetixExport:V 2>/dev/null || true)"
    if printf '%s\n' "$log_line" | grep -qiE "failed|error"; then
      echo "FAIL: $label GIF KinetixExport reported failure:" >&2
      printf '%s\n' "$log_line" >&2
      exit 1
    fi
    if printf '%s\n' "$log_line" | grep -qi "done"; then
      echo "$label GIF done after ${i}s"
      return 0
    fi
  done
  echo "FAIL: Timed out waiting for $label GIF KinetixExport 'done' within ${timeout_s}s" >&2
  exit 1
}

GIF_COLD_BEFORE_KB="$(gif_pss_kb)"
if ! [[ "$GIF_COLD_BEFORE_KB" =~ ^[0-9]+$ ]] || [ "$GIF_COLD_BEFORE_KB" -le 0 ]; then
  echo "FAIL: A5_GIF_PSS_FAIL invalid cold baseline TOTAL PSS='$GIF_COLD_BEFORE_KB'" >&2
  exit 1
fi
GIF_PSS_PEAK_KB="$GIF_COLD_BEFORE_KB"
run_gif_export_and_wait "warmup" 180
GIF_COLD_PEAK_KB="$GIF_PSS_PEAK_KB"
WARMUP_GIF="$(adb -s "$PHONE" shell "ls -t /sdcard/Pictures/Kinetix3D/kinetix-export-*.gif /sdcard/Movies/Kinetix3D/kinetix-export-*.gif /sdcard/Download/kinetix-export-*.gif 2>/dev/null | head -n 1" | tr -d '\r')"
test -n "$WARMUP_GIF"
adb -s "$PHONE" pull "$WARMUP_GIF" "$OUT_DIR/exports/p0int_export_warmup.gif" >/dev/null
adb -s "$PHONE" shell "rm -f '$WARMUP_GIF'" || true
sleep 2

GIF_PSS_BEFORE_KB="$(gif_pss_kb)"
if ! [[ "$GIF_PSS_BEFORE_KB" =~ ^[0-9]+$ ]] || [ "$GIF_PSS_BEFORE_KB" -le 0 ]; then
  echo "FAIL: A5_GIF_PSS_FAIL invalid warm baseline TOTAL PSS='$GIF_PSS_BEFORE_KB'" >&2
  exit 1
fi
GIF_PSS_PEAK_KB="$GIF_PSS_BEFORE_KB"
run_gif_export_and_wait "warm" 180
EXPORTED_GIF="$(adb -s "$PHONE" shell "ls -t /sdcard/Pictures/Kinetix3D/kinetix-export-*.gif /sdcard/Movies/Kinetix3D/kinetix-export-*.gif /sdcard/Download/kinetix-export-*.gif 2>/dev/null | head -n 1" | tr -d '\r')"
test -n "$EXPORTED_GIF"
adb -s "$PHONE" pull "$EXPORTED_GIF" "$OUT_DIR/exports/p0int_export.gif" >/dev/null
adb -s "$PHONE" shell "rm -f '$EXPORTED_GIF'" || true


python3 - \
  "$OUT_DIR/shots/p0int_04_display0_stage3d_cubemap.png" \
  "$OUT_DIR/stage3d_logcat.txt" \
  "$OUT_DIR/exports/p0int_export.gif" \
  "${GIF_PSS_BEFORE_KB:-0}" \
  "${GIF_PSS_PEAK_KB:-0}" \
  "${GIF_COLD_BEFORE_KB:-0}" \
  "${GIF_COLD_PEAK_KB:-0}" \
  "$OUT_DIR/metrics/gate3_metrics.json" << 'PY'
import json, re, sys
from PIL import Image


stage_png, stage_log_p, gif_p, pss_b_kb, pss_p_kb, cold_b_kb, cold_p_kb, out_json = (
    sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5]),
    int(sys.argv[6]), int(sys.argv[7]), sys.argv[8],
)
stage_log = open(stage_log_p, encoding="utf-8", errors="replace").read()
bad_err = re.findall(r"(?:NoSuchMethodError|IllegalArgumentException|FATAL EXCEPTION|GL_INVALID|EGL_BAD|gl_error|optional kernel init failed|FBO incomplete|shader compile failed|program link failed|EGL initialize failed|DAG executor initialization failed)", stage_log, re.IGNORECASE)
assert not bad_err, f"A5_STAGE3D_FAIL: Filament/JNI/GL errors in Stage3D cubemap logcat: {bad_err[:5]}"


img = Image.open(stage_png).convert("RGB")
w, h = img.size
crop = img.crop((int(w * 0.10), int(h * 0.14), int(w * 0.90), int(h * 0.42)))
px = list(crop.getdata())
mean_luma = sum(0.299 * r + 0.587 * g + 0.114 * b for r, g, b in px) / len(px)
assert mean_luma > 15.0, f"A5_STAGE3D_FAIL: Stage3D preview viewport appears blank (mean_luma={mean_luma:.2f} <= 15.0)"


gif_hdr = open(gif_p, "rb").read(6)
assert gif_hdr == b"GIF89a", f"A5_GIF_FAIL: invalid GIF header {gif_hdr!r}"
assert pss_b_kb > 0 and pss_p_kb > 0, f"A5_GIF_PSS_FAIL: invalid PSS readings before={pss_b_kb} KB peak={pss_p_kb} KB"
gif_delta_mb = max(0.0, (pss_p_kb - pss_b_kb) / 1024.0)
cold_delta_mb = max(0.0, (cold_p_kb - cold_b_kb) / 1024.0)
assert gif_delta_mb < 64.0, f"A5_GIF_PSS_FAIL: warm-process GIF PSS delta {gif_delta_mb:.1f} MB >= 64.0 MB (cold first-export delta {cold_delta_mb:.1f} MB is warm-up only)"


with open(out_json, "w", encoding="utf-8") as fh:
    json.dump(
        {
            "stage3d_mean_luma": round(mean_luma, 2),
            "stage3d_errors": 0,
            "export_4k_chip_visible": True,
            "gif_pss_before_mb": round(pss_b_kb / 1024.0, 1),
            "gif_pss_peak_mb": round(pss_p_kb / 1024.0, 1),
            "gif_pss_delta_mb": round(gif_delta_mb, 1),
            "gif_pss_cold_before_mb": round(cold_b_kb / 1024.0, 1),
            "gif_pss_cold_peak_mb": round(cold_p_kb / 1024.0, 1),
            "gif_pss_cold_delta_mb": round(cold_delta_mb, 1),
        },
        fh,
        indent=2,
    )
print(f"GATE3_CLOSURE_PASS stage3d_luma={mean_luma:.1f} 4k_chip=OK gif_pss_delta={gif_delta_mb:.1f}MB (< 64 MB)")
PY


# ---- Scenario B3 (A7): P0-C Text2D Post-Dismissal Persistence (A7.1) & Portrait QR Share Row Inset (A7.2) ----
echo "=== [Scenario B3] P0-C A7 Closures: Text2D Post-Dismissal Persistence & Portrait QR Share Row ==="
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
  --el kinetix_seek_us 0 >/dev/null
sleep 3
capture_display0_png "$OUT_DIR/a7_checks/a7_clean_preview.png"
adb -s "$PHONE" logcat -d -s KinetixWorkflow:V > "$OUT_DIR/a7_checks/a7_clean_workflow.log"


# A7.1: Add Text2D clip via bottom dock "Add" -> "Add Text", author a large title,
# dismiss the Text inspector sheet, verify non-zero preview MAD after dismissal.
tap_display0_ui "Add" "bottom" "0"
sleep 0.8
tap_display0_ui "Add Text" "any" "1"
sleep 1.5
# Mount the Text inspector (FX side panel) so there is a sheet to dismiss;
# without it BACK exits the activity and the MAD comparison is meaningless.
tap_display0_ui "FX" "bottom" "0"
sleep 1.0
# Author a large title so the persistence MAD is meaningful (a default 64 sp title
# measures only ~2.3). Material3 slider thumbs ignore off-thumb swipes on this
# device, so tap the Font Size track's right end (verified on-device).
if find_node_bounds "Font Size" "any" "0" >/dev/null 2>&1; then
  FONT_TAP="$(python3 - "$OUT_DIR/ui_dump.xml" "$(get_display0_size | cut -dx -f1)" << 'PY'
import re, sys, xml.etree.ElementTree as ET

tree = ET.parse(sys.argv[1])
sw = int(sys.argv[2])
for node in tree.iter("node"):
    if (node.attrib.get("text") or "").strip() == "Font Size":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if m:
            _, _, _, y2 = map(int, m.groups())
            print(sw - 70, y2 + 90)
            break
PY
)"
  if [ -n "$FONT_TAP" ]; then
    # shellcheck disable=SC2086
    adb -s "$PHONE" shell input -d 0 tap $FONT_TAP
    sleep 0.8
  fi
fi
# Dismiss Text inspector sheet (tap Done/Close if mounted, otherwise KEYCODE_BACK) and verify overlay persists on main preview
if find_node_bounds "Done" "any" "0" >/dev/null 2>&1; then
  tap_display0_ui "Done" "any" "0"
elif find_node_bounds "Close" "any" "0" >/dev/null 2>&1; then
  tap_display0_ui "Close" "any" "0"
else
  adb -s "$PHONE" shell input -d 0 keyevent KEYCODE_BACK
fi
sleep 1.2
# A BACK that leaves the app would make the MAD comparison meaningless; fail hard instead.
A7_FG_AFTER="$(adb -s "$PHONE" shell "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'" 2>/dev/null | tr -d '\r' || true)"
printf '%s\n' "$A7_FG_AFTER" | grep -q "$PKG" || { echo "FAIL: A7.1 dismissal sent $PKG to background; preview MAD would be meaningless" >&2; exit 1; }
capture_display0_png "$OUT_DIR/a7_checks/a7_text_post_dismiss.png"
adb -s "$PHONE" logcat -d -s KinetixWorkflow:V > "$OUT_DIR/a7_checks/a7_text_workflow.log"


# A7.2: Open Preset Manager in portrait (no landscape rotation), assert "Share / Import Card" clears gesture-nav bar, and tap it directly
# StudioTopBar is a bounded, non-scrolling Row tiered by width: the
# "Presets" icon is only composed at >=840dp (fullTier, showPresets). At
# burst portrait width (~384dp) it exists only as a "Presets" text item in
# the "More actions" (MoreVert) overflow DropdownMenu, so open that menu
# and tap the item. There is NO Presets entry inside the FX sheet.
# Anchor on the "Untitled" project pill to confirm the top bar is present
# (wordmark is hidden below 600dp) before seeking the overflow button.
A7_ANCHOR_XY="$(find_node_bounds "Untitled" "any" "1" 2>/dev/null || true)"
test -n "$A7_ANCHOR_XY" || { echo "FAIL: A7.2 cannot locate visible top-bar anchor ('Untitled' project pill)" >&2; exit 1; }
A7_TOP_Y="${A7_ANCHOR_XY#* }"
A7_OVERFLOW_XY="$(find_node_bounds "More actions" "any" "0" 2>/dev/null || true)"
test -n "$A7_OVERFLOW_XY" || { echo "FAIL: A7.2 'More actions' overflow button not found in top bar (anchor y=$A7_TOP_Y)" >&2; exit 1; }
# shellcheck disable=SC2086
adb -s "$PHONE" shell input -d 0 tap $A7_OVERFLOW_XY || { echo "FAIL: A7.2 'More actions' overflow tap (adb input) failed" >&2; exit 1; }
sleep 1.0
# Overflow-menu "Presets" centre-tap (mirror burst_task_011a §4 pattern from
# 4697efa): the menu item's text node is ~45px tall on SM-M366B inside its
# ~135px clickable parent row (§4's global finder rejects such nodes at its
# 48px minimum; here a one-shot global-finder lookup intermittently misses
# the item as bounds vary with font scale/menu state and a single dump can
# land mid-animation, which failed B3 at 963cbce). Locate the exact
# "Presets" node with local sane bounds (fully on-screen, w>=24px, h>=20px;
# global finder untouched), polling across dumps,
# tap its centre (inside the clickable parent), and verify the Preset
# Manager opened ("Share / Import Card" node appears) before the existing
# Share-row assert/tap below. One retry re-opens the overflow, mirroring §4.
A7_SZ="$(get_display0_size)"
A7_SW="${A7_SZ%x*}"
A7_SH="${A7_SZ#*x}"
{ [ -n "$A7_SW" ] && [ -n "$A7_SH" ]; } || { echo "FAIL: A7.2 could not determine Display 0 size for Presets centre-tap (got '$A7_SZ')" >&2; exit 1; }
A7_PRESETS_TAPPED=0
for A7_PRESETS_ATTEMPT in 1 2; do
  if python3 - "$PHONE" "$OUT_DIR/ui_dump.xml" "$A7_SW" "$A7_SH" "$A7_PRESETS_ATTEMPT" << 'PY'
import re, subprocess, sys, time
import xml.etree.ElementTree as ET


phone, out_xml, sw, sh, attempt_s = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
stage = f"presets_entry_attempt{attempt_s}"


def fail(s, detail):
    print(f"FAIL: A7.2 center-tap stage={s}: {detail}", file=sys.stderr)
    raise SystemExit(1)


def dump_nodes(s):
    for _ in range(3):
        r = subprocess.run(
            ["adb", "-s", phone, "shell",
             "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1 && cat /sdcard/kinetix_ui.xml"],
            capture_output=True, text=True,
        )
        if "<hierarchy" in r.stdout:
            open(out_xml, "w", encoding="utf-8").write(r.stdout)
            return list(ET.fromstring(r.stdout).iter("node"))
        time.sleep(0.5)
    fail(s, "uiautomator dump failed after 3 attempts")


def parse_bounds(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not m:
        return None
    return tuple(map(int, m.groups()))


def exact_candidates(nodes, value):
    # Local sane-bounds bypass (see shell comment): fully on-screen exact
    # text/content-desc match, w>=24px (same as global finder), h>=20px,
    # polled across dumps instead of a one-shot global-finder lookup.
    candidates = []
    seen = []
    for node in nodes:
        if (node.attrib.get("text") or "").strip() != value and (node.attrib.get("content-desc") or "").strip() != value:
            continue
        b = parse_bounds(node)
        if b is None:
            continue
        x1, y1, x2, y2 = b
        seen.append(node.attrib.get("bounds", ""))
        if x1 >= 0 and x2 <= sw and y1 >= 0 and y2 <= sh and (x2 - x1) >= 24 and (y2 - y1) >= 20:
            candidates.append((y1, x1, (x1 + x2) // 2, (y1 + y2) // 2, node.attrib.get("bounds", "")))
    candidates.sort()
    return candidates, seen


found = None
seen = []
for _attempt in range(5):
    nodes = dump_nodes(stage)
    candidates, seen = exact_candidates(nodes, "Presets")
    if candidates:
        found = candidates[0]
        break
    if _attempt + 1 < 5:
        time.sleep(1)
if found is None:
    fail(stage, f"no on-screen exact 'Presets' overflow-menu node (w>=24, h>=20, inside {sw}x{sh}) after 5 attempts; seen bounds={seen}")
_, _, cx, cy, bounds = found
subprocess.run(["adb", "-s", phone, "shell", "input", "-d", "0", "tap", str(cx), str(cy)],
               capture_output=True, text=True)
time.sleep(1)
print(f"CENTER_TAP_STAGE_PASS({stage}): tapped 'Presets' center {cx},{cy} bounds={bounds}")


seen_verify = []
for _verify in range(5):
    time.sleep(1)
    nodes = dump_nodes(f"{stage}_verify")
    candidates, seen_verify = exact_candidates(nodes, "Share / Import Card")
    if candidates:
        _y1, _x1, scx, scy, sbounds = candidates[0]
        print(f"CENTER_TAP_STAGE_PASS({stage}_verify): Preset Manager opened, 'Share / Import Card' bounds={sbounds} center=({scx},{scy})")
        raise SystemExit(0)
fail(f"{stage}_verify", f"Preset Manager did not open after tapping 'Presets' bounds={bounds}: 'Share / Import Card' node not found within 5s; seen bounds={seen_verify}")
PY
  then
    A7_PRESETS_TAPPED=1
    break
  fi
  echo "INFO: A7.2 Presets overflow centre-tap attempt $A7_PRESETS_ATTEMPT failed (stage FAIL above); re-opening 'More actions' overflow and retrying once" >&2
  if [ "$A7_PRESETS_ATTEMPT" -eq 1 ]; then
    A7_OVERFLOW_XY="$(find_node_bounds "More actions" "any" "0" 2>/dev/null || true)"
    test -n "$A7_OVERFLOW_XY" || { echo "FAIL: A7.2 retry could not re-locate 'More actions' overflow button" >&2; exit 1; }
    # shellcheck disable=SC2086
    adb -s "$PHONE" shell input -d 0 tap $A7_OVERFLOW_XY || { echo "FAIL: A7.2 retry 'More actions' overflow tap (adb input) failed" >&2; exit 1; }
    sleep 1.0
  fi
done
test "$A7_PRESETS_TAPPED" -eq 1 || { echo "FAIL: A7.2 'Presets' overflow item centre-tap failed after 2 attempts (Presets node not tappable or Preset Manager did not open; see stage FAILs above)" >&2; exit 1; }
A7_SHARE_XY="$(find_node_bounds "Share / Import Card" "any" "0" 2>/dev/null || true)"
test -n "$A7_SHARE_XY" || { echo "FAIL: A7.2 'Share / Import Card' button not found or clipped in portrait Preset Manager" >&2; exit 1; }
# shellcheck disable=SC2086
adb -s "$PHONE" shell input -d 0 tap $A7_SHARE_XY || { echo "FAIL: A7.2 'Share / Import Card' tap (adb input) failed" >&2; exit 1; }
sleep 1.0
A7_FG="$(adb -s "$PHONE" shell "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'" 2>/dev/null | tr -d '\r' || true)"
printf '%s\n' "$A7_FG" | grep -q "$PKG" || { echo "FAIL: A7.2 tapping 'Share / Import Card' in portrait triggered system gesture / backgrounded $PKG" >&2; exit 1; }
capture_display0_png "$OUT_DIR/a7_checks/a7_portrait_qr_share.png"
adb -s "$PHONE" shell input -d 0 keyevent KEYCODE_BACK
sleep 0.6


python3 - \
  "$OUT_DIR/a7_checks/a7_clean_preview.png" \
  "$OUT_DIR/a7_checks/a7_text_post_dismiss.png" \
  "$OUT_DIR/a7_checks/a7_clean_workflow.log" \
  "$A7_SHARE_XY" \
  "$OUT_DIR/metrics/a7_p0c_closures.json" << 'PY'
import json, re, sys
from PIL import Image


clean_img = Image.open(sys.argv[1]).convert("RGB")
text_img = Image.open(sys.argv[2]).convert("RGB")
wf_log = open(sys.argv[3], encoding="utf-8", errors="replace").read()
share_xy = sys.argv[4].strip()
out_json = sys.argv[5]


w, h = clean_img.size
rects = re.findall(r"preview_viewport_rect x=(\d+) y=(\d+) w=(\d+) h=(\d+)", wf_log)
if rects:
    rx, ry, rw, rh = map(int, rects[-1])
    box = (max(0, rx), max(0, ry), min(w, rx + rw), min(h, ry + rh))
else:
    box = (0, int(h * 0.12), w, int(h * 0.42))


c_px = list(clean_img.crop(box).getdata())
t_px = list(text_img.crop(box).getdata())
mad = sum(abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2]) for a, b in zip(c_px, t_px)) / (3.0 * len(c_px))
assert mad > 4.0, f"A7_1_FAIL: Text2D overlay vanished after sheet dismissal (post-dismiss preview MAD={mad:.3f} <= 4.0)"


sx, sy = map(int, share_xy.split())
# Verify portrait tap coordinate stayed safely above Android gesture-navigation bottom inset
assert sy < int(h * 0.96), f"A7_2_FAIL: Portrait 'Share / Import Card' tap y={sy} clips into bottom gesture-nav zone (h={h})"


with open(out_json, "w", encoding="utf-8") as fh:
    json.dump(
        {
            "a7_1_text_post_dismiss_mad": round(mad, 3),
            "a7_2_portrait_qr_share_tap_xy": [sx, sy],
            "a7_2_portrait_qr_share_ok": True,
        },
        fh,
        indent=2,
    )
print(f"A7_CLOSURES_PASS text_post_dismiss_mad={mad:.3f} (> 4.0) portrait_qr_share_xy=({sx},{sy})")
PY


# ---- Scenario C: Steady-Playback Telemetry (KinetixRecomp == 0, >= 58 fps, >= 5 frameMs samples, 0 freezes >= 33ms, 0 GL errors, PSS < 380 MB) ----
echo "=== [Scenario C] Steady-Playback Telemetry Window ==="
# Scenario C: window (8s) + engagement latency must fit inside genuine
# playback; the 4s fixture reaches EOF mid-window (loop off) and the
# post-EOF duplicate presents pollute the fps median.
ffmpeg -y -stream_loop 4 -i "$V1_LOCAL" -c copy "$OUT_DIR/v1_long20.mp4" >/dev/null 2>&1
adb -s "$PHONE" push "$OUT_DIR/v1_long20.mp4" "$MEDIA_DIR/v1_base.mp4" >/dev/null
# Re-resolve V1 after overwriting the fixture with the 20s loop variant.
V1_IMPORT_URI="$(register_media_uri "$MEDIA_DIR/v1_base.mp4")"
adb -s "$PHONE" shell am force-stop "$PKG"
# Deterministic playback duration: wipe ONLY the persisted project store
# (files/projects + files/wal) so the debug import below starts from the
# empty creation project and creates a fresh V1 clip spanning the full
# 20s fixture. Cumulative-burst failure evidence (last ui_dump.xml at
# failure): timecode exactly 00:04.000, transport Play, v1_base pill
# settled, restored V1+V2 tracks present. Cold-start restore applied
# the persisted A/B project (4s V1 clip); rebindV1ClipForAsset bound()
# preserves an existing clip's durationUs and never extends it to the
# longer asset, so autoplay hit EOF at composition durationUs=4s and
# the playback tick loop stopped (isPlaying=false) before the harness
# could confirm "Pause"; a Play tap at EOF re-stops on the first frame.
# Focused runs passed because no persisted clip existed to restore.
# Everything else in app state (proxy cache, permissions, prefs) is
# intentionally preserved; asserts below are unchanged.
adb -s "$PHONE" shell "run-as $PKG rm -rf files/projects files/wal" || { echo "FAIL: Scenario C could not wipe persisted project store (run-as rm files/projects files/wal)" >&2; exit 1; }
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$V1_IMPORT_URI" -t "video/mp4" \
  --es kinetix_import_uri "$V1_IMPORT_URI" --es kinetix_import_mode "replace" \
  --ez kinetix_autoplay true >/dev/null
# Deterministic import readiness (Scenario A poll) instead of a fixed
# sleep: the v1_base pill only publishes after the V1 rebind lands, at
# which point the autoplay extra sets isPlaying=true. Waiting for
# readiness removes the stale-dump Play-tap toggle race (a tap based on
# a pre-autoplay "Play" dump landing after autoplay would pause).
wait_for_v1_imported_display0 30
# Deterministic playback engagement via UI dump (autoplay extra is
# fire-and-forget): "Pause" content-desc => already playing; otherwise
# tap "Play" from a fresh dump and re-poll, re-tapping on later
# iterations so any toggle race recovers on the next pass. Must
# complete BEFORE logcat -c so toggle recomposition is outside the
# KinetixRecomp==0 window.
for _ in 1 2 3 4 5 6 7 8; do
  if find_node_bounds "Pause" "any" "0" >/dev/null 2>&1; then break; fi
  if C_PLAY_XY="$(find_node_bounds "Play" "any" "0" 2>/dev/null || true)" && [ -n "$C_PLAY_XY" ]; then
    # shellcheck disable=SC2086
    adb -s "$PHONE" shell input -d 0 tap $C_PLAY_XY
  fi
  sleep 0.5
done
find_node_bounds "Pause" "any" "0" >/dev/null 2>&1 || {
  # Fail-closed diagnostics from the last dump + recent workflow/proxy logs.
  python3 - "$OUT_DIR/ui_dump.xml" << 'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    tree = ET.parse(sys.argv[1])
except Exception as exc:
    print(f"Scenario C engagement diagnostics: ui_dump.xml unparsable ({exc})", file=sys.stderr)
    sys.exit(0)
transport, pill, timecode, tracks = [], [], "", []
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").strip()
    desc = (node.attrib.get("content-desc") or "").strip()
    if desc in ("Play", "Pause"):
        transport.append(f"{desc}@{node.attrib.get('bounds', '')}")
    if "v1_base" in txt or "Procedural" in txt:
        pill.append(txt[:60])
    if re.fullmatch(r"\d{2}:\d{2}\.\d{3}", txt):
        timecode = txt
    if txt in ("V1", "V2", "A1"):
        tracks.append(txt)
print(
    f"Scenario C engagement diagnostics: transport={transport} pill={pill[:2]} "
    f"timecode={timecode!r} tracks={tracks}",
    file=sys.stderr,
)
PY
  adb -s "$PHONE" logcat -d -s KinetixWorkflow:V KinetixProxy:V 2>/dev/null | tail -n 50 >&2 || true
  echo "FAIL: Scenario C playback did not engage ('Pause' node never appeared)" >&2; exit 1; }
adb -s "$PHONE" logcat -c
# 8s window (DECISION-P0INT-CLOSURE): stats post every 250ms, so the
# first-to-last sample span is ~window-0.3s; at ~50 presents/s the span
# needs >= 6.3s to reach the frames-span >= 300 assert below.
sleep 8
adb -s "$PHONE" logcat -d -s \
  KinetixRecomp:V \
  KinetixRenderStats:V \
  KinetixDagExecutor:W \
  KinetixTestPattern:W \
  KinetixRenderThread:W \
  KinetixFboPool:W \
  KinetixEglCore:W \
  KinetixFullscreenQuad:W \
  KinetixQuadEs3:W \
  Filament:W \
  AndroidRuntime:E > "$OUT_DIR/steady_telemetry.log"
# Archive full raw logcat (closing P0-A footer-only burst3_run.log gap)
adb -s "$PHONE" logcat -d > "$OUT_DIR/full_display0_logcat.txt"
PSS_KB="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ {print $3; exit}' | tr -d '\r')"


python3 - "$OUT_DIR/steady_telemetry.log" "${PSS_KB:-0}" "$OUT_DIR/metrics/telemetry.json" << 'PY'
import json, re, statistics, sys
log = open(sys.argv[1], encoding="utf-8", errors="replace").read()
pss_mb = int(sys.argv[2]) / 1024.0
metrics_out = sys.argv[3]
recomp_count = sum(1 for line in log.splitlines() if "KinetixRecomp" in line and "scope=" in line)
frames = [int(m) for m in re.findall(r"frames=(\d+)", log)]
fps_vals = [float(m) for m in re.findall(r"fps=([0-9.]+)", log)]
# RenderThread.kt:684 logs exact camelCase frameMs=<float>
frame_ms_samples = [float(m) for m in re.findall(r"frameMs=([0-9.]+)", log)]
gl_err_matches = re.findall(r"(?:gl_error|glError|GL error(?: after blit)?:?\s*0x[0-9a-fA-F]+|0x050[0-9a-fA-F]|EGL_BAD|FATAL EXCEPTION|Filament.*(?:error|panic|abort|fail)|JNI.*(?:error|abort)|NoSuchMethodError|IllegalArgumentException|optional kernel init failed|FBO incomplete|shader compile failed|program link failed|EGL initialize failed|DAG executor initialization failed)", log, re.IGNORECASE)


assert recomp_count == 0, f"TELEMETRY_FAIL: KinetixRecomp scope= count {recomp_count} != 0"
assert len(frames) >= 2 and frames[-1] > frames[0], f"TELEMETRY_FAIL: frames did not advance: {frames}"
assert frames[-1] - frames[0] >= 300, f"TELEMETRY_FAIL: window not fully inside playback (frame span {frames[-1]-frames[0]} < 300)"
assert len(frame_ms_samples) >= 5, f"TELEMETRY_FAIL: expected >= 5 frameMs= samples, got {len(frame_ms_samples)}"
assert fps_vals and statistics.median(fps_vals) >= 58.0, f"TELEMETRY_FAIL: median fps < 58.0 ({fps_vals})"
freezes = [ms for ms in frame_ms_samples if ms >= 33.0]
assert not freezes, f"TELEMETRY_FAIL: freezes >= 33.0ms detected: {freezes}"
assert len(gl_err_matches) == 0, f"TELEMETRY_FAIL: GL errors detected ({len(gl_err_matches)}): {gl_err_matches[:5]}"
assert 0.0 < pss_mb < 380.0, f"TELEMETRY_FAIL: peak PSS {pss_mb:.1f} MB out of (0, 380) MB"
median_fps = statistics.median(fps_vals)
max_frame_ms = max(frame_ms_samples)
with open(metrics_out, "w", encoding="utf-8") as fh:
    json.dump(
        {
            "recomp_count": recomp_count,
            "frames_start": frames[0],
            "frames_end": frames[-1],
            "frame_ms_samples": len(frame_ms_samples),
            "median_fps": round(median_fps, 2),
            "max_frame_ms": round(max_frame_ms, 2),
            "freezes": len(freezes),
            "gl_errors": len(gl_err_matches),
            "pss_mb": round(pss_mb, 1),
        },
        fh,
        indent=2,
    )
print(
    f"TELEMETRY_PASS recomp=0 frames={frames[0]}->{frames[-1]} "
    f"samples={len(frame_ms_samples)} median_fps={median_fps:.1f} "
    f"max_frame_ms={max_frame_ms:.2f} gl_errors=0 pss={pss_mb:.1f}MB"
)
PY


# ---- Scenario D: Fail-Closed Open-Ended Zero-Hint VISION_REVIEW_JSON Gate ----
run_vision_gate


# ---- Gate E: Explicit Cleanup with Exit-Code Propagation ----
cleanup_gate_e || exit $?
echo "PASS: burst_p0_int_sm_m366b.sh completed all cross-track hardware gates."
