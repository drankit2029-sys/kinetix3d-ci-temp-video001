#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-018 Static, Unit, Packaging, Lint & AVD Persistence/Security Smoke Suite.
# Runs on remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_018_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 Pins (d7d509e), coreV100==14, ABI==4,
# Exact File Caps, Shaders, Dead-Wires & scoped ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 SHA-256 pins (d7d509e), file caps, shaders, dead-wires, and ktlint-1.8.0..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


PINNED_FILES = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}


LINE_CAPS = {
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/wal/AndroidWalJournal.kt": 400,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectStore.kt": 320,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectCatalog.kt": 150,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/PortableProjectArchive.kt": 1180,
    "core-platform-api/src/test/kotlin/com/kinetix3d/platform/project/Task018PersistenceHardeningTest.kt": 520,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigStore.kt": 190,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigVerifier.kt": 530,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticPiiRedactor.kt": 140,
    "core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticReportBuilder.kt": 210,
    "core-platform-api/src/test/kotlin/com/kinetix3d/platform/ops/Task018OpsSecurityHardeningTest.kt": 460,
    "app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt": 1240,
    "app/src/main/java/com/kinetix3d/studio/ExportProjectPlanBuilder.kt": 230,
    "app/src/main/java/com/kinetix3d/studio/DeepLinkUriSanitizer.kt": 75,
    "app/src/main/java/com/kinetix3d/studio/OffscreenReaderCache.kt": 180,
    "app/src/main/java/com/kinetix3d/studio/ProxyPreemptionController.kt": 175,
    "app/src/main/java/com/kinetix3d/studio/ExportUriHelper.kt": 140,
    "app/src/main/java/com/kinetix3d/studio/MainActivity.kt": 870,
    "app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt": 290,
    "app/src/test/java/com/kinetix3d/studio/Task018AppHardeningTest.kt": 520,
    "core-platform-api/build.gradle.kts": 60,
    "core-platform-api/src/androidTest/kotlin/com/kinetix3d/platform/Task018PlatformPersistenceSmokeAndroidTest.kt": 380,
    "scripts/verify_task_018_avd.sh": 480,
    "scripts/burst_task_018_sm_m366b.sh": 340,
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


platform_gradle = (root / "core-platform-api/build.gradle.kts").read_text(encoding="utf-8")
if "testInstrumentationRunner" not in platform_gradle:
    errors.append("testInstrumentationRunner not found in core-platform-api/build.gradle.kts")


line_counts = {}
for rel, cap in LINE_CAPS.items():
    p = root / rel
    if not p.is_file():
        errors.append(f"Missing capped file: {rel}")
        continue
    n = len(p.read_text(encoding="utf-8").splitlines())
    line_counts[rel] = n
    if n > cap:
        errors.append(f"Line cap exceeded in {rel}: {n} > {cap}")


report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED_FILES),
    "coreV100_size": len(core_items),
    "kinetix_audio_abi_version": abi_ver,
    "line_counts": line_counts,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY

python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" --repo-root "$ROOT_DIR" --json-out "$OUT_DIR/shaders.json" \
  | tee "$OUT_DIR/shaders.log"

python3 "$ROOT_DIR/scripts/audit_dead_wires.py" --check-git-base main --json-out "$OUT_DIR/dead_wires.json" \
  | tee "$OUT_DIR/dead_wires.log"

# TASK-018 owns :core-platform-api, :app and the two WS-D scripts; everything else must be 0-diff.
OUT_OF_SCOPE="$(git diff --name-only main | grep -vE '^(core-platform-api/|app/|scripts/verify_task_018_avd\.sh$|scripts/burst_task_018_sm_m366b\.sh$)' || true)"
if [ -n "$OUT_OF_SCOPE" ]; then
  log "FAIL: TASK-018 modified files outside its ownership matrix:"
  printf '%s\n' "$OUT_OF_SCOPE"
  exit 1
fi

KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
fi
if [ -z "$KTLINT_BIN" ] || [ ! -x "$KTLINT_BIN" ]; then
  log "FAIL: Standalone ktlint-1.8.0 binary not found"
  exit 1
fi
# Scope ktlint-1.8.0 to the 20 TASK-018-owned Kotlin files (pre-existing debt elsewhere is not ours).
KT_FILES=(
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/wal/AndroidWalJournal.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectStore.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectCatalog.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/PortableProjectArchive.kt
  core-platform-api/src/test/kotlin/com/kinetix3d/platform/project/Task018PersistenceHardeningTest.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigStore.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/RemoteConfigVerifier.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticPiiRedactor.kt
  core-platform-api/src/main/kotlin/com/kinetix3d/platform/ops/DiagnosticReportBuilder.kt
  core-platform-api/src/test/kotlin/com/kinetix3d/platform/ops/Task018OpsSecurityHardeningTest.kt
  app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt
  app/src/main/java/com/kinetix3d/studio/ExportProjectPlanBuilder.kt
  app/src/main/java/com/kinetix3d/studio/DeepLinkUriSanitizer.kt
  app/src/main/java/com/kinetix3d/studio/OffscreenReaderCache.kt
  app/src/main/java/com/kinetix3d/studio/ProxyPreemptionController.kt
  app/src/main/java/com/kinetix3d/studio/ExportUriHelper.kt
  app/src/main/java/com/kinetix3d/studio/MainActivity.kt
  app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt
  app/src/test/java/com/kinetix3d/studio/Task018AppHardeningTest.kt
  core-platform-api/src/androidTest/kotlin/com/kinetix3d/platform/Task018PlatformPersistenceSmokeAndroidTest.kt
)
"$KTLINT_BIN" --relative "${KT_FILES[@]}" 2>&1 | tee "$OUT_DIR/ktlint.log"

# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full 8-Module JVM Unit Tests + Roborazzi + lintDebug
# ---------------------------------------------------------------------------
log "GATE 1: Running cargo test (17/17), 8-module JVM unit tests, Roborazzi verify, and :core-platform-api/:app lintDebug..."
cargo test --manifest-path engine-media/rust/Cargo.toml 2>&1 | tee "$OUT_DIR/cargo_test.log"
grep -q "17 passed; 0 failed" "$OUT_DIR/cargo_test.log"

./gradlew --no-daemon \
  :core-model:test \
  :core-evaluator:test \
  :core-platform-api:testDebugUnitTest \
  :engine-ai:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :app:testDebugUnitTest \
  :ui-studio:verifyRoborazziDebug \
  :core-platform-api:lintDebug \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.project.Task018PersistenceHardeningTest.xml",
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.ops.Task018OpsSecurityHardeningTest.xml",
    "app/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.studio.Task018AppHardeningTest.xml",
]


module_dirs = [
    "core-model/build/test-results/test",
    "core-evaluator/build/test-results/test",
    "core-platform-api/build/test-results/testDebugUnitTest",
    "engine-ai/build/test-results/testDebugUnitTest",
    "engine-media/build/test-results/testDebugUnitTest",
    "engine-render/build/test-results/testDebugUnitTest",
    "ui-studio/build/test-results/testDebugUnitTest",
    "app/build/test-results/testDebugUnitTest",
]


for rel in required_xmls:
    p = root / rel
    assert p.is_file(), f"Missing required JUnit XML: {rel}"
    suite = ET.parse(p).getroot()
    tests = int(suite.attrib.get("tests", "0"))
    failures = int(suite.attrib.get("failures", "0"))
    errors = int(suite.attrib.get("errors", "0"))
    assert tests > 0, f"Zero tests executed in {rel}"
    assert failures == 0 and errors == 0, f"Test failures in {rel}: failures={failures} errors={errors}"


total_tests = 0
non_roborazzi_tests = 0
roborazzi_tests = 0
platform_tests = 0
app_tests = 0
for mdir in module_dirs:
    d = root / mdir
    xmls = sorted(d.glob("TEST-*.xml")) if d.is_dir() else []
    assert xmls, f"No JUnit XMLs found in {mdir}"
    for x in xmls:
        s = ET.parse(x).getroot()
        assert int(s.attrib.get("failures", "0")) == 0 and int(s.attrib.get("errors", "0")) == 0, f"Failure in {x}"
        cnt = int(s.attrib.get("tests", "0"))
        total_tests += cnt
        if "Roborazzi" not in x.name:
            non_roborazzi_tests += cnt
        else:
            roborazzi_tests += cnt
        if mdir.startswith("core-platform-api/"):
            platform_tests += cnt
        if mdir.startswith("app/"):
            app_tests += cnt


assert platform_tests >= 101, f":core-platform-api regression: {platform_tests} < 101"
assert app_tests >= 59, f":app regression: {app_tests} < 59"
assert non_roborazzi_tests >= 2023, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 2023"
assert roborazzi_tests >= 106, f":ui-studio Roborazzi regression: {roborazzi_tests} < 106 (93/93 PNGs 0-diff)"
assert total_tests >= 2129, f"Repo-wide total regression: {total_tests} < 2129"
print(
    f"JUNIT_XML_OK core_platform_api={platform_tests} (>=101) app={app_tests} (>=59) "
    f"non_roborazzi={non_roborazzi_tests} (>=2023) roborazzi={roborazzi_tests} (>=106) total={total_tests} (>=2129)"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: APK/AAB + 16 KB ELF Alignment + :core-platform-api androidTest APK
# ---------------------------------------------------------------------------
log "GATE 2: Building APK/AAB + 16 KB ELF check + core-platform-api androidTest APK..."
./gradlew --no-daemon \
  :app:assembleDebug \
  :app:assembleRelease \
  :app:bundleRelease \
  :core-platform-api:assembleDebug \
  :core-platform-api:assembleDebugAndroidTest \
  -PkinetixAllowDebugSign=true \
  2>&1 | tee "$OUT_DIR/gradle_apk_aab.log"

python3 "$ROOT_DIR/scripts/verify_release_aab.py" \
  --json-out "$OUT_DIR/release_aab.json" \
  | tee "$OUT_DIR/release_aab.log"

TEST_APK="$ROOT_DIR/core-platform-api/build/outputs/apk/androidTest/debug/core-platform-api-debug-androidTest.apk"
if [ ! -f "$TEST_APK" ]; then
  log "FAIL: missing androidTest APK $TEST_APK"
  exit 1
fi

# ---------------------------------------------------------------------------
# Gate 3: AVD Instrumentation (Task018PlatformPersistenceSmokeAndroidTest) + Metrics Proof
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 3: Running Task018PlatformPersistenceSmokeAndroidTest on API <= 36 AVD..."
  TEST_PKG="com.kinetix3d.platform.test"
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [ -n "${AVD_SERIAL:-}" ]; then
      adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task018_out'" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
    fi
    if [ -n "${AVD_LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" >/dev/null 2>&1 || true
    fi
    if [ -n "${AVD_SERIAL:-}" ]; then
      local pm_out
      pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages "$TEST_PKG" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${TEST_PKG}"; then
        log "GATE_E_FAIL: $TEST_PKG still installed on AVD"
        return 1
      fi
      log "GATE_E_PASS: AVD cleaned, $TEST_PKG uninstalled"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [ -x "$HOME/bin/resmgr" ]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-018 Tier-2 AVD persistence smoke" 2>/dev/null || true)"
  fi

  AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"
  if [ -z "$AVD_SERIAL" ]; then
    log "FAIL: No running AVD emulator found (set SKIP_AVD=1 on headless VM)"
    exit 1
  fi
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [ "${AVD_SDK:-99}" -gt 36 ]; then
    log "FAIL: AVD API level $AVD_SDK > 36"
    exit 1
  fi

  PULLED_DIR="$OUT_DIR/avd_metrics"
  rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"

  adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$TEST_APK"
  adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task018_out && mkdir -p files/task018_out'"

  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class com.kinetix3d.platform.Task018PlatformPersistenceSmokeAndroidTest \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_logcat.txt" 2>/dev/null || true

  adb -s "$AVD_SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task018_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"

  python3 - "$PULLED_DIR" "$OUT_DIR/avd_smoke_verify.json" "$OUT_DIR/avd_logcat.txt" <<'PY'
import json
import pathlib
import sys


out_dir = pathlib.Path(sys.argv[1])
report_path = pathlib.Path(sys.argv[2])
logcat_path = pathlib.Path(sys.argv[3])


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
assert int(metrics["peak_pss_kb"]) > 0, f"Missing/zero peak_pss_kb: {metrics}"


smoke_lines = [
    line.split("TASK018_SMOKE_METRICS ", 1)[1].strip()
    for line in logcat_path.read_text(encoding="utf-8", errors="replace").splitlines()
    if "TASK018_SMOKE_METRICS " in line
]
assert smoke_lines, "TASK018_SMOKE_METRICS line missing from logcat"
smoke = json.loads(smoke_lines[-1])
smoke_keys = {"wal_ok", "project_store_ok", "archive_ok", "remote_config_ok", "diagnostic_zip_ok", "peak_pss_kb"}
assert set(smoke) == smoke_keys, f"TASK018_SMOKE_METRICS keys mismatch: {smoke}"
for key in sorted(smoke_keys - {"peak_pss_kb"}):
    assert smoke[key] is True, f"TASK018_SMOKE_METRICS {key} not true: {smoke}"
smoke_pss_kb = int(smoke["peak_pss_kb"])
assert 0 < smoke_pss_kb < 389120, f"TASK018_SMOKE_METRICS PSS exceeded 380 MB budget: {smoke_pss_kb} KB"


report = {"status": "PASS", "metrics": metrics, "smoke_metrics": smoke}
report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_018_AVD_PASS"
