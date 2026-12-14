#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
BASE_REF="${BASE_REF:-origin/main}"
MODE="${ROBORAZZI_MODE:-verify}" # verify | record | compare
JVM_TEST_FLOOR="${JVM_TEST_FLOOR:-1668}"
ROBORAZZI_TOTAL_FLOOR="${ROBORAZZI_TOTAL_FLOOR:-93}"
SNAP_DIR="$REPO_ROOT/ui-studio/src/test/snapshots/images"


cd "$REPO_ROOT"


# 1. Protected-6 Zero-Diff SHA-256 Lock (6/6)
python3 - "$REPO_ROOT" << 'EOF'
import hashlib, os, sys


repo = sys.argv[1]
pinned = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
}
for rel, exp in pinned.items():
    got = hashlib.sha256(open(os.path.join(repo, rel), "rb").read()).hexdigest()
    assert got == exp, f"Protected-6 modified: {rel} ({got} != {exp})"
print("PASS: Protected-6 SHA-256 lock verified (6/6).")
EOF


# 2. God-File Line Caps, Static Contracts & Anti-AI-Slop Audit
python3 - "$REPO_ROOT" << 'EOF'
import os, re, sys


repo = sys.argv[1]
def read(rel):
    return open(os.path.join(repo, rel), encoding="utf-8").read()


caps = {
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt": 900,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt": 2200,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt": 2130,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorInspectorPanel.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt": 750,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt": 1380,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt": 410,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSplitModeOverlay.kt": 360,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt": 1020,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt": 790,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineClipCanvas.kt": 580,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineContextualBar.kt": 570,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/NodeStudioCanvas.kt": 1480,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/ViewportFrameScrubber.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/InspectorParamControls.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/ColorWheelsSection.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/InspectorHalfSheetHost.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/AddFxBrowserSheetHost.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/InspectorFxRootPanel.kt": 520,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/Stage3dParticlesGlslSection.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/AiAndAudioReactiveCards.kt": 450,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/GlslEditorHost.kt": 450,
}
for rel, cap in caps.items():
    lines = len(read(rel).splitlines())
    assert lines <= cap, f"Line cap violated: {rel} ({lines} > {cap})"


assert not os.path.exists(os.path.join(repo, "ui-studio/src/main/kotlin/com/kinetix3d/ui/Stage3dGlslInspectorTab.kt")), \
    "Superseded Stage3dGlslInspectorTab.kt (with invalid InlineGlslRecipes) must be deleted"
for root_dir, _, files in os.walk(os.path.join(repo, "ui-studio/src/main/kotlin")):
    for fname in files:
        if fname.endswith(".kt"):
            src_txt = open(os.path.join(root_dir, fname), encoding="utf-8").read()
            assert "InlineGlslRecipes" not in src_txt and "vec4 kinetix(vec4" not in src_txt, \
                f"Legacy invalid InlineGlslRecipes still present in {fname}"


bsp_rend_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt")
assert "headerActions" in bsp_rend_src and "hoistViewportSwitcher" in bsp_rend_src and 'contentDescription = "Switch pane"' in bsp_rend_src, \
    "WorkspaceBspRenderer.kt must provide inline headerActions, hoistViewportSwitcher, and preserve Switch pane semantics"
assert "testTagsAsResourceId = true" in bsp_rend_src, \
    "WorkspaceBspRenderer.kt DropdownMenu (L329) must set testTagsAsResourceId = true"
assert "PHONE_LANDSCAPE -> 36.dp" not in bsp_rend_src and "PHONE_LANDSCAPE -> 44.dp" in bsp_rend_src, \
    "WorkspaceBspRenderer.kt (L278) must raise BspPaneHeader PHONE_LANDSCAPE height from 36.dp to 44.dp"


op_insp_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/OperatorInspectorPanel.kt")
assert "testTagsAsResourceId = true" in op_insp_src, \
    "OperatorInspectorPanel.kt DropdownMenu (L141) must set testTagsAsResourceId = true"


split_overlay_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSplitModeOverlay.kt")
assert "Alignment.BottomCenter" in split_overlay_src and "Alignment.TopCenter" not in split_overlay_src, \
    "BspSplitModeOverlay.kt must place Split Mode pill at BottomCenter (never TopCenter overlapping Viewport header)"
assert "PHONE_LANDSCAPE -> 36.dp" not in split_overlay_src and "PHONE_LANDSCAPE -> 44.dp" in split_overlay_src, \
    "BspSplitModeOverlay.kt (L114) must raise cancelHeight for PHONE_LANDSCAPE from 36.dp to 44.dp"


app_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt")
assert "Stage3dGlslWorkspacePane" not in app_src and "Stage3dGlslInspectorTab" not in app_src, \
    "Legacy Stage3dGlslWorkspacePane / Stage3dGlslInspectorTab must not be referenced in KinetixStudioApp.kt"
assert "contentWindowInsets = WindowInsets(0, 0, 0, 0)" in app_src, \
    "KinetixStudioApp.kt root Scaffold must use WindowInsets(0, 0, 0, 0) for edge-to-edge full screen"
assert "WindowInsets.navigationBars.getBottom(" in app_src, \
    "KinetixStudioApp.kt must conditionally pad bottom chrome only when WindowInsets.navigationBars.getBottom(density) > 0"
assert "hasSelectedClip =" in app_src and "onOpenAddFx =" in app_src, \
    "KinetixStudioApp.kt must wire hasSelectedClip and onOpenAddFx into NodeStudioCanvas"
assert "hoistViewportSwitcher = true" in app_src and "viewportPaneSwitcherSlot" in app_src, \
    "KinetixStudioApp.kt must hoist VIEWPORT switcher into StudioViewportContainer"
assert "val rootMaxHeightDp = maxHeight" in app_src, \
    "KinetixStudioApp.kt must convert outer root Box (L1332) to BoxWithConstraints and capture val rootMaxHeightDp = maxHeight"
assert "isClipOnLockedTrack(" in app_src, \
    "KinetixStudioApp.kt must guard NodeStudioCanvas callbacks and deep-link preset import with isClipOnLockedTrack"
assert "showHeader = false" in app_src and "showHeader = true" not in app_src, \
    "KinetixStudioApp.kt must pass showHeader = false for both InspectorHalfSheetHost and docked INSPECTOR_FX panes (headerActions owns the docked header)"


dialog_host_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt")
assert "isClipOnLockedTrack(" in dialog_host_src or "commitClipNodeGraph(" in dialog_host_src, \
    "StudioDialogOverlayHost.kt must guard OperatorDeepSearchSheet and PresetPackageManager with track-lock check"


dialogs_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt")
assert "isClipOnLockedTrack(" in dialogs_src or "commitClipNodeGraph(" in dialogs_src, \
    "StudioDialogs.kt must guard PresetShareCardSheet.onImportPayload with track-lock check"


side_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt")
assert "internal fun launchMotionTracking(" in side_src and "internal fun launchAutoCutout(" in side_src, \
    "StudioSidePanelHost.kt must keep forwarding wrappers for StudioDebugAndShortcuts.kt"
assert "internal fun ColorLookRow(" in side_src and "internal data class ColorLookSpec(" in side_src and "internal fun applyColorLook(" in side_src, \
    "StudioSidePanelHost.kt must widen ColorLookRow, ColorLookSpec, and applyColorLook to internal for cross-package import by InspectorFxRootPanel"
assert "COMPACT_LANDSCAPE) {\n                                36.dp" not in side_src and "COMPACT_LANDSCAPE) 36.dp" not in side_src, \
    "StudioSidePanelHost.kt must remove 36.dp InspectorActionPill hardcode for COMPACT_LANDSCAPE"


vp_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt")
assert "viewportPaneSwitcherSlot" in vp_src and "TelemetryStatusPillLeaf(" in vp_src and "end = 52.dp" in vp_src, \
    "StudioViewportContainer.kt must compose viewportPaneSwitcherSlot and TelemetryStatusPillLeaf side-by-side in a TopStart Row (end = 52.dp, zIndex(2f))"
assert "scope=StudioViewportContainer" in vp_src and "BuildConfig.DEBUG" not in vp_src, \
    "StudioViewportContainer.kt must emit KinetixRecomp debug logging without BuildConfig.DEBUG"
assert vp_src.count('contentDescription = "preview_viewport_rect"') == 1 and 'testTag("preview_viewport_rect")' in vp_src, \
    "StudioViewportContainer.kt must preserve single contentDescription = preview_viewport_rect (L480) and testTag(preview_viewport_rect)"
assert vp_src.count("testTagsAsResourceId = true") >= 3, \
    "StudioViewportContainer.kt DropdownMenu calls (L1302, L1786, L1834) must set testTagsAsResourceId = true"
assert "hasPreviewBounds" in vp_src and "splitModeActiveState" in vp_src, \
    "StudioViewportContainer.kt must gate ViewportFrameScrubber on hasPreviewBounds and viewportPaneSwitcherSlot on !splitModeActiveState.value"


ctx_bar_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/timeline/TimelineContextualBar.kt")
assert "WindowInsets.navigationBars.getBottom(" in ctx_bar_src, \
    "TimelineContextualBar.kt must conditionally pad bottom navigationBars inside surfaceChrome when getBottom(density) > 0"
tl_panel_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/TimelinePanel.kt")
assert "WindowInsets.navigationBars.getBottom(" in tl_panel_src, \
    "TimelinePanel.kt TracksArea must conditionally add bottom navigationBars clearance when getBottom(density) > 0"


comp_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/theme/StudioComponents.kt")
assert comp_src.count("testTagsAsResourceId = true") >= 2, \
    "StudioComponents.kt must enable testTagsAsResourceId = true on both StudioBottomSheet (L604-608) and StudioDialog (L1058)"


half_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/InspectorHalfSheetHost.kt")
assert "StudioBottomSheet(" not in half_src, \
    "InspectorHalfSheetHost.kt must be a non-modal bottom overlay (no StudioBottomSheet scrim)"
assert 'testTag("inspector_half_sheet_close")' in half_src and "BackHandler(" in half_src, \
    "InspectorHalfSheetHost.kt must provide Close button (inspector_half_sheet_close) and LIFO BackHandler"
assert 'testTag("inspector_pill_strip")' in half_src, \
    "InspectorHalfSheetHost.kt must expose testTag(inspector_pill_strip) on the 4-pill switcher"
assert "220.dp" in half_src and "LocalDensity" in half_src and "rootMaxHeightDp" in half_src and "screenHeightDp" not in half_src, \
    "InspectorHalfSheetHost.kt must dynamically cap maxSheetHeightDp using rootMaxHeightDp (never LocalConfiguration.current.screenHeightDp)"
assert ".imePadding()" in half_src, \
    "InspectorHalfSheetHost.kt bottom-aligned sheet container must apply .imePadding()"


stage_sec_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/Stage3dParticlesGlslSection.kt")
assert 'testTag("stage3d_subtab_3d")' in stage_sec_src and 'testTag("stage3d_subtab_particles")' in stage_sec_src and 'testTag("stage3d_subtab_glsl")' in stage_sec_src, \
    "Stage3dParticlesGlslSection.kt must expose stage3d_subtab_3d, stage3d_subtab_particles, and stage3d_subtab_glsl"
assert 'testTag("glsl_recipe_apply_button")' in stage_sec_src, \
    "Stage3dParticlesGlslSection.kt GLSL sub-tab must expose glsl_recipe_apply_button"


root_panel_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/InspectorFxRootPanel.kt")
assert "showHeader: Boolean = true" in root_panel_src, \
    "InspectorFxRootPanel.kt must expose showHeader: Boolean = true for single-owner header contract"
assert 'testTag("inspector_pin_button")' in root_panel_src, \
    "InspectorFxRootPanel.kt must expose inspector_pin_button when pinned/docked in Portrait"
assert "ColorWheelsSection(" in root_panel_src, \
    "InspectorFxRootPanel.kt Pill 2 (Color / Mask) must directly mount ColorWheelsSection"
assert "ObsidianColorPickerSheet(" in root_panel_src and "onCommit(initial)" not in root_panel_src, \
    "InspectorFxRootPanel.kt (NodeInspectorPanelFor) must replace the no-op onColorPickRequest stub with a real track-lock-guarded ObsidianColorPickerSheet trigger"


wheels_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/inspector/ColorWheelsSection.kt")
assert "color_wheel_readout_" in wheels_src, \
    "ColorWheelsSection.kt must expose color_wheel_readout_$wheelKey live readout testTags"


fx_stack_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/ClipFxStackPanel.kt")
assert "fx_stack_card_" in fx_stack_src, \
    "ClipFxStackPanel.kt must attach fx_stack_card_${node.nodeId} on every effect card"


node_canvas_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/NodeStudioCanvas.kt")
assert 'testTag("node_studio_canvas")' in node_canvas_src, \
    "NodeStudioCanvas.kt must attach testTag(node_studio_canvas) on root container"
assert "hasSelectedClip: Boolean = true" in node_canvas_src and "onOpenAddFx: () -> Unit = {}" in node_canvas_src, \
    "NodeStudioCanvas.kt must expose defaulted hasSelectedClip and onOpenAddFx parameters"
assert 'testTag("node_studio_add_effect_cta")' in node_canvas_src, \
    "NodeStudioCanvas.kt must attach testTag(node_studio_add_effect_cta) on empty-state Add Effect CTA"
assert "WindowInsets.navigationBars.getBottom(" in node_canvas_src, \
    "NodeStudioCanvas.kt + Add Node FAB must conditionally pad bottom navigationBars when getBottom(density) > 0"


text_factory_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/TextClipFactory.kt")
assert "isClipOnLockedTrack(" in text_factory_src, \
    "TextClipFactory.kt must guard commitTextSource and commitTextNodeChannels with isClipOnLockedTrack"


stage3d_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/Stage3DInspectorPanel.kt")
assert "isLocked: Boolean" in stage3d_src and "currentOnStateCommit(defaults)" not in stage3d_src, \
    "Stage3DInspectorPanel.kt must support isLocked and delegate Reset Camera strictly to onResetCamera()"


particles_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/Particles3DPhysicsPanel.kt")
assert "isLocked: Boolean" in particles_src and "onLockedAttempt" in particles_src, \
    "Particles3DPhysicsPanel.kt must support isLocked and onLockedAttempt guard"


mask_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/MaskInspectorDeck.kt")
assert "enableScroll: Boolean" in mask_src, \
    "MaskInspectorDeck.kt must expose enableScroll: Boolean = true to prevent nested verticalScroll"
assert "enableScroll = false" in root_panel_src, \
    "InspectorFxRootPanel.kt Pill 2 must pass enableScroll = false to MaskInspectorDeck"


coord_src = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/state/NodeGraphCoordinator.kt")
assert "updateChannelPreservingCurve" in coord_src and "newValueY" in coord_src, \
    "NodeGraphCoordinator.kt must preserve curves and Vec2/Vec3 valueY"


slop_patterns = [
    (r"\b(ObsidianCanvas|ObsidianPanel|ObsidianCard|ObsidianElevated|ObsidianHairline|ObsidianBottomSheet|KinetixCyan|InkPrimary|InkSecondary|InkMuted)\b", "legacy token"),
    (r"[▾▸✓◆◇◀▶]", "Unicode chrome glyph"),
    (r"\bObsidianDialog\b", "forbidden ObsidianDialog"),
    (r"\bModalBottomSheet\s*\(", "forbidden stock M3 ModalBottomSheet"),
    (r"(?<!\.)\bSlider\s*\(", "forbidden raw Material Slider"),
]
for rel in caps:
    stripped = re.sub(r"/\*.*?\*/", "", read(rel), flags=re.S)
    stripped = re.sub(r"//[^\n]*", "", stripped)
    for pat, desc in slop_patterns:
        m = re.search(pat, stripped)
        assert not m, f"Anti-AI-Slop violation ({desc}) in {rel}: {m.group(0)!r}"


print("PASS: All TASK-013D God-file caps, static contracts, and Anti-AI-Slop checks verified.")
EOF


# 3. Standalone ktlint-1.8.0 gate
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint || true)"
fi
test -n "$KTLINT_BIN" && test -x "$KTLINT_BIN" || { echo "FAIL: Standalone ktlint binary not found" >&2; exit 1; }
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
task_pngs = [p for p in pngs if "task013d_" in os.path.basename(p).lower()]
assert len(pngs) >= total_floor, f"Expected >= {total_floor} total Roborazzi PNGs, found {len(pngs)}"
assert len(task_pngs) >= 11, f"Expected >= 11 TASK-013D Roborazzi PNGs, found {len(task_pngs)}"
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
    if "viewport_frame_scrubber_portrait" in os.path.basename(path).lower():
        # Verify edge-to-edge bottom (no dead pure-black inset band in bottom 4% of full-screen Portrait golden)
        y_start = int(h * 0.96)
        bottom_lums = [
            0.2126 * rgb[idx * 3] + 0.7152 * rgb[idx * 3 + 1] + 0.0722 * rgb[idx * 3 + 2]
            for y in range(y_start, h)
            for x in range(0, w, 4)
            for idx in (y * w + x,)
        ]
        assert max(bottom_lums) > 2.0, f"Dead black bottom band detected in {path}"
print(f"PASS: Audited {len(pngs)} total Roborazzi PNGs ({len(task_pngs)} non-blank TASK-013D goldens).")
EOF
