#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-012B Static, Unit, Packaging, Shader, Lint & AVD Verification Suite.
# Runs on remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.


ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"


OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_012b_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }


# ---------------------------------------------------------------------------
# Gate 0: Forbidden-5 + AndroidManifest.xml SHA-256 Pins, coreV100==14, ABI==4,
# God-File Line Caps & Unconditional glslangValidator Shader Audit
# ---------------------------------------------------------------------------
log "GATE 0: Verifying 497042d static pins, god-file caps, and GLSL shaders..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


PINNED_FILES = {
    "gradle/libs.versions.toml": "46df65a22db6bf30a37430d000157f28da95922af5f5eb16f380c3737def0788",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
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


sd_lines = len((root / "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt").read_text(encoding="utf-8").splitlines())
dag_lines = len((root / "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt").read_text(encoding="utf-8").splitlines())
if sd_lines > 1500:
    errors.append(f"StudioDialogs.kt lines={sd_lines} > 1500")
if dag_lines > 1080:
    errors.append(f"DagRenderExecutor.kt lines={dag_lines} > 1080")


report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED_FILES),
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


python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" \
  --repo-root "$ROOT_DIR" --require-glslang --json-out "$OUT_DIR/shaders.json" \
  | tee "$OUT_DIR/shaders.log"


# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full Unit Tests Across All 8 Modules + :app:lintDebug
# ---------------------------------------------------------------------------
log "GATE 1: Running Rust cargo test (17/17), unit tests across all 8 Gradle modules, and :app:lintDebug..."
cargo test --manifest-path engine-media/rust/Cargo.toml 2>&1 | tee "$OUT_DIR/cargo_test.log"
./gradlew --no-daemon \
  :core-model:test \
  :core-evaluator:test \
  :core-platform-api:testDebugUnitTest \
  :engine-ai:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :app:testDebugUnitTest \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"


python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    # Core & pre-existing invariants (6 XMLs)
    # JUnit XMLs follow class names: ModelAndCatalogTest.kt declares class OperatorCatalogTest (L13) and class ProjectStateTest (L283)
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.OperatorCatalogTest.xml",
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.ProjectStateTest.xml",
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.project.PortableProjectArchiveTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ProxyCacheManagerTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.BeatDetectorTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ThermalThrottlePolicyTest.xml",
    # TASK-011A cumulative regression suites (4 XMLs)
    "app/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.studio.ReleaseHardeningInvariantsTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.GlslEs300PortabilityTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.ReferenceCountedFboPoolTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.stage3d.PbrLightRigCubemapTest.xml",
    # TASK-011B cumulative regression suites (4 XMLs)
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.GpuCodecQuirksEnforcementTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.OfflineAudioMixerDriftTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.PtsIndexSeekIntegrationTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.HdrToneMapPolicyTest.xml",
    # TASK-011C cumulative regression suites (7 XMLs)
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.WaveformPyramidCodecTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.StreamingBeatAnalyzerTest.xml",
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.project.PortableProjectArchiveSafTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ProxyCacheManagerExtendedTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ThermalPreviewPolicyTest.xml",
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.api.ThermalStatusFlowTest.xml",
    "app/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.studio.ExportThermalWarningTest.xml",
    # TASK-012A cumulative regression suites (8 XMLs)
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.PyramidalLkOpticalFlowTrackerTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.PlanarHomographyTrackerTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.OfflineSubjectMatteEngineTest.xml",
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.AiBackendBridgeTest.xml",
    "core-evaluator/build/test-results/test/TEST-com.kinetix3d.evaluator.ExpressionRuntimeCacheTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.DagParamExpressionTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.Stage3DModelPolicyTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task012ACreatorWiringTest.xml",
    # TASK-012B new unit test suites (6 XMLs -> 35 total)
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.AudioDuckingEnvelopeTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.StreamingMultiTrackDuckingTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.BlendModeMapperTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.MultiClipExportParityTest.xml",
    "app/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.studio.ExportProjectPlanBuilderTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task012BCreatorControlsTest.xml",
]


module_dirs = [
    ("core-model/build/test-results/test", True),
    ("core-evaluator/build/test-results/test", True),
    ("core-platform-api/build/test-results/testDebugUnitTest", True),
    ("engine-ai/build/test-results/testDebugUnitTest", True),
    ("engine-media/build/test-results/testDebugUnitTest", True),
    ("engine-render/build/test-results/testDebugUnitTest", True),
    ("ui-studio/build/test-results/testDebugUnitTest", True),
    ("app/build/test-results/testDebugUnitTest", True),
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
for mdir, is_required in module_dirs:
    d = root / mdir
    xmls = sorted(d.glob("TEST-*.xml")) if d.is_dir() else []
    if is_required:
        assert xmls, f"No JUnit XMLs found in {mdir}"
    for x in xmls:
        s = ET.parse(x).getroot()
        t = int(s.attrib.get("tests", "0"))
        f = int(s.attrib.get("failures", "0"))
        e = int(s.attrib.get("errors", "0"))
        assert f == 0 and e == 0, f"Failure in {x}: failures={f} errors={e}"
        total_tests += t


assert total_tests >= 1406, (
    f"Cumulative JVM test regression: total_tests={total_tests} < 1406 "
    f"(497042d baseline 1333 + 73 TASK-012B)"
)
print(f"JUNIT_XML_OK required={len(required_xmls)} modules={len(module_dirs)} total_tests={total_tests} (>=1406)")
PY


# ---------------------------------------------------------------------------
# Gate 2: Assemble Debug + Release APKs + Release AAB (-PkinetixAllowDebugSign=true)
# & verify_release_aab.py Compliance Gate
# ---------------------------------------------------------------------------
log "GATE 2: Building Debug + Release APKs + Release AAB and running verify_release_aab.py..."
./gradlew --no-daemon \
  :app:assembleDebug \
  :app:assembleRelease \
  :app:bundleRelease \
  -PkinetixAllowDebugSign=true \
  2>&1 | tee "$OUT_DIR/gradle_apk_aab.log"


python3 "$ROOT_DIR/scripts/verify_release_aab.py" \
  --json-out "$OUT_DIR/release_aab.json" \
  | tee "$OUT_DIR/release_aab.log"


# ---------------------------------------------------------------------------
# Gate 3: Dual Debug + Release Merged Manifest Permission Audit
# ---------------------------------------------------------------------------
log "GATE 3: Auditing debug and release merged manifests..."
python3 - "$ROOT_DIR" <<'PY'
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])


def resolve_manifest(variant: str) -> pathlib.Path:
    primary = root / f"app/build/intermediates/merged_manifests/{variant}/process{variant.capitalize()}Manifest/AndroidManifest.xml"
    if primary.is_file():
        return primary
    candidates = sorted((root / f"app/build/intermediates/merged_manifests/{variant}").glob("*/AndroidManifest.xml"))
    assert candidates, f"Missing merged manifest for variant={variant}"
    return candidates[0]


manifests = [resolve_manifest("debug"), resolve_manifest("release")]
forbidden = [
    r"android\.permission\.INTERNET",
    r"android\.permission\.CAMERA",
    r"android\.permission\.RECORD_AUDIO",
    r"android\.permission\.READ_MEDIA_[A-Z_]+",
]
for mf in manifests:
    text = mf.read_text(encoding="utf-8")
    for pat in forbidden:
        m = re.search(pat, text)
        assert not m, f"Forbidden permission {m.group(0)} found in {mf}"
print(f"MANIFEST_AUDIT_OK checked={[str(m.relative_to(root)) for m in manifests]}")
PY


# ---------------------------------------------------------------------------
# Gate 4: Dead-Wire Static Audit (--check-git-base main) + 8-Module Scoped ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 4: Running audit_dead_wires.py --check-git-base main and ktlint-1.8.0..."
python3 scripts/audit_dead_wires.py --check-git-base main --json-out "$OUT_DIR/dead_wires.json" | tee "$OUT_DIR/dead_wires.log"


KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
fi
if [ -z "$KTLINT_BIN" ] || [ ! -x "$KTLINT_BIN" ]; then
  log "FAIL: Standalone ktlint binary not found at \$HOME/.cache/check-on-phone/ktlint-1.8.0 or PATH"
  exit 1
fi
"$KTLINT_BIN" --relative \
  "app/src/**/*.kt" \
  "core-evaluator/src/**/*.kt" \
  "core-model/src/**/*.kt" \
  "core-platform-api/src/**/*.kt" \
  "engine-ai/src/**/*.kt" \
  "engine-media/src/**/*.kt" \
  "engine-render/src/**/*.kt" \
  "ui-studio/src/**/*.kt" \
  2>&1 | tee "$OUT_DIR/ktlint.log"


# ---------------------------------------------------------------------------
# Gate 5: API <= 36 AVD ADB E2E Functional Smoke Suite
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 5: Running API <= 36 AVD ADB E2E functional smoke suite..."
  AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"
  if [ -z "$AVD_SERIAL" ]; then
    log "FAIL: No running AVD emulator found (start an API <= 36 AVD or set SKIP_AVD=1 on headless VM)"
    exit 1
  fi
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [ "${AVD_SDK:-99}" -gt 36 ]; then
    log "FAIL: AVD API level $AVD_SDK > 36"
    exit 1
  fi
  DEBUG_APK="${KINETIX_APK:-$(find app/build/outputs/apk/debug -maxdepth 2 -name '*.apk' | awk 'NR==1{print}')}"
  if [ -z "$DEBUG_APK" ] || [ ! -f "$DEBUG_APK" ]; then
    log "FAIL: Debug APK not found for AVD smoke suite"
    exit 1
  fi
  PKG="com.kinetix3d.studio"
  ACTIVITY="$PKG/.MainActivity"
  AVD_MEDIA_DIR="/sdcard/Movies/kinetix3d_avd_012b"
  AVD_FIXTURE_LOCAL="$OUT_DIR/avd_fixtures"
  AVD_CLIP_A_URI=""
  AVD_CLIP_B_URI=""
  mkdir -p "$AVD_FIXTURE_LOCAL"


  cleanup_avd_fixtures() {
    adb -s "$AVD_SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
    [ -n "$AVD_CLIP_A_URI" ] && adb -s "$AVD_SERIAL" shell "content delete --uri '$AVD_CLIP_A_URI'" >/dev/null 2>&1 || true
    [ -n "$AVD_CLIP_B_URI" ] && adb -s "$AVD_SERIAL" shell "content delete --uri '$AVD_CLIP_B_URI'" >/dev/null 2>&1 || true
    adb -s "$AVD_SERIAL" shell "rm -rf '$AVD_MEDIA_DIR' '/sdcard/Android/data/$PKG/files/kinetix-import-'*.mp4" >/dev/null 2>&1 || true
    adb -s "$AVD_SERIAL" shell "run-as $PKG rm -rf cache/peaks files/projects/*.tmp" >/dev/null 2>&1 || true
    adb -s "$AVD_SERIAL" shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true
    rm -rf "$AVD_FIXTURE_LOCAL"
  }
  trap cleanup_avd_fixtures EXIT INT TERM


  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "color=c=0x1e40af:s=640x360:r=30:d=3" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=3" \
    -c:v libx264 -pix_fmt yuv420p -g 15 -c:a aac -b:a 96k "$AVD_FIXTURE_LOCAL/avd_clip_a.mp4"
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i "color=c=0xd97706:s=640x360:r=30:d=3" \
    -f lavfi -i "sine=frequency=660:sample_rate=48000:duration=3" \
    -c:v libx264 -pix_fmt yuv420p -g 15 -c:a aac -b:a 96k "$AVD_FIXTURE_LOCAL/avd_clip_b.mp4"


  adb -s "$AVD_SERIAL" uninstall "$PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r "$DEBUG_APK" | tee "$OUT_DIR/avd_install.log"
  adb -s "$AVD_SERIAL" shell pm clear "$PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" shell "mkdir -p '$AVD_MEDIA_DIR'"
  adb -s "$AVD_SERIAL" push "$AVD_FIXTURE_LOCAL/avd_clip_a.mp4" "$AVD_MEDIA_DIR/avd_clip_a.mp4" >/dev/null
  adb -s "$AVD_SERIAL" push "$AVD_FIXTURE_LOCAL/avd_clip_b.mp4" "$AVD_MEDIA_DIR/avd_clip_b.mp4" >/dev/null
  for fn in avd_clip_a.mp4 avd_clip_b.mp4; do
    if ! adb -s "$AVD_SERIAL" shell content call --uri content://media/external/file \
      --method scan_file --arg "$AVD_MEDIA_DIR/$fn" >/dev/null 2>&1; then
      adb -s "$AVD_SERIAL" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
        -d "file://$AVD_MEDIA_DIR/$fn" >/dev/null 2>&1 || true
    fi
  done


  resolve_avd_uri() {
    local name="$1"
    for _ in $(seq 1 15); do
      local q out
      q="$(adb -s "$AVD_SERIAL" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
      out="$(python3 - "$name" "$q" <<'PY'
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
      )" && { printf '%s\n' "$out"; return 0; }
      sleep 1
    done
    return 1
  }


  AVD_CLIP_A_URI="$(resolve_avd_uri avd_clip_a.mp4)"
  AVD_CLIP_B_URI="$(resolve_avd_uri avd_clip_b.mp4)"


  wait_avd_latched() {
    for _ in $(seq 1 25); do
      if adb -s "$AVD_SERIAL" logcat -d -s KinetixRenderStats:D 2>/dev/null | grep -q "latched=true"; then
        return 0
      fi
      sleep 1
    done
    log "FAIL: AVD KinetixRenderStats latched=true timeout"
    return 1
  }


  wait_avd_event() {
    local pattern="$1"
    for _ in $(seq 1 25); do
      if adb -s "$AVD_SERIAL" logcat -d -s KinetixWorkflow:I 2>/dev/null | grep -q "$pattern"; then
        return 0
      fi
      sleep 1
    done
    log "FAIL: AVD missing KinetixWorkflow pattern: $pattern"
    return 1
  }


  adb -s "$AVD_SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" logcat -c


  adb -s "$AVD_SERIAL" shell am start -W -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$AVD_CLIP_A_URI" -t "video/mp4" \
    --es kinetix_import_uri "$AVD_CLIP_A_URI" --ez kinetix_autoplay true \
    --es kinetix_apply_blend_mode "overlay" >/dev/null
  wait_avd_latched
  wait_avd_event "event=blend_mode"
  PID_1="$(adb -s "$AVD_SERIAL" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$AVD_SERIAL" exec-out screencap -p > "$OUT_DIR/avd_blend_overlay.png"


  adb -s "$AVD_SERIAL" shell am start -W -n "$ACTIVITY" \
    --grant-read-uri-permission -d "$AVD_CLIP_B_URI" -t "video/mp4" \
    --es kinetix_import_uri "$AVD_CLIP_B_URI" --es kinetix_import_mode "append" \
    --es kinetix_apply_transition "Cross\\ Dissolve" >/dev/null
  wait_avd_event "event=cut_transition"
  adb -s "$AVD_SERIAL" exec-out screencap -p > "$OUT_DIR/avd_cut_transition.png"


  adb -s "$AVD_SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_toggle_reverse true >/dev/null
  wait_avd_event "event=toggle_reverse"
  adb -s "$AVD_SERIAL" exec-out screencap -p > "$OUT_DIR/avd_reverse.png"


  adb -s "$AVD_SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_insert_freeze true >/dev/null
  wait_avd_event "event=insert_freeze"
  PID_2="$(adb -s "$AVD_SERIAL" shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' || true)"
  adb -s "$AVD_SERIAL" exec-out screencap -p > "$OUT_DIR/avd_freeze.png"


  if [ -n "$PID_1" ]; then
    adb -s "$AVD_SERIAL" logcat -d -v time --pid="$PID_1" > "$OUT_DIR/avd_smoke_logcat.txt"
  else
    adb -s "$AVD_SERIAL" logcat -d -v time > "$OUT_DIR/avd_smoke_logcat.txt"
  fi
  adb -s "$AVD_SERIAL" logcat -d -v time -s ActivityManager:E > "$OUT_DIR/avd_am_errors.txt"
  cleanup_avd_fixtures
  trap - EXIT INT TERM


  python3 - "$OUT_DIR" "$PID_1" "$PID_2" <<'PY'
import os
import re
import struct
import subprocess
import sys


out_dir, pid1, pid2 = sys.argv[1], sys.argv[2].strip(), sys.argv[3].strip()
assert pid1 and pid2 and pid1 == pid2, f"AVD app PID unstable or crashed: {pid1!r} -> {pid2!r}"


def compute_mean_luma(path: str) -> float:
    try:
        from PIL import Image
        img = Image.open(path).convert("L")
        px = list(img.getdata())
        return sum(px) / max(len(px), 1)
    except ImportError:
        gray = subprocess.check_output(
            ["ffmpeg", "-v", "error", "-i", path, "-f", "rawvideo", "-pix_fmt", "gray", "-"]
        )
        return sum(gray) / max(len(gray), 1)


for name in ("avd_blend_overlay.png", "avd_cut_transition.png", "avd_reverse.png", "avd_freeze.png"):
    p = os.path.join(out_dir, name)
    assert os.path.isfile(p) and os.path.getsize(p) > 4096, f"Missing/empty AVD screenshot: {p}"
    raw = open(p, "rb").read()
    assert raw[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {p}"
    w, h = struct.unpack(">II", raw[16:24])
    assert w > 0 and h > 0, f"Invalid PNG dims {w}x{h}: {p}"
    mean_luma = compute_mean_luma(p)
    assert mean_luma > 4.0, f"AVD screenshot too dark ({mean_luma:.2f} <= 4.0): {p}"


log_text = open(os.path.join(out_dir, "avd_smoke_logcat.txt"), encoding="utf-8", errors="replace").read()
am_err_text = open(os.path.join(out_dir, "avd_am_errors.txt"), encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in log_text, "FATAL EXCEPTION detected during AVD smoke suite"
assert "ANR in com.kinetix3d.studio" not in am_err_text, "ANR detected in ActivityManager:E during AVD smoke suite"


start_re = re.compile(r"StrictMode policy violation|DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
disk_io_re = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
frame_re = re.compile(r"(?:StrictMode[^:]*:\s+|\A\s+)(?:at\s+\S+|Caused by:|Suppressed:|\.\.\.\s+\d+\s+more)", re.IGNORECASE)
strictmode_tag_re = re.compile(r"StrictMode", re.IGNORECASE)


blocks, current = [], None
for line in log_text.splitlines():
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


app_blocks = [b for b in blocks if disk_io_re.search("\n".join(b)) and "com.kinetix3d." in "\n".join(b)]
assert not app_blocks, f"StrictMode disk I/O violation on AVD (com.kinetix3d.*): {[' | '.join(b[:4]) for b in app_blocks[:3]]}"


for ev in ("event=blend_mode", "event=cut_transition", "event=toggle_reverse", "event=insert_freeze"):
    assert ev in log_text, f"Missing KinetixWorkflow logcat event: {ev}"
print(f"AVD_E2E_SMOKE_OK pid={pid1} screenshots=4 events=4 app_strict_mode_io=0 crashes=0")
PY
fi


log "VERIFY_TASK_012B_AVD_PASS"
