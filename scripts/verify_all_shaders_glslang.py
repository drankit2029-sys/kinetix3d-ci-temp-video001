#!/usr/bin/env python3
"""Repo-wide GLSL ES 3.00 portability & glslangValidator verifier (TASK-011A).

Stdlib Python 3 only. Scans engine-render/src/main and engine-media/src/main,
resolves Kotlin companion string/int interpolations, fails closed on any
unresolved Kotlin template '$', verifies ES 3.00 shaders against multi-GPU
portability rules (sampler budget <= 16, precision qualifiers, built-in
shadowing, fp16 literal bounds), and runs glslangValidator when present
(or required via --require-glslang).
"""


import argparse
import json
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap
from pathlib import Path


SCAN_ROOTS = [
    "engine-render/src/main",
    "engine-media/src/main",
]


BUILTIN_SHADOW_NAMES = {
    "step",
    "tan",
    "refract",
    "reflect",
    "sin",
    "cos",
    "mix",
    "clamp",
    "smoothstep",
    "dot",
    "cross",
    "length",
    "distance",
    "normalize",
}


TRIPLE_STR_RE = re.compile(
    r'(?:(?:private|internal|public)\s+)?(?:const\s+)?val\s+([A-Za-z0-9_]+)\s*(?::\s*String\s*)?=\s*"""(.*?)"""',
    re.DOTALL,
)
INT_CONST_RE = re.compile(
    r'(?:(?:private|internal|public)\s+)?const\s+val\s+([A-Za-z0-9_]+)\s*(?::\s*Int\s*)?=\s*(\d+)',
)
SAMPLER_DECL_RE = re.compile(
    r'\buniform\s+(?:(?:lowp|mediump|highp)\s+)?'
    r'(?:[iu]?sampler(?:2D|3D|Cube|2DArray|2DShadow|CubeShadow|2DArrayShadow|ExternalOES))\s+'
    r'([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[\s*(\d+)\s*\])?\s*;'
)
VAR_DECL_RE = re.compile(
    r'\b(?:float|int|uint|bool|vec[234]|ivec[234]|uvec[234]|bvec[234]|mat[234](?:x[234])?)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?:=|;|,)'
)
SCI_LIT_RE = re.compile(r'(?<![A-Za-z0-9_])(\d+(?:\.\d+)?[eE][+-]?\d+)(?![A-Za-z0-9_])')
UNRESOLVED_INTERP_RE = re.compile(r'\$\{?[A-Za-z0-9_]+\}?|\$')
BUILTIN_RECIPES_REL = "engine-render/src/main/kotlin/com/kinetix3d/render/glsl/BuiltinGlslRecipes.kt"
ES300_FRAG_HEADER = (
    "#version 300 es\n"
    "precision highp float;\n"
    "precision highp int;\n"
    "in vec2 vUv;\n"
    "out vec4 fragColor;\n"
)
INT_LITERAL_RE = re.compile(r'^[+-]?(?:\d+|0[xX][0-9a-fA-F]+)$')
GLSL_RECIPE_RE = re.compile(
    r'\bGlslRecipe\(\s*id\s*=\s*"([^"]+)".*?source\s*=\s*"""(.*?)"""\s*\.trimIndent\(\)',
    re.DOTALL,
)



def strip_glsl_comments(src: str) -> str:
    src = re.sub(r'/\*.*?\*/', '', src, flags=re.DOTALL)
    src = re.sub(r'//[^\n]*', '', src)
    return src



def is_glsl_source(body: str) -> bool:
    if "#version 300 es" in body:
        return True
    if "void main" in body and (
        "gl_Position" in body
        or "gl_FragColor" in body
        or "out vec4" in body
        or "layout(location" in body
    ):
        return True
    return False



def infer_stage(name: str, body: str) -> str:
    upper = name.upper()
    if "VERT" in upper or "VERTEX" in upper or "gl_Position" in body:
        return "vert"
    return "frag"



def expand_kotlin_interpolations(body: str, str_consts: dict, int_consts: dict) -> str:
    def repl(match: re.Match) -> str:
        key = match.group(1) or match.group(2)
        if key in str_consts:
            return str_consts[key]
        if key in int_consts:
            return str(int_consts[key])
        if key == "HISTORY_SAMPLER_FN":
            n = int_consts.get("MAX_HISTORY_UNITS", 15)
            lines = ["vec4 sampleHistory(int idx, vec2 uv) {"]
            for i in range(n):
                lines.append(f"  if (idx == {i}) return texture(uHistory[{i}], uv);")
            lines.append("  return vec4(0.0);")
            lines.append("}")
            return "\n".join(lines)
        return match.group(0)


    expanded = body
    for _ in range(3):
        nxt = re.sub(r'\$\{([A-Za-z0-9_]+)\}|\$([A-Za-z0-9_]+)', repl, expanded)
        if nxt == expanded:
            break
        expanded = nxt
    return expanded



def extract_builtin_recipes(text: str) -> list[tuple[str, str]]:
    """Return (id, source) for every GlslRecipe(...) with a triple-quoted trimIndent() source."""
    return [(m.group(1), m.group(2)) for m in GLSL_RECIPE_RE.finditer(text)]



def wrap_builtin_recipe(source: str) -> str:
    """Wrap a recipe body in the canonical ES 3.00 fragment header emitted by GlslSandboxValidator.wrap."""
    return ES300_FRAG_HEADER + textwrap.dedent(source).strip("\n") + "\n"



def check_es300_shader(
    rel_path: str,
    name: str,
    stage: str,
    src: str,
    glslang_bin: str | None,
) -> list[str]:
    errors: list[str] = []
    clean = strip_glsl_comments(src)


    # 0. Fail closed on any unresolved Kotlin template interpolation '$'
    if "$" in clean:
        unresolved = sorted(set(UNRESOLVED_INTERP_RE.findall(clean)))
        errors.append(
            f"{rel_path}:{name}: unresolved Kotlin template interpolation in GLSL source: {unresolved}"
        )


    # 1. Sampler unit count <= 16 (GLES 3.0 Table 6.32 minimum)
    sampler_units = 0
    for m in SAMPLER_DECL_RE.finditer(clean):
        count = int(m.group(2)) if m.group(2) else 1
        sampler_units += count
    if sampler_units > 16:
        errors.append(
            f"{rel_path}:{name}: uses {sampler_units} sampler units (> 16 GLES 3.0 minimum)"
        )


    # 2. Precision qualifier checks
    if stage == "frag" and not re.search(r'precision\s+(?:highp|mediump)\s+float\s*;', clean):
        errors.append(f"{rel_path}:{name}: ES 3.00 fragment shader missing float precision qualifier")


    if "sampler3D" in clean and not re.search(r'precision\s+highp\s+sampler3D\s*;', clean):
        errors.append(f"{rel_path}:{name}: sampler3D requires 'precision highp sampler3D;'")


    if "texelFetch(" in clean and "sampler2D" in clean:
        has_highp_s2d = bool(
            re.search(r'precision\s+highp\s+sampler2D\s*;', clean)
            or re.search(r'uniform\s+highp\s+sampler2D\b', clean)
        )
        if not has_highp_s2d:
            errors.append(f"{rel_path}:{name}: texelFetch on sampler2D requires highp sampler2D precision")


    if "uAccum" in clean and not re.search(r'precision\s+highp\s+sampler2D\s*;', clean):
        errors.append(f"{rel_path}:{name}: HDR uAccum sampler2D requires 'precision highp sampler2D;'")


    # 3. Built-in function shadowing
    for m in VAR_DECL_RE.finditer(clean):
        ident = m.group(1)
        if ident in BUILTIN_SHADOW_NAMES:
            errors.append(f"{rel_path}:{name}: variable '{ident}' shadows GLSL built-in function '{ident}()'")


    # 4. fp16 literal bounds under mediump float
    if re.search(r'precision\s+mediump\s+float\s*;', clean):
        for m in SCI_LIT_RE.finditer(clean):
            val = float(m.group(1))
            if val >= 65504.0:
                errors.append(
                    f"{rel_path}:{name}: mediump literal {m.group(1)} overflows fp16 MAX_HALF (65504)"
                )
            elif 0.0 < val < 6.2e-5:
                errors.append(
                    f"{rel_path}:{name}: mediump literal {m.group(1)} flushes to 0.0 on FTZ fp16 GPUs"
                )


    # 5. Optional / CI-mandatory glslangValidator offline compile (never silently skipped)
    if glslang_bin and "$" not in clean:
        with tempfile.NamedTemporaryFile("w", suffix=f".{stage}", delete=False, encoding="utf-8") as tf:
            tf.write(src.lstrip())
            tmp_path = Path(tf.name)
        try:
            proc = subprocess.run(
                [glslang_bin, "-S", stage, str(tmp_path)],
                capture_output=True,
                text=True,
                check=False,
            )
            if proc.returncode != 0:
                detail = (proc.stdout + "\n" + proc.stderr).strip().splitlines()[:6]
                errors.append(f"{rel_path}:{name}: glslangValidator failed: {' | '.join(detail)}")
        finally:
            tmp_path.unlink(missing_ok=True)


    return errors



def _glsl_call_args(clean: str, start: int) -> list[str]:
    """Split the arguments of a GLSL call whose '(' ends just before start."""
    args: list[str] = []
    depth, current = 1, ""
    for ch in clean[start:]:
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                break
        if ch == "," and depth == 1:
            args.append(current.strip())
            current = ""
        else:
            current += ch
    args.append(current.strip())
    return args



def find_dynamic_sampler_indexing(src: str) -> list[str]:
    """Flag uSampler[expr] on declared sampler arrays when expr is not an integer literal."""
    clean = strip_glsl_comments(src)
    hits: list[str] = []
    for decl in SAMPLER_DECL_RE.finditer(clean):
        if not decl.group(2):
            continue
        name = decl.group(1)
        for idx in re.finditer(rf'\b{re.escape(name)}\s*\[\s*([^\]]+?)\s*\]', clean):
            if not INT_LITERAL_RE.match(idx.group(1)):
                hits.append(f"dynamic sampler array indexing {name}[{idx.group(1)}]")
    return hits



def find_inverted_smoothstep(src: str) -> list[str]:
    """Flag smoothstep(x, x - c, ...) with literal c > 0 (edge0 > edge1 is ES 3.00 UB).

    Only symbolic subtraction is in scope: numeric-literal pairs such as
    smoothstep(0.5, 0.0, d) in unowned kernels are deliberately not flagged.
    """
    clean = strip_glsl_comments(src)
    hits: list[str] = []
    for m in re.finditer(r'\bsmoothstep\s*\(', clean):
        args = _glsl_call_args(clean, m.end())
        if len(args) < 2:
            continue
        edge0 = re.sub(r'\s+', '', args[0])
        sub = re.fullmatch(r'(.*?)-(\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)', re.sub(r'\s+', '', args[1]))
        if sub and sub.group(1) == edge0 and float(sub.group(2)) > 0.0:
            hits.append(f"smoothstep({args[0]}, {args[1]}, ...) has edge0 > edge1 (ES 3.00 UB)")
    return hits



def main() -> int:
    parser = argparse.ArgumentParser(description="Verify all GLSL shaders across engine-render and engine-media.")
    parser.add_argument("--repo-root", default=".", help="Repository root directory")
    parser.add_argument(
        "--require-glslang",
        action="store_true",
        help="Fail closed if glslangValidator is not installed on PATH",
    )
    parser.add_argument("--json-out", default="", help="Optional path to write structured JSON report")
    args = parser.parse_args()


    root = Path(args.repo_root).resolve()
    glslang_bin = shutil.which("glslangValidator")
    if args.require_glslang and not glslang_bin:
        print("FAIL: --require-glslang set but glslangValidator not found on PATH", file=sys.stderr)
        return 1


    es300_checked = 0
    legacy_es100: list[str] = []
    violations: list[str] = []


    for scan_rel in SCAN_ROOTS:
        scan_dir = root / scan_rel
        if not scan_dir.is_dir():
            continue
        for kt_file in sorted(scan_dir.rglob("*.kt")):
            text = kt_file.read_text(encoding="utf-8", errors="replace")
            rel_path = kt_file.relative_to(root).as_posix()
            int_consts = {m.group(1): int(m.group(2)) for m in INT_CONST_RE.finditer(text)}
            str_consts = {m.group(1): m.group(2) for m in TRIPLE_STR_RE.finditer(text)}


            for m in TRIPLE_STR_RE.finditer(text):
                name, raw_body = m.group(1), m.group(2)
                if not is_glsl_source(raw_body):
                    continue
                expanded = expand_kotlin_interpolations(raw_body, str_consts, int_consts)
                if "#version 300 es" in expanded:
                    es300_checked += 1
                    stage = infer_stage(name, expanded)
                    violations.extend(check_es300_shader(rel_path, name, stage, expanded, glslang_bin))
                else:
                    legacy_es100.append(f"{rel_path}:{name}")


    recipes_path = root / BUILTIN_RECIPES_REL
    if recipes_path.is_file():
        recipes_rel = recipes_path.relative_to(root).as_posix()
        recipes_text = recipes_path.read_text(encoding="utf-8", errors="replace")
        for recipe_id, source in extract_builtin_recipes(recipes_text):
            name = f"recipe:{recipe_id}"
            wrapped = wrap_builtin_recipe(source)
            es300_checked += 1
            violations.extend(check_es300_shader(recipes_rel, name, "frag", wrapped, glslang_bin))
            for msg in find_dynamic_sampler_indexing(wrapped) + find_inverted_smoothstep(wrapped):
                violations.append(f"{recipes_rel}:{name}: {msg}")


    report = {
        "status": "PASS" if (es300_checked > 0 and not violations) else "FAIL",
        "glslang_validator": glslang_bin or "not_installed_static_only",
        "es300_checked": es300_checked,
        "legacy_es100_count": len(legacy_es100),
        "legacy_es100_shaders": legacy_es100,
        "violation_count": len(violations),
        "violations": violations,
    }
    if args.json_out:
        Path(args.json_out).parent.mkdir(parents=True, exist_ok=True)
        Path(args.json_out).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


    print(json.dumps(report, indent=2))
    if es300_checked == 0:
        print("FAIL: zero ES 3.00 shaders discovered; check scan paths", file=sys.stderr)
        return 1
    return 0 if not violations else 1



if __name__ == "__main__":
    raise SystemExit(main())
