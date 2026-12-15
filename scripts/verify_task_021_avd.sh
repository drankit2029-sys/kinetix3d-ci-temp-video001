#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-021 Static, Unit, Roborazzi, Lint & AVD Render/Audio Smoke Suite.
# Runs on the remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_021_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

GIT_BASE="${GIT_BASE:-31d2610}"
RENDER_TEST_PKG="com.kinetix3d.render.test"
MEDIA_TEST_PKG="com.kinetix3d.media.test"
RENDER_TEST_CLASS="com.kinetix3d.render.Task021RenderSmokeAndroidTest"
MEDIA_TEST_CLASS="com.kinetix3d.media.Task021AudioSmokeAndroidTest"
RENDER_TEST_APK="$ROOT_DIR/engine-render/build/outputs/apk/androidTest/debug/engine-render-debug-androidTest.apk"
MEDIA_TEST_APK="$ROOT_DIR/engine-media/build/outputs/apk/androidTest/debug/engine-media-debug-androidTest.apk"

# The 19 touched + new TASK-021 .kt files: 5 WS-A + 9 WS-B + 5 WS-C.
# Passed explicitly to ktlint so it never runs on 0 files on a non-git rsynced VM tree.
TOUCHED_KT=(
  # WS-A (:core-model)
  core-model/src/main/kotlin/com/kinetix3d/model/DirtyRenderLock.kt
  core-model/src/main/kotlin/com/kinetix3d/model/NodeGraphTopologyHelper.kt
  core-model/src/main/kotlin/com/kinetix3d/model/PresetBundleCodec.kt
  core-model/src/main/kotlin/com/kinetix3d/model/ProjectEditor.kt
  core-model/src/test/kotlin/com/kinetix3d/model/Task021CoreModelHardeningTest.kt
  # WS-B (:engine-render)
  engine-render/src/main/kotlin/com/kinetix3d/render/DagFxPassHandlers.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/DagScenePassHandlers.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/ReferenceCountedFboPool.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt
  engine-render/src/main/kotlin/com/kinetix3d/render/plan/DagRenderPlanner.kt
  engine-render/src/androidTest/kotlin/com/kinetix3d/render/Task021RenderSmokeAndroidTest.kt
  engine-render/src/test/kotlin/com/kinetix3d/render/Task021RenderHardeningTest.kt
  # WS-C (:engine-media)
  engine-media/src/main/kotlin/com/kinetix3d/media/AudioPlayback.kt
  engine-media/src/main/kotlin/com/kinetix3d/media/OfflineAudioMixer.kt
  engine-media/src/main/kotlin/com/kinetix3d/media/StreamingMultiTrackMixer.kt
  engine-media/src/test/kotlin/com/kinetix3d/media/Task021EngineMediaHardeningTest.kt
  engine-media/src/androidTest/kotlin/com/kinetix3d/media/Task021AudioSmokeAndroidTest.kt
)

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 pins, coreV100==14, ABI==4, WS-B line caps,
# cargo 17/17, zero-overlap module diff, touched-file ktlint-1.8.0 (--relative),
# dead-wire audit and GLSL shader gate (es300_checked >= 55).
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 pins, coreV100, ABI, WS-B caps, zero-overlap diff, ktlint-1.8.0, dead wires and shaders..."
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


# TASK-021 §5.1: the 7 touched :engine-render main files must stay <= 1,100 L.
LINE_CAPS = {
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagFxPassHandlers.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagScenePassHandlers.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/ReferenceCountedFboPool.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt": 1100,
    "engine-render/src/main/kotlin/com/kinetix3d/render/plan/DagRenderPlanner.kt": 1100,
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

# Rust audio crate is frozen: cargo test must stay 17/17.
if ! command -v cargo >/dev/null 2>&1; then
  log "FAIL: cargo not found on PATH"
  exit 1
fi
log "GATE 0: cargo test (Rust audio crate frozen at 17/17)..."
cargo test --manifest-path engine-media/rust/Cargo.toml 2>&1 | tee "$OUT_DIR/cargo_test.log"
grep -q "17 passed; 0 failed" "$OUT_DIR/cargo_test.log"

# Zero-overlap module boundary vs 31d2610: only the declared WS-A/WS-B/WS-C trees
# and scripts/*_021_* may change. Degrade quietly on non-git rsynced VM trees.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  if git rev-parse --verify -q HEAD >/dev/null 2>&1; then
    CHANGED_FILES="$(git diff --name-only "$GIT_BASE"..HEAD 2>/dev/null || true)"
  else
    CHANGED_FILES="$(git diff --name-only "$GIT_BASE" 2>/dev/null || true)"
  fi
  OUT_OF_SCOPE="$(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | grep -vE '^(core-model/|engine-render/|engine-media/|scripts/[^/]*_021_)' || true)"
  if [ -n "$OUT_OF_SCOPE" ]; then
    log "FAIL: TASK-021 modified files outside :core-model, :engine-render, :engine-media and scripts/*_021_*:"
    printf '%s\n' "$OUT_OF_SCOPE"
    exit 1
  fi
  # Explicit frozen-subtree check (Protected-6 & TASK-020 owned paths, Rust, glsl/, kernels/).
  FORBIDDEN_DIFF="$(git diff --name-only "$GIT_BASE"..HEAD -- \
    core-evaluator/ ui-studio/ app/ core-platform-api/ engine-ai/ \
    engine-render/src/main/kotlin/com/kinetix3d/render/glsl/ \
    engine-render/src/main/kotlin/com/kinetix3d/render/kernels/ \
    engine-media/rust/ 'scripts/*_020_*' 2>/dev/null || true)"
  if [ -n "$FORBIDDEN_DIFF" ]; then
    log "FAIL: TASK-021 must not modify frozen/TASK-020 paths (engine-media/rust included):"
    printf '%s\n' "$FORBIDDEN_DIFF"
    exit 1
  fi
  log "ZERO_OVERLAP_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) files vs $GIT_BASE)"
else
  log "WARN: git not available; zero-overlap diff skipped (ktlint still runs on the explicit 19-file list)"
fi

# Touched/new .kt ktlint-1.8.0 (--relative) with KTLINT_BIN discovery from
# scripts/verify_task_019_avd.sh:141-148 (:ui-studio carries pre-existing debt, never run ktlintCheck).
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
fi
if [ -z "$KTLINT_BIN" ] || [ ! -x "$KTLINT_BIN" ]; then
  log "FAIL: Standalone ktlint-1.8.0 binary not found"
  exit 1
fi
for f in "${TOUCHED_KT[@]}"; do
  if [ ! -f "$f" ]; then
    log "FAIL: missing touched/new .kt file: $f"
    exit 1
  fi
done
log "ktlint-1.8.0 --relative on ${#TOUCHED_KT[@]} touched/new .kt files (5 WS-A + 9 WS-B + 5 WS-C)"
"$KTLINT_BIN" --relative "${TOUCHED_KT[@]}" 2>&1 | tee "$OUT_DIR/ktlint.log"

python3 "$ROOT_DIR/scripts/audit_dead_wires.py" | tee "$OUT_DIR/dead_wires.log"

SHADER_ARGS=(--repo-root "$ROOT_DIR" --json-out "$OUT_DIR/shaders.json")
if command -v glslangValidator >/dev/null 2>&1; then
  SHADER_ARGS+=(--require-glslang)
fi
python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" "${SHADER_ARGS[@]}" | tee "$OUT_DIR/shaders.log"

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

# ---------------------------------------------------------------------------
# Gate 1: 8-module JVM unit tests + :ui-studio Roborazzi verify + lintDebug.
# non_roborazzi >= 2,095 + new TASK-021 tests, roborazzi >= 106 (93/93 PNGs
# 0-diff), total >= 2,201 + new TASK-021 tests, 0 failures.
# ---------------------------------------------------------------------------
log "GATE 1: Running 8-module JVM unit tests, Roborazzi verify and :ui-studio/:app lintDebug..."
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
  :ui-studio:lintDebug \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    # New TASK-021 hardening suites (WS-A / WS-B / WS-C).
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.Task021CoreModelHardeningTest.xml",
    "engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.Task021RenderHardeningTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.Task021EngineMediaHardeningTest.xml",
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
new_task021_tests = 0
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
        if "Task021" in x.name:
            new_task021_tests += cnt


# 93/93 Roborazzi golden PNGs 0-diff (verifyRoborazziDebug fails on any diff).
goldens = sorted((root / "ui-studio/src/test/snapshots/images").glob("*.png"))
assert len(goldens) == 93, f"Roborazzi golden PNG count {len(goldens)} != 93"


assert new_task021_tests > 0, "No new TASK-021 JVM tests found in the JUnit XMLs"
assert non_roborazzi_tests >= 2095 + new_task021_tests, (
    f"8-module non-Roborazzi regression: {non_roborazzi_tests} < {2095 + new_task021_tests} (2095 + {new_task021_tests} new)"
)
assert roborazzi_tests >= 106, f":ui-studio Roborazzi regression: {roborazzi_tests} < 106 (93/93 PNGs 0-diff)"
assert total_tests >= 2201 + new_task021_tests, (
    f"Repo-wide total regression: {total_tests} < {2201 + new_task021_tests} (2201 + {new_task021_tests} new)"
)
print(
    f"JUNIT_XML_OK non_roborazzi={non_roborazzi_tests} (>={2095 + new_task021_tests}) "
    f"roborazzi={roborazzi_tests} (>=106, 93/93 PNGs 0-diff) total={total_tests} (>={2201 + new_task021_tests}) "
    f"new_task021={new_task021_tests}"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: :engine-render + :engine-media androidTest APKs (render/audio smoke).
# ---------------------------------------------------------------------------
log "GATE 2: Building :engine-render and :engine-media androidTest APKs..."
./gradlew --no-daemon :engine-render:assembleDebugAndroidTest :engine-media:assembleDebugAndroidTest \
  2>&1 | tee "$OUT_DIR/gradle_androidTest.log"

for apk in "$RENDER_TEST_APK" "$MEDIA_TEST_APK"; do
  if [ ! -f "$apk" ]; then
    log "FAIL: missing androidTest APK $apk"
    exit 1
  fi
done

# ---------------------------------------------------------------------------
# Gate 3: AVD instrumentation (render + audio smoke) + metrics proof.
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" = "1" ]; then
  log "SKIP_AVD=1: AVD render/audio smoke skipped (headless VM)."
else
  log "GATE 3: Running render/audio smoke instrumentations on API <= 36 AVD..."
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell "run-as $RENDER_TEST_PKG sh -c 'rm -rf files/task021_out'" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" shell "run-as $MEDIA_TEST_PKG sh -c 'rm -rf files/task021_out'" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$RENDER_TEST_PKG" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$MEDIA_TEST_PKG" >/dev/null 2>&1 || true
    fi
    if [[ -n "${AVD_LEASE_ID:-}" ]] && [[ -x "$HOME/bin/resmgr" ]]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" || true
    fi
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      local pkg pm_out
      for pkg in "$RENDER_TEST_PKG" "$MEDIA_TEST_PKG"; do
        pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages "$pkg" 2>/dev/null)" || {
          echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
          return 1
        }
        if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${pkg}"; then
          log "GATE_E_FAIL: $pkg still installed on AVD"
          return 1
        fi
      done
      log "GATE_E_PASS: AVD cleaned, $RENDER_TEST_PKG and $MEDIA_TEST_PKG uninstalled"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [[ -x "$HOME/bin/resmgr" ]]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-021 AVD render/audio smoke" 2>/dev/null || true)"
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
  log "AVD $AVD_SERIAL API ${AVD_SDK}"

  PULLED_DIR="$OUT_DIR/avd_metrics"
  rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"

  adb -s "$AVD_SERIAL" uninstall "$RENDER_TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" uninstall "$MEDIA_TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$RENDER_TEST_APK" | tee "$OUT_DIR/avd_install_render.log"
  grep -q "Success" "$OUT_DIR/avd_install_render.log" || { log "FAIL: $RENDER_TEST_PKG install failed"; exit 1; }
  adb -s "$AVD_SERIAL" install -r -t "$MEDIA_TEST_APK" | tee "$OUT_DIR/avd_install_media.log"
  grep -q "Success" "$OUT_DIR/avd_install_media.log" || { log "FAIL: $MEDIA_TEST_PKG install failed"; exit 1; }

  # The AAC .m4a fixture is generated in-test (MediaCodec + MediaMuxer), so no push is needed;
  # just make sure both app-private output dirs exist.
  adb -s "$AVD_SERIAL" shell run-as "$RENDER_TEST_PKG" mkdir -p files/task021_out
  adb -s "$AVD_SERIAL" shell run-as "$MEDIA_TEST_PKG" mkdir -p files/task021_out

  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class "$RENDER_TEST_CLASS" \
    "${RENDER_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_render_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_render_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_render_logcat.txt" 2>/dev/null || true

  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class "$MEDIA_TEST_CLASS" \
    "${MEDIA_TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_audio_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_audio_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_audio_logcat.txt" 2>/dev/null || true

  # Deterministic pull of the pure-JSON metrics via run-as cat.
  adb -s "$AVD_SERIAL" shell run-as "$RENDER_TEST_PKG" cat files/task021_out/task021_render_metrics.json \
    > "$PULLED_DIR/task021_render_metrics.json"
  adb -s "$AVD_SERIAL" shell run-as "$MEDIA_TEST_PKG" cat files/task021_out/task021_audio_metrics.json \
    > "$PULLED_DIR/task021_audio_metrics.json"

  python3 - "$PULLED_DIR" "$OUT_DIR/avd_smoke_verify.json" \
    "$OUT_DIR/avd_render_logcat.txt" "$OUT_DIR/avd_audio_logcat.txt" <<'PY'
import json
import pathlib
import sys


pulled = pathlib.Path(sys.argv[1])
report_path = pathlib.Path(sys.argv[2])
render_log_path = pathlib.Path(sys.argv[3])
audio_log_path = pathlib.Path(sys.argv[4])


def load_metrics(name):
    raw = (pulled / name).read_text(encoding="utf-8").strip()
    assert raw, f"{name} is empty (run-as cat failed?)"
    return json.loads(raw)


def marker_json(log_path, marker):
    text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.is_file() else ""
    assert marker in text, f"{marker} line missing from {log_path.name}"
    for line in text.splitlines():
        if marker not in line:
            continue
        tail = line[line.rindex(marker) + len(marker):].strip().lstrip(":").strip()
        try:
            return json.loads(tail)
        except json.JSONDecodeError:
            continue
    raise AssertionError(f"{marker} line found but no parseable JSON payload in {log_path.name}")


render = load_metrics("task021_render_metrics.json")
peak_render = int(render["peak_pss_kb"])
assert 0 < peak_render < 389120, f"render peak_pss_kb={peak_render} outside (0, 389120)"
assert int(render["gl_errors"]) == 0, f"render gl_errors={render['gl_errors']} != 0"
marker_json(render_log_path, "TASK021_RENDER_METRICS")

audio = load_metrics("task021_audio_metrics.json")
peak_audio = int(audio["peak_pss_kb"])
assert 0 < peak_audio < 389120, f"audio peak_pss_kb={peak_audio} outside (0, 389120)"
assert int(audio["errors"]) == 0, f"audio errors={audio['errors']} != 0"
marker_json(audio_log_path, "TASK021_AUDIO_METRICS")

report = {
    "status": "PASS",
    "render": {"peak_pss_kb": peak_render, "metrics": render},
    "audio": {"peak_pss_kb": peak_audio, "metrics": audio},
}
report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_021_AVD_PASS"
