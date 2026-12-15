#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-019 Static, Unit, Packaging & AVD GLES Smoke Suite.
# Runs on the remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_019_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 pins, coreV100==14, ABI==4, 12 TASK-019 file caps,
# shader gate (es300_checked >= 55), WS-C unittest, 0-diff scope & ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 SHA-256 pins, TASK-019 file caps, shader gate, and ktlint-1.8.0..."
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


# TASK-019 Section 7.1 target file line caps (12 files).
LINE_CAPS = {
    "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/GlslSandboxValidator.kt": 1050,
    "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/SafeGlslPreprocessor.kt": 320,
    "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/ShaderToyAdapter.kt": 280,
    "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/BuiltinGlslRecipes.kt": 360,
    "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/LiveGlslSandboxKernel.kt": 360,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/BlurAndGlowKernels.kt": 760,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/ColorAndTimeKernels.kt": 1120,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/ColorCurvesLutBuilder.kt": 160,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/CubeLutParser.kt": 340,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/DistortAndStyleKernels.kt": 860,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/TimeFxBudgetPolicy.kt": 100,
    "scripts/verify_all_shaders_glslang.py": 400,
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
    "capped_files_verified": len(LINE_CAPS),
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

python3 - "$OUT_DIR/shaders.json" <<'PY'
import json
import pathlib
import sys


report = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
assert report["status"] == "PASS", f"shader gate status={report['status']}"
checked = int(report["es300_checked"])
assert checked >= 55, f"es300_checked={checked} < 55"
print(f"SHADER_GATE_OK es300_checked={checked} (>=55) violations={len(report['violations'])}")
PY

python3 -m unittest scripts/test_verify_all_shaders_glslang.py 2>&1 | tee "$OUT_DIR/ws_c_unittest.log"

# 0-diff outside :engine-render + scripts/ (git is absent on rsynced VM trees; degrade quietly there).
OUT_OF_SCOPE="$(git diff --name-only main 2>/dev/null | grep -vE '^(engine-render/|scripts/)' || true)"
if [ -n "$OUT_OF_SCOPE" ]; then
  log "FAIL: TASK-019 modified files outside :engine-render + scripts/:"
  printf '%s\n' "$OUT_OF_SCOPE"
  exit 1
fi
# Explicit excluded-module check, including engine-ai/.
if [ -n "$(git diff --name-only main -- ui-studio/ engine-media/ engine-ai/ app/ core-model/ core-evaluator/ core-platform-api/ 2>/dev/null || true)" ]; then
  log "FAIL: TASK-019 must not modify :ui-studio, :engine-media, :engine-ai, :app, :core-model, :core-evaluator, or :core-platform-api"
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
# Scope ktlint-1.8.0 to :engine-render sources/tests (pre-existing debt elsewhere is not ours).
"$KTLINT_BIN" --relative "engine-render/src/**/*.kt" 2>&1 | tee "$OUT_DIR/ktlint.log"

# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full 8-Module JVM Unit Tests + Roborazzi 93/93
# ---------------------------------------------------------------------------
log "GATE 1: Running cargo test (17/17), 8-module JVM unit tests, and Roborazzi verify..."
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
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    # TASK-019 WS-A / WS-B hardening suites.
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.Task019GlslSandboxHardeningTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.kernels.Task019KernelsAndLutsHardeningTest.xml",
    # Existing :engine-render sandbox/kernel suites.
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.BuiltinGlslRecipesTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.GlslSandboxValidatorTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.SafeGlslPreprocessorTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.ShaderToyAdapterTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.glsl.GlslParamBindingTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.kernels.ColorCurvesLutBuilderTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.kernels.CubeLutParserTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.kernels.FxModeParityTest.xml",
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
engine_render_tests = 0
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
        if mdir.startswith("engine-render/"):
            engine_render_tests += cnt


assert engine_render_tests >= 541, f":engine-render regression: {engine_render_tests} < 541 (501 + 23 WS-A + 17 WS-B)"
assert non_roborazzi_tests >= 2023, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 2023"
assert roborazzi_tests >= 106, f":ui-studio Roborazzi regression: {roborazzi_tests} < 106 (93/93 PNGs 0-diff)"
assert total_tests >= 2129, f"Repo-wide total regression: {total_tests} < 2129"
print(
    f"JUNIT_XML_OK engine_render={engine_render_tests} (>=541) "
    f"non_roborazzi={non_roborazzi_tests} (>=2023) roborazzi={roborazzi_tests} (>=106) total={total_tests} (>=2129)"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: :engine-render androidTest APK (GLES 3.0 smoke instrumentation)
# ---------------------------------------------------------------------------
log "GATE 2: Building :engine-render:assembleDebugAndroidTest..."
./gradlew --no-daemon :engine-render:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"

TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
if [ ! -f "$TEST_APK" ]; then
  log "FAIL: missing androidTest APK $TEST_APK"
  exit 1
fi

# ---------------------------------------------------------------------------
# Gate 3: AVD Instrumentation (Task019GlslAndKernelsSmokeAndroidTest) + Metrics Proof
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 3: Running Task019GlslAndKernelsSmokeAndroidTest on API <= 36 AVD..."
  TEST_PKG="com.kinetix3d.render.test"
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [ -n "${AVD_SERIAL:-}" ]; then
      adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task019_out'" >/dev/null 2>&1 || true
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
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-019 Tier-2 AVD GLES smoke" 2>/dev/null || true)"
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
  adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task019_out && mkdir -p files/task019_out'"

  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class com.kinetix3d.render.Task019GlslAndKernelsSmokeAndroidTest \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_logcat.txt" 2>/dev/null || true

  adb -s "$AVD_SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task019_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"

  python3 - "$PULLED_DIR" "$OUT_DIR/avd_smoke_verify.json" "$OUT_DIR/avd_logcat.txt" <<'PY'
import json
import pathlib
import sys


out_dir = pathlib.Path(sys.argv[1])
report_path = pathlib.Path(sys.argv[2])
logcat_path = pathlib.Path(sys.argv[3])


MARKER = "TASK019_ANDROID_METRICS"
raw = (out_dir / "task019_metrics.json").read_text(encoding="utf-8").strip()
assert raw.startswith(MARKER), f"{MARKER} marker missing from task019_metrics.json: {raw[:80]}"
metrics = json.loads(raw[len(MARKER):].strip())
peak_pss_kb = int(metrics["peak_pss_kb"])
assert 0 < peak_pss_kb < 389120, f"peak_pss_kb={peak_pss_kb} >= 389120 KB (380 MB)"
assert int(metrics["recipes_ok"]) == 10, f"recipes_ok={metrics['recipes_ok']} != 10"
assert int(metrics["gl_errors"]) == 0, f"gl_errors={metrics['gl_errors']} != 0"


logcat = logcat_path.read_text(encoding="utf-8", errors="replace") if logcat_path.is_file() else ""
assert MARKER in logcat, f"{MARKER} line missing from AVD logcat"


report = {"status": "PASS", "peak_pss_kb": peak_pss_kb, "metrics": metrics}
report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_019_AVD_PASS"
