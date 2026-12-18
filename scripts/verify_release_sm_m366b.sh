#!/usr/bin/env bash
# Kinetix3D Studio - TASK-047 WS-2: Release AAB/APK gate + on-device R8 smoke (SM-M366B).
#
# Two explicit modes:
#   --play-release       Play Console mode (default, fail-closed): requires real signing
#                        credentials and explicit --version-code/--version-name.
#   --allow-debug-sign   Local R8 smoke mode: debug-signed release build, NOT Play-uploadable.
#
# Stages:
#   1. Gradle release build (:app:processDebugManifest :app:assembleRelease :app:bundleRelease)
#   2. Static AAB/APK verification: verify_release_aab.py + dexdump Log.v/d stripping,
#      R8 entry-point preservation, and aapt2 externalized notification resources.
#   3A. Automated on-device R8 cold-start + deep-link smoke on SM-M366B (optional --skip-device).
#
# Environment failures (phone absent / preflight thermal-keyguard failure) are recorded as
# ENV_BLOCKED in build/verify_release_sm_m366b/release_smoke_report.json, never faked as PASS.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
if [ -d "$HOME/.cargo/bin" ]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

usage() {
  cat <<'EOF'
usage: verify_release_sm_m366b.sh [--play-release | --allow-debug-sign] [options]

Modes:
  --play-release         Play Console release build (default). Requires real signing
                         credentials (KINETIX_KEYSTORE_PATH/_PASSWORD/_ALIAS/_KEY_PASSWORD
                         or repo-root keystore.properties) and explicit version flags.
  --allow-debug-sign     Local R8 smoke build signed with the debug key.
                         Prints LOCAL_R8_SMOKE_ONLY and is NOT Play-uploadable.

Options:
  --version-code <N>     Monotonic versionCode (>= 2; 1 only with --allow-version-1).
  --version-name <X.Y.Z> SemVer versionName (required in --play-release mode).
  --allow-version-1      Permit versionCode 1 for the initial internal-track upload.
  --skip-device          Build + static Stage 2 only (no phone attached).
  --keep-installed       Keep com.kinetix3d.studio installed after the smoke
                         (start Interactive Gate 3B dogfooding immediately).
  --serial <ADB_SERIAL>  Override the adb device serial.
  -h | --help            Show this help.
EOF
}

MODE="play-release"
VERSION_CODE=""
VERSION_NAME=""
ALLOW_VERSION_1=0
SKIP_DEVICE=0
KEEP_INSTALLED=0
SERIAL_ARG=""
while [ $# -gt 0 ]; do
  case "$1" in
    --play-release) MODE="play-release"; shift ;;
    --allow-debug-sign) MODE="debug-sign"; shift ;;
    --version-code) VERSION_CODE="${2:-}"; shift 2 || { usage; exit 2; } ;;
    --version-name) VERSION_NAME="${2:-}"; shift 2 || { usage; exit 2; } ;;
    --allow-version-1) ALLOW_VERSION_1=1; shift ;;
    --skip-device) SKIP_DEVICE=1; shift ;;
    --keep-installed) KEEP_INSTALLED=1; shift ;;
    --serial) SERIAL_ARG="${2:-}"; shift 2 || { usage; exit 2; } ;;
    -h | --help) usage; exit 0 ;;
    *) echo "FAIL: unknown argument: $1" >&2; usage; exit 2 ;;
  esac
done
if [ -n "$SERIAL_ARG" ]; then export ANDROID_SERIAL="$SERIAL_ARG"; fi

# Resolve the SDK (Gradle, verify_release_aab.py zipalign, dexdump, aapt2 all need it).
if [ -z "${ANDROID_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" 2>/dev/null | head -1 || true)"
  [ -n "$SDK_DIR" ] || SDK_DIR="${ANDROID_SDK_ROOT:-}"
  if [ -n "$SDK_DIR" ]; then
    ANDROID_HOME="$SDK_DIR"
    export ANDROID_HOME
  fi
fi
if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
  ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)"
  export ANDROID_NDK_HOME
fi
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_release_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

PKG="com.kinetix3d.studio"
RELEASE_APK="$ROOT_DIR/app/build/outputs/apk/release/app-release.apk"
RELEASE_AAB="$ROOT_DIR/app/build/outputs/bundle/release/app-release.aab"
PSS_LIMIT_KB=389120 # 380 MB
PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"

# ---------------------------------------------------------------------------
# Mode / signing / version fail-closed validation.
# ---------------------------------------------------------------------------
if [ "$MODE" = "play-release" ]; then
  [ -n "$VERSION_CODE" ] || { log "FAIL: --play-release requires --version-code <N>"; exit 2; }
  [ -n "$VERSION_NAME" ] || { log "FAIL: --play-release requires --version-name <X.Y.Z>"; exit 2; }
  case "$VERSION_NAME" in
    *[!0-9A-Za-z.+-]* | "" | .* | *.) log "FAIL: --version-name '$VERSION_NAME' is not a SemVer X.Y.Z"; exit 2 ;;
  esac
  [[ "$VERSION_NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+ ]] || { log "FAIL: --version-name '$VERSION_NAME' is not a SemVer X.Y.Z"; exit 2; }
  SIGNING_OK=0
  if [ -n "${KINETIX_KEYSTORE_PATH:-}" ] && [ -f "${KINETIX_KEYSTORE_PATH}" ] &&
    [ -n "${KINETIX_KEYSTORE_PASSWORD:-}" ] && [ -n "${KINETIX_KEY_ALIAS:-}" ] && [ -n "${KINETIX_KEY_PASSWORD:-}" ]; then
    SIGNING_OK=1
  elif [ -f "$ROOT_DIR/keystore.properties" ]; then
    KEYSTORE_FILE="$(sed -n 's/^storeFile=//p' "$ROOT_DIR/keystore.properties" | head -1)"
    # app/build.gradle.kts resolves storeFile against the :app project dir.
    if [ -n "$KEYSTORE_FILE" ] && { [ -f "$KEYSTORE_FILE" ] || [ -f "$ROOT_DIR/app/$KEYSTORE_FILE" ]; }; then SIGNING_OK=1; fi
  fi
  [ "$SIGNING_OK" -eq 1 ] || {
    log "FAIL: --play-release needs KINETIX_KEYSTORE_PATH (existing file), KINETIX_KEYSTORE_PASSWORD, KINETIX_KEY_ALIAS, KINETIX_KEY_PASSWORD or keystore.properties"
    exit 2
  }
else
  VERSION_CODE="${VERSION_CODE:-1}"
  VERSION_NAME="${VERSION_NAME:-1.0.0-r8smoke}"
  echo "############################################################################"
  echo "# LOCAL_R8_SMOKE_ONLY - NOT PLAY-UPLOADABLE (debug-signed release build)"
  echo "############################################################################"
fi
case "$VERSION_CODE" in
  "" | *[!0-9]*) log "FAIL: --version-code must be an integer (got '$VERSION_CODE')"; exit 2 ;;
esac
[ "$VERSION_CODE" -ge 1 ] || { log "FAIL: --version-code must be >= 1"; exit 2; }
if [ "$MODE" = "play-release" ] && [ "$VERSION_CODE" -eq 1 ] && [ "$ALLOW_VERSION_1" -ne 1 ]; then
  log "FAIL: --version-code 1 is only allowed with --allow-version-1 (initial internal-track upload)"
  exit 2
fi
log "MODE=$MODE versionCode=$VERSION_CODE versionName=$VERSION_NAME skipDevice=$SKIP_DEVICE keepInstalled=$KEEP_INSTALLED"

# ---------------------------------------------------------------------------
# Shared temp dirs + Gate E cleanup (EXIT/INT/TERM), matching burst_sm_m366b.sh.
# ---------------------------------------------------------------------------
DEX_TMP=""
SERIAL=""
LEASE_ID=""
APK_INSTALLED=0
GATE_E_DONE=0
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    adb -s "$SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
    if [ "$APK_INSTALLED" -eq 1 ] && [ "$KEEP_INSTALLED" -eq 0 ]; then
      adb -s "$SERIAL" uninstall "$PKG" >/dev/null 2>&1 || true
      local pm_out
      pm_out="$(adb -s "$SERIAL" shell pm list packages "$PKG" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${PKG}"; then
        log "GATE_E_FAIL: $PKG still installed on SM-M366B"
        return 1
      fi
      log "GATE_E_PASS: SM-M366B cleaned, $PKG uninstalled"
    elif [ "$APK_INSTALLED" -eq 1 ]; then
      log "GATE_E_KEEP_INSTALLED: $PKG left on SM-M366B for Interactive Gate 3B"
    fi
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  return "$rc"
}
on_exit() {
  local rc=$?
  if [ -n "${DEX_TMP:-}" ]; then rm -rf "$DEX_TMP" || true; fi
  gate_e_cleanup || true
  return "$rc"
}
trap on_exit EXIT
trap 'on_exit; exit 130' INT
trap 'on_exit; exit 143' TERM

# ---------------------------------------------------------------------------
# Stage 1: Gradle release build (debug manifest needed by verify_release_aab.py).
# ---------------------------------------------------------------------------
GRADLE_ARGS=(
  --no-daemon --max-workers=2
  :app:processDebugManifest :app:assembleRelease :app:bundleRelease
  "-PversionCode=$VERSION_CODE" "-PversionName=$VERSION_NAME"
)
if [ "$MODE" = "debug-sign" ]; then GRADLE_ARGS+=(-PkinetixAllowDebugSign=true); fi
log "STAGE 1: Gradle release build on $ROOT_DIR..."
flock -w 900 "${KINETIX_GRADLE_LOCK:-/tmp/kinetix3d_gradle.lock}" ./gradlew "${GRADLE_ARGS[@]}" 2>&1 | tee "$OUT_DIR/gradle_release_build.log"
[ -f "$RELEASE_APK" ] || { log "FAIL: missing release APK $RELEASE_APK"; exit 1; }
[ -f "$RELEASE_AAB" ] || { log "FAIL: missing release AAB $RELEASE_AAB"; exit 1; }

# ---------------------------------------------------------------------------
# Stage 2: Static AAB/APK verification (R8 log stripping, entry points, resources).
# ---------------------------------------------------------------------------
log "STAGE 2: verify_release_aab.py + dexdump/aapt2 static verification..."
python3 "$ROOT_DIR/scripts/verify_release_aab.py" --json-out "$OUT_DIR/release_aab_report.json" |
  tee "$OUT_DIR/release_aab_stdout.log"

BT_DIR="$(ls -d "${ANDROID_HOME:-/nonexistent}"/build-tools/* 2>/dev/null | sort -V | tail -1)"
DEXDUMP="${BT_DIR:+$BT_DIR/dexdump}"
AAPT2="${BT_DIR:+$BT_DIR/aapt2}"
if [ -z "$BT_DIR" ] || [ ! -x "${DEXDUMP:-/nonexistent}" ]; then
  log "FAIL: dexdump not found under \$ANDROID_HOME/build-tools (ANDROID_HOME=${ANDROID_HOME:-unset})"
  exit 1
fi
if [ ! -x "${AAPT2:-/nonexistent}" ]; then
  log "FAIL: aapt2 not found under \$ANDROID_HOME/build-tools (ANDROID_HOME=${ANDROID_HOME:-unset})"
  exit 1
fi

DEX_TMP="$(mktemp -d)"
unzip -o -q "$RELEASE_APK" 'classes*.dex' -d "$DEX_TMP" || true
mapfile -t DEX_FILES < <(find "$DEX_TMP" -maxdepth 1 -name 'classes*.dex' -type f | sort)
[ "${#DEX_FILES[@]}" -gt 0 ] || { log "FAIL: no classes*.dex extracted from $RELEASE_APK"; exit 1; }
DEXDUMP_D="$OUT_DIR/dexdump_disassembly.txt"
DEXDUMP_F="$OUT_DIR/dexdump_headers.txt"
: >"$DEXDUMP_D"
: >"$DEXDUMP_F"
for dex in "${DEX_FILES[@]}"; do
  "$DEXDUMP" -d "$dex" >>"$DEXDUMP_D"
  "$DEXDUMP" -f "$dex" >>"$DEXDUMP_F"
done

# 1. Zero Log.v / Log.d call sites survive R8 full mode.
LOG_VD_COUNT="$(grep -cE 'invoke-static.*Landroid/util/Log;\.[vd]:\(' "$DEXDUMP_D" || true)"
if [ "${LOG_VD_COUNT:-0}" -ne 0 ]; then
  log "FAIL: $LOG_VD_COUNT Log.v/Log.d call site(s) survived R8 in the release APK:"
  grep -nE 'invoke-static.*Landroid/util/Log;\.[vd]:\(' "$DEXDUMP_D" | head -10
  exit 1
fi
log "R8_LOG_STRIPPING_PASS: 0 Log.v/Log.d call sites"

# 2. R8 preserved the 5 critical runtime entry points.
dex_class_section() {
  awk -v d="$1" '
    index($0, "Class descriptor") { inclass = index($0, d) > 0 }
    inclass { print }
  ' "$DEXDUMP_D"
}
ENTRY_POINTS=(
  "Lcom/kinetix3d/media/KinetixAudioNative;"
  "Lcom/google/android/filament/Engine;"
  "Lcom/kinetix3d/model/ProjectState\$\$serializer;"
  "Lcom/kinetix3d/studio/ExportForegroundService;"
  "Landroidx/media3/extractor/Extractor;"
)
ENTRY_POINTS_VERIFIED=0
for descriptor in "${ENTRY_POINTS[@]}"; do
  if ! grep -Fq "$descriptor" "$DEXDUMP_D"; then
    log "FAIL: R8 stripped required entry point $descriptor"
    exit 1
  fi
  ENTRY_POINTS_VERIFIED=$((ENTRY_POINTS_VERIFIED + 1))
done
AUDIO_SECTION="$(dex_class_section 'Lcom/kinetix3d/media/KinetixAudioNative;')"
if ! printf '%s\n' "$AUDIO_SECTION" | grep -q 'abiVersion' ||
  ! printf '%s\n' "$AUDIO_SECTION" | grep -qE '\(.*NATIVE.*\)'; then
  log "FAIL: KinetixAudioNative lost its native abiVersion method under R8"
  exit 1
fi
log "R8_ENTRY_POINTS_PASS: $ENTRY_POINTS_VERIFIED/5 descriptors preserved (+ native abiVersion)"

# 3. Externalized notification strings survived resource shrinking.
AAPT2_OUT="$OUT_DIR/aapt2_resources.txt"
"$AAPT2" dump resources "$RELEASE_APK" >"$AAPT2_OUT"
grep -q 'string/export_notification_title' "$AAPT2_OUT" || {
  log "FAIL: string/export_notification_title missing from aapt2 resources (isShrinkResources stripped it)"
  exit 1
}
grep -q 'Kinetix3D Studio export' "$AAPT2_OUT" || {
  log "FAIL: 'Kinetix3D Studio export' value missing from aapt2 resources"
  exit 1
}
AAPT2_VERIFIED=1
log "AAPT2_NOTIFICATION_STRINGS_PASS: string/export_notification_title survived shrinkResources"

# ---------------------------------------------------------------------------
# Stage 3A: On-device R8 cold-start + deep-link smoke on SM-M366B.
# ---------------------------------------------------------------------------
write_env_blocked() {
  local reason="$1"
  log "ENV_BLOCKED: $reason"
  python3 - "$OUT_DIR/release_smoke_report.json" "$reason" "$MODE" "$VERSION_CODE" "$VERSION_NAME" <<'PY'
import json
import pathlib
import sys

pathlib.Path(sys.argv[1]).write_text(
    json.dumps(
        {
            "status": "ENV_BLOCKED",
            "reason": sys.argv[2],
            "signing_mode": sys.argv[3],
            "version_code": int(sys.argv[4]),
            "version_name": sys.argv[5],
        },
        indent=2,
    )
    + "\n",
    encoding="utf-8",
)
PY
  exit 2
}

resolve_device() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1 || write_env_blocked "ANDROID_SERIAL $ANDROID_SERIAL unreachable"
    SERIAL="$ANDROID_SERIAL"
    return 0
  fi
  if adb devices | tr -d '\r' | awk -v s="$PRIMARY_SERIAL" 'NR>1 && $1==s && $2=="device" {found=1} END {exit !found}' &&
    adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
    SERIAL="$PRIMARY_SERIAL"
    return 0
  fi
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  if adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1; then
    SERIAL="$TCPIP_FALLBACK"
    return 0
  fi
  log "PHONE_ABSENT: Neither USB ($PRIMARY_SERIAL) nor TCP/IP ($TCPIP_FALLBACK) reachable"
  write_env_blocked "SM-M366B unreachable over USB ($PRIMARY_SERIAL) and TCP/IP ($TCPIP_FALLBACK)"
}

check_device_preflight() {
  local phase="$1"
  local power_state window_policy th_out bat_temp
  power_state="$(adb -s "$SERIAL" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
  window_policy="$(adb -s "$SERIAL" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  if ! grep -q 'mWakefulness=Awake' <<<"$power_state" ||
    grep -qE 'Dozing|Asleep|Dreaming' <<<"$power_state" ||
    [ -z "$window_policy" ] ||
    grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<<"$window_policy"; then
    echo "BLOCKED($phase): SM-M366B Display-0 asleep, empty policy, or keyguard locked - aborting" >&2
    if [ "$phase" = "pre_flight" ]; then write_env_blocked "SM-M366B Display-0 asleep or keyguard locked before the R8 smoke"; fi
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
    if [ "$phase" = "pre_flight" ]; then write_env_blocked "SM-M366B thermal/battery guard failed before the R8 smoke"; fi
    exit 2
  fi
}

if [ "$SKIP_DEVICE" -eq 1 ]; then
  log "STAGE 3A: skipped (--skip-device)"
  python3 - "$OUT_DIR/release_smoke_report.json" "$MODE" "$VERSION_CODE" "$VERSION_NAME" "$LOG_VD_COUNT" "$ENTRY_POINTS_VERIFIED" "$AAPT2_VERIFIED" <<'PY'
import json
import pathlib
import sys

pathlib.Path(sys.argv[1]).write_text(
    json.dumps(
        {
            "status": "PASS",
            "device_stage": "SKIPPED",
            "signing_mode": sys.argv[2],
            "version_code": int(sys.argv[3]),
            "version_name": sys.argv[4],
            "pss_kb": None,
            "debuggable_flag": None,
            "logcat_violations": [],
            "dexdump_log_vd_count": int(sys.argv[5]),
            "dexdump_entry_points_verified": int(sys.argv[6]),
            "aapt2_notification_strings_verified": sys.argv[7] == "1",
        },
        indent=2,
    )
    + "\n",
    encoding="utf-8",
)
PY
  log "VERIFY_RELEASE_SM_M366B_PASS (static only)"
  exit 0
fi

# Shared-device flock + optional resmgr lease (resmgr lives on the operator host;
# when this script runs on the build VM the operator holds the lease around it).
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 1800 9 || write_env_blocked "SM-M366B shared-device lock timeout after 1800s"
fi
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-047 R8 release smoke on SM-M366B" 2>/dev/null || true)"
fi
resolve_device
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
SDK="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
log "Connected device: serial=$SERIAL model=$MODEL sdk=$SDK"
[[ "$MODEL" == "SM-M366B" ]] || write_env_blocked "unexpected device model $MODEL (expected SM-M366B)"
[[ "${SDK:-0}" -eq 37 ]] || write_env_blocked "SM-M366B SDK $SDK != 37"
check_device_preflight "pre_flight"

log "STAGE 3A: installing $RELEASE_APK..."
adb -s "$SERIAL" uninstall "$PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -d "$RELEASE_APK" 2>&1 | tee "$OUT_DIR/device_install.log" || true
grep -q "Success" "$OUT_DIR/device_install.log" || write_env_blocked "release APK install failed"
APK_INSTALLED=1

PKG_DUMP="$(adb -s "$SERIAL" shell dumpsys package "$PKG" | tr -d '\r')"
DEBUGGABLE_FLAG=0
if grep -q 'DEBUGGABLE' <<<"$PKG_DUMP"; then
  DEBUGGABLE_FLAG=1
  log "FAIL: installed release APK reports FLAG_DEBUGGABLE"
  exit 1
fi
log "RELEASE_DEBUGGABLE_FLAG_PASS: FLAG_DEBUGGABLE == 0"

adb -s "$SERIAL" logcat -c || true
adb -s "$SERIAL" shell am start -W -n "$PKG/.MainActivity" | tee "$OUT_DIR/device_cold_start.log"
sleep 6
PID="$(adb -s "$SERIAL" shell pidof "$PKG" | tr -d '\r')"
[ -n "$PID" ] || { log "FAIL: $PKG not running after cold start"; exit 1; }
log "COLD_START_PASS: pid=$PID"

adb -s "$SERIAL" shell am start -W -a android.intent.action.VIEW -d "https://kx3d.app/p/smoke" "$PKG/.MainActivity" |
  tee "$OUT_DIR/device_deep_link.log"
sleep 2
PID="$(adb -s "$SERIAL" shell pidof "$PKG" | tr -d '\r')"
[ -n "$PID" ] || { log "FAIL: $PKG died after the deep-link launch"; exit 1; }
log "DEEP_LINK_PASS: pid=$PID"
adb -s "$SERIAL" logcat -d >"$OUT_DIR/device_logcat.txt" 2>/dev/null || true

LOGCAT_VIOLATIONS=()
while IFS= read -r violation; do
  [ -n "$violation" ] && LOGCAT_VIOLATIONS+=("$violation")
done < <(
  grep -nE 'KinetixRecomp| [VD] Kinetix|FATAL EXCEPTION|ANR in com\.kinetix3d\.studio|UnsatisfiedLinkError|NoSuchMethodError|Resources\$NotFoundException' "$OUT_DIR/device_logcat.txt" || true
)
if [ "${#LOGCAT_VIOLATIONS[@]}" -ne 0 ]; then
  log "FAIL: logcat violations after cold-start + deep-link:"
  printf '%s\n' "${LOGCAT_VIOLATIONS[@]}" | head -20
  exit 1
fi
log "LOGCAT_CLEAN_PASS: 0 KinetixRecomp/Log.d/FATAL/ANR/UnsatisfiedLinkError/NoSuchMethodError/Resources\$NotFoundException lines"

PSS_KB="$(adb -s "$SERIAL" shell dumpsys meminfo "$PKG" | tr -d '\r' | awk '/TOTAL PSS:/ {print $3; exit}')"
case "$PSS_KB" in
  "" | *[!0-9]* | 0)
    log "FAIL: cold-start PSS '${PSS_KB:-<none>}' KB is not a positive integer"
    exit 1
    ;;
esac
if [ "$PSS_KB" -ge "$PSS_LIMIT_KB" ]; then
  log "FAIL: cold-start PSS ${PSS_KB} KB >= ${PSS_LIMIT_KB} KB (380 MB)"
  exit 1
fi
log "PSS_PASS: cold-start TOTAL PSS ${PSS_KB} KB < ${PSS_LIMIT_KB} KB (380 MB)"

check_device_preflight "post_burst"

python3 - "$OUT_DIR/release_smoke_report.json" "$MODE" "$VERSION_CODE" "$VERSION_NAME" "$PSS_KB" "$DEBUGGABLE_FLAG" "$LOG_VD_COUNT" "$ENTRY_POINTS_VERIFIED" "$AAPT2_VERIFIED" "$SERIAL" <<'PY'
import json
import pathlib
import sys

pathlib.Path(sys.argv[1]).write_text(
    json.dumps(
        {
            "status": "PASS",
            "device_stage": "SM-M366B",
            "device_serial": sys.argv[10],
            "signing_mode": sys.argv[2],
            "version_code": int(sys.argv[3]),
            "version_name": sys.argv[4],
            "pss_kb": int(sys.argv[5]),
            "debuggable_flag": int(sys.argv[6]),
            "logcat_violations": [],
            "dexdump_log_vd_count": int(sys.argv[7]),
            "dexdump_entry_points_verified": int(sys.argv[8]),
            "aapt2_notification_strings_verified": sys.argv[9] == "1",
        },
        indent=2,
    )
    + "\n",
    encoding="utf-8",
)
PY
trap - EXIT INT TERM
gate_e_cleanup
log "VERIFY_RELEASE_SM_M366B_PASS"
