#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio - TASK-022 Static, Unit, Roborazzi & AVD NLE Track-Stacking Smoke Suite.
# Runs on the remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.
# The 6 canonical StudioFormFactor dp buckets are asserted by Task022SmokeAndroidTest at exact
# dp sizes; this script adds the mandatory DESKTOP_EXPANDED 5-track unclipped uiautomator assertion.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_022_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

GIT_BASE="${GIT_BASE:-c98cad1}"
APP_PKG="com.kinetix3d.studio"
APP_ACTIVITY="$APP_PKG/.MainActivity"
TEST_PKG="com.kinetix3d.ui.test"
TEST_CLASS="com.kinetix3d.ui.Task022SmokeAndroidTest"
TEST_APK="$ROOT_DIR/ui-studio/build/outputs/apk/androidTest/debug/ui-studio-debug-androidTest.apk"
APP_APK="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"

# Touched/new TASK-022 .kt files for ktlint: derived from git when available, else
# the explicit WS-C file (a non-git rsynced VM tree has no diff baseline).
TOUCHED_KT=()
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  mapfile -t TOUCHED_KT < <(git diff --name-only "$GIT_BASE" -- '*.kt' 2>/dev/null; git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null)
fi
if [ "${#TOUCHED_KT[@]}" -eq 0 ]; then
  TOUCHED_KT=(ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task022SmokeAndroidTest.kt)
fi

# Gate 0: Protected-6 pins, coreV100==14, ABI==4, wc -l caps (26 owned files).
log "GATE 0: Verifying Protected-6 pins, coreV100, ABI, line caps, zero-overlap diff, ktlint-1.8.0 and dead wires..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib, json, pathlib, re, sys
root, out_json = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
PINNED = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}
CAPS = {
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectEditor.kt": 1395,
    "core-model/src/main/kotlin/com/kinetix3d/model/TextClipHelper.kt": 285,
    "core-model/src/test/kotlin/com/kinetix3d/model/ProjectEditorMultiTrackTest.kt": 295,
    "core-model/src/test/kotlin/com/kinetix3d/model/ProjectEditorTrackStackingTest.kt": 220,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/DemoProject.kt": 370,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt": 785,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt": 595,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTrackHeaderRail.kt": 365,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelineGeometry.kt": 395,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/TimelineEditCoordinator.kt": 1395,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/StudioStateHolder.kt": 415,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/AiTrackingJobs.kt": 335,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/PlaybackCoordinator.kt": 235,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt": 2265,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/MediaImportCoordinator.kt": 1265,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/NodeGraphCoordinator.kt": 680,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt": 375,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/ExportCoordinator.kt": 185,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt": 745,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/SidePanelTabContent.kt": 360,
    "ui-studio/src/test/kotlin/com/kinetix3d/ui/state/TimelineTrackLockAndEditTest.kt": 405,
    "ui-studio/src/test/kotlin/com/kinetix3d/ui/Task022HardeningTest.kt": 380,
    "ui-studio/src/androidTest/kotlin/com/kinetix3d/ui/Task022SmokeAndroidTest.kt": 240,
    "scripts/burst_p0_int_sm_m366b.sh": 2210,
    "scripts/verify_task_022_avd.sh": 320,
    "scripts/burst_task_022_sm_m366b.sh": 260,
}
errors = [
    f"Protected-6 drift in {rel}" for rel, exp in PINNED.items()
    if hashlib.sha256((root / rel).read_bytes()).hexdigest() != exp
]
schema = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema, re.DOTALL)
core_n = len([x for x in m_core.group(1).split(",") if x.strip()]) if m_core else 0
if core_n != 14:
    errors.append(f"coreV100={core_n} != 14")
rust = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
m_abi = re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*(\d+)\s*;", rust)
abi_n = int(m_abi.group(1)) if m_abi else -1
if abi_n != 4:
    errors.append(f"ABI={abi_n} != 4")
counts = {}
for rel, cap in CAPS.items():
    n = len((root / rel).read_text(encoding="utf-8").splitlines())
    counts[rel] = n
    if n > cap:
        errors.append(f"cap {rel}: {n} > {cap}")
report = {"status": "PASS" if not errors else "FAIL", "coreV100_size": core_n,
          "abi_version": abi_n, "line_counts": counts, "errors": errors}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY
# Rust audio crate is frozen: cargo test must stay 17/17.
command -v cargo >/dev/null 2>&1 || { log "FAIL: cargo not found on PATH"; exit 1; }
cargo test --manifest-path engine-media/rust/Cargo.toml 2>&1 | tee "$OUT_DIR/cargo_test.log"
grep -q "17 passed; 0 failed" "$OUT_DIR/cargo_test.log"
# Zero-overlap module boundary vs c98cad1: only the WS-A/WS-B/WS-C trees and scripts/*_022_*.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  CHANGED_FILES="$(git diff --name-only "$GIT_BASE"..HEAD 2>/dev/null || git diff --name-only "$GIT_BASE" 2>/dev/null || true)"
  OUT_OF_SCOPE="$(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | grep -vE '^(core-model/|ui-studio/|scripts/[^/]*_022_|scripts/burst_p0_int_sm_m366b\.sh$)' || true)"
  [ -z "$OUT_OF_SCOPE" ] || { log "FAIL: TASK-022 modified files outside :core-model, :ui-studio and scripts/*_022_*:"; printf '%s\n' "$OUT_OF_SCOPE"; exit 1; }
  log "ZERO_OVERLAP_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) files vs $GIT_BASE)"
else
  log "WARN: git not available; zero-overlap diff skipped (ktlint runs on the explicit 23-file list)"
fi
# Gate 0 ktlint DELTA vs main, never weakening: :ui-studio carries pre-existing debt and a full
# reformat would break the caps above (TimelineClipCanvas 581 -> 615 > 595), so only NEW violations
# fail: a new file with any violation, or a touched file above its main count.
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"; [ -x "$KTLINT_BIN" ] || KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
[ -n "$KTLINT_BIN" ] && [ -x "$KTLINT_BIN" ] || { log "FAIL: Standalone ktlint-1.8.0 binary not found"; exit 1; }
kt_count() { "$KTLINT_BIN" --relative "$1" 2>/dev/null | grep -cE '^.+:[0-9]+:[0-9]+: ' || true; }
BASE_TMP="$ROOT_DIR/.ktlint_base"; rm -rf "$BASE_TMP"; mkdir -p "$BASE_TMP"; FAIL=0
printf '%-90s %5s %5s\n' KTLINT_FILE MAIN HEAD
for f in "${TOUCHED_KT[@]}"; do
  [ -f "$f" ] || { log "FAIL: missing touched/new .kt file: $f"; exit 1; }; H=$(kt_count "$f"); M=NEW
  if git cat-file -e "$GIT_BASE:$f" 2>/dev/null; then
    mkdir -p "$BASE_TMP/${f%/*}"; git show "$GIT_BASE:$f" > "$BASE_TMP/$f"; M=$(cd "$BASE_TMP" && kt_count "$f")
    [ "$H" -le "$M" ] || FAIL=1
  else [ "$H" -eq 0 ] || FAIL=1; fi
  printf '%-90s %5s %5s\n' "$f" "$M" "$H"
done; rm -rf "$BASE_TMP"
[ "$FAIL" -eq 0 ] || { log "FAIL: NEW ktlint violations vs $GIT_BASE (see table)"; exit 1; }
log "KTLINT_DELTA_PASS: no new violations vs $GIT_BASE on ${#TOUCHED_KT[@]} touched/new .kt files"

python3 "$ROOT_DIR/scripts/audit_dead_wires.py" | tee "$OUT_DIR/dead_wires.log"
# Gate 1: 8-module JVM unit tests + :ui-studio Roborazzi verify.
# Post-TASK-021 baseline 2,129 non-Roborazzi / 2,235 total; >= 106 Roborazzi
# tests over 93 golden PNGs (92/93 0-diff + intentional disabled-row delta).
log "GATE 1: Running 8-module JVM unit tests and :ui-studio Roborazzi verify..."
./gradlew --no-daemon \
  :core-model:test :core-evaluator:test :core-platform-api:testDebugUnitTest \
  :engine-ai:testDebugUnitTest :engine-media:testDebugUnitTest :engine-render:testDebugUnitTest \
  :ui-studio:testDebugUnitTest :app:testDebugUnitTest \
  :ui-studio:verifyRoborazziDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"

python3 - "$ROOT_DIR" <<'PY'
import pathlib, sys, xml.etree.ElementTree as ET
root = pathlib.Path(sys.argv[1])
required = [
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.ProjectEditorTrackStackingTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task022HardeningTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.state.TimelineTrackLockAndEditTest.xml",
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
new = sum(c for x, c in counts if "Roborazzi" not in x.name and ("Task022" in x.name or "ProjectEditorTrackStacking" in x.name))
assert len(sorted((root / "ui-studio/src/test/snapshots/images").glob("*.png"))) == 93, "Roborazzi goldens != 93"
assert new > 0, "No new TASK-022 JVM tests found in the JUnit XMLs"
assert non_robo >= 2129 + new, f"non-Roborazzi {non_robo} < {2129 + new} (2129 + {new} new)"
assert robo >= 106, f"roborazzi {robo} < 106 (93/93 PNGs verified)"
assert total >= 2235 + new, f"total {total} < {2235 + new} (2235 + {new} new)"
print(f"JUNIT_XML_OK non_roborazzi={non_robo} (>={2129 + new}) roborazzi={robo} (>=106) total={total} (>={2235 + new}) new_task022={new}")
PY
# Gate 2: :ui-studio androidTest APK + :app debug APK, AVD instrumentation and the
# mandatory DESKTOP_EXPANDED 5-track unclipped uiautomator Y-ordering assertion.
log "GATE 2: Building :ui-studio androidTest APK and :app debug APK..."
./gradlew --no-daemon :ui-studio:assembleDebugAndroidTest :app:assembleDebug 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
for apk in "$TEST_APK" "$APP_APK"; do [ -f "$apk" ] || { log "FAIL: missing APK $apk"; exit 1; }; done
if [ "${SKIP_AVD:-0}" = "1" ]; then
  log "SKIP_AVD=1: AVD Task022 smoke + DESKTOP_EXPANDED uiautomator assertion skipped (headless VM)."
else
  log "GATE 2: Running Task022SmokeAndroidTest + DESKTOP_EXPANDED 5-track uiautomator assertion on AVD..."
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell wm size reset || true
      adb -s "$AVD_SERIAL" shell wm density reset || true
      adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$APP_PKG" >/dev/null 2>&1 || true
    fi
    if [[ -n "${AVD_LEASE_ID:-}" ]] && [[ -x "$HOME/bin/resmgr" ]]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" || true
    fi
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      local pm_out
      if ! pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages 2>/dev/null | tr -d '\r')"; then
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      fi
      if printf '%s\n' "$pm_out" | grep -Eq "^package:(${TEST_PKG}|${APP_PKG})$"; then
        log "GATE_E_FAIL: TASK-022 packages still installed on AVD"
        return 1
      fi
      log "GATE_E_PASS: AVD cleaned, $TEST_PKG and $APP_PKG uninstalled, wm size/density reset"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [[ -x "$HOME/bin/resmgr" ]]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-022 AVD NLE smoke" 2>/dev/null || true)"
  fi
  AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"
  [ -n "$AVD_SERIAL" ] || { log "FAIL: No running AVD emulator found (set SKIP_AVD=1 on headless VM)"; exit 1; }
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  [ "${AVD_SDK:-99}" -le 36 ] || { log "FAIL: AVD API level $AVD_SDK > 36"; exit 1; }
  log "AVD $AVD_SERIAL API ${AVD_SDK}"
  adb -s "$AVD_SERIAL" shell "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$TEST_APK" | tee "$OUT_DIR/avd_install_test.log" | grep -q "Success"
  adb -s "$AVD_SERIAL" install -r "$APP_APK" | tee "$OUT_DIR/avd_install_app.log" | grep -q "Success"
  adb -s "$AVD_SERIAL" logcat -c || true
  adb -s "$AVD_SERIAL" shell am instrument -w -e class "$TEST_CLASS" \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT_DIR/avd_task022_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_task022_instrument.log"
  adb -s "$AVD_SERIAL" logcat -d > "$OUT_DIR/avd_task022_logcat.txt" 2>/dev/null || true
  dump_ui() {
    local out="$1"
    for _ in 1 2 3; do
      adb -s "$AVD_SERIAL" shell "uiautomator dump /sdcard/kinetix_ui.xml >/dev/null 2>&1; cat /sdcard/kinetix_ui.xml" > "$out" 2>/dev/null || true
      grep -q '<hierarchy' "$out" 2>/dev/null && return 0
      sleep 1
    done
    log "FAIL: uiautomator dump failed for $out"
    return 1
  }

  tap_rid() {
    local rid="$1" xy=""
    for _ in 1 2 3 4 5; do
      dump_ui "$OUT_DIR/ui_dump.xml" || return 1
      xy="$(python3 - "$OUT_DIR/ui_dump.xml" "$rid" <<'PY'
import re, sys, xml.etree.ElementTree as ET
target = sys.argv[2]
for n in ET.parse(sys.argv[1]).iter("node"):
    rid = n.attrib.get("resource-id", "")
    if rid == target or rid.endswith("/" + target):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
)"
      if [ -n "$xy" ]; then
        # shellcheck disable=SC2086
        adb -s "$AVD_SERIAL" shell input tap $xy
        sleep 1
        return 0
      fi
      adb -s "$AVD_SERIAL" shell input swipe 1440 143 1260 143 150 || true
    done
    log "FAIL: no tappable '$rid' node in uiautomator dump"
    return 1
  }

  # Mandatory DESKTOP_EXPANDED (1600x900 @ density 160) 5-track stack: add V3, V2 and A2
  # through the transport Add-track menu (scrolled into view), dump and assert Y ordering.
  log "DESKTOP_EXPANDED 1600x900 @ density 160: 5-track unclipped stack assertion"
  adb -s "$AVD_SERIAL" shell "wm size 1600x900 && wm density 160"
  sleep 2
  adb -s "$AVD_SERIAL" shell "pm clear $APP_PKG; am start -W -n $APP_ACTIVITY" >/dev/null
  sleep 3
  tap_rid timeline_add_track; tap_rid timeline_add_video_track
  tap_rid timeline_add_track; tap_rid timeline_add_video_track
  tap_rid timeline_add_track; tap_rid timeline_add_audio_track
  dump_ui "$OUT_DIR/desktop_tracks.xml"
  python3 - "$OUT_DIR/desktop_tracks.xml" "$OUT_DIR/desktop_tracks_verify.json" <<'PY'
import json, re, sys, xml.etree.ElementTree as ET
xml_path, out_json = sys.argv[1], sys.argv[2]
nodes = []
for n in ET.parse(xml_path).iter("node"):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
    if m:
        nodes.append((n.attrib, tuple(map(int, m.groups()))))
app = [b for a, b in nodes if a.get("package", "") == "com.kinetix3d.studio"]
assert app, "no com.kinetix3d.studio nodes in uiautomator dump"
window = (min(b[0] for b in app), min(b[1] for b in app), max(b[2] for b in app), max(b[3] for b in app))
def find(rid):
    hits = [b for a, b in nodes if a.get("resource-id", "") == rid or a.get("resource-id", "").endswith("/" + rid)]
    assert hits, f"{rid} missing from uiautomator dump"
    return max(hits, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]))
order = ["V3", "V2", "V1", "A1", "A2"]
bounds = {t: find(f"track_header_{t}") for t in order}
for t, b in bounds.items():
    assert b[2] > b[0] and b[3] > b[1] and b[3] - b[1] >= 43, f"{t} row clipped/empty: {b} (48dp row @ density 160)"
    assert window[0] <= b[0] and b[2] <= window[2] and window[1] <= b[1] and b[3] <= window[3], f"{t} {b} outside window {window}"
ys = [bounds[t][1] for t in order]
assert ys == sorted(ys) and len(set(ys)) == len(ys), f"track header Y order broken: {dict(zip(order, ys))}"
with open(out_json, "w", encoding="utf-8") as fh:
    json.dump({"status": "PASS", "window_bounds": window, "track_header_bounds": bounds, "y_order": ys}, fh, indent=2)
print(f"DESKTOP_FIVE_TRACK_STACK_PASS y(V3)<y(V2)<y(V1)<y(A1)<y(A2) {ys} window={window}")
PY

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_022_AVD_PASS"
