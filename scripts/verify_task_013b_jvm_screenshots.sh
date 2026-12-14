#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
MODE="${ROBORAZZI_MODE:-verify}" # record | verify | compare
SNAP_DIR="$REPO_ROOT/ui-studio/src/test/snapshots/images"
BASE_REF="${GIT_BASE_REF:-main}"
JVM_TEST_FLOOR="${JVM_TEST_FLOOR:-1583}"            # 1539 + 44 on post-TASK-013A (e88518e)
ROBORAZZI_TOTAL_FLOOR="${ROBORAZZI_TOTAL_FLOOR:-71}" # 57 + 14 on post-TASK-013A (e88518e)


cd "$REPO_ROOT"
echo "=== TASK-013B Tier-1: Protected-6 Lock, God-File Caps, Static Contracts, 8-Module JVM (>= $JVM_TEST_FLOOR) & Roborazzi (>= $ROBORAZZI_TOTAL_FLOOR PNGs) ==="


# 1. Protected-6 zero-diff + SHA-256 lock + God-file line caps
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


caps = {
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt": 600,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt": 2808,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt": 1351,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt": 2239,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt": 1175,
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt": 2441,
    "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt": 953,
}
for rel, cap in caps.items():
    lines = sum(1 for _ in open(os.path.join(repo_root, rel), encoding="utf-8"))
    assert lines <= cap, f"Line cap exceeded on {rel}: {lines} > {cap}"


print("PASS: Protected-6 6/6 zero-diff + SHA-256 lock and all God-file caps verified.")
EOF


# 2. Static contract & Anti-AI-Slop checks
python3 - "$REPO_ROOT" << 'EOF'
import os, re, sys


repo = sys.argv[1]
def read(rel):
    return open(os.path.join(repo, rel), encoding="utf-8").read()


model = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspModel.kt")
assert "STAGE_3D_GLSL" not in model, "STAGE_3D_GLSL must be removed from WorkspaceBspModel.kt"
for sym in (
    "BSP_SLIDE_MERGE_LOW_THRESHOLD",
    "BSP_SLIDE_MERGE_HIGH_THRESHOLD",
    "BSP_LIVE_DRAG_MIN_RATIO",
    "BSP_LIVE_DRAG_MAX_RATIO",
    "clampLiveSashDragRatio",
    "computeRootCoordSashRatio",
    "resolveSlideToMergeTarget",
    "resolvePreferredMergeKeepFirst",
    "resolveSplitModeCut",
    "collapseSplit",
    "resolveNodeStudioRailWidthDp",
):
    assert sym in model, f"Missing {sym} in WorkspaceBspModel.kt"


codec = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspCodec.kt")
assert '"STAGE_3D_GLSL"' in codec and "WorkspacePaneType.INSPECTOR_FX" in codec, "Missing lossless STAGE_3D_GLSL migration in WorkspaceBspCodec.kt"


ctrl = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspController.kt")
assert "STAGE_3D_GLSL" not in ctrl, "Stale STAGE_3D_GLSL reference in WorkspaceBspController.kt"
for sym in ("splitModeActiveState", "mergePreviewTargetState", "enterSplitMode", "exitSplitMode", "mergeSplitCollapse", "clampLiveSashDragRatio", "findViewportPaneIds", "isSoleViewportFocused"):
    assert sym in ctrl, f"Missing {sym} in WorkspaceBspController.kt"


rend = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt")
assert "leaf.type != WorkspacePaneType.VIEWPORT" not in rend, "VIEWPORT header exclusion must be removed"
assert "BSP_LIVE_DRAG_MIN_RATIO" in rend and "BSP_LIVE_DRAG_MAX_RATIO" in rend, "BspSplitLayout MeasurePolicy must use BSP_LIVE_DRAG_MIN_RATIO..BSP_LIVE_DRAG_MAX_RATIO"
for forbidden in ("Split horizontally", "Split vertically", "Maximize pane", "Join pane", "Pane actions"):
    assert forbidden not in rend, f"Forbidden legacy header action {forbidden!r} still in WorkspaceBspRenderer.kt"
assert "BspSplitModeOverlay" in rend and "BspSashHandle" in rend, "Missing BspSplitModeOverlay/BspSashHandle wiring"
assert "BSP_MAX_LEAVES" in rend and "canSplitMore" in rend, "WorkspaceBspRenderer must pass canSplitMore = root.leafCount() < BSP_MAX_LEAVES to BspSashHandle"
assert "clearAndSetSemantics" in rend, "WorkspaceBspRenderer must isolate underlying BSP panes with clearAndSetSemantics while Split Mode is active"


sash = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSashHandle.kt")
assert "internal fun computeBspSashRatioDelta(" in sash, "BspSashHandle.kt must preserve internal fun computeBspSashRatioDelta for WorkspaceBspSashMathTest.kt"
assert "isAttached" in sash and "localToRoot" in sash, "BspSashHandle must guard localToRoot with isAttached"
assert "computeRootCoordSashRatio" in sash and "resolveSlideToMergeTarget" in sash, "BspSashHandle must use root-coord 1:1 tracking + slide-to-merge"
assert "resolvePreferredMergeKeepFirst" in sash, "BspSashHandle tap-pill Merge must use resolvePreferredMergeKeepFirst"
assert "HapticFeedbackType" in sash, "Missing haptic tick on slide-to-merge threshold crossing"
assert "canSplitMore" in sash, "BspSashHandle must gate tap-pill Split item with canSplitMore"
assert 'CustomAccessibilityAction("Merge panes")' in sash and "onClick(" in sash, "BspSashHandle must expose TalkBack onClick and Merge panes CustomAccessibilityAction"


overlay = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSplitModeOverlay.kt")
assert "0.56f" in overlay and "Release to Merge" in overlay and "bsp_split_mode_overlay" in overlay, "Missing Split Mode scrim/tag or Release to Merge label"
assert "pointerInput(root, containerSizeDp)" in overlay or "rememberUpdatedState(containerSizeDp)" in overlay, "BspSplitModeOverlay must capture fresh containerSizeDp across resizes"
assert "TextOverflow.Ellipsis" in overlay and "maxLines = 1" in overlay and "softWrap = false" in overlay, "BspSplitModeOverlay pill & BspMergeAbsorptionScrim must guard overflow with maxLines = 1, softWrap = false, and TextOverflow.Ellipsis"
assert "CustomAccessibilityAction" in overlay and "Split horizontally" in overlay and "Split vertically" in overlay, "BspSplitModeOverlay must expose TalkBack Split horizontally / Split vertically customActions"
assert "isTraversalGroup = true" in overlay and ".focusable()" in overlay, "BspSplitModeOverlay must set isTraversalGroup = true on root Box and attach Split Mode customActions on a .focusable() status pill"


vp = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt")
assert 'contentDescription = "More actions"' in vp, "Must preserve 'More actions' contentDescription verbatim"
assert "resolveTopBarOverflowItems" in vp and "Split Pane" in vp, "Missing pruned top bar overflow contract"
assert "fun WorkspaceMenuLabel(" not in vp, "Orphaned WorkspaceMenuLabel must be removed from StudioViewportContainer.kt"
assert "holder.activeTrackpadModeState.value == OmniTrackpadMode.PIVOT" not in vp, "allowAnchorDrag must be decoupled from OmniTrackpadMode.PIVOT"
assert "showTrackpadSheetState" in vp, "Missing on-demand Trackpad trigger in ViewportOptionsMenuButton"


side = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt")
assert "fun StudioBottomDock(" not in side, "StudioBottomDock must be removed from StudioSidePanelHost.kt"
assert "resolveEffectiveSidePanelTabWithStage3d" in side and "allowCompactDeckTabs" in side, "Missing STAGE_3D_GLSL_TAB / allowCompactDeckTabs resolution in StudioSidePanelHost.kt"
assert "compactSpec.tabIds" in side and "SideEffect { holder.sidePanelTabState.intValue = 0 }" in side, "compactFxTabs must defensively coerce non-compact/stale TRACKPAD_TAB to 0"
assert "compactStageLabel" in side and "maxWidth < 210.dp" in side, "COMPACT_LANDSCAPE subset bar must preserve adaptive compactStageLabel guard"
assert "Stage3dGlslInspectorTab(" in side, "Missing Stage3dGlslInspectorTab wiring in StudioSidePanelHost.kt"
assert "showTrackpadSheetState.value = false" in side, "OmniTrackpadDeckHost onOpenMask must dismiss showTrackpadSheetState"
assert "holder.nodeGraph.showPresetManagerState.value = true" in side and 'contentDescription = "Open Presets"' in side, "Inspector & FX Tab 0 must wire Open Presets pill to holder.nodeGraph.showPresetManagerState.value = true"
assert "focusOrSwapWorkspacePane(WorkspacePaneType.INSPECTOR_FX)" in side and "holder.sidePanelTabState.intValue = MASK_TAB" in side, "OmniTrackpadDeckHost onOpenMask must select MASK_TAB and focus/swap INSPECTOR_FX across all form factors"
assert "holder.showLandscapeFxDrawerState.value = true" not in side and "LOWER_DECK_MASK" not in side, "OmniTrackpadDeckHost onOpenMask must remove dead showLandscapeFxDrawerState and LOWER_DECK_MASK branches"


stage_tab = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/Stage3dGlslInspectorTab.kt")
assert "onGraphChanged" in stage_tab, "Stage3dGlslInspectorTab must plumb onGraphChanged for GlslRecipePane persistence"
assert "FlowRow(" in stage_tab and "TextOverflow.Ellipsis" in stage_tab, "Stage3dGlslInspectorTab GlslRecipePane must use FlowRow and TextOverflow.Ellipsis on bottom CTAs"


curve = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioCurveEditorHost.kt")
assert "LOWER_DECK_TRACKPAD" not in curve, "StudioCurveEditorHost.kt must remove LOWER_DECK_TRACKPAD and route all onOpenTransform branches to showTrackpadSheetState"
assert "showTrackpadSheetState" in curve, "Missing showTrackpadSheetState routing in StudioCurveEditorHost.kt"


dbg = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDebugAndShortcuts.kt")
assert "STAGE_3D_GLSL_TAB" in dbg, "StudioDebugAndShortcuts.kt must update sidePanelTab upper clamp to STAGE_3D_GLSL_TAB"
assert "LOWER_DECK_TRACKPAD" not in dbg, "StudioDebugAndShortcuts.kt must replace LOWER_DECK_TRACKPAD in cfg.openTrackpad with showTrackpadSheetState"
assert "showTrackpadSheetState.value = false" in dbg, "dismissAllModals must reset holder.showTrackpadSheetState.value = false"
assert "showTrackpadSheetState.value = true" in dbg, "cfg.openTrackpad must set holder.showTrackpadSheetState.value = true"
assert "splitModeActiveState.value" in dbg and "Key.Escape" in dbg and "exitSplitMode()" in dbg, "StudioDebugAndShortcuts.kt must include splitModeActiveState in hasModalDialog and exit Split Mode on Key.Escape"


app = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt")
assert "Stage3dGlslWorkspacePane" not in app, "Duplicate Stage3dGlslWorkspacePane must be removed from KinetixStudioApp.kt"
assert "StudioBottomDock(" not in app, "StudioBottomDock wiring must be removed from KinetixStudioApp.kt"
assert "stage3dGlslSlot" not in app, "stage3dGlslSlot must be removed from KinetixStudioApp.kt"
assert "resolveNodeStudioRailWidthDp" in app, "Missing responsive Node Studio rail width clamp in KinetixStudioApp.kt"
assert "AudioEqStrip(" in app, "AudioEqStrip must be placed inside scrollable audioMixerSlot in KinetixStudioApp.kt"


host = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt")
assert "showTrackpadSheetState" in host and "sheetGesturesEnabled = false" in host, "Missing on-demand OmniTrackpad StudioBottomSheet(sheetGesturesEnabled = false)"
assert "0.75f" in host and "0.62f" in host and "weight(1f, fill = false)" in host, "Missing explicit 0.75f/0.62f maxHeightFraction + direct weight(1f, fill = false) mount on OmniTrackpad sheet"


dialogs = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt")
assert "STAGE_3D_GLSL_TAB = 8" in dialogs and "3D / GLSL" in dialogs, "Missing STAGE_3D_GLSL_TAB = 8 in StudioDialogs.kt"


glsl = read("ui-studio/src/main/kotlin/com/kinetix3d/ui/LiveGlslEditorSheet.kt")
assert glsl.count(".verticalScroll(") == 1, f"LiveGlslEditorSheet.kt must have exactly 1 verticalScroll (found {glsl.count('.verticalScroll(')})"
assert "heightIn(min = 120.dp)" in glsl, "LiveGlslEditorSheet.kt must use heightIn(min = 120.dp) on code editor inside sole outer verticalScroll"


# Anti-AI-Slop sweep on modified/new :ui-studio files
ui_files = [
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspModel.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspCodec.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspController.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/WorkspaceBspRenderer.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSashHandle.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/workspace/BspSplitModeOverlay.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/Stage3dGlslInspectorTab.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/WorkspacePaneContentHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioViewportContainer.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioShells.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogOverlayHost.kt",
    "ui-studio/src/main/kotlin/com/kinetix3d/ui/LiveGlslEditorSheet.kt",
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


print("PASS: All TASK-013B static contracts and Anti-AI-Slop checks verified.")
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
task_pngs = [p for p in pngs if "task013b_" in os.path.basename(p).lower()]
assert len(pngs) >= total_floor, f"Expected >= {total_floor} total Roborazzi PNGs, found {len(pngs)}"
assert len(task_pngs) >= 14, f"Expected >= 14 TASK-013B Roborazzi PNGs, found {len(task_pngs)}"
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
print(f"PASS: Audited {len(pngs)} total Roborazzi PNGs ({len(task_pngs)} non-blank TASK-013B goldens).")
EOF
