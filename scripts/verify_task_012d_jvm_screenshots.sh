#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
MODE="${ROBORAZZI_MODE:-verify}" # record | verify | compare
SNAP_DIR="$REPO_ROOT/ui-studio/src/test/snapshots/images"
UI_MAIN="$REPO_ROOT/ui-studio/src/main/kotlin"


echo "=== TASK-012D Tier-1 Gate 0: Protected-5, Anti-AI-Slop, Hierarchy & Compact-Modal Locks ==="
cd "$REPO_ROOT"


# 1. Protected-5 zero-diff SHA-256 check (gradle/libs.versions.toml has explicit user-approved 012D exception)
declare -A P5=(
  ["settings.gradle.kts"]="a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc"
  ["core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt"]="2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a"
  ["engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt"]="53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e"
  ["engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt"]="1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d"
  ["app/src/main/AndroidManifest.xml"]="c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a"
)
for f in "${!P5[@]}"; do
  actual="$(sha256sum "$f" | awk '{print $1}')"
  test "$actual" = "${P5[$f]}" || { echo "FAIL: Protected file mutated: $f" >&2; exit 1; }
done


# 1b. Fail-closed gradle/libs.versions.toml test-only allowlist diff check vs main
python3 - "$REPO_ROOT" <<'PYTOML'
import re, subprocess, sys
repo_root = sys.argv[1]
base_ref = "main" if subprocess.run(["git", "-C", repo_root, "rev-parse", "--verify", "main"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0 else "origin/main"
toml_diff = subprocess.check_output(["git", "-C", repo_root, "diff", "-U0", base_ref, "--", "gradle/libs.versions.toml"], text=True)
allowed_keys = {"roborazzi", "robolectric", "roborazzi-core", "roborazzi-compose", "roborazzi-junit-rule", "androidx-compose-ui-test-junit4", "androidx-compose-ui-test-manifest"}
for ln in toml_diff.splitlines():
    if ln.startswith(("--- ", "+++ ", "@@ ", "diff --git ", "index ")):
        continue
    if ln.startswith("-"):
        raise AssertionError(f"gradle/libs.versions.toml must not delete or modify existing lines: {ln}")
    if ln.startswith("+"):
        body = ln[1:].strip()
        if not body or body.startswith("#"):
            continue
        m = re.match(r"^([A-Za-z0-9_-]+)\s*=\s*(.+)$", body)
        assert m and m.group(1) in allowed_keys, f"Unapproved gradle/libs.versions.toml addition: {body}"
        val = m.group(2).strip()
        approved_groups = {"io.github.takahirom.roborazzi", "org.robolectric", "androidx.compose.ui"}
        version_only_keys = {"roborazzi", "robolectric"}
        if "id =" in val or "id=" in val:
            assert re.search(r'\bid\s*=\s*"io\.github\.takahirom\.roborazzi"', val), f"Unapproved plugin in gradle/libs.versions.toml: {body}"
        elif val.startswith('"'):
            assert m.group(1) in version_only_keys and ":" not in val, f"Unapproved bare string coordinate in gradle/libs.versions.toml: {body}"
        else:
            gm = re.search(r'\bgroup\s*=\s*"([^"]+)"', val)
            mm = re.search(r'\bmodule\s*=\s*"([^":]+):', val)
            grp = gm.group(1) if gm else (mm.group(1) if mm else None)
            assert grp in approved_groups, f"Unapproved or missing library group in gradle/libs.versions.toml: {body}"
print("PASS: Tier-1 libs.versions.toml test-only additions verified")
PYTOML


# 2. God-file line cap
dialogs_lines="$(wc -l < ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt)"
test "$dialogs_lines" -le 1500 || { echo "FAIL: StudioDialogs.kt=$dialogs_lines > 1500" >&2; exit 1; }
# Baseline correction: post-012C main = 2805 lines; WS-B sanctioned +3; cap = zero further net growth.
side_lines="$(wc -l < ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioSidePanelHost.kt)"
test "$side_lines" -le 2808 || { echo "FAIL: StudioSidePanelHost.kt=$side_lines > 2808" >&2; exit 1; }
dag_lines="$(wc -l < engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt)"
test "$dag_lines" -le 1080 || { echo "FAIL: DagRenderExecutor.kt=$dag_lines > 1080" >&2; exit 1; }


# 3. Embedded Python Gate 0 Validator (comment-stripped)
python3 - "$UI_MAIN" << 'EOF'
import os, re, sys


ui_main = sys.argv[1]
ALLOWED_DP = {0.0, 6.0, 10.0, 16.0, 999.0}
BORDER_ALLOWLIST_TOKENS = {
    "accentPrimary", "accentMuted", "accentFocus", "ctaBackground",
    "semanticWarn", "semanticDanger", "danger", "warning", "Color.Transparent",
}
HELPER_BORDER_EXEMPT_FILES = {"StudioComponents.kt", "StudioViewportContainer.kt"}
HELPER_BORDER_FORWARD_RE = re.compile(r"^\.border\(\s*borderWidth\s*,\s*borderColor\s*,\s*shape\s*\)$")
FORBIDDEN_BORDER_RE = re.compile(r"\b(dividerHairline|hairline|ObsidianHairline)\b", re.IGNORECASE)
LEGACY_GLOBALS_RE = re.compile(
    r"\b(ObsidianCanvas|ObsidianPanel|ObsidianCard|ObsidianElevated|"
    r"ObsidianHairline|ObsidianBottomSheet|KinetixCyan|InkPrimary|InkSecondary|InkMuted)\b"
)
OBSIDIAN_DIALOG_RE = re.compile(r"\bObsidianDialog\b")
ALERT_DIALOG_CALL_RE = re.compile(r"\bAlertDialog\s*\(")
RAW_SLIDER_RE = re.compile(r"(^|[^A-Za-z0-9_])Slider\s*\(")
LEGACY_SHAPE_RE = re.compile(r"\b(radiusXs|radiusSlider|radiusXl)\b")
UNICODE_CHROME_RE = re.compile(r"[▾▸✓◆◇◀▶]")
BLUR_RE = re.compile(r"RenderEffect\.createBlurEffect|Modifier\.blur|\.blur\(")
HUD_SHEEN_RE = re.compile(r"\bhudSheenBrush\b|Active Color Look|showColorLookBadge|\blandscapeDrawerBlocking\b")
BORDER_COLOR_ARG_RE = re.compile(r"\bborderColor\s*=(?!=)")
LOCAL_BORDER_DECL_PREFIX_RE = re.compile(r"\b(?:val|var)\s+(?:[A-Za-z0-9_<>?:.\s]+\s+)?$")
NAMED_ARG_PREFIX_RE = re.compile(r"[(,]\s*$")
BORDER_WIDTH_ARG_RE = re.compile(r"\bborderWidth\s*=\s*(\d+(?:\.\d+)?)\.dp\b")
PURE_BSP_FILES = {"WorkspaceBspModel.kt", "WorkspaceBspPresets.kt", "WorkspaceBspCodec.kt"}
FORBIDDEN_BSP_IMPORT_RE = re.compile(r"^\s*import\s+(?:android\.|androidx\.|org\.json\.)", re.MULTILINE)


violations = []


def strip_kotlin_comments(src):
    out, i, n = [], 0, len(src)
    while i < n:
        if src.startswith('"""', i):
            out.append('"""'); i += 3
            while i < n:
                if src.startswith('"""', i):
                    out.append('"""'); i += 3; break
                out.append(src[i]); i += 1
        elif src[i] == '"':
            out.append('"'); i += 1
            while i < n:
                ch = src[i]; out.append(ch); i += 1
                if ch == '\\' and i < n:
                    out.append(src[i]); i += 1
                elif ch == '"':
                    break
        elif src[i] == "'":
            out.append("'"); i += 1
            while i < n:
                ch = src[i]; out.append(ch); i += 1
                if ch == '\\' and i < n:
                    out.append(src[i]); i += 1
                elif ch == "'":
                    break
        elif src.startswith('//', i):
            while i < n and src[i] != '\n':
                out.append(' '); i += 1
        elif src.startswith('/*', i):
            depth = 1; out.append('  '); i += 2
            while i < n and depth > 0:
                if src.startswith('/*', i):
                    depth += 1; out.append('  '); i += 2
                elif src.startswith('*/', i):
                    depth -= 1; out.append('  '); i += 2
                else:
                    out.append('\n' if src[i] == '\n' else ' '); i += 1
        else:
            out.append(src[i]); i += 1
    return "".join(out)


def find_balanced_spans(text, prefix):
    spans, start = [], 0
    while True:
        idx = text.find(prefix, start)
        if idx == -1:
            break
        depth = 0
        for pos in range(idx + len(prefix) - 1, len(text)):
            ch = text[pos]
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
                if depth == 0:
                    spans.append((text.count("\n", 0, idx) + 1, text[idx:pos + 1]))
                    start = pos + 1
                    break
        else:
            break
    return spans


def _split_top_level_args(inner):
    args, buf, dp, db, dk, i, n = [], [], 0, 0, 0, 0, len(inner)
    while i < n:
        ch = inner[i]
        if ch in ('"', "'"):
            q = ch; buf.append(ch); i += 1
            while i < n:
                c = inner[i]; buf.append(c); i += 1
                if c == "\\" and i < n:
                    buf.append(inner[i]); i += 1
                elif c == q:
                    break
            continue
        if ch == "(": dp += 1
        elif ch == ")": dp = max(0, dp - 1)
        elif ch == "{": db += 1
        elif ch == "}": db = max(0, db - 1)
        elif ch == "[": dk += 1
        elif ch == "]": dk = max(0, dk - 1)
        elif ch == "," and dp == 0 and db == 0 and dk == 0:
            args.append("".join(buf).strip()); buf = []; i += 1; continue
        buf.append(ch); i += 1
    tail = "".join(buf).strip()
    if tail:
        args.append(tail)
    return args


def is_strict_half_dp_border(span):
    open_idx = span.find("(")
    inner = span[open_idx + 1:-1] if open_idx != -1 else span
    for arg in _split_top_level_args(inner):
        if re.match(r"^(?:border\s*=\s*)?(?:[A-Za-z0-9_.]*\.)?BorderStroke\s*\(", arg):
            return is_strict_half_dp_border(arg[arg.find("BorderStroke"):])
    top_level, depth = [], 0
    for ch in inner:
        if ch == "(": depth += 1
        elif ch == ")": depth -= 1
        elif depth == 0: top_level.append(ch)
    dp_vals = re.findall(r"\b(\d+(?:\.\d+)?)\.dp\b", "".join(top_level))
    return bool(dp_vals) and all(float(v) == 0.5 for v in dp_vals)


def extract_border_color_expr(span):
    open_idx = span.find("(")
    inner = span[open_idx + 1:-1] if open_idx != -1 else span
    args = _split_top_level_args(inner)
    for arg in args:
        m = re.match(r"^(?:color|brush)\s*=\s*(.+)$", arg, re.DOTALL)
        if m:
            return m.group(1).strip()
    if args and re.match(r"^(?:border\s*=\s*)?(?:[A-Za-z0-9_.]*\.)?BorderStroke\s*\(", args[0]):
        return extract_border_color_expr(args[0][args[0].find("BorderStroke"):])
    return args[1] if len(args) >= 2 else inner.strip()


def has_valid_border_token(expr, allow_glass=False):
    if FORBIDDEN_BORDER_RE.search(expr):
        return False
    allowed = BORDER_ALLOWLIST_TOKENS | ({"glassBorder"} if allow_glass else set())
    return any(re.search(rf"\b{re.escape(tok)}\b", expr) for tok in allowed)


def extract_enclosing_call_and_arg(text, match_start, value_start):
    dp = db = dk = 0
    pos, n = value_start, len(text)
    while pos < n:
        ch = text[pos]
        if ch == "(": dp += 1
        elif ch == ")":
            if dp == 0 and db == 0 and dk == 0: break
            dp = max(0, dp - 1)
        elif ch == "{": db += 1
        elif ch == "}": db = max(0, db - 1)
        elif ch == "[": dk += 1
        elif ch == "]": dk = max(0, dk - 1)
        elif ch == "," and dp == 0 and db == 0 and dk == 0: break
        pos += 1
    arg_expr = text[value_start:pos].strip()
    open_pos, depth = None, 0
    for j in range(match_start - 1, -1, -1):
        if text[j] == ")": depth += 1
        elif text[j] == "(":
            if depth == 0: open_pos = j; break
            depth -= 1
    call_span = ""
    if open_pos is not None:
        depth = 0
        for j in range(open_pos, n):
            if text[j] == "(": depth += 1
            elif text[j] == ")":
                depth -= 1
                if depth == 0: call_span = text[open_pos:j + 1]; break
    return arg_expr, call_span


for root, _, files in os.walk(ui_main):
    for fname in sorted(files):
        if not fname.endswith(".kt"):
            continue
        fpath = os.path.join(root, fname)
        rel = os.path.relpath(fpath, ui_main)
        with open(fpath, "r", encoding="utf-8") as fh:
            code = strip_kotlin_comments(fh.read())


        if fname in PURE_BSP_FILES and FORBIDDEN_BSP_IMPORT_RE.search(code):
            violations.append(f"{rel}: Pure-JVM BSP file must not import android.*, androidx.*, or org.json.*")


        if fname == "StudioComponents.kt":
            if "maxHeightFraction" not in code:
                violations.append(f"{rel}: StudioBottomSheet missing maxHeightFraction parameter")


        for m in re.finditer(r"\bskipPartiallyExpanded\s*=\s*true\b", code):
            line_no = code.count("\n", 0, m.start()) + 1
            violations.append(f"{rel}:{line_no}: Bottom sheet must not set skipPartiallyExpanded = true")


        if fname == "StudioSidePanelHost.kt":
            for m in re.finditer(r'DockAction\s*\(\s*(?:label\s*=\s*)?"(?:FX|Audio)"[^{]*\{', code):
                depth, pos, n = 1, m.end(), len(code)
                while pos < n and depth > 0:
                    if code[pos] == "{": depth += 1
                    elif code[pos] == "}": depth -= 1
                    pos += 1
                block = code[m.start():pos]
                if re.search(r"\b(?:showPortraitSheetState|showEqState)\.value\s*=\s*true\b", block):
                    line_no = code.count("\n", 0, m.start()) + 1
                    violations.append(f"{rel}:{line_no}: Portrait FX/Audio DockAction must route to BSP bottom pane, not modal sheet")


        if fname == "StudioDialogs.kt":
            if re.search(r"Box\s*\([^)]*fillMaxSize\s*\(\)[^)]*\)[\s\S]{0,400}PresetPackageManager\s*\(", code):
                violations.append(f"{rel}: PresetPackageManager must use compact StudioBottomSheet, not Box(fillMaxSize())")


        for line_no, span in find_balanced_spans(code, "RoundedCornerShape("):
            for dp_val in re.findall(r"\b(\d+(?:\.\d+)?)\.dp\b", span):
                if float(dp_val) not in ALLOWED_DP:
                    violations.append(f"{rel}:{line_no}: Disallowed RoundedCornerShape literal '{dp_val}.dp'")


        for line_no, span in find_balanced_spans(code, ".border("):
            if fname in HELPER_BORDER_EXEMPT_FILES and HELPER_BORDER_FORWARD_RE.match(span):
                continue
            color_expr = extract_border_color_expr(span)
            allow_glass = is_strict_half_dp_border(span)
            if not has_valid_border_token(color_expr, allow_glass=allow_glass):
                violations.append(f"{rel}:{line_no}: Non-allowlisted .border(...): {span[:120]!r}")


        for line_no, span in find_balanced_spans(code, "BorderStroke("):
            color_expr = extract_border_color_expr(span)
            allow_glass = is_strict_half_dp_border(span)
            if not has_valid_border_token(color_expr, allow_glass=allow_glass):
                violations.append(f"{rel}:{line_no}: Non-allowlisted BorderStroke(...): {span[:120]!r}")


        for m in BORDER_COLOR_ARG_RE.finditer(code):
            prefix = code[:m.start()]
            if LOCAL_BORDER_DECL_PREFIX_RE.search(prefix) or not NAMED_ARG_PREFIX_RE.search(prefix):
                continue
            line_no = code.count("\n", 0, m.start()) + 1
            arg_expr, call_span = extract_enclosing_call_and_arg(code, m.start(), m.end())
            if "glassBorder" in arg_expr:
                bw_matches = BORDER_WIDTH_ARG_RE.findall(call_span)
                if not (bw_matches and all(float(v) == 0.5 for v in bw_matches)) or not has_valid_border_token(arg_expr, allow_glass=True):
                    violations.append(f"{rel}:{line_no}: Invalid glassBorder borderColor= argument: {arg_expr[:120]!r}")
            elif not has_valid_border_token(arg_expr, allow_glass=False):
                violations.append(f"{rel}:{line_no}: Non-allowlisted borderColor= argument: {arg_expr[:120]!r}")


        for idx, line in enumerate(code.splitlines(), 1):
            if OBSIDIAN_DIALOG_RE.search(line):
                violations.append(f"{rel}:{idx}: Residual ObsidianDialog reference")
            if ALERT_DIALOG_CALL_RE.search(line):
                violations.append(f"{rel}:{idx}: Raw Material AlertDialog() call")
            if RAW_SLIDER_RE.search(line):
                violations.append(f"{rel}:{idx}: Raw Material Slider() call")
            if LEGACY_SHAPE_RE.search(line):
                violations.append(f"{rel}:{idx}: Legacy shape token")
            if LEGACY_GLOBALS_RE.search(line):
                violations.append(f"{rel}:{idx}: Legacy color/container global token")
            if UNICODE_CHROME_RE.search(line):
                violations.append(f"{rel}:{idx}: Disallowed Unicode chrome glyph")
            if BLUR_RE.search(line):
                violations.append(f"{rel}:{idx}: Disallowed blur call")
            if fname == "StudioViewportContainer.kt" and HUD_SHEEN_RE.search(line):
                violations.append(f"{rel}:{idx}: Disallowed hudSheenBrush / Active Color Look / landscapeDrawerBlocking")


if violations:
    sys.stderr.write(f"FAIL: Gate 0 validator found {len(violations)} violation(s):\n")
    for v in violations[:30]:
        sys.stderr.write(f"  - {v}\n")
    sys.exit(1)
print("PASS: Gate 0 Python validator (0 violations across ui-studio/src/main/kotlin)")
EOF


# 4. Run Roborazzi JVM Compose screenshot suite
case "$MODE" in
  record)  ./gradlew :ui-studio:recordRoborazziDebug --no-daemon ;;
  verify)  ./gradlew :ui-studio:verifyRoborazziDebug --no-daemon ;;
  compare) ./gradlew :ui-studio:compareRoborazziDebug --no-daemon ;;
  *) echo "FAIL: Unknown ROBORAZZI_MODE=$MODE" >&2; exit 2 ;;
esac


# 5. Audit generated golden PNGs (count >= 40, valid PNG signature, non-blank size)
python3 - "$SNAP_DIR" << 'EOF'
import glob, os, struct, sys


snap_dir = sys.argv[1]
pngs = sorted(glob.glob(os.path.join(snap_dir, "**", "*.png"), recursive=True))
assert len(pngs) >= 40, f"Expected >= 40 Roborazzi golden PNGs, found {len(pngs)} in {snap_dir}"
for path in pngs:
    with open(path, "rb") as fh:
        hdr = fh.read(24)
    assert hdr[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {path}"
    w, h = struct.unpack(">II", hdr[16:24])
    size = os.path.getsize(path)
    assert w >= 320 and h >= 200, f"Unexpected dimensions {w}x{h} for {path}"
    assert size >= 2048, f"Suspiciously tiny/blank PNG ({size} B): {path}"
print(f"PASS: Audited {len(pngs)} valid non-blank Roborazzi golden PNGs (>= 40) in {snap_dir}")
EOF
