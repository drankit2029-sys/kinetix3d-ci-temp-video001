#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-017 Static, Unit, Packaging, Lint & AVD Stage3D/Sim/Text2D Smoke Suite.
# Runs on remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_017_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 Pins (7d3dd72), coreV100==14, ABI==4,
# Exact File Caps, Shaders, Dead-Wires, Roborazzi 93/93 0-Diff & ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 SHA-256 pins (7d3dd72), file caps, shaders, dead-wires, and ktlint-1.8.0..."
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
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt": 1500,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 990,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/WboitPass.kt": 320,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/Stage3DEngine.kt": 670,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/GlbValidator.kt": 920,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/GltfModelLoader.kt": 195,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/PbrLightRig.kt": 450,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/Camera3DController.kt": 310,
    "engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/AlphaOverCompositePass.kt": 175,
    "engine-render/src/main/kotlin/com/kinetix3d/render/sim/Particles3DKernel.kt": 380,
    "engine-render/src/main/kotlin/com/kinetix3d/render/sim/Particles3DSolver.kt": 710,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/Particles2DKernel.kt": 440,
    "engine-render/src/main/kotlin/com/kinetix3d/render/kernels/ParticleBudgetPolicy.kt": 65,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/GlyphAtlasCache.kt": 420,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/GlyphShaper.kt": 270,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/TextRangeSelector.kt": 410,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/Text2DKernel.kt": 720,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/Text2DLayoutEngine.kt": 420,
    "engine-render/src/main/kotlin/com/kinetix3d/render/text/Text2DShaders.kt": 190,
    "engine-render/src/androidTest/kotlin/com/kinetix3d/render/stage3d/Task017Stage3DSimTextSmokeAndroidTest.kt": 400,
    "engine-render/src/test/kotlin/com/kinetix3d/render/stage3d/Task017Stage3DHardeningTest.kt": 520,
    "engine-render/src/test/kotlin/com/kinetix3d/render/sim/Task017SimHardeningTest.kt": 440,
    "engine-render/src/test/kotlin/com/kinetix3d/render/text/Task017Text2DHardeningTest.kt": 540,
    "scripts/verify_task_017_avd.sh": 480,
    "scripts/burst_task_017_sm_m366b.sh": 340,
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


render_gradle = (root / "engine-render/build.gradle.kts").read_text(encoding="utf-8")
if "testInstrumentationRunner" not in render_gradle:
    errors.append("TASK-016 prerequisite missing: testInstrumentationRunner not found in engine-render/build.gradle.kts")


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

# Verify 0 edits outside :engine-render + scripts/verify_task_017_avd.sh + scripts/burst_task_017_sm_m366b.sh
if [ -n "$(git diff --name-only main -- ui-studio/ engine-media/ engine-ai/ app/ core-model/ core-evaluator/ core-platform-api/ engine-render/build.gradle.kts engine-render/src/main/kotlin/com/kinetix3d/render/export/ engine-render/src/test/kotlin/com/kinetix3d/render/export/ engine-render/src/androidTest/kotlin/com/kinetix3d/render/export/ 2>/dev/null || true)" ]; then
  log "FAIL: TASK-017 must not modify sibling modules or engine-render/export/"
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
# Scope ktlint-1.8.0 to TASK-017 target module (:ui-studio has pre-existing style debt on main @ 7d3dd72)
"$KTLINT_BIN" --relative \
  "engine-render/src/**/*.kt" \
  2>&1 | tee "$OUT_DIR/ktlint.log"

# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full 8-Module JVM Unit Tests + Roborazzi + lintDebug
# ---------------------------------------------------------------------------
log "GATE 1: Running cargo test (17/17), 8-module JVM unit tests, Roborazzi verify, and :engine-render/:app lintDebug..."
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
  :engine-render:lintDebug \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.stage3d.Task017Stage3DHardeningTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.sim.Task017SimHardeningTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.text.Task017Text2DHardeningTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.stage3d.GlbValidatorTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.stage3d.Camera3DControllerTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.stage3d.PbrLightRigCubemapTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.sim.Particles3DScrubDeterminismTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.Phase5BudgetPolicyTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.TextRangeSelectorTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.text.Text2DKernelParamTest.xml",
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
        if mdir.startswith("engine-render/"):
            engine_render_tests += cnt


assert engine_render_tests >= 501, f":engine-render regression: {engine_render_tests} < 501"
assert non_roborazzi_tests >= 1973, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 1973"
assert total_tests >= 2079, f"Repo-wide total regression: {total_tests} < 2079"
print(
    f"JUNIT_XML_OK engine_render={engine_render_tests} (>=501) "
    f"non_roborazzi={non_roborazzi_tests} (>=1973) total={total_tests} (>=2079)"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: APK/AAB + 16 KB ELF Alignment + :engine-render:assembleDebugAndroidTest
# ---------------------------------------------------------------------------
log "GATE 2: Building APK/AAB + 16 KB ELF check + engine-render androidTest APK..."
./gradlew --no-daemon \
  :app:assembleDebug \
  :app:assembleRelease \
  :app:bundleRelease \
  :engine-render:assembleDebugAndroidTest \
  -PkinetixAllowDebugSign=true \
  2>&1 | tee "$OUT_DIR/gradle_apk_aab.log"

python3 "$ROOT_DIR/scripts/verify_release_aab.py" \
  --json-out "$OUT_DIR/release_aab.json" \
  | tee "$OUT_DIR/release_aab.log"

# ---------------------------------------------------------------------------
# Gate 3: AVD Instrumentation (Task017Stage3DSimTextSmokeAndroidTest) + Metrics Proof
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 3: Running Task017Stage3DSimTextSmokeAndroidTest on API <= 36 AVD..."
  TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
  TEST_PKG="com.kinetix3d.render.test"
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [ -n "${AVD_SERIAL:-}" ]; then
      adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task017_out'" >/dev/null 2>&1 || true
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
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-017 Tier-2 AVD GLES smoke" 2>/dev/null || true)"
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
  adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task017_out && mkdir -p files/task017_out'"

  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class com.kinetix3d.render.stage3d.Task017Stage3DSimTextSmokeAndroidTest \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_instrument.log"

  adb -s "$AVD_SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task017_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"

  python3 - "$PULLED_DIR" "$OUT_DIR/avd_smoke_verify.json" <<'PY'
import json
import pathlib
import sys


out_dir = pathlib.Path(sys.argv[1])
report_path = pathlib.Path(sys.argv[2])


metrics = json.loads((out_dir / "task017_metrics.json").read_text(encoding="utf-8"))
assert bool(metrics["wboit_fbo_complete"]), f"WBOIT FBO incomplete (check EXT_color_buffer_float/GLES 3.2): {metrics}"
assert int(metrics["wboit_nonzero_pixels"]) > 0, f"WBOIT produced zero pixels: {metrics}"
assert int(metrics["wboit_gl_errors"]) == 0, f"WBOIT GL errors: {metrics}"
assert int(metrics["particles2d_nonzero_pixels"]) > 0, f"Particles2D produced zero pixels: {metrics}"
assert int(metrics["text2d_nonzero_pixels"]) > 0, f"Text2D produced zero pixels: {metrics}"
assert isinstance(metrics["wboit_used_separatei"], bool), f"Missing wboit_used_separatei bool: {metrics}"
assert int(metrics["stage3d_initial_width"]) > 0 and int(metrics["stage3d_initial_height"]) > 0, f"Stage3D initial alloc failed: {metrics}"
assert int(metrics["stage3d_resized_width"]) > int(metrics["stage3d_initial_width"]) and int(metrics["stage3d_resized_height"]) > int(metrics["stage3d_initial_height"]), f"Stage3D resize did not grow target: {metrics}"
assert bool(metrics["cubemap_rb_ok"]), f"Cubemap R/B channel check failed: {metrics}"
assert int(metrics["peak_pss_kb"]) > 0, f"Missing/zero peak_pss_kb: {metrics}"


report = {"status": "PASS", "metrics": metrics}
report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_017_AVD_PASS"
