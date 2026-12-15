#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-018 Physical Hardware Burst on Samsung Galaxy M36 5G (SM-M366B, 8 GB RAM).
# Enforces Gate 0 (d7d509e Protected-6 + TASK-018 file caps), DECISION-013B-AUTONOMOUS-MERGE keyguard &
# thermal policy, Task018PlatformPersistenceSmokeAndroidTest, PSS < 380 MB, and Gate E cleanup.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_018_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# Gate 0: Protected-6 SHA-256 (d7d509e) + coreV100==14 + ABI==4 + TASK-018 file caps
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
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/wal/AndroidWalJournal.kt": 400,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectStore.kt": 320,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectCatalog.kt": 150,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/PortableProjectArchive.kt": 1180,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigStore.kt": 190,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigVerifier.kt": 530,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticPiiRedactor.kt": 140,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticReportBuilder.kt": 210,
    "core-platform-api/src/test/kotlin/com/kinetix3d/platform/project/Task018PersistenceHardeningTest.kt": 520,
    "core-platform-api/src/test/kotlin/com/kinetix3d/platform/ops/Task018OpsSecurityHardeningTest.kt": 460,
    "app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt": 1240,
    "app/src/main/java/com/kinetix3d/studio/MainActivity.kt": 870,
    "app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt": 290,
    "app/src/test/java/com/kinetix3d/studio/Task018AppHardeningTest.kt": 520,
    "core-platform-api/build.gradle.kts": 60,
    "core-platform-api/src/androidTest/kotlin/com/kinetix3d/platform/Task018PlatformPersistenceSmokeAndroidTest.kt": 380,
    "scripts/verify_task_018_avd.sh": 480,
    "scripts/burst_task_018_sm_m366b.sh": 340,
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
TEST_APK="$ROOT_DIR/core-platform-api/build/outputs/apk/androidTest/debug/core-platform-api-debug-androidTest.apk"
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  ./gradlew --no-daemon :core-platform-api:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
test -f "$TEST_APK" || { echo "ERROR: APK_MISSING: $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }
APP_APK="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"

PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"

# Shared-device flock + optional resmgr lease
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 900 9 || { echo "ERROR: SM-M366B lock timeout" >&2; exit 2; }
fi
TEST_PKG="com.kinetix3d.platform.test"
SERIAL=""
LEASE_ID=""
GATE_E_DONE=0
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task018_out'" >/dev/null 2>&1 || true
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
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-018 SM-M366B persistence smoke burst" 2>/dev/null || true)"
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

PULLED_DIR="$OUT_DIR/device_metrics"
rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"

# Both APKs: the app host (when built) and the self-contained library androidTest APK.
adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
if [ -f "$APP_APK" ]; then
  adb -s "$SERIAL" install -r -t "$APP_APK" | tee "$OUT_DIR/device_install_app.log"
fi
adb -s "$SERIAL" install -r -t "$TEST_APK" | tee "$OUT_DIR/device_install_test.log"
adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task018_out && mkdir -p files/task018_out'"

adb -s "$SERIAL" shell am instrument -w \
  -e class com.kinetix3d.platform.Task018PlatformPersistenceSmokeAndroidTest \
  "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  | tee "$OUT_DIR/device_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_instrument.log"

adb -s "$SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task018_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"

python3 - "$PULLED_DIR" "$OUT_DIR/device_smoke_verify.json" <<'PY'
import json, pathlib, sys

out_dir = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])

metrics = json.loads((out_dir / "task018_metrics.json").read_text(encoding="utf-8"))
assert str(metrics["wal_journal_mode"]).lower() == "wal", f"SQLite WAL mode not active: {metrics}"
assert int(metrics["wal_records_replayed"]) >= 1, f"WAL replay missing: {metrics}"
assert bool(metrics["project_roundtrip_ok"]), f"ProjectStore round trip failed: {metrics}"
assert int(metrics["project_recovered_out_us"]) == 2500000, f"WAL replay did not recover the crash edit: {metrics}"
assert int(metrics["archive_media_bytes"]) == 4096, f"Archive media bytes mismatch: {metrics}"
assert bool(metrics["archive_stream_roundtrip_ok"]), f"Archive stream round trip failed: {metrics}"
assert int(metrics["remote_config_version"]) == 7, f"RemoteConfigStore version mismatch: {metrics}"
assert bool(metrics["remote_config_expired_reset"]), f"Expired remote config did not reset: {metrics}"
assert bool(metrics["pii_path_redacted"]), f"PII path redaction failed: {metrics}"
assert bool(metrics["pii_email_redacted"]), f"PII e-mail redaction failed: {metrics}"
assert int(metrics["report_zip_entries"]) == 5, f"Diagnostic zip entries mismatch: {metrics}"
peak_pss_kb = int(metrics["peak_pss_kb"])
assert 0 < peak_pss_kb < 389120, f"PSS exceeded 380 MB budget: {peak_pss_kb} KB"

out_json.write_text(json.dumps({
    "status": "PASS",
    "peak_pss_kb": peak_pss_kb,
    "metrics": metrics,
}, indent=2) + "\n")
print("DEVICE_SMOKE_VERIFY_PASS")
PY

check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_018_SM_M366B_PASS"
