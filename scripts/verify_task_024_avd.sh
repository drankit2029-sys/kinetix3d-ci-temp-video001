#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-024 Static, Unit, Roborazzi, Lint & AVD Smoke Suite.
# Runs on the remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.
# Gate 0 pins Protected-6/coreV100/ABI, the 14 TASK-024 wc -l caps, proves zero overlap with
# the 25 TASK-023 files, applies the ktlint-1.8.0 DELTA gate and enforces that
# Task024HardwareSmokeAndroidTest stays free of compose test rules/UI-test framework calls.
# Gate 3 runs Task024UiSmokeAndroidTest (Compose, Tier-2 AVD only) and
# Task024HardwareSmokeAndroidTest on the API <= 36 AVD with a sampled PSS bound.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_024_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

# :engine-media builds the Rust JNI lib through cargo-ndk: make cargo and the SDK NDK discoverable
# on a bare build VM when the caller did not export them.
if ! command -v cargo >/dev/null 2>&1 && [ -x "$HOME/.cargo/bin/cargo" ]; then
  export PATH="$HOME/.cargo/bin:$PATH"
fi
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1)"
  if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)"
    export ANDROID_NDK_HOME
  fi
fi

GIT_BASE="${GIT_BASE:-226f97e}"
UI_TEST_PKG="com.kinetix3d.ui.test"
UI_TEST_CLASS="com.kinetix3d.ui.Task024UiSmokeAndroidTest"
HW_TEST_CLASS="com.kinetix3d.ui.Task024HardwareSmokeAndroidTest"
UI_TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
HW_TEST_KT="ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task024HardwareSmokeAndroidTest.kt"
PSS_LIMIT_KB=389120 # 380 MB

# The 12 TASK-024 .kt files (10 WS-1/WS-2 + 2 integration androidTest): ktlint fallback on a non-git tree.
TASK024_KT=(
  ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/state/MediaImportCoordinator.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/PolygonPenOverlay.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/SidePanelTabContent.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/LiveGlslEditorSheet.kt
  ui-studio/src/test/kotlin/com/kinetix3d/ui/Task024FilmstripImportPenTest.kt
  ui-studio/src/test/kotlin/com/kinetix3d/ui/Task024TouchAndImeHardeningTest.kt
  ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task024UiSmokeAndroidTest.kt
  ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task024HardwareSmokeAndroidTest.kt
)

# The 25 TASK-023 owned files (TASK-024-drive.md §1.2): TASK-024 must touch none.
TASK023_FILES=(
  engine-render/src/main/kotlin/com/kinetix3d/render/KinetixRenderView.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecProxyLatchPolicy.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/PlaybackSeekPolicy.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/export/AudioEncodeCodecCoordinator.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/OesHdrBlitKernel.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/Phase2Kernels.kt
  engine-media/src/main/kotlin/com/kinetix3d/media/ProxyEglTranscoder.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/ColorWheelsSection.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/OmniTrackpadDeck.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/DualModeGraphEditor.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/theme/StudioComponents.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/AddFxBrowserSheetHost.kt
  ui-studio/src/main/kotlin/com/kinetix3d/ui/WorkspacePaneContentHost.kt
  scripts/verify_task_023_avd.sh
  scripts/burst_task_023_sm_m366b.sh
  engine-render/src/test/kotlin/com/kinetix3d/render/Task023RenderMediaHardeningTest.kt
  engine-render/src/androidTest/kotlin/com/kinetix3d/render/Task023RenderSmokeAndroidTest.kt
  ui-studio/src/test/kotlin/com/kinetix3d/ui/Task023UiAccessibilityHardeningTest.kt
)

# Touched/new TASK-024 .kt files for ktlint: derived from git when available.
TOUCHED_KT=()
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  mapfile -t TOUCHED_KT < <(git diff --name-only "$GIT_BASE" -- '*.kt' 2>/dev/null; git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null)
fi
if [ "${#TOUCHED_KT[@]}" -eq 0 ]; then
  TOUCHED_KT=("${TASK024_KT[@]}")
fi

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 pins, coreV100==14, ABI==4, TASK-024 wc -l caps,
# zero-overlap with TASK-023, ktlint-1.8.0 delta, UI-framework-free hardware smoke.
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 pins, coreV100, ABI, TASK-024 caps, zero-overlap, ktlint-1.8.0 delta and hardware-smoke isolation..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])

PINNED = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}

# TASK-024 §5 wc -l budgets (see TASK-024-drive.md).
CAPS = {
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt": 630,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt": 805,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/MediaImportCoordinator.kt": 1435,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/PolygonPenOverlay.kt": 555,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/SidePanelTabContent.kt": 385,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt": 395,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt": 375,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/LiveGlslEditorSheet.kt": 605,
    "ui-studio/src/test/kotlin/com/kinetix3d/ui/Task024FilmstripImportPenTest.kt": 280,
    "ui-studio/src/test/kotlin/com/kinetix3d/ui/Task024TouchAndImeHardeningTest.kt": 240,
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task024UiSmokeAndroidTest.kt": 240,
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task024HardwareSmokeAndroidTest.kt": 240,
    "scripts/verify_task_024_avd.sh": 470,
    "scripts/burst_task_024_sm_m366b.sh": 260,
}

errors = []
for rel, expected in PINNED.items():
    p = root / rel
    if not p.is_file():
        errors.append(f"Missing pinned file: {rel}")
        continue
    actual = hashlib.sha256(p.read_bytes()).hexdigest()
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

# Hardware smoke must stay free of compose test rules and the UI-test framework (SM-M366B SDK 37).
if grep -nE 'createAndroidComposeRule|androidx\.compose\.ui\.test\.junit4|[Ee]spresso' "$HW_TEST_KT"; then
  log "FAIL: $HW_TEST_KT must stay free of compose test rules and UI-test framework calls"
  exit 1
fi
log "HARDWARE_SMOKE_UI_FRAMEWORK_FREE_PASS"

# Zero overlap with the 25 TASK-023 files; TASK-024 may only touch :ui-studio and scripts/*_024_*.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  CHANGED_FILES="$(git diff --name-only "$GIT_BASE"..HEAD 2>/dev/null || git diff --name-only "$GIT_BASE" 2>/dev/null || true)"
  CHANGED_FILES="$( { printf '%s\n' "$CHANGED_FILES"; git ls-files --others --exclude-standard 2>/dev/null; } | sed '/^$/d' | sort -u )"
  OVERLAP=""
  while IFS= read -r f; do
    for t in "${TASK023_FILES[@]}"; do [ "$f" = "$t" ] && OVERLAP+="$f"$'\n'; done
  done <<< "$CHANGED_FILES"
  if [ -n "$OVERLAP" ]; then
    log "FAIL: TASK-024 overlaps TASK-023 owned files:"; printf '%s' "$OVERLAP"; exit 1
  fi
  OUT_OF_SCOPE="$(printf '%s\n' "$CHANGED_FILES" | grep -vE '^(ui-studio/|scripts/[^/]*_024_)' || true)"
  if [ -n "$OUT_OF_SCOPE" ]; then
    log "FAIL: TASK-024 modified files outside :ui-studio and scripts/*_024_*:"
    printf '%s\n' "$OUT_OF_SCOPE"; exit 1
  fi
  log "ZERO_OVERLAP_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) files vs $GIT_BASE, 0 of 25 TASK-023 files touched)"
else
  log "WARN: git not available; zero-overlap diff skipped (ktlint runs on the explicit 12-file list)"
fi

# Gate 0 ktlint DELTA vs main: :ui-studio carries pre-existing debt and a full reformat would
# break the caps, so only NEW violations fail: any violation on a new file, or a touched
# :ui-studio file above its main count.
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"; [ -x "$KTLINT_BIN" ] || KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
[ -n "$KTLINT_BIN" ] && [ -x "$KTLINT_BIN" ] || { log "FAIL: Standalone ktlint-1.8.0 binary not found"; exit 1; }
kt_count() { "$KTLINT_BIN" --relative "$1" 2>/dev/null | grep -cE '^.+:[0-9]+:[0-9]+: ' || true; }
BASE_TMP="$ROOT_DIR/.ktlint_base"; rm -rf "$BASE_TMP"; mkdir -p "$BASE_TMP"; FAIL=0
printf '%-100s %5s %5s\n' KTLINT_FILE MAIN HEAD
for f in "${TOUCHED_KT[@]}"; do
  [ -f "$f" ] || { log "FAIL: missing touched/new .kt file: $f"; exit 1; }; H=$(kt_count "$f"); M=NEW
  if git cat-file -e "$GIT_BASE:$f" 2>/dev/null; then
    mkdir -p "$BASE_TMP/${f%/*}"; git show "$GIT_BASE:$f" > "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
    if [[ "$f" == ui-studio/* ]]; then [ "$H" -le "$M" ] || FAIL=1; else [ "$H" -eq 0 ] || FAIL=1; fi
  else [ "$H" -eq 0 ] || FAIL=1; fi
  printf '%-100s %5s %5s\n' "$f" "$M" "$H"
done; rm -rf "$BASE_TMP"
[ "$FAIL" -eq 0 ] || { log "FAIL: NEW ktlint violations vs $GIT_BASE (see table)"; exit 1; }
log "KTLINT_DELTA_PASS: 0 violations on new files, no :ui-studio increase vs $GIT_BASE (${#TOUCHED_KT[@]} files)"

# ---------------------------------------------------------------------------
# Gate 1: 8-module JVM unit tests + :ui-studio Roborazzi verify + lintDebug.
# non_roborazzi >= 2,170 + new TASK-024 tests, :ui-studio >= 780 + new,
# total >= 2,277 + new, roborazzi >= 106 (93/93 PNGs 0-diff), 0 failures.
# ---------------------------------------------------------------------------
log "GATE 1: Running 8-module JVM unit tests, Roborazzi verify and :ui-studio lintDebug..."
./gradlew --no-daemon --max-workers=2 \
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
required = [
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task024FilmstripImportPenTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task024TouchAndImeHardeningTest.xml",
]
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


for rel in required:
    p = root / rel
    assert p.is_file() and suite(p) > 0, f"Missing/empty required JUnit XML: {rel}"
xmls = [x for m in mods for x in sorted((root / m).glob("TEST-*.xml"))]
assert xmls, "No JUnit XMLs found in the 8-module result dirs"
counts = [(x, suite(x)) for x in xmls]
total = sum(c for _, c in counts)
robo = sum(c for x, c in counts if "Roborazzi" in x.name)
non_robo = total - robo
new = sum(c for x, c in counts if "Roborazzi" not in x.name and "Task024" in x.name)
ui_studio = sum(c for x, c in counts if "ui-studio/build/test-results" in str(x))
goldens = len(sorted((root / "ui-studio/src/test/snapshots/images").glob("*.png")))
assert goldens == 93, f"Roborazzi golden PNG count {goldens} != 93"
assert new > 0, "No new TASK-024 JVM tests found in the JUnit XMLs"
assert ui_studio >= 780 + new, f":ui-studio {ui_studio} < {780 + new} (780 + {new} new)"
assert non_robo >= 2170 + new, f"non-Roborazzi {non_robo} < {2170 + new} (2170 + {new} new)"
assert robo >= 106, f"roborazzi {robo} < 106 (93/93 PNGs verified)"
assert total >= 2277 + new, f"total {total} < {2277 + new} (2277 + {new} new)"
print(f"JUNIT_XML_OK ui_studio={ui_studio} (>={780 + new}) non_roborazzi={non_robo} (>={2170 + new}) "
      f"roborazzi={robo} (>=106, 93/93 PNGs 0-diff) total={total} (>={2277 + new}) new_task024={new}")
PY

# ---------------------------------------------------------------------------
# Gate 2: :ui-studio androidTest APK (Task024UiSmokeAndroidTest + Task024HardwareSmokeAndroidTest).
# ---------------------------------------------------------------------------
log "GATE 2: Building :ui-studio androidTest APK..."
./gradlew --no-daemon --max-workers=2 :ui-studio:assembleDebugAndroidTest \
  2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
[ -f "$UI_TEST_APK" ] || { log "FAIL: missing androidTest APK $UI_TEST_APK"; exit 1; }

# ---------------------------------------------------------------------------
# Gate 3: AVD API <= 36 instrumentation (Compose UI smoke + hardware smoke) + sampled PSS proof.
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" = "1" ]; then
  log "SKIP_AVD=1: AVD smoke matrix skipped (headless VM)."
else
  log "GATE 3: Running Task024UiSmokeAndroidTest + Task024HardwareSmokeAndroidTest on API <= 36 AVD..."
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell "run-as $UI_TEST_PKG sh -c 'rm -rf files/task024_out'" >/dev/null 2>&1 || true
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
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-024 AVD smoke matrix" 2>/dev/null || true)"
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

  PEAK_PSS=0
  PSS_SAMPLES=0
  for TEST_CLASS in "$UI_TEST_CLASS" "$HW_TEST_CLASS"; do
    log "AVD instrumentation: $TEST_CLASS"
    adb -s "$AVD_SERIAL" logcat -c || true
    adb -s "$AVD_SERIAL" shell am instrument -w \
      -e class "$TEST_CLASS" \
      "${UI_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
      > "$OUT_DIR/avd_${TEST_CLASS##*.}_instrument.log" 2>&1 &
    INSTR_PID=$!
    read -r RUN_PSS RUN_SAMPLES <<< "$(sample_pss_peak "$UI_TEST_PKG" "$INSTR_PID")"
    wait "$INSTR_PID" || true
    cat "$OUT_DIR/avd_${TEST_CLASS##*.}_instrument.log"
    grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_${TEST_CLASS##*.}_instrument.log"
    [ "$RUN_PSS" -gt "$PEAK_PSS" ] && PEAK_PSS="$RUN_PSS"
    PSS_SAMPLES=$((PSS_SAMPLES + RUN_SAMPLES))
  done
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_logcat.txt" 2>/dev/null || true

  [ "${PSS_SAMPLES:-0}" -gt 0 ] || { log "FAIL: no PSS samples captured while the TASK-024 smokes ran"; exit 1; }
  [ "${PEAK_PSS:-$PSS_LIMIT_KB}" -lt "$PSS_LIMIT_KB" ] || { log "FAIL: peak PSS ${PEAK_PSS} KB >= ${PSS_LIMIT_KB} KB (380 MB)"; exit 1; }
  printf '{"status":"PASS","peak_pss_kb":%s,"pss_samples":%s,"pss_limit_kb":%s}\n' \
    "$PEAK_PSS" "$PSS_SAMPLES" "$PSS_LIMIT_KB" > "$OUT_DIR/avd_smoke_verify.json"
  log "AVD_PSS_PASS peak_pss_kb=$PEAK_PSS (< $PSS_LIMIT_KB) samples=$PSS_SAMPLES"

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_024_AVD_PASS"
