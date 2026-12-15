#!/usr/bin/env bash
set -euo pipefail

# Kinetix3D Studio — TASK-020 Static, Unit, Roborazzi, Lint & AVD 6-Form-Factor Matrix.
# Runs on the remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_020_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }

GIT_BASE="${GIT_BASE:-6d5f709}"
APP_PKG="com.kinetix3d.studio"
APP_ACTIVITY="$APP_PKG/.MainActivity"

# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 pins, coreV100==14, ABI==4, zero-overlap module
# diff, touched-file ktlint-1.8.0 (--relative) and dead-wire audit.
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 pins, coreV100, ABI, zero-overlap diff, ktlint-1.8.0 and dead wires..."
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


report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED_FILES),
    "coreV100_size": len(core_items),
    "kinetix_audio_abi_version": abi_ver,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY

# Zero-overlap module boundary: only :core-evaluator, :ui-studio and the TASK-020 scripts.
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  if git rev-parse --verify -q HEAD >/dev/null 2>&1; then
    CHANGED_FILES="$(git diff --name-only "$GIT_BASE"..HEAD 2>/dev/null || true)"
  else
    CHANGED_FILES="$(git diff --name-only "$GIT_BASE" 2>/dev/null || true)"
  fi
  OUT_OF_SCOPE="$(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | grep -vE '^(core-evaluator/|ui-studio/|scripts/[^/]*_020_)' || true)"
  if [ -n "$OUT_OF_SCOPE" ]; then
    log "FAIL: TASK-020 modified files outside :core-evaluator, :ui-studio and scripts/*_020_*:"
    printf '%s\n' "$OUT_OF_SCOPE"
    exit 1
  fi
  log "ZERO_OVERLAP_PASS ($(printf '%s\n' "$CHANGED_FILES" | sed '/^$/d' | wc -l) files vs $GIT_BASE)"
else
  log "WARN: git not available; zero-overlap diff and tracked-file ktlint scope skipped"
fi

# Touched/new .kt ktlint-1.8.0 (--relative) exactly as run_e2e_stabilization_suite.sh:111-131
# (:ui-studio carries ~605 pre-existing violations on main, so never run ktlintCheck).
TOUCHED_KT=""
while IFS= read -r f; do
  [ -f "$f" ] && TOUCHED_KT="$TOUCHED_KT $f"
done <<EOF
$(git diff --name-only "$GIT_BASE" -- '*.kt' 2>/dev/null || true)
$(git ls-files --others --exclude-standard -- '*.kt' 2>/dev/null || true)
EOF
# shellcheck disable=SC2086
set -- $TOUCHED_KT
if [ "$#" -eq 0 ]; then
  log "ktlint: PASS (no touched .kt files vs $GIT_BASE)"
else
  KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
  if [ ! -x "$KTLINT_BIN" ]; then
    KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
  fi
  if [ -z "$KTLINT_BIN" ] || [ ! -x "$KTLINT_BIN" ]; then
    log "FAIL: Standalone ktlint-1.8.0 binary not found"
    exit 1
  fi
  log "ktlint-1.8.0 --relative on $# touched/new .kt files"
  if ! "$KTLINT_BIN" --relative "$@" 2>&1 | tee "$OUT_DIR/ktlint.log"; then
    log "FAIL: ktlint violations in touched .kt files"
    exit 1
  fi
fi

python3 "$ROOT_DIR/scripts/audit_dead_wires.py" | tee "$OUT_DIR/dead_wires.log"

# ---------------------------------------------------------------------------
# Gate 1: 8-module JVM unit tests + :ui-studio Roborazzi verify + lintDebug.
# The six TASK-020 required tasks are always run; the remaining five module
# test tasks populate the 8-module baseline (>= 2,063 non-Roborazzi, >= 2,169 total).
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
    "core-evaluator/build/test-results/test/TEST-com.kinetix3d.evaluator.Task020EvaluatorDeterminismAndSafetyTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.Task020UiHardeningTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.StudioWindowLayoutTest.xml",
    "ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.workspace.WorkspaceBspModelAndCodecTest.xml",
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


assert non_roborazzi_tests >= 2063, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 2063"
assert roborazzi_tests >= 106, f":ui-studio Roborazzi regression: {roborazzi_tests} < 106 (93/93 PNGs 0-diff)"
assert total_tests >= 2169, f"Repo-wide total regression: {total_tests} < 2169"
print(
    f"JUNIT_XML_OK non_roborazzi={non_roborazzi_tests} (>=2063) "
    f"roborazzi={roborazzi_tests} (>=106) total={total_tests} (>=2169)"
)
PY

# ---------------------------------------------------------------------------
# Gate 2: :app:assembleDebug + AVD 6-form-factor matrix (SKIP_AVD=1 on headless VM).
# ---------------------------------------------------------------------------
log "GATE 2: Building :app:assembleDebug..."
./gradlew --no-daemon :app:assembleDebug 2>&1 | tee "$OUT_DIR/gradle_app_debug.log"

APP_APK="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$APP_APK" ]; then
  log "FAIL: missing debug APK $APP_APK"
  exit 1
fi

if [ "${SKIP_AVD:-0}" = "1" ]; then
  log "SKIP_AVD=1: AVD 6-form-factor matrix skipped (headless VM)."
else
  log "GATE 2: Running AVD 6-form-factor matrix on API <= 36 emulator..."
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  PREV_ACCEL_ROT=""
  PREV_USER_ROT=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      adb -s "$AVD_SERIAL" shell wm size reset || true
      adb -s "$AVD_SERIAL" shell wm density reset || true
      if [[ -n "${PREV_ACCEL_ROT:-}" ]]; then
        adb -s "$AVD_SERIAL" shell settings put system accelerometer_rotation "$PREV_ACCEL_ROT" || true
      fi
      if [[ -n "${PREV_USER_ROT:-}" ]]; then
        adb -s "$AVD_SERIAL" shell settings put system user_rotation "$PREV_USER_ROT" || true
      fi
      adb -s "$AVD_SERIAL" uninstall "$APP_PKG" >/dev/null 2>&1 || true
    fi
    if [[ -n "${AVD_LEASE_ID:-}" ]] && [[ -x "$HOME/bin/resmgr" ]]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" || true
    fi
    if [[ -n "${AVD_SERIAL:-}" ]]; then
      local pm_out
      pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages "$APP_PKG" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${APP_PKG}"; then
        log "GATE_E_FAIL: $APP_PKG still installed on AVD"
        return 1
      fi
      log "GATE_E_PASS: AVD cleaned, $APP_PKG uninstalled"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [[ -x "$HOME/bin/resmgr" ]]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-020 AVD Matrix" 2>/dev/null || true)"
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

  adb -s "$AVD_SERIAL" install -r "$APP_APK" | tee "$OUT_DIR/avd_install.log"
  grep -q "Success" "$OUT_DIR/avd_install.log" || { log "FAIL: $APP_PKG install failed"; exit 1; }

  PREV_ACCEL_ROT="$(adb -s "$AVD_SERIAL" shell settings get system accelerometer_rotation | tr -d '\r')"
  PREV_USER_ROT="$(adb -s "$AVD_SERIAL" shell settings get system user_rotation | tr -d '\r')"
  [ "$PREV_ACCEL_ROT" != "null" ] || PREV_ACCEL_ROT=""
  [ "$PREV_USER_ROT" != "null" ] || PREV_USER_ROT=""
  adb -s "$AVD_SERIAL" shell settings put system accelerometer_rotation 0
  adb -s "$AVD_SERIAL" shell settings put system user_rotation 0

  # Cold-start the app with a BSP swap, wait for the workflow logs to settle,
  # and capture workflow/runtime/logcat/dumpsys/uiautomator evidence.
  launch_and_capture() {
    local tag="$1" leaf="$2"
    local dir="$OUT_DIR/$tag"
    rm -rf "$dir" && mkdir -p "$dir"
    adb -s "$AVD_SERIAL" shell am force-stop "$APP_PKG"
    adb -s "$AVD_SERIAL" logcat -c || true
    adb -s "$AVD_SERIAL" shell am start -W -n "$APP_ACTIVITY" -e kinetix_bsp_swap "${leaf}:CURVE_EDITOR" \
      > "$dir/am_start.log" 2>&1 || true
    local deadline=$((SECONDS + 60))
    while [ "$SECONDS" -lt "$deadline" ]; do
      if adb -s "$AVD_SERIAL" logcat -d -s KinetixWorkflow 2>/dev/null | grep -q "preview_viewport_rect"; then
        break
      fi
      sleep 2
    done
    sleep 3
    adb -s "$AVD_SERIAL" logcat -d -s KinetixWorkflow > "$dir/workflow.log" 2>/dev/null || true
    adb -s "$AVD_SERIAL" logcat -d -s AndroidRuntime:E > "$dir/runtime.log" 2>/dev/null || true
    adb -s "$AVD_SERIAL" logcat -d > "$dir/logcat.txt" 2>/dev/null || true
    adb -s "$AVD_SERIAL" shell dumpsys window displays > "$dir/window_displays.txt" 2>/dev/null || true
    adb -s "$AVD_SERIAL" shell dumpsys window > "$dir/window.txt" 2>/dev/null || true
    local attempt ok=0
    for attempt in 1 2 3 4 5; do
      adb -s "$AVD_SERIAL" shell uiautomator dump /sdcard/window_dump.xml > "$dir/uiautomator.log" 2>&1 || true
      if adb -s "$AVD_SERIAL" pull /sdcard/window_dump.xml "$dir/window_dump.xml" >/dev/null 2>&1 \
        && python3 -c 'import sys, xml.etree.ElementTree as ET; ET.parse(sys.argv[1])' "$dir/window_dump.xml" 2>/dev/null; then
        ok=1
        break
      fi
      sleep 2
    done
    if [ "$ok" -ne 1 ]; then
      log "FAIL: uiautomator dump failed for $tag"
      return 1
    fi
  }

  check_form_factor() {
    local tag="$1" w="$2" h="$3" expected_ff="$4" expected_landscape="$5" require_inspector="$6"
    python3 - "$tag" "$w" "$h" "$expected_ff" "$expected_landscape" "$require_inspector" "$OUT_DIR/$tag" <<'PY'
import json
import pathlib
import re
import sys
import xml.etree.ElementTree as ET


tag, w, h, expected_ff, expected_landscape, require_inspector, out_dir = sys.argv[1:8]
W, H = int(w), int(h)
out = pathlib.Path(out_dir)


def read(name):
    p = out / name
    return p.read_text(encoding="utf-8", errors="replace") if p.is_file() else ""


# 1. Zero FATAL EXCEPTION in the AndroidRuntime:E capture; in the full logcat
#    only a Kinetix3D-process crash is fatal for this gate.
runtime = read("runtime.log")
assert "FATAL EXCEPTION" not in runtime, f"FATAL EXCEPTION in AndroidRuntime:E capture:\n{runtime[-2000:]}"
full = read("logcat.txt")
kinetix_fatal = [
    line
    for line in full.splitlines()
    if "FATAL EXCEPTION" in line and "kinetix3d" in line.lower()
]
assert not kinetix_fatal, "FATAL EXCEPTION in Kinetix3D process:\n" + "\n".join(kinetix_fatal)


# 2. KinetixWorkflow form-factor + preview viewport assertions.
workflow = read("workflow.log")
ff_matches = re.findall(r"studio_form_factor=([A-Z_]+) is_landscape=(true|false)", workflow)
assert ff_matches, f"studio_form_factor workflow line missing:\n{workflow[-2000:]}"
actual_ff, actual_landscape = ff_matches[-1]
assert actual_ff == expected_ff, f"studio_form_factor={actual_ff} != expected {expected_ff}"
assert actual_landscape == expected_landscape, (
    f"is_landscape={actual_landscape} != expected {expected_landscape} for {W}x{H}"
)
m_preview = re.search(r"preview_viewport_rect x=(\d+) y=(\d+) w=(\d+) h=(\d+)", workflow)
assert m_preview, f"preview_viewport_rect workflow line missing:\n{workflow[-2000:]}"
px, py, pw, ph = (int(v) for v in m_preview.groups())
assert 0 < pw <= W and 0 < ph <= H, f"preview_viewport_rect {pw}x{ph} outside {W}x{H}"
assert px >= 0 and py >= 0 and px + pw <= W + 4 and py + ph <= H + 4, (
    f"preview_viewport_rect origin/size outside display: x={px} y={py} w={pw} h={ph} display={W}x{H}"
)


# 3. uiautomator hierarchy: window bounds match the expected form factor.
root = ET.parse(out / "window_dump.xml").getroot()


def parse_bounds(raw):
    m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", raw or "")
    return tuple(int(m.group(i)) for i in range(1, 5)) if m else None


nodes = []
for n in root.iter("node"):
    b = parse_bounds(n.attrib.get("bounds"))
    if b:
        nodes.append((n.attrib, b))

app_nodes = [(a, b) for a, b in nodes if a.get("package", "") == "com.kinetix3d.studio"]
assert app_nodes, "no com.kinetix3d.studio nodes in uiautomator dump"
window_bounds = (
    min(b[0] for _, b in app_nodes),
    min(b[1] for _, b in app_nodes),
    max(b[2] for _, b in app_nodes),
    max(b[3] for _, b in app_nodes),
)
win_w = window_bounds[2] - window_bounds[0]
win_h = window_bounds[3] - window_bounds[1]
assert abs(win_w - W) <= 2, f"uiautomator window width {win_w} != wm size width {W} ({window_bounds})"
assert 0 < win_h <= H, f"uiautomator window height {win_h} outside wm size height {H} ({window_bounds})"
if expected_landscape == "true":
    assert win_w > win_h, f"expected landscape window, got {win_w}x{win_h}"
else:
    assert win_h >= win_w, f"expected portrait window, got {win_w}x{win_h}"


def find(tag_name):
    hits = []
    for a, b in nodes:
        rid = a.get("resource-id", "")
        if rid == tag_name or rid.endswith("/" + tag_name):
            hits.append(b)
    return hits


def largest(rects):
    return max(rects, key=lambda r: (r[2] - r[0]) * (r[3] - r[1]))


host = find("studio_curve_editor_host")
assert host, "studio_curve_editor_host missing from uiautomator dump"
host_b = largest(host)
toggle = find("curve_key_toggle")
assert toggle, "curve_key_toggle missing from uiautomator dump"
toggle_b = largest(toggle)
for name, b in (("studio_curve_editor_host", host_b), ("curve_key_toggle", toggle_b)):
    assert b[2] > b[0] and b[3] > b[1], f"{name} has empty bounds {b}"
    assert 0 <= b[0] < b[2] <= W, f"{name} outside display horizontally: {b}"
    assert 0 <= b[1] < b[3] <= H, f"{name} outside display vertically: {b}"


# 4. Navigation-bar bounds from dumpsys window displays / mStable bottom inset
#    (falling back to the com.android.systemui node in the uiautomator dump).
nav_candidates = []
for text in (read("window_displays.txt"), read("window.txt")):
    for m in re.finditer(
        r"mStable[^\n=]*=\s*Rect\(\s*(-?\d+),\s*(-?\d+)\s*-\s*(-?\d+),\s*(-?\d+)\s*\)", text
    ):
        nav_candidates.append(int(m.group(4)))
    for m in re.finditer(
        r"navigationBars[^\n]*?frame=\[\s*(-?\d+),\s*(-?\d+)\s*\]\[\s*(-?\d+),\s*(-?\d+)\s*\]", text
    ):
        top, bottom = int(m.group(2)), int(m.group(4))
        if bottom > 0:
            nav_candidates.append(max(0, H - top) if top >= H * 0.5 else 0)
nav_h = max([c for c in nav_candidates if 0 < c <= H * 0.3] or [0])
if nav_h == 0:
    sysui = [b for a, b in nodes if a.get("package", "") == "com.android.systemui"]
    bottom_sysui = [b for b in sysui if b[1] >= H * 0.6 and b[3] >= H * 0.95]
    if bottom_sysui:
        nav_h = H - min(b[1] for b in bottom_sysui)
assert nav_h > 0, "could not determine navigation-bar height from dumpsys window displays / uiautomator"
assert nav_h <= H * 0.3, f"navigation-bar height suspicious: {nav_h}px of {H}"
nav_rect = (0, H - nav_h, W, H)


def overlaps(a, b):
    return a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]


assert not overlaps(host_b, nav_rect), (
    f"studio_curve_editor_host {host_b} overlaps navigation bar {nav_rect}"
)
assert not overlaps(toggle_b, nav_rect), (
    f"curve_key_toggle {toggle_b} overlaps navigation bar {nav_rect}"
)


# 5. Non-bottom-edge probe: the host must sit above the bottom-edge
#    pane-inspector (pill strip is its top-most stable marker) and nav bar.
inspector_ref = None
if require_inspector == "1":
    inspector_top = None
    pills = find("inspector_pill_strip")
    if pills:
        inspector_top = min(b[1] for b in pills)
    reference = min(nav_rect[1], inspector_top) if inspector_top is not None else nav_rect[1]
    reference_name = "pane-inspector/nav-bar" if inspector_top is not None else "nav-bar"
    assert host_b[3] <= reference, (
        f"non-bottom-edge studio_curve_editor_host bottom {host_b[3]} not above "
        f"{reference_name} top {reference}"
    )
    inspector_ref = inspector_top


report = {
    "status": "PASS",
    "tag": tag,
    "display_px": [W, H],
    "expected_form_factor": expected_ff,
    "studio_form_factor": actual_ff,
    "is_landscape": actual_landscape == "true",
    "preview_viewport_rect": [px, py, pw, ph],
    "window_bounds": list(window_bounds),
    "studio_curve_editor_host": list(host_b),
    "curve_key_toggle": list(toggle_b),
    "navigation_bar_height_px": nav_h,
    "inspector_top_px": inspector_ref,
}
(out / f"{tag}_verify.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(f"FORM_FACTOR_OK {tag} {W}x{H} studio_form_factor={actual_ff} is_landscape={actual_landscape} "
      f"nav={nav_h}px host={host_b} toggle={toggle_b}")
PY
  }

  FORM_FACTORS=(
    "COMPACT_PORTRAIT 320 568 pane-timeline false"
    "STANDARD_PORTRAIT 360 780 pane-timeline false"
    "PHONE_LANDSCAPE 540 360 pane-timeline true"
    "FOLDABLE_UNFOLDED 673 841 pane-inspector false"
    "TABLET_LANDSCAPE 900 490 pane-inspector true"
    "DESKTOP_EXPANDED 1600 900 pane-inspector true"
  )
  for spec in "${FORM_FACTORS[@]}"; do
    read -r ff w h leaf landscape <<< "$spec"
    log "FORM FACTOR $ff: ${w}x${h} @ density 160 (swap ${leaf}:CURVE_EDITOR)"
    adb -s "$AVD_SERIAL" shell wm size "${w}x${h}"
    adb -s "$AVD_SERIAL" shell wm density 160
    sleep 2
    adb -s "$AVD_SERIAL" shell wm size | tr -d '\r' | sed 's/^/  /' || true
    launch_and_capture "$ff" "$leaf"
    check_form_factor "$ff" "$w" "$h" "$ff" "$landscape" 0
  done

  # 7th non-bottom-edge probe on TABLET_LANDSCAPE: swap the upper pane-timeline
  # (the bottom-edge pane is pane-inspector here) to CURVE_EDITOR.
  log "NON-BOTTOM-EDGE PROBE: TABLET_LANDSCAPE 900x490 (swap pane-timeline:CURVE_EDITOR)"
  adb -s "$AVD_SERIAL" shell wm size 900x490
  adb -s "$AVD_SERIAL" shell wm density 160
  sleep 2
  launch_and_capture "TABLET_LANDSCAPE_non_bottom" "pane-timeline"
  check_form_factor "TABLET_LANDSCAPE_non_bottom" 900 490 TABLET_LANDSCAPE true 1

  trap - EXIT INT TERM
  cleanup_avd
fi

log "VERIFY_TASK_020_AVD_PASS"
