#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
MODE="${ROBORAZZI_MODE:-verify}" # record | verify | compare
SNAP_DIR="$REPO_ROOT/ui-studio/src/test/snapshots/images"
BASE_REF="${GIT_BASE_REF:-main}"


cd "$REPO_ROOT"
echo "=== TASK-013A Tier-1: Protected-6 Lock, God-File Caps, Hotfix A/B & Anti-AI-Slop Guards, 8-Module JVM (>= 1,539) & Roborazzi (>= 57 PNGs) ==="


# 1. Protected-6 zero-diff check against BASE_REF + live SHA-256 verification on all 6/6 files (main @ 0200b63)
python3 - "$REPO_ROOT" "$BASE_REF" << 'EOF'
import hashlib, os, subprocess, sys


repo_root, base_ref = sys.argv[1], sys.argv[2]
protected_6 = [
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt",
    "app/src/main/AndroidManifest.xml",
    "settings.gradle.kts",
    "gradle/libs.versions.toml",
]
pinned_sha256 = {
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
}


for rel, expected in pinned_sha256.items():
    full = os.path.join(repo_root, rel)
    actual = hashlib.sha256(open(full, "rb").read()).hexdigest()
    assert actual == expected, f"Protected-6 SHA-256 mismatch on {rel}: {actual} != {expected}"


if subprocess.run(["git", "-C", repo_root, "rev-parse", "--verify", base_ref], capture_output=True).returncode == 0:
    diff_out = subprocess.check_output(
        ["git", "-C", repo_root, "diff", "--name-only", base_ref, "--", *protected_6],
        text=True,
    ).strip()
    assert not diff_out, f"Protected-6 modified relative to {base_ref}:\n{diff_out}"


god_caps = {
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt": 1500,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 1080,
}
for rel, cap in god_caps.items():
    lines = sum(1 for _ in open(os.path.join(repo_root, rel), encoding="utf-8"))
    assert lines <= cap, f"God-file cap exceeded on {rel}: {lines} > {cap}"


dialogs_lines = sum(1 for _ in open(os.path.join(repo_root, "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt"), encoding="utf-8"))
assert dialogs_lines < 1354, f"Hotfix A must shrink StudioDialogs.kt strictly below 1,354 L (got {dialogs_lines})"


print("PASS: Protected-6 6/6 zero-diff + SHA-256 lock and God-file caps verified.")
EOF


# 2. Static contract checks for TASK-013A defect fixes + Hotfix A & Hotfix B guards
python3 - "$REPO_ROOT" << 'EOF'
import os, re, sys


repo = sys.argv[1]


def read(rel):
    return open(os.path.join(repo, rel), encoding="utf-8").read()


gizmo = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/ViewportTransformGizmoOverlay.kt")
assert "rightEdgeSashExclusionPx" in gizmo, "Missing rightEdgeSashExclusionPx retention in ViewportTransformGizmoOverlay.kt"
assert "onTransientOverridesChanged" in gizmo, "Missing onTransientOverridesChanged in ViewportTransformGizmoOverlay.kt"
assert "rememberUpdatedState(compRect)" in gizmo, "Missing rememberUpdatedState(compRect) in ViewportTransformGizmoOverlay.kt"
assert "rememberUpdatedState(viewportBounds)" in gizmo, "Missing rememberUpdatedState(viewportBounds) in ViewportTransformGizmoOverlay.kt"
assert "computeScreenRotationDeltaDeg" in gizmo, "Missing computeScreenRotationDeltaDeg in ViewportTransformGizmoOverlay.kt"
assert "computeGizmoBaseScale" in gizmo, "Missing non-compounding computeGizmoBaseScale in ViewportTransformGizmoOverlay.kt"
assert "startClipId" in gizmo and "startClipTransform" in gizmo, "Missing mid-drag startClipId/startClipTransform abort guard in ViewportTransformGizmoOverlay.kt"
assert "GizmoReadoutLeaf" in gizmo, "Missing isolated GizmoReadoutLeaf in ViewportTransformGizmoOverlay.kt"


vp = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt")
assert "val previewAxisLock = holder.previewAxisLockState.value" not in vp, "Composition read of holder.previewAxisLockState.value must be eliminated"
assert "axisLockProvider" in vp, "Missing draw-phase axisLockProvider on MagneticAxisGuide in StudioViewportContainer.kt"
assert "Snapshot.withoutReadObservation" in vp and "holder.splitFractionState.floatValue" in vp, "Missing Snapshot.withoutReadObservation on holder.splitFractionState.floatValue for ViewerSplitOverlay"
assert "onTransientOverridesChanged" in vp, "Missing gizmo onTransientOverridesChanged wiring in StudioViewportContainer.kt"
assert "onPlayheadChange(0L)" in vp, "Missing EOF rewind on floating Viewport HUD Play button in StudioViewportContainer.kt"
assert "ClipTimeRemapEvaluator.evaluateSourcePtsUs" in vp, "Missing overlay ClipTimeRemapEvaluator wiring in StudioViewportContainer.kt"


vso = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/ViewerSplitOverlay.kt")
assert "isDragging" in vso and "clampSplitFraction(initialFraction)" in vso, "Missing isDragging / clampSplitFraction(initialFraction) sync in ViewerSplitOverlay.kt"


bmo = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/BeatMarkersOverlay.kt")
assert "scrollPxProvider" in bmo and "viewportWidthPxProvider" in bmo, "Missing viewport culling providers in BeatMarkersOverlay.kt"


# Hotfix B guard: WorkspaceBspRenderer must use containerAxisPx + computeBspSashRatioDelta (never sash size.width/height)
bsp = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt")
assert "fun computeBspSashRatioDelta(" in bsp, "Missing computeBspSashRatioDelta helper in WorkspaceBspRenderer.kt"
assert "containerAxisPx" in bsp, "Missing parent containerAxisPx wiring in WorkspaceBspRenderer.kt"
assert "if (horizontal) size.width.toFloat() else size.height.toFloat()" not in bsp, "Stale sash-thickness axisPx bug still present in WorkspaceBspRenderer.kt"


# Hotfix A guard: zero StudioDialog call sites may wrap an uncapped verticalScroll directly inside StudioDialog
ui_kotlin_root = os.path.join(repo, "ui-studio/src/main/kotlin")
uncapped_dialog_scrolls = []
for dirpath, _, files in os.walk(ui_kotlin_root):
    for fname in sorted(files):
        if not fname.endswith(".kt"):
            continue
        full = os.path.join(dirpath, fname)
        raw = open(full, encoding="utf-8").read()
        stripped = re.sub(r"/\*.*?\*/", "", raw, flags=re.S)
        stripped = re.sub(r"//[^\n]*", "", stripped)
        for m in re.finditer(r"\bStudioDialog\s*\(", stripped):
            depth = 0
            idx = m.end() - 1
            while idx < len(stripped):
                ch = stripped[idx]
                if ch == "(":
                    depth += 1
                elif ch == ")":
                    depth -= 1
                    if depth == 0:
                        break
                idx += 1
            call_body = stripped[m.start():idx + 1]
            for vm in re.finditer(r"\.verticalScroll\s*\(", call_body):
                prefix = call_body[max(0, vm.start() - 160):vm.start()]
                if ".heightIn(" not in prefix:
                    line_no = stripped[:m.start() + vm.start()].count("\n") + 1
                    uncapped_dialog_scrolls.append(f"{os.path.relpath(full, repo)}:{line_no}")
assert not uncapped_dialog_scrolls, f"Hotfix A violated — uncapped verticalScroll inside StudioDialog: {uncapped_dialog_scrolls}"


tp = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt")
assert "showInlineSelectionBar" in tp, "Missing showInlineSelectionBar parameter in TimelinePanel.kt"
assert 'contentDescription = "timeline_tracks_row"' in tp and "testTagsAsResourceId = true" in tp, "Missing timeline_tracks_row uiautomator semantics in TimelinePanel.kt"
assert "dragProjectGeneration" in tp, "Missing dragProjectGeneration mid-drag undo abort guard in TimelinePanel.kt"
assert tp.find("TimelineStaticTracksLayer(") < tp.find("BeatMarkersOverlay("), "BeatMarkersOverlay must compose AFTER TimelineStaticTracksLayer"


pc = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/state/PlaybackCoordinator.kt")
assert "resolvePlaybackStartUs" in pc and "fun setPlaying(" in pc, "Missing EOF rewind helpers in PlaybackCoordinator.kt"


pe = read("core-model/src/main/kotlin/com/kinetix3d/model/ProjectEditor.kt")
assert "fun moveClipToTrack(" in pe, "Missing moveClipToTrack helper in ProjectEditor.kt"


mcs = read("engine-render/src/main/kotlin/com/kinetix3d/render/MediaCodecSource.kt")
assert "MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek" in mcs, "Missing proxy latch policy hook in MediaCodecSource.kt"


rt = read("engine-render/src/main/kotlin/com/kinetix3d/render/RenderThread.kt")
assert "MediaCodecProxyLatchPolicy.shouldMarkTicketRendered" in rt, "Missing hasRenderedTicket latch gate in RenderThread.kt"
assert "lastLoggedLatched" in rt, "Missing lastLoggedLatched throttle bypass in RenderThread.kt"


# Verify pinned 0200b63 (TASK-012D) & MainActivity.kt debug intent extras used by Tier-2/Tier-3 scripts
dbg = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDebugAndShortcuts.kt")
for extra in ("kinetix_bsp_reset", "kinetix_debug_lower_deck", "kinetix_debug_select_first_clip", "kinetix_debug_autoplay", "kinetix_debug_theme"):
    assert extra in dbg, f"Missing 0200b63 debug intent extra '{extra}' in StudioDebugAndShortcuts.kt"
assert "holder.playback.togglePlayback()" in dbg and "holder.playback.setPlaying(true)" in dbg, "Missing centralized EOF rewind routing for Key.Spacebar/Key.L in StudioDebugAndShortcuts.kt"
ma = read("app/src/main/java/com/kinetix3d/studio/MainActivity.kt")
for extra in ("kinetix_import_uri", "kinetix_autoplay", "kinetix_seek_us"):
    assert extra in ma, f"Missing MainActivity intent extra '{extra}' in MainActivity.kt"


# Anti-AI-Slop static regression gate across all TASK-013A modified :ui-studio files (comment-stripped)
ui_modified = [
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/ViewportTransformGizmoOverlay.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/ViewerSplitOverlay.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/SafeZoneOverlay.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/BeatMarkersOverlay.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelineGeometry.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/TimelineEditCoordinator.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/PlaybackCoordinator.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDebugAndShortcuts.kt",
]
slop_patterns = [
    (r"\b(ObsidianCanvas|ObsidianPanel|ObsidianCard|ObsidianElevated|ObsidianHairline|ObsidianBottomSheet|KinetixCyan|InkPrimary|InkSecondary|InkMuted)\b", "legacy color/container token"),
    (r"StudioShapeTokens\.(radiusXs|radiusSlider|radiusXl)\b", "legacy StudioShapeTokens radius"),
    (r"Color\s*\(\s*0x[0-9A-Fa-f_]+\s*\)", "hardcoded Color(0x...) literal"),
    (r"[▾▸✓◆◇◀▶]", "Unicode chrome glyph"),
    (r"\.blur\s*\(", "forbidden .blur( call"),
    (r"\bObsidianDialog\b", "forbidden ObsidianDialog reference"),
    (r"(?<!\.)\bSlider\s*\(", "forbidden raw Material Slider("),
    (r"\bhudSheenBrush\b", "forbidden hudSheenBrush reference"),
]
for rel in ui_modified:
    src = read(rel)
    stripped = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    stripped = re.sub(r"//[^\n]*", "", stripped)
    for pat, desc in slop_patterns:
        m = re.search(pat, stripped)
        assert not m, f"Anti-AI-Slop violation ({desc}) in {rel}: {m.group(0)!r}"


print("PASS: All TASK-013A static wiring, Hotfix A/B, 0200b63 extras, and Anti-AI-Slop invariants verified.")
EOF


# 2b. Standalone ktlint-1.8.0 gate over modified/added .kt/.kts files vs BASE_REF
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint || true)"
fi
test -n "$KTLINT_BIN" && test -x "$KTLINT_BIN" || {
  echo "FAIL: Standalone ktlint binary not found at \$HOME/.cache/check-on-phone/ktlint-1.8.0 or PATH" >&2
  exit 1
}
mapfile -t TOUCHED_KT < <(
  {
    if git -C "$REPO_ROOT" rev-parse --verify "$BASE_REF" >/dev/null 2>&1; then
      git -C "$REPO_ROOT" diff --name-only --diff-filter=ACMRT "$(git -C "$REPO_ROOT" merge-base "$BASE_REF" HEAD)"
    fi
    git -C "$REPO_ROOT" ls-files --others --exclude-standard
  } | { grep -E '\.kts?$' || true; } | sort -u
)
if [ "${#TOUCHED_KT[@]}" -gt 0 ]; then
  "$KTLINT_BIN" --relative "${TOUCHED_KT[@]}"
else
  echo "WARN: No touched .kt/.kts files found relative to $BASE_REF"
fi


# 3. 8-module pure-JVM unit tests + JUnit XML floor (>= 1,539 = 1,489 baseline + 50 new)
./gradlew \
  :core-model:test :core-evaluator:test \
  :core-platform-api:testDebugUnitTest :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest :engine-ai:testDebugUnitTest \
  :ui-studio:testDebugUnitTest :app:testDebugUnitTest --no-daemon


python3 - "$REPO_ROOT" << 'EOF'
import fnmatch, glob, os, sys, xml.etree.ElementTree as ET


repo_root = sys.argv[1]
raw_xmls = (
    glob.glob(os.path.join(repo_root, "*", "build", "test-results", "test", "TEST-*.xml"))
    + glob.glob(os.path.join(repo_root, "*", "build", "test-results", "testDebugUnitTest", "TEST-*.xml"))
)
xml_files = sorted(p for p in set(raw_xmls) if not fnmatch.fnmatch(os.path.basename(p), "TEST-*Roborazzi*.xml"))
assert xml_files, "No pure-JVM JUnit XML files found"
total = failures = errors = skipped = 0
for path in xml_files:
    root = ET.parse(path).getroot()
    total += int(root.attrib.get("tests", 0))
    failures += int(root.attrib.get("failures", 0))
    errors += int(root.attrib.get("errors", 0))
    skipped += int(root.attrib.get("skipped", 0))
executed = total - skipped
assert failures == 0 and errors == 0, f"JUnit failures={failures}, errors={errors}"
assert executed >= 1539, f"Pure-JVM test floor violated: executed={executed} < 1539"
print(f"PASS: Pure-JVM JUnit XML audit — {executed} executed @Tests (>= 1,539), 0 failures/errors.")
EOF


# 4. Roborazzi JVM Compose screenshot verification
case "$MODE" in
  record)  ./gradlew :ui-studio:recordRoborazziDebug --no-daemon ;;
  verify)  ./gradlew :ui-studio:verifyRoborazziDebug --no-daemon ;;
  compare) ./gradlew :ui-studio:compareRoborazziDebug --no-daemon ;;
  *) echo "FAIL: Unknown ROBORAZZI_MODE=$MODE" >&2; exit 2 ;;
esac


python3 - "$SNAP_DIR" "$REPO_ROOT" << 'EOF'
import glob, math, os, struct, sys


snap_dir, repo_root = sys.argv[1], sys.argv[2]
sys.path.insert(0, os.path.join(repo_root, "scripts"))
from check_ui_screenshots import decode_png_stdlib


pngs = sorted(glob.glob(os.path.join(snap_dir, "**", "*.png"), recursive=True))
task_pngs = [p for p in pngs if "task013a_" in os.path.basename(p).lower()]
assert len(pngs) >= 57, f"Expected >= 57 total Roborazzi PNGs (44 baseline + 13 new), found {len(pngs)}"
assert len(task_pngs) >= 13, f"Expected >= 13 TASK-013A Roborazzi PNGs, found {len(task_pngs)}"
for path in task_pngs:
    with open(path, "rb") as fh:
        hdr = fh.read(24)
    assert hdr[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {path}"
    w, h = struct.unpack(">II", hdr[16:24])
    size = os.path.getsize(path)
    assert w >= 320 and h >= 200 and size >= 4096, f"Suspicious PNG {w}x{h} ({size}B): {path}"
    dw, dh, rgb = decode_png_stdlib(path)
    assert dw == w and dh == h and len(rgb) == w * h * 3, f"Decoded dimension mismatch: {path}"
    step = max(1, (w * h) // 4096)
    lums = [
        0.2126 * rgb[i * 3] + 0.7152 * rgb[i * 3 + 1] + 0.0722 * rgb[i * 3 + 2]
        for i in range(0, w * h, step)
    ]
    mean = sum(lums) / len(lums)
    std = math.sqrt(sum((v - mean) ** 2 for v in lums) / len(lums))
    assert std >= 5.0 and mean > 2.0, f"Blank or flat-color golden PNG (mean={mean:.2f}, std={std:.2f}): {path}"
print(f"PASS: Audited {len(pngs)} total Roborazzi PNGs ({len(task_pngs)} non-blank TASK-013A goldens with luminance variance).")
EOF
