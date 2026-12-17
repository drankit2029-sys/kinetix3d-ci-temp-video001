#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-031 Static, Unit, Roborazzi, Lint & AVD Smoke Suite (SKIP_AVD=1 on headless VM).
# Gate 0: disk headroom, Protected-6 pins, coreV100, ABI, TASK-031 §5 caps, overlap, ktlint delta,
# shaders, Espresso-free UI smoke and UI-framework-free hardware smoke. Gate 1: 8-module JVM tests +
# Roborazzi + lintDebug floors. Gate 2: androidTest APK. Gate 3: both TASK-031 androidTest classes on
# an API <= 36 AVD with PSS sampling and task031_ui_metrics.json / task031_metrics.json validation.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_031_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# TASK-031 §1.3: pre-flight VM disk headroom reclaim BEFORE Gradle or the AVD.
log "PRE-FLIGHT: reclaiming stale TASK-02x/03x temp artifacts and checking disk headroom..."
rm -rf /tmp/kinetix_task02* /tmp/kinetix_task03* /tmp/kinetix-task-0*-burst 2>/dev/null || true
find "$ROOT_DIR/build" -maxdepth 1 -name 'verify_task_0*_avd' -mtime +1 -exec rm -rf {} + 2>/dev/null || true
NEED_KB=$((5 * 1024 * 1024)) # 5 GB
avail_kb() { df -Pk "$1" 2>/dev/null | awk 'NR==2 {print $4}'; }
AVAIL_ROOT=$(avail_kb /); AVAIL_WORK=$(avail_kb "$ROOT_DIR")
if [ -z "$AVAIL_ROOT" ] || [ -z "$AVAIL_WORK" ] || [ "$AVAIL_ROOT" -lt "$NEED_KB" ] || [ "$AVAIL_WORK" -lt "$NEED_KB" ]; then
  log "WARN: disk headroom below 5 GB (/: ${AVAIL_ROOT:-?} KB, $ROOT_DIR: ${AVAIL_WORK:-?} KB); pruning Gradle caches..."
  rm -rf "$HOME"/.gradle/caches/build-cache-* 2>/dev/null || true
  find "$HOME/.gradle/daemon" -name '*.log' -type f -mtime +1 -delete 2>/dev/null || true
  AVAIL_ROOT=$(avail_kb /); AVAIL_WORK=$(avail_kb "$ROOT_DIR")
  if [ "$AVAIL_ROOT" -lt "$NEED_KB" ] || [ "$AVAIL_WORK" -lt "$NEED_KB" ]; then
    log "WARN: still below 5 GB after prune (/: $AVAIL_ROOT KB, work: $AVAIL_WORK KB); continuing"
  fi
fi
log "DISK_HEADROOM_CHECKED /: $((AVAIL_ROOT / 1024)) MB, $ROOT_DIR: $((AVAIL_WORK / 1024)) MB"

# :engine-media builds the Rust JNI lib via cargo-ndk: expose cargo and the SDK NDK on a bare VM.
if ! command -v cargo >/dev/null 2>&1 && [ -x "$HOME/.cargo/bin/cargo" ]; then
  export PATH="$HOME/.cargo/bin:$PATH"
fi
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1 || true)"
  [ -n "$SDK_DIR" ] || SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)"
    export ANDROID_NDK_HOME
  fi
fi

GIT_BASE="${GIT_BASE:-5575554}"
UI_TEST_PKG="com.kinetix3d.ui.test"
UI_TEST_CLASS="com.kinetix3d.ui.Task031UiSmokeAndroidTest"
HW_TEST_CLASS="com.kinetix3d.ui.Task031HardwareSmokeAndroidTest"
UI_TEST_KT="ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031UiSmokeAndroidTest.kt"
HW_TEST_KT="ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031HardwareSmokeAndroidTest.kt"
UI_TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
PSS_LIMIT_KB=389120 # 380 MB
# TASK-031 §5 inventory (10 lane + 4 QA): exact scope + ktlint fallback list.
TASK031_FILES="
engine-media/src/main/kotlin/com/kinetix3d/media/AudioPlayback.kt
engine-media/src/main/kotlin/com/kinetix3d/media/WaveformGenerator.kt
engine-ai/src/main/kotlin/com/kinetix3d/ai/VideoFrameSampler.kt
engine-media/src/test/kotlin/com/kinetix3d/media/Task031AudioSeekAndWaveformTest.kt
engine-ai/src/test/kotlin/com/kinetix3d/ai/Task031VideoFrameSamplerSafTest.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/state/PlaybackCoordinator.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/StarterTemplateGallerySheet.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task031PlaybackAndSheetA11yTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031UiSmokeAndroidTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031HardwareSmokeAndroidTest.kt
scripts/verify_task_031_avd.sh
scripts/burst_task_031_sm_m366b.sh
"

# TASK-028/029/030 owned files in full; TASK-027 derived from git (Task027*/scripts/*_task_027_*).
TASK027_FILES="$(git ls-tree -r --name-only "$GIT_BASE" 2>/dev/null | grep -E 'Task027|task_027' || true)"
TASK028_FILES="
gradle/libs.versions.toml
ui-studio/build.gradle.kts
core-platform-api/build.gradle.kts
engine-media/build.gradle.kts
engine-render/build.gradle.kts
app/src/test/java/com/kinetix3d/studio/Task028DependencyAndManifestGuardTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task028ComposeSdk37SmokeAndroidTest.kt
scripts/verify_task_028_avd.sh
scripts/burst_task_028_sm_m366b.sh
"
TASK029_FILES="
engine-render/src/main/kotlin/com/kinetix3d/render/DagScenePassHandlers.kt
engine-render/src/main/kotlin/com/kinetix3d/render/stage3d/Stage3DEngine.kt
engine-render/src/main/kotlin/com/kinetix3d/render/Phase2Kernels.kt
engine-render/src/main/kotlin/com/kinetix3d/render/export/TransitionCompositor.kt
engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt
engine-render/consumer-rules.pro
engine-render/src/test/kotlin/com/kinetix3d/render/Task029Stage3DAndTransitionParityTest.kt
app/build.gradle.kts
app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/ExportStudioSheet.kt
app/src/test/java/com/kinetix3d/studio/Task029AppHardeningTest.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task029ExportTouchTargetTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task029HardwareSmokeAndroidTest.kt
scripts/verify_task_029_avd.sh
scripts/burst_task_029_sm_m366b.sh
"
TASK030_FILES="
engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareExportSession.kt
engine-render/src/test/kotlin/com/kinetix3d/render/Task030MultiLayerExportPlanTest.kt
core-platform-api/src/main/kotlin/com/kinetix3d/platform/api/MediaImportApiManager.kt
app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt
app/proguard-rules.pro
core-platform-api/src/test/kotlin/com/kinetix3d/platform/api/Task030MediaImportSafTest.kt
app/src/test/java/com/kinetix3d/studio/Task030ExportServiceHardeningTest.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/PresetPackageManager.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/PrivacyComplianceSheet.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/Stage3dParticlesGlslSection.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task030SecondarySheetA11yTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task030HardwareSmokeAndroidTest.kt
scripts/verify_task_030_avd.sh
scripts/burst_task_030_sm_m366b.sh
"

# Touched/new TASK-031 .kt files for ktlint: derived from git when available.
TOUCHED_KT=()
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  mapfile -t TOUCHED_KT < <(git diff --name-only "$GIT_BASE" -- '*.kt' 2>/dev/null; git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null)
fi
[ "${#TOUCHED_KT[@]}" -gt 0 ] || { mapfile -t TOUCHED_KT < <(printf '%s\n' "$TASK031_FILES" | grep '\.kt$'); }

# Single cross-process Gradle serializer: every ./gradlew call goes through here.
run_gradle() { flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 "$@"; }

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 pins, coreV100==14, ABI==4, TASK-031 §5 wc -l caps.
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 pins, coreV100, ABI and the TASK-031 caps..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" "$GIT_BASE" <<'PY'
import hashlib
import json
import pathlib
import re
import subprocess
import sys

root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])
git_base = sys.argv[3]

PINNED = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "gradle/libs.versions.toml": "e7cef92bd138ffff8354db9f6dbc78ba4db99173e7f79cbe51836c8274d4713f",
}
CAPS = {
    "engine-media/src/main/kotlin/com/kinetix3d/media/AudioPlayback.kt": 865,
    "engine-media/src/main/kotlin/com/kinetix3d/media/WaveformGenerator.kt": 365,
    "engine-ai/src/main/kotlin/com/kinetix3d/ai/VideoFrameSampler.kt": 255,
    "engine-media/src/test/kotlin/com/kinetix3d/media/Task031AudioSeekAndWaveformTest.kt": 190,
    "engine-ai/src/test/kotlin/com/kinetix3d/ai/Task031VideoFrameSamplerSafTest.kt": 165,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/PlaybackCoordinator.kt": 240,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt": 2280,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt": 765,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StarterTemplateGallerySheet.kt": 355,
    "ui-studio/src/test/kotlin/com/kinetix3d/ui/Task031PlaybackAndSheetA11yTest.kt": 250,
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031UiSmokeAndroidTest.kt": 190,
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task031HardwareSmokeAndroidTest.kt": 160,
    "scripts/verify_task_031_avd.sh": 480,
    "scripts/burst_task_031_sm_m366b.sh": 275,
}

errors = []
for rel, expected in PINNED.items():
    p = root / rel
    data = None
    if p.is_file():
        data = p.read_bytes()
    elif (root / ".git").exists():
        try:
            data = subprocess.run(
                ["git", "-C", str(root), "show", f"{git_base}:{rel}"], capture_output=True, check=True
            ).stdout
        except Exception:
            data = None
    if data is None:
        errors.append(f"Missing pinned file: {rel}")
        continue
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected:
        errors.append(f"SHA-256 drift in {rel}: actual={actual} expected={expected}")

schema = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema, re.DOTALL)
core_n = len([x for x in m_core.group(1).split(",") if x.strip()]) if m_core else 0
if core_n != 14:
    errors.append(f"KinetixOperatorCatalog.coreV100.size={core_n} != 14")

rust = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
m_abi = re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*(\d+)\s*;", rust)
abi_n = int(m_abi.group(1)) if m_abi else -1
if abi_n != 4:
    errors.append(f"KINETIX_AUDIO_ABI_VERSION={abi_n} != 4")

counts = {}
for rel, cap in CAPS.items():
    p = root / rel
    if not p.is_file():
        errors.append(f"Missing capped file: {rel}")
        continue
    n = len(p.read_text(encoding="utf-8").splitlines())
    counts[rel] = n
    if n > cap:
        errors.append(f"Line cap exceeded in {rel}: {n} > {cap}")

report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED),
    "coreV100_size": core_n,
    "kinetix_audio_abi_version": abi_n,
    "capped_files_verified": len(CAPS),
    "line_counts": counts,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps({"status": report["status"], "coreV100_size": core_n, "abi_version": abi_n,
                  "capped_files_verified": len(CAPS), "errors": errors}, indent=2))
if errors:
    raise SystemExit(1)
PY

# UI smoke must stay Espresso-free; hardware smoke must stay free of Compose test rules and UI-test framework.
if grep -nE '[Ee]spresso' "$UI_TEST_KT"; then
  log "FAIL: $UI_TEST_KT must stay Espresso-free"
  exit 1
fi
log "UI_SMOKE_ESPRESSO_FREE_PASS"
if grep -nE 'createAndroidComposeRule|createComposeRule|androidx\.compose\.ui\.test\.junit4|[Ee]spresso' "$HW_TEST_KT"; then
  log "FAIL: $HW_TEST_KT must stay free of compose test rules and UI-test framework calls"
  exit 1
fi
log "HARDWARE_SMOKE_UI_FRAMEWORK_FREE_PASS"

# Zero overlap with TASK-027/028/029/030 owned files and an exact TASK-031 scope check.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  CHANGED_FILES="$(git diff --name-only "$GIT_BASE"..HEAD 2>/dev/null || git diff --name-only "$GIT_BASE" 2>/dev/null || true)"
  CHANGED_FILES="$( { printf '%s\n' "$CHANGED_FILES"; git ls-files --others --exclude-standard 2>/dev/null; } | sed '/^$/d' | sort -u )"
  OVERLAP=""; OUT_OF_SCOPE=""
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    printf '%s\n%s\n%s\n%s\n' "$TASK027_FILES" "$TASK028_FILES" "$TASK029_FILES" "$TASK030_FILES" | grep -Fxq "$f" && OVERLAP+="$f"$'\n'
    printf '%s\n' "$TASK031_FILES" | grep -Fxq "$f" || OUT_OF_SCOPE+="$f"$'\n'
  done <<< "$CHANGED_FILES"
  if [ -n "$OVERLAP" ]; then log "FAIL: TASK-031 overlaps TASK-027/028/029/030 owned files:"; printf '%s' "$OVERLAP"; exit 1; fi
  if [ -n "$OUT_OF_SCOPE" ]; then log "FAIL: TASK-031 modified files outside its owned files:"; printf '%s' "$OUT_OF_SCOPE"; exit 1; fi
  log "ZERO_OVERLAP_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) files vs $GIT_BASE, 0 TASK-027/028/029/030 files touched)"
else
  log "WARN: git not available; zero-overlap diff skipped (ktlint runs on the explicit TASK-031 list)"
fi

# Gate 0 ktlint DELTA vs GIT_BASE: 0 violations on new files, no increase on modified files.
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"; [ -x "$KTLINT_BIN" ] || KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
[ -n "$KTLINT_BIN" ] && [ -x "$KTLINT_BIN" ] || { log "FAIL: Standalone ktlint-1.8.0 binary not found"; exit 1; }
kt_count() { "$KTLINT_BIN" --relative "$1" 2>/dev/null | grep -cE '^.+:[0-9]+:[0-9]+: ' || true; }
BASE_TMP="$ROOT_DIR/.ktlint_base"; rm -rf "$BASE_TMP"; mkdir -p "$BASE_TMP"; FAIL=0
printf '%-100s %5s %5s\n' KTLINT_FILE MAIN HEAD
for f in "${TOUCHED_KT[@]}"; do
  [ -f "$f" ] || { log "FAIL: missing touched/new .kt file: $f"; exit 1; }; H=$(kt_count "$f"); M=NEW
  if git cat-file -e "$GIT_BASE:$f" 2>/dev/null; then
    mkdir -p "$BASE_TMP/${f%/*}"; git show "$GIT_BASE:$f" > "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
    [ "$H" -le "$M" ] || FAIL=1
  else [ "$H" -eq 0 ] || FAIL=1; fi
  printf '%-100s %5s %5s\n' "$f" "$M" "$H"
done; rm -rf "$BASE_TMP"
[ "$FAIL" -eq 0 ] || { log "FAIL: NEW ktlint violations vs $GIT_BASE (see table)"; exit 1; }
log "KTLINT_DELTA_PASS: 0 violations on new files, no increase vs $GIT_BASE (${#TOUCHED_KT[@]} files)"

# Shader portability gate: status == PASS and violation_count == 0.
SHADER_ARGS=(--repo-root "$ROOT_DIR" --json-out "$OUT_DIR/shaders.json")
if command -v glslangValidator >/dev/null 2>&1; then SHADER_ARGS+=(--require-glslang); fi
python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" "${SHADER_ARGS[@]}" | tee "$OUT_DIR/shaders.log"
python3 - "$OUT_DIR/shaders.json" <<'PY'
import json
import pathlib
import sys

report = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
assert report["status"] == "PASS", f"shader gate status={report['status']}"
assert int(report["violation_count"]) == 0, f"shader violation_count={report['violation_count']}"
print(f"SHADER_GATE_OK es300_checked={report['es300_checked']} violation_count=0")
PY

# ---------------------------------------------------------------------------
# Gate 1: 8-module JVM unit tests + :ui-studio Roborazzi verify + lintDebug.
# new_task031 >= 15 (audio >= 5, saf >= 4, a11y >= 6), non_roborazzi >= 2,315 + new,
# :ui-studio >= 837 + new_ui, roborazzi >= 106 (93/93 PNGs 0-diff), total >= 2,421 + new, 0 failures.
# ---------------------------------------------------------------------------
log "GATE 1: Running 8-module JVM unit tests, Roborazzi verify and :ui-studio lintDebug..."
run_gradle \
  :core-model:test \
  :core-evaluator:test \
  :core-platform-api:testDebugUnitTest \
  :engine-ai:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :app:testDebugUnitTest \
  :ui-studio:verifyRoborazziDebug \
  :ui-studio:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path(sys.argv[1])
required = {
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.Task031AudioSeekAndWaveformTest.xml": 5,
    "engine-ai/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ai.Task031VideoFrameSamplerSafTest.xml": 4,
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task031PlaybackAndSheetA11yTest.xml": 6,
}
mods = [
    "core-model/build/test-results/test", "core-evaluator/build/test-results/test",
    "core-platform-api/build/test-results/testDebugUnitTest", "engine-ai/build/test-results/testDebugUnitTest",
    "engine-media/build/test-results/testDebugUnitTest", "engine-render/build/test-results/testDebugUnitTest",
    "ui-studio/build/test-results/testDebugUnitTest", "app/build/test-results/testDebugUnitTest",
]

def suite(x):
    s = ET.parse(x).getroot()
    assert int(s.attrib.get("failures", 0)) == 0 and int(s.attrib.get("errors", 0)) == 0, f"Failure in {x}"
    return int(s.attrib.get("tests", 0))

for rel, floor in required.items():
    p = root / rel
    assert p.is_file(), f"Missing required JUnit XML: {rel}"
    n = suite(p)
    assert n >= floor, f"{rel} has {n} tests < {floor}"
xmls = [x for m in mods for x in sorted((root / m).glob("TEST-*.xml"))]
assert xmls, "No JUnit XMLs found in the 8-module result dirs"
counts = [(x, suite(x)) for x in xmls]
total = sum(c for _, c in counts)
robo = sum(c for x, c in counts if "Roborazzi" in x.name)
non_robo = total - robo
new = sum(c for x, c in counts if "Roborazzi" not in x.name and "Task031" in x.name)
new_ui = sum(c for x, c in counts if "Roborazzi" not in x.name and "Task031" in x.name and "ui-studio/build/test-results" in str(x))
ui_studio = sum(c for x, c in counts if "ui-studio/build/test-results" in str(x))
goldens = len(sorted((root / "ui-studio/src/test/snapshots/images").glob("*.png")))
assert goldens == 93, f"Roborazzi golden PNG count {goldens} != 93"
assert new >= 15, f"new TASK-031 JVM tests {new} < 15"
assert new_ui >= 6, f"new TASK-031 :ui-studio tests {new_ui} < 6"
assert ui_studio >= 837 + new_ui, f":ui-studio {ui_studio} < {837 + new_ui}"
assert non_robo >= 2315 + new, f"non-Roborazzi {non_robo} < {2315 + new} (2,315 + new_task031)"
assert robo >= 106, f"roborazzi {robo} < 106 (93/93 PNGs verified)"
assert total >= 2421 + new, f"total {total} < {2421 + new} (2,421 + new_task031)"
print(f"JUNIT_XML_OK ui_studio={ui_studio} (>={837 + new_ui}) non_roborazzi={non_robo} (>={2315 + new}) "
      f"roborazzi={robo} (>=106, 93/93 PNGs 0-diff) total={total} (>={2421 + new}) new_task031={new} (>=15)")
PY

# ---------------------------------------------------------------------------
# Gate 2: :ui-studio androidTest APK (Task031UiSmokeAndroidTest + Task031HardwareSmokeAndroidTest).
# ---------------------------------------------------------------------------
log "GATE 2: Building :ui-studio androidTest APK..."
run_gradle :ui-studio:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
[ -f "$UI_TEST_APK" ] || { log "FAIL: missing androidTest APK $UI_TEST_APK"; exit 1; }

# ---------------------------------------------------------------------------
# Gate 3: AVD API <= 36 instrumentation of both TASK-031 smoke classes + PSS/metrics proof.
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" = "1" ]; then
  log "SKIP_AVD=1: AVD smoke matrix skipped (headless VM)."
else
  log "GATE 3: Running Task031UiSmokeAndroidTest + Task031HardwareSmokeAndroidTest on API <= 36 AVD..."
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell "run-as $UI_TEST_PKG sh -c 'rm -rf files/task031_out'" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$UI_TEST_PKG" >/dev/null 2>&1 || true
    fi
    if [[ -n "${AVD_LEASE_ID:-}" ]] && [[ -x "$HOME/bin/resmgr" ]]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" || true
    fi
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      local pm_out
      pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages "$UI_TEST_PKG" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${UI_TEST_PKG}"; then
        log "GATE_E_FAIL: $UI_TEST_PKG still installed on AVD"
        return 1
      fi
      log "GATE_E_PASS: AVD cleaned, $UI_TEST_PKG uninstalled"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [[ -x "$HOME/bin/resmgr" ]]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-031 AVD smoke matrix" 2>/dev/null || true)"
  fi

  AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"
  [ -n "$AVD_SERIAL" ] || { log "FAIL: No running AVD emulator found (set SKIP_AVD=1 on headless VM)"; exit 1; }
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  [ "${AVD_SDK:-99}" -le 36 ] || { log "FAIL: AVD API level $AVD_SDK > 36"; exit 1; }
  log "AVD $AVD_SERIAL API ${AVD_SDK}"
  adb -s "$AVD_SERIAL" shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard" >/dev/null 2>&1 || true

  adb -s "$AVD_SERIAL" uninstall "$UI_TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$UI_TEST_APK" | tee "$OUT_DIR/avd_install.log"
  grep -q "Success" "$OUT_DIR/avd_install.log" || { log "FAIL: $UI_TEST_PKG install failed"; exit 1; }

  sample_pss_peak() {
    local pkg="$1" bg_pid="$2" peak=0 samples=0 pid="" total
    for _ in $(seq 1 100); do
      pid="$(adb -s "$AVD_SERIAL" shell pidof "$pkg" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
      [ -n "$pid" ] && break
      kill -0 "$bg_pid" 2>/dev/null || break
      sleep 0.1
    done
    while [ -n "$pid" ]; do
      total="$(adb -s "$AVD_SERIAL" shell dumpsys meminfo "$pid" 2>/dev/null | tr -d '\r' | awk '/TOTAL PSS:/ {print $3; exit}')"
      if [ -n "$total" ]; then samples=$((samples + 1)); [ "$total" -gt "$peak" ] && peak=$total; fi
      kill -0 "$bg_pid" 2>/dev/null || break
      sleep 0.1
      pid="$(adb -s "$AVD_SERIAL" shell pidof "$pkg" 2>/dev/null | tr -d '\r' | awk '{print $1}')"
    done
    echo "$peak $samples"
  }

  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class "$UI_TEST_CLASS,$HW_TEST_CLASS" \
    "${UI_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    > "$OUT_DIR/avd_Task031_instrument.log" 2>&1 &
  INSTR_PID=$!
  read -r RUN_PSS PSS_SAMPLES <<< "$(sample_pss_peak "$UI_TEST_PKG" "$INSTR_PID")"
  wait "$INSTR_PID" || true
  cat "$OUT_DIR/avd_Task031_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_Task031_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_logcat.txt" 2>/dev/null || true

  [ "${PSS_SAMPLES:-0}" -gt 0 ] || { log "FAIL: no PSS samples captured while the TASK-031 smoke ran"; exit 1; }
  [ "${RUN_PSS:-$PSS_LIMIT_KB}" -lt "$PSS_LIMIT_KB" ] || { log "FAIL: peak PSS ${RUN_PSS} KB >= ${PSS_LIMIT_KB} KB (380 MB)"; exit 1; }
  log "AVD_PSS_PASS peak_pss_kb=$RUN_PSS (< $PSS_LIMIT_KB) samples=$PSS_SAMPLES"

  adb -s "$AVD_SERIAL" exec-out run-as "$UI_TEST_PKG" cat files/task031_out/task031_ui_metrics.json \
    > "$OUT_DIR/task031_ui_metrics.json"
  adb -s "$AVD_SERIAL" exec-out run-as "$UI_TEST_PKG" cat files/task031_out/task031_metrics.json \
    > "$OUT_DIR/task031_metrics.json"
  python3 - "$OUT_DIR/task031_ui_metrics.json" "$OUT_DIR/task031_metrics.json" <<'PY'
import json
import pathlib
import sys

for name in sys.argv[1:]:
    raw = pathlib.Path(name).read_text(encoding="utf-8").strip()
    assert raw, f"{name} is empty (run-as cat failed?)"
    m = json.loads(raw)
    assert m.get("status") == "PASS", f"{name} status={m.get('status')!r}"
    assert 0 < float(m["pss_mb"]) < 380, f"{name} pss_mb={m['pss_mb']} outside (0, 380)"
    assert len(m.get("verified_checks") or []) >= 3, f"{name} verified_checks={m.get('verified_checks')}"
    assert int(m["sdk_int"]) >= 26, f"{name} sdk_int={m['sdk_int']} < 26"
    print(f"AVD_METRICS_PASS {pathlib.Path(name).name} status=PASS pss_mb={m['pss_mb']} (< 380) "
          f"verified_checks={len(m['verified_checks'])} sdk_int={m['sdk_int']}")
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_031_AVD_PASS"
