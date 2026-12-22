#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - parameterized MEGA-WAVE verification pipeline (v6.0).
# Usage: verify_wave.sh --wave <id> --base <commit> [--skip-avd]
# Gate 0: disk headroom, origin-only remote, Protected-6 pins, §1 manifest
#   disjointness + line caps, coreV100, ABI, cargo, shaders, ktlint delta, greps.
# Gate 1: 8-module JVM tests + Roborazzi verify + :ui-studio lintDebug floors.
# Gate 2: :ui-studio androidTest APK.
# Gate 3: consolidated UI + hardware smoke on an API <= 36 AVD with PSS and
#   metrics validation, then Gate E cleanup (SKIP_AVD=1/--skip-avd on headless).
# Prints VERIFY_WAVE_<ID>_PASS (e.g. VERIFY_WAVE_041_045_PASS).

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# PATH guard: :engine-media builds the Rust JNI lib via cargo-ndk on a bare VM.
if [ -d "$HOME/.cargo/bin" ]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

usage() { echo "usage: $0 --wave <id> --base <commit> [--skip-avd]" >&2; }
WAVE=""
BASE=""
SKIP_AVD="${SKIP_AVD:-0}"
while [ $# -gt 0 ]; do
  case "$1" in
    --wave) WAVE="${2:-}"; shift 2 || { usage; exit 1; } ;;
    --base) BASE="${2:-}"; shift 2 || { usage; exit 1; } ;;
    --skip-avd) SKIP_AVD=1; shift ;;
    -h | --help) usage; exit 0 ;;
    *) echo "FAIL: unknown argument: $1" >&2; usage; exit 1 ;;
  esac
done
[ -n "$WAVE" ] || { echo "FAIL: --wave is required" >&2; usage; exit 1; }
case "$WAVE" in
  *[!0-9A-Za-z_-]*) echo "FAIL: --wave must match [0-9A-Za-z_-]+ (got '$WAVE')" >&2; exit 1 ;;
esac
# Fail fast unless --base is a real, non-placeholder commit SHA (never a template token).
case "$BASE" in
  "" | *[!0-9a-f]* | 0000000*) echo "FAIL: --base must be a valid non-placeholder commit SHA (got '$BASE')" >&2; exit 1 ;;
esac
[ "${#BASE}" -ge 7 ] || { echo "FAIL: --base is too short to be a commit SHA: $BASE" >&2; exit 1; }
GITLESS=0
if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  [ -n "${CHANGED_FILES_MANIFEST:-}" ] && [ -f "$CHANGED_FILES_MANIFEST" ] || {
    echo "FAIL: not a git worktree (and no CHANGED_FILES_MANIFEST given)" >&2
    exit 1
  }
  GITLESS=1
  echo "NOTE: gitless tree - §1 scope uses CHANGED_FILES_MANIFEST=$CHANGED_FILES_MANIFEST"
else
  git cat-file -e "${BASE}^{commit}" 2>/dev/null || { echo "FAIL: --base $BASE is not a commit in this repository" >&2; exit 1; }
  git merge-base --is-ancestor "$BASE" HEAD 2>/dev/null || { echo "FAIL: --base $BASE is not an ancestor of HEAD" >&2; exit 1; }
fi

WAVE_UPPER="$(printf '%s' "$WAVE" | tr 'a-z' 'A-Z')"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_wave_${WAVE}}"
mkdir -p "$OUT_DIR"
WAVE_ENV="$ROOT_DIR/scripts/waves/${WAVE}.env"
if [ -f "$WAVE_ENV" ]; then
  # shellcheck disable=SC1090
  source "$WAVE_ENV"
elif [ "$WAVE" != "041_045" ]; then
  echo "FAIL: missing wave config $WAVE_ENV" >&2
  exit 1
fi
log() { echo "[$(date +%H:%M:%S)] $*"; }

# AVD compact-api36 instrumentation package/class constants.
UI_TEST_PKG="com.kinetix3d.ui.test"
UI_TEST_CLASS="${UI_TEST_CLASS:-com.kinetix3d.ui.MegaWave041045UiSmokeAndroidTest}"
HW_TEST_CLASS="${HW_TEST_CLASS:-com.kinetix3d.ui.MegaWave041045HardwareSmokeAndroidTest}"
UI_TEST_KT="${UI_TEST_KT:-ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045UiSmokeAndroidTest.kt}"
HW_TEST_KT="${HW_TEST_KT:-ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045HardwareSmokeAndroidTest.kt}"
UI_TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
DEVICE_OUT_DIR="files/wave_${WAVE}_out"
PSS_LIMIT_KB=389120 # 380 MB

# §1 owned-file manifest: 27 production files + 17 lane tests + 4 integration QA files.
WAVE_MANIFEST="${WAVE_MANIFEST:-
core-model/src/main/kotlin/com/kinetix3d/model/MathTypes.kt
core-model/src/main/kotlin/com/kinetix3d/model/PolygonShape.kt
core-model/src/test/kotlin/com/kinetix3d/model/Task042MathTypesFiniteGuardTest.kt
core-model/src/test/kotlin/com/kinetix3d/model/Task044PolygonShapeFiniteTest.kt
core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectStore.kt
core-platform-api/src/test/kotlin/com/kinetix3d/platform/project/Task045ProjectStoreCancellationTest.kt
engine-media/src/main/kotlin/com/kinetix3d/media/AudioPlayback.kt
engine-media/src/main/kotlin/com/kinetix3d/media/BeatDetector.kt
engine-media/src/main/kotlin/com/kinetix3d/media/MediaImportProbe.kt
engine-media/src/main/kotlin/com/kinetix3d/media/ProxyEglTranscoder.kt
engine-media/src/main/kotlin/com/kinetix3d/media/StreamingBeatAnalyzer.kt
engine-media/src/test/kotlin/com/kinetix3d/media/Task041BeatDetectorNanTest.kt
engine-media/src/test/kotlin/com/kinetix3d/media/Task043TranscoderAndBeatSlotCapTest.kt
engine-media/src/test/kotlin/com/kinetix3d/media/Task044AudioPlaybackSanitizerTest.kt
engine-media/src/test/kotlin/com/kinetix3d/media/Task045MediaImportProbeStreamTest.kt
engine-render/src/main/kotlin/com/kinetix3d/render/CurveDeformKernel.kt
engine-render/src/main/kotlin/com/kinetix3d/render/Homography.kt
engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt
engine-render/src/main/kotlin/com/kinetix3d/render/PolygonSdfKernel.kt
engine-render/src/main/kotlin/com/kinetix3d/render/export/ExportRangePolicy.kt
engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt
engine-render/src/main/kotlin/com/kinetix3d/render/playback/PlaybackClock.kt
engine-render/src/test/kotlin/com/kinetix3d/render/Task041CurveDeformAndClockTest.kt
engine-render/src/test/kotlin/com/kinetix3d/render/Task042HomographyAndPolygonSdfPolicyTest.kt
engine-render/src/test/kotlin/com/kinetix3d/render/Task043MediaCodecSlotCapTest.kt
engine-render/src/test/kotlin/com/kinetix3d/render/export/Task044HardwareAudioEncoderPolicyTest.kt
engine-render/src/test/kotlin/com/kinetix3d/render/export/Task045ExportRangePolicySanitizeTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045HardwareSmokeAndroidTest.kt
ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/MegaWave041045UiSmokeAndroidTest.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/AudioMixerSheet.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/ObsidianColorPickerSheet.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/PermissionGuideOverlay.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/PrecisionValuePill.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioRootLeaves.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/TextInspectorPanel.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/SidePanelTabContent.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/Stage3dParticlesGlslSection.kt
ui-studio/src/main/kotlin/com/kinetix3d/ui/state/ExportCoordinator.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task041OverlayAndShellA11yTest.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task042StatusBannerAndMediaPoolA11yTest.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task043MaskAndTextInspectorA11yTest.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task044PillSearchAndStage3dA11yTest.kt
ui-studio/src/test/kotlin/com/kinetix3d/ui/Task045ExportRestoreColorAndMixerA11yTest.kt
scripts/burst_sm_m366b.sh
scripts/verify_wave.sh
}"
# §1 line caps for the 27 owned production files (path cap pairs).
WAVE_CAPS="${WAVE_CAPS:-
engine-render/src/main/kotlin/com/kinetix3d/render/CurveDeformKernel.kt 500
engine-render/src/main/kotlin/com/kinetix3d/render/playback/PlaybackClock.kt 140
engine-media/src/main/kotlin/com/kinetix3d/media/BeatDetector.kt 220
engine-render/src/main/kotlin/com/kinetix3d/render/Homography.kt 120
core-model/src/main/kotlin/com/kinetix3d/model/MathTypes.kt 260
engine-render/src/main/kotlin/com/kinetix3d/render/PolygonSdfKernel.kt 330
engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt 985
engine-media/src/main/kotlin/com/kinetix3d/media/ProxyEglTranscoder.kt 870
engine-media/src/main/kotlin/com/kinetix3d/media/StreamingBeatAnalyzer.kt 710
engine-media/src/main/kotlin/com/kinetix3d/media/AudioPlayback.kt 945
engine-render/src/main/kotlin/com/kinetix3d/render/export/HardwareAudioEncoder.kt 405
core-model/src/main/kotlin/com/kinetix3d/model/PolygonShape.kt 190
core-platform-api/src/main/kotlin/com/kinetix3d/platform/project/ProjectStore.kt 360
engine-render/src/main/kotlin/com/kinetix3d/render/export/ExportRangePolicy.kt 55
engine-media/src/main/kotlin/com/kinetix3d/media/MediaImportProbe.kt 310
ui-studio/src/main/kotlin/com/kinetix3d/ui/PermissionGuideOverlay.kt 330
ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt 900
ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioRootLeaves.kt 150
ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/SidePanelTabContent.kt 420
ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt 420
ui-studio/src/main/kotlin/com/kinetix3d/ui/TextInspectorPanel.kt 720
ui-studio/src/main/kotlin/com/kinetix3d/ui/PrecisionValuePill.kt 435
ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorDeepSearchSheet.kt 390
ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/Stage3dParticlesGlslSection.kt 465
ui-studio/src/main/kotlin/com/kinetix3d/ui/state/ExportCoordinator.kt 255
ui-studio/src/main/kotlin/com/kinetix3d/ui/ObsidianColorPickerSheet.kt 565
ui-studio/src/main/kotlin/com/kinetix3d/ui/AudioMixerSheet.kt 910
}"

# Gate 1 & Gate 3 floors/expected checks: 041_045 defaults, overridden by scripts/waves/<wave>.env.
FLOOR_NON_ROBORAZZI="${FLOOR_NON_ROBORAZZI:-2557}"
FLOOR_UI_STUDIO="${FLOOR_UI_STUDIO:-927}"
FLOOR_ROBORAZZI="${FLOOR_ROBORAZZI:-106}"
ROBORAZZI_GOLDENS="${ROBORAZZI_GOLDENS:-93}"
FLOOR_TOTAL="${FLOOR_TOTAL:-2663}"
FLOOR_NEW_WAVE="${FLOOR_NEW_WAVE:-72}"
NEW_WAVE_TEST_REGEX="${NEW_WAVE_TEST_REGEX:-Task04[1-5]}"
EXPECTED_UI_CHECKS="${EXPECTED_UI_CHECKS:-18}"
EXPECTED_HW_CHECKS="${EXPECTED_HW_CHECKS:-15}"

# Single cross-process Gradle serializer: every ./gradlew call goes through here.
run_gradle() { flock -w 900 /tmp/kinetix3d_gradle.lock ./gradlew --no-daemon --max-workers=2 "$@"; }

# ---------------------------------------------------------------------------
# Pre-flight: reclaim stale temp artifacts and check 5 GB disk headroom.
# ---------------------------------------------------------------------------
log "PRE-FLIGHT: reclaiming stale kinetix temp artifacts and checking disk headroom..."
find /tmp -maxdepth 1 -name 'kinetix_*' -mtime +1 -exec rm -rf {} + 2>/dev/null || true
find "$ROOT_DIR/build" -maxdepth 1 -name 'verify_*' -mtime +1 -exec rm -rf {} + 2>/dev/null || true
NEED_KB=$((5 * 1024 * 1024)) # 5 GB
avail_kb() { df -Pk "$1" 2>/dev/null | awk 'NR==2 {print $4}'; }
AVAIL_ROOT=$(avail_kb /)
AVAIL_WORK=$(avail_kb "$ROOT_DIR")
if [ -z "$AVAIL_ROOT" ] || [ -z "$AVAIL_WORK" ] || [ "$AVAIL_ROOT" -lt "$NEED_KB" ] || [ "$AVAIL_WORK" -lt "$NEED_KB" ]; then
  log "WARN: disk headroom below 5 GB (/: ${AVAIL_ROOT:-?} KB, $ROOT_DIR: ${AVAIL_WORK:-?} KB); pruning Gradle caches..."
  rm -rf "$HOME"/.gradle/caches/build-cache-* 2>/dev/null || true
  find "$HOME/.gradle/daemon" -name '*.log' -type f -mtime +1 -delete 2>/dev/null || true
  AVAIL_ROOT=$(avail_kb /)
  AVAIL_WORK=$(avail_kb "$ROOT_DIR")
fi
if [ "${AVAIL_WORK:-0}" -lt "$NEED_KB" ]; then
  log "FAIL: $ROOT_DIR has ${AVAIL_WORK:-0} KB < 5 GB free disk"
  exit 1
fi
if [ "${AVAIL_ROOT:-0}" -lt "$NEED_KB" ]; then
  # Root often lives on a read-only overlay in CI containers: prune what we can, then soft-warn.
  log "WARN: / has ${AVAIL_ROOT:-0} KB < 5 GB (overlay filesystem?); continuing after cache prune"
fi
log "DISK_HEADROOM_CHECKED /: $(( ${AVAIL_ROOT:-0} / 1024 )) MB, $ROOT_DIR: $(( ${AVAIL_WORK:-0} / 1024 )) MB"

# Expose the SDK NDK for the :engine-media Rust build before any APK build on a bare VM.
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  SDK_DIR="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1 || true)"
  [ -n "$SDK_DIR" ] || SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$SDK_DIR" ] && [ -d "$SDK_DIR/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "$SDK_DIR"/ndk/* 2>/dev/null | sort -V | tail -1)"
    export ANDROID_NDK_HOME
  fi
fi

# Single-Remote Policy: origin is the sole Git remote (never kinetix3d-ci-temp).
if [ "$GITLESS" -eq 0 ]; then
  EXTRA_REMOTES="$(git remote | grep -vx origin || true)"
  if [ -n "$EXTRA_REMOTES" ]; then
    log "FAIL: origin must be the only git remote (found: $(printf '%s' "$EXTRA_REMOTES" | tr '\n' ' '))"
    exit 1
  fi
fi
log "GIT_REMOTE_PASS: origin is the only remote (base $BASE is an ancestor of HEAD)"

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 pins, coreV100==14, ABI==4, §1 scope + caps.
# ---------------------------------------------------------------------------
log "GATE 0: Protected-6 pins, coreV100, ABI, §1 manifest disjointness and caps..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" "$BASE" "$WAVE_MANIFEST" <<'PY'
import hashlib
import json
import pathlib
import re
import subprocess
import sys

root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])
git_base = sys.argv[3]
wave_files = [line.strip() for line in sys.argv[4].splitlines() if line.strip()]

PINNED = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "b141729d26da706235973431b3b9b1b42c8f850676ccbb2784dda0b50490173b",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": (
        "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a"
    ),
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": (
        "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e"
    ),
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": (
        "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d"
    ),
    "gradle/libs.versions.toml": "e7cef92bd138ffff8354db9f6dbc78ba4db99173e7f79cbe51836c8274d4713f",
}

errors = []
for rel, expected in PINNED.items():
    p = root / rel
    data = p.read_bytes() if p.is_file() else None
    if data is None and (root / ".git").exists():
        try:
            data = subprocess.run(
                ["git", "-C", str(root), "show", f"{git_base}:{rel}"],
                capture_output=True,
                check=True,
            ).stdout
        except Exception:
            data = None
    if data is None:
        errors.append(f"Missing pinned file: {rel}")
        continue
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected:
        errors.append(f"SHA-256 drift in {rel}: actual={actual} expected={expected}")

schema = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(
    encoding="utf-8"
)
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema, re.DOTALL)
core_n = len([x for x in m_core.group(1).split(",") if x.strip()]) if m_core else 0
if core_n != 14:
    errors.append(f"KinetixOperatorCatalog.coreV100.size={core_n} != 14")

rust = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
m_abi = re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*(\d+)\s*;", rust)
abi_n = int(m_abi.group(1)) if m_abi else -1
if abi_n != 4:
    errors.append(f"KINETIX_AUDIO_ABI_VERSION={abi_n} != 4")

for rel in wave_files:
    if not (root / rel).is_file():
        errors.append(f"Missing wave manifest file: {rel}")

report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED),
    "coreV100_size": core_n,
    "kinetix_audio_abi_version": abi_n,
    "wave_files_verified": len(wave_files),
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(
    json.dumps(
        {
            "status": report["status"],
            "coreV100_size": core_n,
            "abi_version": abi_n,
            "wave_files_verified": len(wave_files),
            "errors": errors,
        },
        indent=2,
    )
)
if errors:
    raise SystemExit(1)
PY

# §1 manifest disjointness: every changed file is owned, and caps hold.
if [ "$GITLESS" -eq 1 ]; then
  CHANGED_FILES="$(sed '/^$/d' "$CHANGED_FILES_MANIFEST" | sort -u)"
else
  CHANGED_FILES="$(
    {
      git diff --name-only "$BASE"..HEAD
      git diff --name-only "$BASE"
      git ls-files --others --exclude-standard
    } | sed '/^$/d' | sort -u
  )"
fi
[ -n "$CHANGED_FILES" ] || { log "FAIL: empty changed-file set"; exit 1; }
OUT_OF_SCOPE=""
while IFS= read -r f; do
  [ -n "$f" ] || continue
  printf '%s\n' "$WAVE_MANIFEST" | grep -Fxq "$f" || OUT_OF_SCOPE+="$f"$'\n'
done <<< "$CHANGED_FILES"
if [ -n "$OUT_OF_SCOPE" ]; then
  log "FAIL: files outside the §1 manifest (not owned by WAVE_${WAVE_UPPER}):"
  printf '%s' "$OUT_OF_SCOPE"
  exit 1
fi
CAP_FAIL=0
CAP_ROWS=0
printf '%-100s %5s %5s\n' CAPPED_FILE CAP LINES
while read -r f cap; do
  [ -n "$f" ] || continue
  [ -f "$f" ] || { log "FAIL: missing capped file $f"; exit 1; }
  lines=$(wc -l < "$f")
  CAP_ROWS=$((CAP_ROWS + 1))
  printf '%-100s %5s %5s\n' "$f" "$cap" "$lines"
  [ "$lines" -le "$cap" ] || CAP_FAIL=1
done <<< "$WAVE_CAPS"
[ "$CAP_FAIL" -eq 0 ] || { log "FAIL: §1 line cap exceeded (see table)"; exit 1; }
log "SCOPE_AND_CAPS_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) changed files vs $BASE, $CAP_ROWS capped files)"

# Frozen native invariant: cargo test stays 17 passed / 0 failed.
cargo test --manifest-path "$ROOT_DIR/engine-media/rust/Cargo.toml" 2>&1 | tee "$OUT_DIR/cargo_test.log"
grep -qE 'test result: ok\. 17 passed; 0 failed' "$OUT_DIR/cargo_test.log" || { log "FAIL: cargo test != 17 passed / 0 failed"; exit 1; }

# UI smoke stays Espresso-free; hardware smoke stays free of Compose test rules and UI-test framework.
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

# Gate 0 ktlint DELTA vs BASE: 0 violations on new files, no increase on modified files.
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"; [ -x "$KTLINT_BIN" ] || KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
[ -n "$KTLINT_BIN" ] && [ -x "$KTLINT_BIN" ] || { log "FAIL: Standalone ktlint-1.8.0 binary not found"; exit 1; }
kt_count() { "$KTLINT_BIN" --relative "$1" 2>/dev/null | grep -cE '^.+:[0-9]+:[0-9]+: ' || true; }
if [ "$GITLESS" -eq 1 ]; then
  mapfile -t TOUCHED_KT < <(sed '/^$/d' "$CHANGED_FILES_MANIFEST" | grep -E '\.kt$' | sort -u)
else
  mapfile -t TOUCHED_KT < <(git diff --name-only "$BASE" -- '*.kt' 2>/dev/null; git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null)
fi
[ "${#TOUCHED_KT[@]}" -gt 0 ] || { log "FAIL: no touched/new .kt files detected for the ktlint delta"; exit 1; }
BASE_TMP="$ROOT_DIR/.ktlint_base_wave"; rm -rf "$BASE_TMP"; mkdir -p "$BASE_TMP"; FAIL=0
printf '%-100s %5s %5s\n' KTLINT_FILE BASE HEAD
for f in "${TOUCHED_KT[@]}"; do
  [ -f "$f" ] || { log "FAIL: missing touched/new .kt file: $f"; exit 1; }
  H=$(kt_count "$f"); M=NEW
  if git cat-file -e "$BASE:$f" 2>/dev/null; then
    mkdir -p "$BASE_TMP/${f%/*}"; git show "$BASE:$f" > "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
    [ "$H" -le "$M" ] || FAIL=1
  elif [ -n "${BASE_SRC_DIR:-}" ] && [ -f "$BASE_SRC_DIR/$f" ]; then
    # Synced tree without .git: compare against pre-extracted base copies.
    mkdir -p "$BASE_TMP/${f%/*}"; cp "$BASE_SRC_DIR/$f" "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
    [ "$H" -le "$M" ] || FAIL=1
  else [ "$H" -eq 0 ] || FAIL=1; fi
  printf '%-100s %5s %5s\n' "$f" "$M" "$H"
done
rm -rf "$BASE_TMP"
[ "$FAIL" -eq 0 ] || { log "FAIL: NEW ktlint violations vs $BASE (see table)"; exit 1; }
log "KTLINT_DELTA_PASS: 0 violations on new files, no increase vs $BASE (${#TOUCHED_KT[@]} files)"

# Shader portability gate: 55 ES3 shaders checked, 22 legacy ES1.0, 0 violations.
SHADER_ARGS=(--repo-root "$ROOT_DIR" --json-out "$OUT_DIR/shaders.json")
if command -v glslangValidator >/dev/null 2>&1; then SHADER_ARGS+=(--require-glslang); fi
python3 "$ROOT_DIR/scripts/verify_all_shaders_glslang.py" "${SHADER_ARGS[@]}" | tee "$OUT_DIR/shaders.log"
python3 - "$OUT_DIR/shaders.json" <<'PY'
import json
import pathlib
import sys

report = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
assert report["status"] == "PASS", f"shader gate status={report['status']}"
assert int(report["es300_checked"]) == 55, f"es300_checked={report['es300_checked']} != 55"
assert int(report["legacy_es100_count"]) == 22, f"legacy_es100_count={report['legacy_es100_count']} != 22"
assert int(report["violation_count"]) == 0, f"shader violation_count={report['violation_count']}"
print("SHADER_GATE_OK es300_checked=55 legacy_es100_count=22 violation_count=0")
PY

# ---------------------------------------------------------------------------
# Gate 1: 8-module JVM tests + :ui-studio Roborazzi verify + lintDebug floors.
# Floors/regex come from scripts/waves/<wave>.env (041_045 defaults: non_roborazzi
# >= 2,557, :ui-studio >= 927, roborazzi = 106 (93/93 PNGs 0-diff), total >= 2,663,
# new_wave >= 72 (Task04[1-5]*)), 0 failures.
# ---------------------------------------------------------------------------
log "GATE 1: Running 8-module JVM unit tests, Roborazzi verify and :ui-studio lintDebug..."
run_gradle \
  :core-model:test \
  :core-evaluator:test \
  :engine-ai:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :core-platform-api:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :app:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :ui-studio:verifyRoborazziDebug \
  :ui-studio:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" "$FLOOR_NON_ROBORAZZI" "$FLOOR_UI_STUDIO" "$FLOOR_ROBORAZZI" "$ROBORAZZI_GOLDENS" "$FLOOR_TOTAL" "$FLOOR_NEW_WAVE" "$NEW_WAVE_TEST_REGEX" "$WAVE" <<'PY'
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path(sys.argv[1])
floor_non_robo = int(sys.argv[2])
floor_ui = int(sys.argv[3])
floor_robo = int(sys.argv[4])
goldens_expected = int(sys.argv[5])
floor_total = int(sys.argv[6])
floor_new_wave = int(sys.argv[7])
new_wave_regex = sys.argv[8]
wave = sys.argv[9]
mods = [
    "core-model/build/test-results/test",
    "core-evaluator/build/test-results/test",
    "engine-ai/build/test-results/testDebugUnitTest",
    "engine-media/build/test-results/testDebugUnitTest",
    "core-platform-api/build/test-results/testDebugUnitTest",
    "engine-render/build/test-results/testDebugUnitTest",
    "app/build/test-results/testDebugUnitTest",
    "ui-studio/build/test-results/testDebugUnitTest",
]


def suite(x):
    s = ET.parse(x).getroot()
    assert int(s.attrib.get("failures", 0)) == 0 and int(s.attrib.get("errors", 0)) == 0, f"Failure in {x}"
    return int(s.attrib.get("tests", 0))


xmls = [x for m in mods for x in sorted((root / m).glob("TEST-*.xml"))]
assert xmls, "No JUnit XMLs found in the 8-module result dirs"
counts = [(x, suite(x)) for x in xmls]
total = sum(c for _, c in counts)
robo = sum(c for x, c in counts if "Roborazzi" in x.name)
non_robo = total - robo
new_wave = sum(c for x, c in counts if "Roborazzi" not in x.name and re.search(new_wave_regex, x.name))
ui_studio = sum(c for x, c in counts if "ui-studio/build/test-results" in str(x))
goldens = len(sorted((root / "ui-studio/src/test/snapshots/images").glob("*.png")))
assert goldens == goldens_expected, f"Roborazzi golden PNG count {goldens} != {goldens_expected}"
assert non_robo >= floor_non_robo, f"non-Roborazzi {non_robo} < {floor_non_robo}"
assert ui_studio >= floor_ui, f":ui-studio {ui_studio} < {floor_ui}"
assert robo == floor_robo, f"roborazzi {robo} != {floor_robo} ({goldens_expected}/{goldens_expected} PNGs 0-diff)"
assert total >= floor_total, f"total {total} < {floor_total}"
assert new_wave >= floor_new_wave, f"new wave {wave} tests {new_wave} < {floor_new_wave}"
print(
    f"JUNIT_XML_OK ui_studio={ui_studio} (>={floor_ui}) non_roborazzi={non_robo} (>={floor_non_robo}) "
    f"roborazzi={robo} (=={floor_robo}, {goldens_expected}/{goldens_expected} PNGs 0-diff) "
    f"total={total} (>={floor_total}) new_wave={new_wave} (>={floor_new_wave})"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: :ui-studio androidTest APK (consolidated UI + hardware smoke suites).
# ---------------------------------------------------------------------------
log "GATE 2: Building :ui-studio androidTest APK..."
run_gradle :ui-studio:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
[ -f "$UI_TEST_APK" ] || { log "FAIL: missing androidTest APK $UI_TEST_APK"; exit 1; }

# ---------------------------------------------------------------------------
# Gate 3: AVD (compact-api36, AVD_SDK <= 36) instrumentation of both suites.
# ---------------------------------------------------------------------------
if [ "$SKIP_AVD" = "1" ]; then
  log "SKIP_AVD=1: AVD smoke matrix skipped (headless VM)."
else
  log "GATE 3: Running $UI_TEST_CLASS + $HW_TEST_CLASS on an API <= 36 AVD..."
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell "run-as $UI_TEST_PKG sh -c 'rm -rf $DEVICE_OUT_DIR'" >/dev/null 2>&1 || true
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
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "MEGA-WAVE-${WAVE} AVD smoke" 2>/dev/null || true)"
  fi

  # TASK-032 learning: an explicit emulator ADB_SERIAL always wins over adb device scan order.
  if [[ "${ADB_SERIAL:-}" == emulator-* ]]; then AVD_SERIAL="$ADB_SERIAL"
  else AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"; fi
  [ -n "$AVD_SERIAL" ] || { log "FAIL: No running AVD emulator found (set SKIP_AVD=1 on headless VM)"; exit 1; }
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  [ "${AVD_SDK:-99}" -le 36 ] || { log "FAIL: AVD API level $AVD_SDK > 36"; exit 1; }
  log "AVD $AVD_SERIAL API ${AVD_SDK} (expected compact-api36)"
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
    > "$OUT_DIR/avd_wave_instrument.log" 2>&1 &
  INSTR_PID=$!
  read -r RUN_PSS PSS_SAMPLES <<< "$(sample_pss_peak "$UI_TEST_PKG" "$INSTR_PID")"
  wait "$INSTR_PID" || true
  cat "$OUT_DIR/avd_wave_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_wave_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_logcat.txt" 2>/dev/null || true

  [ "${PSS_SAMPLES:-0}" -gt 0 ] || { log "FAIL: no PSS samples captured while the smoke suites ran"; exit 1; }
  [ "${RUN_PSS:-$PSS_LIMIT_KB}" -lt "$PSS_LIMIT_KB" ] || { log "FAIL: peak PSS ${RUN_PSS} KB >= ${PSS_LIMIT_KB} KB (380 MB)"; exit 1; }
  log "AVD_PSS_PASS peak_pss_kb=$RUN_PSS (< $PSS_LIMIT_KB) samples=$PSS_SAMPLES"

  adb -s "$AVD_SERIAL" exec-out run-as "$UI_TEST_PKG" cat "$DEVICE_OUT_DIR/wave_ui_metrics.json" \
    > "$OUT_DIR/wave_ui_metrics.json"
  adb -s "$AVD_SERIAL" exec-out run-as "$UI_TEST_PKG" cat "$DEVICE_OUT_DIR/wave_metrics.json" \
    > "$OUT_DIR/wave_metrics.json"
  python3 - "$OUT_DIR/wave_ui_metrics.json" "$OUT_DIR/wave_metrics.json" "$EXPECTED_UI_CHECKS" "$EXPECTED_HW_CHECKS" <<'PY'
import json
import pathlib
import sys

LIMITS = {"wave_ui_metrics.json": int(sys.argv[3]), "wave_metrics.json": int(sys.argv[4])}
PSS_LIMIT_KB = 389120  # 380 MB
for name in sys.argv[1:3]:
    raw = pathlib.Path(name).read_text(encoding="utf-8").strip()
    assert raw, f"{name} is empty (run-as cat failed?)"
    m = json.loads(raw)
    base = pathlib.Path(name).name
    checks = list(m.get("verified_checks") or [])
    assert m.get("status") == "PASS", f"{name} status={m.get('status')!r}"
    assert 0 < float(m["pss_mb"]) * 1024.0 < PSS_LIMIT_KB, f"{name} pss_mb={m['pss_mb']} >= 380 MB"
    assert len(checks) >= LIMITS[base], f"{name} verified_checks={len(checks)} < {LIMITS[base]}"
    assert 26 <= int(m["sdk_int"]) <= 36, f"{name} sdk_int={m['sdk_int']} outside 26..36"
    print(
        f"AVD_METRICS_PASS {base} status=PASS pss_mb={m['pss_mb']} (< 380) "
        f"verified_checks={len(checks)} (>= {LIMITS[base]}) sdk_int={m['sdk_int']}"
    )
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_WAVE_${WAVE_UPPER}_PASS"
