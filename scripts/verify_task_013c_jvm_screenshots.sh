#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
MODE="${ROBORAZZI_MODE:-verify}" # record | verify | compare
SNAP_DIR="$REPO_ROOT/ui-studio/src/test/snapshots/images"
BASE_REF="${GIT_BASE_REF:-main}"
# Post-TASK-013A (e88518e) + TASK-013B defaults (override via env if upstream baseline increases)
JVM_TEST_FLOOR="${JVM_TEST_FLOOR:-1638}"            # 1583 + 55 net new 013C pure-JVM @Tests
ROBORAZZI_TOTAL_FLOOR="${ROBORAZZI_TOTAL_FLOOR:-82}" # 71 + 11 new task013c_* real-composable goldens


cd "$REPO_ROOT"
echo "=== TASK-013C Tier-1: Protected-6 Lock, God-File Caps, Static Contracts, 8-Module JVM (>= $JVM_TEST_FLOOR) & Roborazzi (>= $ROBORAZZI_TOTAL_FLOOR PNGs) ==="


# 1. Protected-6 zero-diff + SHA-256 lock + God-file line caps
python3 - "$REPO_ROOT" "$BASE_REF" << 'EOF'
import hashlib, os, subprocess, sys


repo_root, base_ref = sys.argv[1], sys.argv[2]
protected_6 = [
    "settings.gradle.kts",
    "gradle/libs.versions.toml",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt",
    "app/src/main/AndroidManifest.xml",
]
pinned_sha256 = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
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


caps = {
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectEditor.kt": 1180,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt": 750,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt": 895,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt": 2215,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/state/TimelineEditCoordinator.kt": 1350,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/CurveGraphBinding.kt": 520,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/DualModeGraphEditor.kt": 1210,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt": 1175,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/theme/StudioIcons.kt": 1080,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelineGeometry.kt": 380,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTransportBar.kt": 550,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTrackHeaderRail.kt": 550,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineRulerAndPlayhead.kt": 550,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt": 550,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineContextualBar.kt": 550,
}
for rel, cap in caps.items():
    full = os.path.join(repo_root, rel)
    assert os.path.isfile(full), f"Missing required file: {rel}"
    lines = sum(1 for _ in open(full, encoding="utf-8"))
    assert lines <= cap, f"Line cap exceeded on {rel}: {lines} > {cap}"


print("PASS: Protected-6 6/6 zero-diff + SHA-256 lock and all God-file caps verified.")
EOF


# 2. Static contract & Anti-AI-Slop checks (D-01..D-18)
python3 - "$REPO_ROOT" << 'EOF'
import os, re, sys


repo = sys.argv[1]
def read(rel):
    return open(os.path.join(repo, rel), encoding="utf-8").read()


geom = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelineGeometry.kt")
for sym in ("TRIM_GRIP_MIN_CLIP_DP", "resolveTrimGripSpec", "computeAdaptiveRulerStepUs", "formatRulerTickLabel", "computeClipLabelLeftInsetPx"):
    assert sym in geom, f"Missing {sym} in TimelineGeometry.kt"


coord = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/state/TimelineEditCoordinator.kt")
for sym in ("isTrackLocked", "isClipOnLockedTrack", "toggleTrackLock", "toggleTrackShy", "reorderTrack", "deleteTrack", "toggleClipMute", "cycleClipSpeed", "updateClipAudioCurve"):
    assert sym in coord, f"Missing {sym} in TimelineEditCoordinator.kt"
assert "toPersistentList(mutable)" not in coord, "Must use mutable.toPersistentList() extension in TimelineEditCoordinator.kt"


icons = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/theme/StudioIcons.kt")
for sym in ("val Lock:", "val LockOpen:", "val Magnet:", "val Loop:", "val Speed:", "val DragHandle:"):
    assert sym in icons, f"Missing icon {sym} in StudioIcons.kt"


shells = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt")
assert "contextualClipBarSlot" not in shells, "Top-mounted contextualClipBarSlot must be removed from StudioShells.kt"
assert "fun StudioContextualClipBar(" not in shells, "StudioContextualClipBar must be extracted to TimelineContextualBar.kt"


vp = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt")
assert "event=surfaceChanged" in vp, "Missing KinetixRenderView event=surfaceChanged telemetry in StudioViewportContainer.kt"
assert 'testTag("preview_viewport_rect")' in vp, "Missing outer preview_viewport_rect testTag in StudioViewportContainer.kt"
assert 'contentDescription = "preview_viewport_rect"' in vp, "Must preserve L467 contentDescription = preview_viewport_rect for 013A compatibility"


app = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt")
assert "contextualClipBarSlot" not in app, "contextualClipBarSlot argument must be removed from KinetixStudioApp.kt"


curve = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt")
for forbidden in ("LOWER_DECK_TRACKPAD", "LOWER_DECK_CURVE", "LOWER_DECK_MASK", "TRACKPAD_TAB", "showLandscapeFxDrawerState"):
    assert forbidden not in curve, f"Stale post-013B routing {forbidden!r} still in StudioCurveEditorHost.kt"
assert "showTrackpadSheetState" in curve and "focusOrSwapWorkspacePane" in curve, "Missing post-013B BSP routing in StudioCurveEditorHost.kt"
assert "toggleTrackLock" in curve and "toggleClipMute" in curve and "onCycleClipSpeed" in curve, "Missing track lock / persisted clip mute / onCycleClipSpeed wiring in StudioCurveEditorHost.kt"
assert "addMarker" in curve and "splitAll" in curve, "Missing onAddMarker (addMarker) / onSplitAll (splitAll) wiring in StudioCurveEditorHost.kt"
assert "isClipOnLockedTrack" in curve and "isTrackLocked" in curve, "Direct/preview callbacks (incl. previewMoveToTrackBounds & onMoveToTrackCommit) in StudioCurveEditorHost.kt must be guarded by isClipOnLockedTrack / isTrackLocked"


panel = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt")
assert "fun formatTrimDeltaBadge(" in (panel + geom), "Must preserve internal fun formatTrimDeltaBadge in com.kinetix3d.ui (TimelinePanel.kt or TimelineGeometry.kt)"
assert "liveZoomFactorState" in panel and "liveZoomPivotOffsetPxState" in panel, "Missing draw-phase liveZoomFactorState / liveZoomPivotOffsetPxState for KinetixRecomp == 0 focal-point pinch zoom"
assert "pendingZoomScrollPx" in panel and "withFrameNanos" in panel, "Must preserve LaunchedEffect(Unit) pendingZoomScrollPx withFrameNanos scroll commit"
assert "VelocityBezierCurve" in panel and "TimeRemapSpec.SpeedRamp" not in panel, "Must use real TimeRemapSpec.VelocityBezierCurve (not nonexistent SpeedRamp)"
assert "TimelineContextualBar(" in panel, "TimelineContextualBar must be mounted inside TimelinePanel.kt"
assert "TimelineEmptyStateOverlay(" in panel, "TimelineEmptyStateOverlay must be mounted outside scrolling canvas in TimelinePanel.kt"
assert "rulerTickLayouts" not in panel, "Dead rulerTickLayouts must be removed from TimelinePanel.kt"
assert "240.dp" in panel, "TimelinePanel.kt must use maxHeight < 240.dp overlay threshold so 320x225 keeps >= 100.dp tracks"


ctx_bar = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineContextualBar.kt")
assert ".horizontalScroll(" in ctx_bar, "TimelineContextualBar must use horizontalScroll (320dp/fontScale=1.5 safe)"
assert "contextual_clip_bar" in ctx_bar, "Must preserve contextual_clip_bar testTag"
assert "isSelectedTrackLocked" in ctx_bar, "TimelineContextualBar must disable mutating chips when isSelectedTrackLocked"
assert "VolumeOff" in ctx_bar and "VolumeUp" in ctx_bar, "TimelineContextualBar must toggle VolumeOff/VolumeUp dynamically"
# Intent: the Speed chip must never reuse the Undo glyph (Slide -/Slide + legitimately do).
assert "ContextChip(speedLabel, speedIcon" in ctx_bar, "TimelineContextualBar Speed chip must use speedIcon, never StudioIcons.Undo"
assert "Dismiss selection" in ctx_bar, "TimelineContextualBar Close chip must expose contentDescription='Dismiss selection'"
assert "More clip actions" in ctx_bar and "testTagsAsResourceId" in ctx_bar, "TimelineContextualBar must expose 'More clip actions' overflow menu with testTagsAsResourceId = true"


filmstrip_test = read("ui-studio/src/test/kotlin/com/kinetix3d/ui/FilmstripLruCacheTest.kt")
assert "computeTrimGripHitZone" not in filmstrip_test and "resolveTrimGripSpec" in filmstrip_test, "FilmstripLruCacheTest.kt must migrate computeTrimGripHitZone -> resolveTrimGripSpec"


ruler = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineRulerAndPlayhead.kt")
assert "down.isConsumed" in ruler, "TimelineRulerAndPlayhead must guard awaitFirstDown with down.isConsumed"
assert "timeline_ruler" in ruler, "TimelineRulerAndPlayhead must expose testTag(\"timeline_ruler\")"


canvas = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt")
assert "down.isConsumed" in canvas, "TimelineClipCanvas must guard awaitFirstDown with down.isConsumed"
assert "fontScale" in canvas, "TimelineClipCanvas must include fontScale in clipLabelLayouts cache keys"
assert "timeline_empty_import_cta" in canvas and "Import Media" in canvas, "Missing interactive Import Media empty-state CTA"
assert "timeline_tracks_canvas" in canvas, "Must preserve timeline_tracks_canvas testTag"
assert "CustomAccessibilityAction" in canvas and "31" in canvas, "TimelineClipCanvas must cap clip CustomAccessibilityAction entries to <= 31 (<= 32 total with Clear selection)"
assert "edgeHitTester" in canvas and "edgeHitTester" in panel, "TimelineClipCanvas/TimelinePanel must wire defaulted edgeHitTester lambda to hitTestClipEdge(..., density = density.density)"
transport = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTransportBar.kt")
assert "400.dp" in transport, "TimelineTransportBar must use maxWidth < 400.dp compact-zoom breakpoint"
assert "timeline_transport_strip" in transport, "TimelineTransportBar center scrollable Row must expose testTag('timeline_transport_strip')"
assert "BoxWithConstraints" in canvas, "TimelineEmptyStateOverlay in TimelineClipCanvas.kt must adapt via BoxWithConstraints"
assert "fun TimelineEmptyStateOverlay(" in canvas, "TimelineEmptyStateOverlay must be defined as a separate composable in TimelineClipCanvas.kt"


editor = read("core-model/src/main/kotlin/com/kinetix3d/model/ProjectEditor.kt")
assert "fun deleteTrack(" in editor, "Missing ProjectEditor.deleteTrack in ProjectEditor.kt"
extracted_audio = read("core-model/src/main/kotlin/com/kinetix3d/model/ExtractedAudioProjectHelper.kt")
assert "!it.isLocked" in extracted_audio, "ExtractedAudioProjectHelper.attachExtractedAudioClip must filter out locked audio tracks"


assert "Add Video Track" in transport and "Add Audio Track" in transport, "TimelineTransportBar +Track menu must expose explicit Add Video Track and Add Audio Track rows"
assert "timeline_add_video_track" in transport and "timeline_add_audio_track" in transport, "TimelineTransportBar +Track rows must expose timeline_add_video_track / timeline_add_audio_track testTags"
assert "testTagsAsResourceId" in transport, "TimelineTransportBar +Track DropdownMenu must set testTagsAsResourceId = true"


rail = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTrackHeaderRail.kt")
assert "testTagsAsResourceId" in rail, "TimelineTrackHeaderRail popover must set testTagsAsResourceId = true"
assert "contentDescription" in rail, "TimelineTrackHeaderRail collapsed track cells must expose dynamic TalkBack contentDescription"
assert "Delete Track" in rail and "onDeleteTrack" in rail, "TimelineTrackHeaderRail must expose Delete Track action wired to onDeleteTrack"
assert "onDeleteTrack" in panel and "onDeleteTrack" in curve, "TimelinePanel and StudioCurveEditorHost must wire onDeleteTrack"


binding = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/CurveGraphBinding.kt")
for sym in ("AUDIO_CHANNEL", "SPEED_CHANNEL", "listAllClipTargets", "resolveAutoSelectedTarget", "formatParamChipLabel", "resolveAudioCurve", "commitAudioCurve"):
    assert sym in binding, f"Missing {sym} in CurveGraphBinding.kt"
dual = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/DualModeGraphEditor.kt")
assert "Keyframed Only" in dual and "All Keyframes" in dual and "curve_keyframed_filter_chip" in dual, "DualModeGraphEditor must expose Keyframed Only / All Keyframes filter chip"
assert "formatParamChipLabel" in dual, "DualModeGraphEditor must format param chips with keyframe count badges via formatParamChipLabel"
assert "canMutateKeyframes" in dual, "DualModeGraphEditor must disable + Key and GraphCanvas mutations when Keyframed Only is empty"
assert "CurveTargetKind.SPEED_CHANNEL" in dual, "DualModeGraphEditor must show speed Y-axis label and Reset 1x for SPEED_CHANNEL"
assert "listAllClipTargets" in curve and "resolveAutoSelectedTarget" in curve and "updateClipAudioCurve" in curve, "StudioCurveEditorHost must wire all-tab CurveGraphBinding targets, auto-selection, and audio curve commit"
assert "No keyframes on this clip yet. Switch to All Keyframes to select a channel and add keyframes." in curve, "StudioCurveEditorHost must render Keyframed Only empty state message"


fixtures = read("ui-studio/src/test/kotlin/com/kinetix3d/ui/screenshots/StudioScreenshotTestFixtures.kt")
assert "3D Stage & GLSL" not in fixtures, "Stale mockup fixture text '3D Stage & GLSL' must be removed"


# Anti-AI-Slop sweep on all touched/new timeline UI files
ui_files = [
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/DualModeGraphEditor.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTransportBar.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineTrackHeaderRail.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineRulerAndPlayhead.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineContextualBar.kt",
]
slop_patterns = [
    (r"\b(ObsidianCanvas|ObsidianPanel|ObsidianCard|ObsidianElevated|ObsidianHairline|ObsidianBottomSheet|KinetixCyan|InkPrimary|InkSecondary|InkMuted)\b", "legacy token"),
    (r"[▾▸✓◆◇◀▶]", "Unicode chrome glyph"),
    (r"\bObsidianDialog\b", "forbidden ObsidianDialog"),
    (r"\bModalBottomSheet\s*\(", "forbidden stock M3 ModalBottomSheet"),
    (r"(?<!\.)\bSlider\s*\(", "forbidden raw Material Slider"),
]
for rel in ui_files:
    stripped = re.sub(r"/\*.*?\*/", "", read(rel), flags=re.S)
    stripped = re.sub(r"//[^\n]*", "", stripped)
    for pat, desc in slop_patterns:
        m = re.search(pat, stripped)
        assert not m, f"Anti-AI-Slop violation ({desc}) in {rel}: {m.group(0)!r}"


print("PASS: All TASK-013C static contracts (D-01..D-18) and Anti-AI-Slop checks verified.")
EOF


# 3. Standalone ktlint-1.8.0 gate over touched .kt/.kts files
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint || true)"
fi
test -n "$KTLINT_BIN" && test -x "$KTLINT_BIN" || {
  echo "FAIL: Standalone ktlint binary not found" >&2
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
fi


# 4. 8-module pure-JVM unit tests + JUnit XML floor
./gradlew \
  :core-model:test :core-evaluator:test \
  :core-platform-api:testDebugUnitTest :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest :engine-ai:testDebugUnitTest \
  :ui-studio:testDebugUnitTest :app:testDebugUnitTest --no-daemon


python3 - "$REPO_ROOT" "$JVM_TEST_FLOOR" << 'EOF'
import fnmatch, glob, os, sys, xml.etree.ElementTree as ET


repo_root, floor = sys.argv[1], int(sys.argv[2])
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
assert executed >= floor, f"Pure-JVM test floor violated: executed={executed} < {floor}"
print(f"PASS: Pure-JVM JUnit XML audit — {executed} executed @Tests (>= {floor}), 0 failures/errors.")
EOF


# 5. Roborazzi JVM Compose screenshot verification
case "$MODE" in
  record)  ./gradlew :ui-studio:recordRoborazziDebug --no-daemon ;;
  verify)  ./gradlew :ui-studio:verifyRoborazziDebug --no-daemon ;;
  compare) ./gradlew :ui-studio:compareRoborazziDebug --no-daemon ;;
  *) echo "FAIL: Unknown ROBORAZZI_MODE=$MODE" >&2; exit 2 ;;
esac


python3 - "$SNAP_DIR" "$REPO_ROOT" "$ROBORAZZI_TOTAL_FLOOR" << 'EOF'
import glob, math, os, struct, sys


snap_dir, repo_root, total_floor = sys.argv[1], sys.argv[2], int(sys.argv[3])
sys.path.insert(0, os.path.join(repo_root, "scripts"))
from check_ui_screenshots import decode_png_stdlib


pngs = sorted(glob.glob(os.path.join(snap_dir, "**", "*.png"), recursive=True))
task_pngs = [p for p in pngs if "task013c_" in os.path.basename(p).lower()]
assert len(pngs) >= total_floor, f"Expected >= {total_floor} total Roborazzi PNGs, found {len(pngs)}"
assert len(task_pngs) >= 11, f"Expected >= 11 TASK-013C Roborazzi PNGs, found {len(task_pngs)}"
for path in task_pngs:
    with open(path, "rb") as fh:
        hdr = fh.read(24)
    assert hdr[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {path}"
    w, h = struct.unpack(">II", hdr[16:24])
    assert w >= 320 and h >= 200 and os.path.getsize(path) >= 4096, f"Suspicious PNG: {path}"
    dw, dh, rgb = decode_png_stdlib(path)
    assert dw == w and dh == h and len(rgb) == w * h * 3, f"Decoded dimension mismatch: {path}"
    step = max(1, (w * h) // 4096)
    lums = [0.2126 * rgb[i * 3] + 0.7152 * rgb[i * 3 + 1] + 0.0722 * rgb[i * 3 + 2] for i in range(0, w * h, step)]
    mean = sum(lums) / len(lums)
    std = math.sqrt(sum((v - mean) ** 2 for v in lums) / len(lums))
    assert std >= 5.0 and mean > 2.0, f"Blank/flat golden PNG (mean={mean:.2f}, std={std:.2f}): {path}"
print(f"PASS: Audited {len(pngs)} total Roborazzi PNGs ({len(task_pngs)} non-blank TASK-013C goldens).")
EOF
