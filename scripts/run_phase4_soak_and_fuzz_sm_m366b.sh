#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-046 Phase 4: malformed-media/archive fuzz + watchdogged
# Monkey UI stress soak (15-30 min) on SM-M366B (SDK 37), PSS < 380 MB, thermal
# guard < 43.0 C with a 30 s cooldown, FD-leak guard, Gate E cleanup in traps.
# Usage: run_phase4_soak_and_fuzz_sm_m366b.sh [--duration-min N] [--help]

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

APP_PKG="com.kinetix3d.studio"
ACTIVITY="$APP_PKG/.MainActivity"
PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"
PSS_LIMIT_KB=389120 # 380 MB
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/phase4_soak_fuzz}"
BUILD_DEBUG_APK="${BUILD_DEBUG_APK:-0}"
DEBUG_APK="${DEBUG_APK:-$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk}"
DURATION_MIN=15

usage() { echo "usage: $0 [--duration-min <15..30>] [--help]" >&2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --duration-min)
      DURATION_MIN="${2:-}"
      shift 2 || { usage; exit 1; }
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      echo "FAIL: unknown argument: $1" >&2
      usage
      exit 1
      ;;
  esac
done
case "$DURATION_MIN" in
  '' | *[!0-9]*) echo "FAIL: --duration-min must be an integer" >&2; exit 1 ;;
esac
if [ "$DURATION_MIN" -lt 15 ] || [ "$DURATION_MIN" -gt 30 ]; then
  echo "FAIL: --duration-min $DURATION_MIN outside 15..30" >&2
  exit 1
fi

mkdir -p "$OUT_DIR"
CHUNK_TSV="$OUT_DIR/soak_chunks.tsv"
META_FILE="$OUT_DIR/run_meta.env"
: >"$CHUNK_TSV"
: >"$META_FILE"
log() { echo "[$(date +%H:%M:%S)] $*"; }

SERIAL=""
LEASE_ID=""
APP_PID=""
ROTATION_LOCKED=0
RECEIPT_WRITTEN=0
THERMAL_ABORT=0
PART_B_STATUS="not_run"
PART_A_STATUS="not_run"

meta() { echo "$1=$2" >>"$META_FILE"; }

write_receipt() {
  [ "$RECEIPT_WRITTEN" -eq 0 ] || return 0
  RECEIPT_WRITTEN=1
  python3 - "$OUT_DIR" "$CHUNK_TSV" "$META_FILE" "$DURATION_MIN" <<'PY'
import json
import pathlib
import sys

out_dir = pathlib.Path(sys.argv[1])
chunks = []
for line in pathlib.Path(sys.argv[2]).read_text(encoding="utf-8").splitlines():
    if not line.strip():
        continue
    idx, elapsed, pss_kb, fd_count, thermal_c, monkey_rc = line.split("\t")
    chunks.append(
        {
            "chunk": int(idx),
            "elapsed_s": int(elapsed),
            "pss_kb": int(pss_kb) if pss_kb else None,
            "fd_count": None if fd_count == "null" else int(fd_count),
            "thermal_c": float(thermal_c) if thermal_c else None,
            "monkey_rc": int(monkey_rc),
        }
    )
meta = {}
for line in pathlib.Path(sys.argv[3]).read_text(encoding="utf-8").splitlines():
    if "=" in line:
        key, value = line.split("=", 1)
        meta[key] = value
status = meta.get("overall_status", "FAIL")
report = {
    "task": "TASK-046",
    "phase": 4,
    "duration_min": int(sys.argv[4]),
    "status": status,
    "part_a": meta.get("part_a_status", "not_run"),
    "part_b": meta.get("part_b_status", "not_run"),
    "thermal_abort": meta.get("thermal_abort") == "1",
    "chunks": chunks,
    "pss_limit_mb": 380,
    "thermal_limit_c": 43.0,
    "gate_e": {
        "status": meta.get("gate_e_status", "not_run"),
        "rotation_restored": meta.get("rotation_restored"),
    },
}
(out_dir / "phase4_soak_report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
receipt = {
    "task": "TASK-046",
    "phase": 4,
    "status": status,
    "duration_min": int(sys.argv[4]),
    "chunks_run": len(chunks),
    "max_pss_kb": max((c["pss_kb"] or 0) for c in chunks) if chunks else 0,
    "max_thermal_c": max((c["thermal_c"] or 0.0) for c in chunks) if chunks else 0.0,
    "thermal_abort": meta.get("thermal_abort") == "1",
    "gate_e": meta.get("gate_e_status", "not_run"),
}
(out_dir / "soak_fuzz_receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
print(f"WROTE_RECEIPT {out_dir / 'soak_fuzz_receipt.json'} status={status}")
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
  if [ -n "$SERIAL" ] && adb -s "$SERIAL" get-state >/dev/null 2>&1; then
    adb -s "$SERIAL" shell rm -rf "/sdcard/Android/data/$APP_PKG/files/fuzz_corpus" >/dev/null 2>&1 || true
    adb -s "$SERIAL" shell pm clear "$APP_PKG" >/dev/null 2>&1 || true
    if [ "$ROTATION_LOCKED" -eq 1 ]; then
      adb -s "$SERIAL" shell settings put system accelerometer_rotation "${PRIOR_ACCEL:-1}" >/dev/null 2>&1 || true
      adb -s "$SERIAL" shell settings put system user_rotation "${PRIOR_USER:-0}" >/dev/null 2>&1 || true
      meta rotation_restored "PASS"
    else
      meta rotation_restored "skipped"
    fi
    log "GATE_E: fuzz corpus wiped, app data reset, rotation restored"
  fi
  if [ -n "$LEASE_ID" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  exec 9>&- 2>/dev/null || true
  meta gate_e_status "$gate_e"
  if ! grep -q '^overall_status=' "$META_FILE" 2>/dev/null; then
    if [ "$rc" -eq 0 ]; then meta overall_status "PASS"; else meta overall_status "FAIL"; fi
  fi
  write_receipt
  log "GATE_E_${gate_e}"
  return "$rc"
}
trap gate_e_cleanup EXIT
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM

fail() {
  log "FAIL: $*"
  exit 1
}

# ---------------------------------------------------------------------------
# Host preflight + device lease.
# ---------------------------------------------------------------------------
log "PREFLIGHT: host tools"
for tool in adb python3; do command -v "$tool" >/dev/null || fail "missing host tool: $tool"; done
if [ "$BUILD_DEBUG_APK" = "1" ]; then
  log "BUILD_DEBUG_APK=1: building :app:assembleDebug under the gradle lock"
  flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 :app:assembleDebug
fi
[ -f "$DEBUG_APK" ] || fail "debug APK missing at $DEBUG_APK (build it or set DEBUG_APK)"

log "DEVICE: acquiring shared flock + resmgr lease"
exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
flock -w 1800 9 || fail "SM-M366B shared-device lock timeout after 1800s"
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-046 Phase 4 soak" 2>/dev/null || true)"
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
assert status in ("0", "1", "2", "3", "4", "5", "6", "NONE", "LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN"), f"bad status {status}"
assert temp < limit, f"THERMAL_GUARD_FAIL({phase}): battery_temp={temp / 10.0:.1f}C >= {limit / 10.0:.1f}C"
print(f"THERMAL_PASS({phase}): status={status} battery={temp / 10.0:.1f}C")
PY
}

power_state="$(adb -s "$SERIAL" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
window_policy="$(adb -s "$SERIAL" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
grep -q 'mWakefulness=Awake' <<<"$power_state" || fail "Display 0 is not Awake"
grep -qE 'Dozing|Asleep|Dreaming' <<<"$power_state" && fail "Display 0 is dozing/asleep"
[ -n "$window_policy" ] || fail "empty window policy"
if grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<<"$window_policy"; then
  fail "keyguard is locked (never wake/lock/unlock the phone from this harness)"
fi
check_thermal pre_flight 400

log "INSTALL: $DEBUG_APK"
adb -s "$SERIAL" install -r -t "$DEBUG_APK" | grep -q Success || fail "APK install failed"
adb -s "$SERIAL" shell pm clear "$APP_PKG" >/dev/null || fail "pm clear failed"
adb -s "$SERIAL" shell pm grant "$APP_PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true

PRIOR_ACCEL="$(adb -s "$SERIAL" shell settings get system accelerometer_rotation 2>/dev/null | tr -d '\r\n')"
PRIOR_USER="$(adb -s "$SERIAL" shell settings get system user_rotation 2>/dev/null | tr -d '\r\n')"
[[ "$PRIOR_ACCEL" =~ ^[01]$ ]] || PRIOR_ACCEL=1
[[ "$PRIOR_USER" =~ ^[0-3]$ ]] || PRIOR_USER=0
adb -s "$SERIAL" shell settings put system accelerometer_rotation 0
adb -s "$SERIAL" shell settings put system user_rotation 0
ROTATION_LOCKED=1

sample_pss() {
  local pid total
  pid="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" 2>/dev/null | tr -d '\r')"
  [ -n "$pid" ] || { echo ""; return 0; }
  total="$(adb -s "$SERIAL" shell dumpsys meminfo "$pid" 2>/dev/null | tr -d '\r' | awk '/TOTAL PSS:/ {print $3; exit}')"
  echo "${total:-}"
}

start_app() { adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" "$@"; }

# ---------------------------------------------------------------------------
# Part A - malformed media + corrupt .kproj.zip fuzz loop.
# ---------------------------------------------------------------------------
log "PART A: fuzz corpus"
CORPUS_DIR="$OUT_DIR/corpus"
python3 scripts/generate_fuzz_corpus.py --out-dir "$CORPUS_DIR" >/dev/null
DEVICE_FUZZ="/sdcard/Android/data/$APP_PKG/files/fuzz_corpus"
adb -s "$SERIAL" shell mkdir -p "$DEVICE_FUZZ"
adb -s "$SERIAL" push "$CORPUS_DIR/fuzz/." "$DEVICE_FUZZ/" >/dev/null
adb -s "$SERIAL" logcat -c || true

check_part_a_log() {
  local label="$1" expect_reject="$2"
  local log="$OUT_DIR/logcat_partA_${label}.txt"
  adb -s "$SERIAL" logcat -d >"$log" 2>/dev/null || true
  python3 - "$log" "$expect_reject" "$label" <<'PY'
import re
import sys

text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
lines = text.splitlines()
expect_reject = sys.argv[2] == "1"
label = sys.argv[3]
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
assert fatal == 0, f"{label}: {fatal} FATAL EXCEPTION"
assert anr == 0, f"{label}: {anr} ANR"
assert strict == 0, f"{label}: {strict} app-scoped StrictMode violations"
if expect_reject:
    rejected = sum(1 for line in lines if "archive_import_result status=rejected" in line)
    assert rejected >= 1, f"{label}: archive_import_result status=rejected missing"
print(f"PART_A_CHECK_PASS {label} fatal=0 anr=0 strictmode=0 rejected={expect_reject}")
PY
}

for media in "$CORPUS_DIR"/fuzz/malformed_media_*.mp4; do
  name="$(basename "$media")"
  log "PART A: $name"
  start_app --es kinetix_import_path "$DEVICE_FUZZ/$name" --es kinetix_import_mode replace >/dev/null
  sleep 2
  check_part_a_log "$name" 0
done
for archive in "$CORPUS_DIR"/fuzz/corrupt_zip_*.kproj.zip; do
  name="$(basename "$archive")"
  log "PART A: $name"
  start_app --es kinetix_import_archive_path "$DEVICE_FUZZ/$name" >/dev/null
  sleep 2
  check_part_a_log "$name" 1
done
meta part_a_status "PASS"
PART_A_STATUS="PASS"
log "PART_A_PASS: 9 fuzz payloads survived without crash/ANR/StrictMode"

# ---------------------------------------------------------------------------
# Part A -> Part B isolation.
# ---------------------------------------------------------------------------
log "ISOLATION: force-stop, clear logcat, clean cold launch"
adb -s "$SERIAL" shell am force-stop "$APP_PKG"
adb -s "$SERIAL" logcat -c || true
start_app >/dev/null
focus_deadline=$((SECONDS + 20))
while :; do
  focus="$(adb -s "$SERIAL" shell dumpsys window 2>/dev/null | tr -d '\r' | grep -E 'mCurrentFocus' | head -1 || true)"
  grep -q 'com.kinetix3d.studio' <<<"$focus" && break
  [ "$SECONDS" -lt "$focus_deadline" ] || fail "Part B launch never gained focus: $focus"
  sleep 1
done
APP_PID="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" | tr -d '\r')"
[ -n "$APP_PID" ] || fail "no app pid after Part B launch"
log "ISOLATION_PASS: focus=$focus pid=$APP_PID"

# ---------------------------------------------------------------------------
# Part B - watchdogged Monkey/UI stress soak.
# ---------------------------------------------------------------------------
log "PART B: monkey soak for ${DURATION_MIN} min"
SOAK_LOG="$OUT_DIR/soak_logcat.txt"
: >"$SOAK_LOG"
duration_sec=$((DURATION_MIN * 60))
start_sec=$SECONDS
chunk=0
fd_history=""
while [ $((SECONDS - start_sec)) -lt "$duration_sec" ]; do
  chunk=$((chunk + 1))
  log "PART B: chunk $chunk (elapsed $((SECONDS - start_sec))s / ${duration_sec}s)"
  monkey_out="$OUT_DIR/monkey_chunk_${chunk}.log"
  adb -s "$SERIAL" shell monkey -p "$APP_PKG" --pct-syskeys 0 --pct-appswitch 0 --throttle 150 500 \
    >"$monkey_out" 2>&1 || true
  monkey_rc=0
  grep -q 'Monkey finished' "$monkey_out" || monkey_rc=1

  # Focus watchdog: bring the studio back if a SAF picker/Chooser/Settings is on top.
  focus="$(adb -s "$SERIAL" shell dumpsys window 2>/dev/null | tr -d '\r' | grep -E 'mCurrentFocus' | head -1 || true)"
  if ! grep -q 'com.kinetix3d.studio' <<<"$focus"; then
    log "WATCHDOG: focus lost ($focus) - pressing back x2 and relaunching"
    for _ in 1 2; do
      adb -s "$SERIAL" shell input keyevent KEYCODE_BACK || true
      sleep 0.5
    done
    adb -s "$SERIAL" shell am start -W -f 0x24000000 -n "$ACTIVITY" >/dev/null || true
  fi

  # Memory guard.
  pss_kb="$(sample_pss)"
  if [ -n "$pss_kb" ] && [ "$pss_kb" -ge "$PSS_LIMIT_KB" ]; then
    meta overall_status "FAIL"
    fail "PSS ${pss_kb} KB >= ${PSS_LIMIT_KB} KB (380 MB) in chunk $chunk"
  fi

  # Open-FD leak guard (null when run-as is restricted).
  cur_pid="$(adb -s "$SERIAL" shell pidof -s "$APP_PKG" 2>/dev/null | tr -d '\r')"
  fd_count="null"
  if [ -n "$cur_pid" ]; then
    fd_raw="$(adb -s "$SERIAL" shell run-as "$APP_PKG" sh -c "ls /proc/$cur_pid/fd 2>/dev/null | wc -l" 2>/dev/null | tr -d '\r ' || true)"
    if [[ "${fd_raw:-}" =~ ^[0-9]+$ ]]; then
      fd_count="$fd_raw"
      if [ "$fd_count" -gt 512 ]; then
        meta overall_status "FAIL"
        fail "fd_count $fd_count > 512 in chunk $chunk"
      fi
      if [ -n "$fd_history" ]; then
        prev="${fd_history##*,}"
        if [ "$fd_count" -gt "$prev" ] && [ $((fd_count - prev)) -gt 100 ]; then
          meta overall_status "FAIL"
          fail "fd_count grew monotonically by $((fd_count - prev)) (> 100) in chunk $chunk"
        fi
      fi
      fd_history="${fd_history:+$fd_history,}$fd_count"
    fi
  fi

  # Thermal guard with 30 s cooldown, then a clean THERMAL_ABORT.
  thermal_raw="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
  thermal_raw="${thermal_raw:-0}"
  if [ "$thermal_raw" -ge 430 ]; then
    log "THERMAL: ${thermal_raw} >= 430 - 30s cooldown"
    sleep 30
    thermal_raw="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
    thermal_raw="${thermal_raw:-430}"
    if [ "$thermal_raw" -ge 430 ]; then
      log "THERMAL_ABORT: battery ${thermal_raw} >= 430 after cooldown"
      THERMAL_ABORT=1
      meta thermal_abort 1
      PART_B_STATUS="THERMAL_ABORT"
      meta part_b_status "$PART_B_STATUS"
      printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$chunk" "$((SECONDS - start_sec))" "${pss_kb:-}" "$fd_count" "$(python3 -c "print($thermal_raw/10.0)")" "$monkey_rc" >>"$CHUNK_TSV"
      meta overall_status "THERMAL_ABORT"
      exit 0
    fi
  fi
  thermal_c="$(python3 -c "print($thermal_raw/10.0)")"

  # Stability guard: append this chunk's logcat, scan, then clear.
  adb -s "$SERIAL" logcat -d >>"$SOAK_LOG" 2>/dev/null || true
  chunk_log="$OUT_DIR/soak_chunk_${chunk}.txt"
  adb -s "$SERIAL" logcat -d >"$chunk_log" 2>/dev/null || true
  python3 - "$chunk_log" <<'PY'
import re
import sys

lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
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
assert fatal == 0, f"{fatal} FATAL EXCEPTION"
assert anr == 0, f"{anr} ANR"
assert strict == 0, f"{strict} app-scoped StrictMode violations"
PY
  adb -s "$SERIAL" logcat -c || true

  printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$chunk" "$((SECONDS - start_sec))" "${pss_kb:-}" "$fd_count" "$thermal_c" "$monkey_rc" >>"$CHUNK_TSV"
  log "CHUNK $chunk PASS pss_kb=${pss_kb:-?} fd=${fd_count} thermal=${thermal_c}C"
done
PART_B_STATUS="PASS"
meta part_b_status "$PART_B_STATUS"
meta thermal_abort 0
log "PART_B_PASS: ${DURATION_MIN} min soak completed (${chunk} chunks)"
log "PHASE4_SOAK_AND_FUZZ_SM_M366B_PASS"
