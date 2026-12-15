#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-016 Static, Unit, Packaging, Lint & AVD Export Smoke Suite.
# Runs on remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.


ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"


OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_016_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }


# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 Pins (1863732), coreV100==14, ABI==4,
# God-File & Split Caps, Shaders, Dead-Wires, Roborazzi 93/93 0-Diff & ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 SHA-256 pins (1863732), split caps, shaders, dead-wires, and ktlint-1.8.0..."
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
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 1080,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareExportSession.kt": 800,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt": 350,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/ExportMuxerController.kt": 250,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/GifExporter.kt": 450,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/MedianCutQuantizer.kt": 250,
    "engine-render/src/main/kotlin/com/kinetix3d/render/export/GifLzwEncoder.kt": 250,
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


# Verify 0 edits in :engine-media, :ui-studio, :app, :core-model, :core-evaluator, :core-platform-api, and 93/93 Roborazzi golden PNGs
if [ -n "$(git diff --name-only main -- ui-studio/ engine-media/ app/ core-model/ core-evaluator/ core-platform-api/ 2>/dev/null || true)" ]; then
  log "FAIL: TASK-016 must not modify :ui-studio, :engine-media, :app, :core-model, :core-evaluator, or :core-platform-api"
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
# Scope ktlint-1.8.0 to TASK-016 target modules (:ui-studio has 605 pre-existing violations on main @ 1863732)
"$KTLINT_BIN" --relative \
  "engine-ai/src/**/*.kt" \
  "engine-render/src/**/*.kt" \
  2>&1 | tee "$OUT_DIR/ktlint.log"


# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full 8-Module JVM Unit Tests + Roborazzi Verify
# ---------------------------------------------------------------------------
log "GATE 1: Running cargo test (17/17), 8-module JVM unit tests, Roborazzi verify, and :engine-render/:engine-ai/:app lintDebug..."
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
  :engine-ai:lintDebug \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"


python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.ExportMuxerGateTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.ExportRangePolicyTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.GifExporterTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.MultiClipExportParityTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.MultiClipExportTimelineTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.Task016ExportHardeningTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.AiBackendBridgeTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.OfflineSubjectMatteEngineTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.PlanarHomographyTrackerTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.PyramidalLkOpticalFlowTrackerTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.Task016AiHardeningTest.xml",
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
engine_ai_tests = 0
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
        if mdir.startswith("engine-ai/"):
            engine_ai_tests += cnt


assert engine_render_tests >= 453, f":engine-render regression: {engine_render_tests} < 453"
assert engine_ai_tests >= 53, f":engine-ai regression: {engine_ai_tests} < 53"
assert non_roborazzi_tests >= 1925, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 1925"
assert total_tests >= 2031, f"Repo-wide total regression: {total_tests} < 2031"
print(
    f"JUNIT_XML_OK engine_render={engine_render_tests} (>=453) engine_ai={engine_ai_tests} (>=53) "
    f"non_roborazzi={non_roborazzi_tests} (>=1925) total={total_tests} (>=2031)"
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
# Gate 3: AVD Instrumentation (Task016ExportSmokeAndroidTest) + ffprobe MP4/GIF Proof
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 3: Running Task016ExportSmokeAndroidTest on API <= 36 AVD..."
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
      adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task016 files/task016_out'" >/dev/null 2>&1 || true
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
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-016 Tier-2 AVD export smoke" 2>/dev/null || true)"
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


  CLIP_A="$OUT_DIR/clip_a.mp4"
  CLIP_B="$OUT_DIR/clip_b.mp4"
  PULLED_DIR="$OUT_DIR/avd_exports"
  rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"


  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "testsrc2=size=640x360:rate=30:duration=2.0" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=2.0" \
    -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k -ac 2 "$CLIP_A"
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "smptebars=size=640x360:rate=30:duration=2.0" \
    -f lavfi -i "sine=frequency=880:sample_rate=48000:duration=2.0" \
    -c:v libx264 -pix_fmt yuv420p -g 30 -c:a aac -b:a 128k -ac 2 "$CLIP_B"


  adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$TEST_APK"
  tar -cf - -C "$OUT_DIR" clip_a.mp4 clip_b.mp4 \
    | adb -s "$AVD_SERIAL" shell -T "run-as $TEST_PKG sh -c 'rm -rf files/task016 files/task016_out && mkdir -p files/task016 files/task016_out && tar -xf - -C files/task016'"


  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class com.kinetix3d.render.export.Task016ExportSmokeAndroidTest \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_instrument.log"


  adb -s "$AVD_SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task016_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"


  python3 - "$PULLED_DIR" "$OUT_DIR/avd_export_verify.json" <<'PY'
import json
import pathlib
import subprocess
import sys


out_dir = pathlib.Path(sys.argv[1])
report_path = pathlib.Path(sys.argv[2])


def ffprobe_streams(path: pathlib.Path):
    proc = subprocess.run(
        ["ffprobe", "-v", "error", "-print_format", "json", "-show_streams", "-show_format", str(path)],
        capture_output=True, text=True, check=True,
    )
    return json.loads(proc.stdout)


mc = ffprobe_streams(out_dir / "multiclip_transition.mp4")
mc_types = {s["codec_type"] for s in mc["streams"]}
assert {"video", "audio"}.issubset(mc_types), f"Missing A/V streams in multiclip_transition.mp4: {mc_types}"


cq = ffprobe_streams(out_dir / "cq_fallback.mp4")
cq_v = [s for s in cq["streams"] if s["codec_type"] == "video"]
assert cq_v and int(cq_v[0].get("has_b_frames", 0)) == 0, f"Unexpected B-frames in cq_fallback.mp4: {cq_v}"


gif_bytes = (out_dir / "streaming_reused_buf.gif").read_bytes()
assert gif_bytes[:6] == b"GIF89a" and len(gif_bytes) > 64, "Invalid GIF89a output"


metrics = json.loads((out_dir / "task016_metrics.json").read_text(encoding="utf-8"))
assert int(metrics["multiclip_frames"]) >= 60, f"Unexpected multiclip_frames: {metrics}"
assert int(metrics["multiclip_audio_frames"]) > 0, f"Expected muxed audio frames: {metrics}"
assert int(metrics["gif_frames"]) > 0, f"Expected GIF frames: {metrics}"
assert int(metrics["cancel_leftovers"]) == 0, f"Cancel leftovers detected: {metrics}"


report = {"status": "PASS", "metrics": metrics, "mc_streams": sorted(mc_types)}
report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY


  trap - EXIT INT TERM
  cleanup_avd
fi


log "VERIFY_TASK_016_AVD_PASS"
