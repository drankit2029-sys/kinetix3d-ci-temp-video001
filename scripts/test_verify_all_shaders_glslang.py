#!/usr/bin/env python3
"""Unit tests for scripts/verify_all_shaders_glslang.py (TASK-019 WS-C).

Pure stdlib Python 3 unittest: covers BuiltinGlslRecipes GlslRecipe extraction (10
recipes wrapped in the canonical ES 3.00 header), dynamic sampler array indexing
rejection (with constant uHistory[0..14] indices accepted), and the inverted
smoothstep gate (symbolic subtraction rejected, numeric literals not rejected).
"""

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import verify_all_shaders_glslang as verifier

REPO_ROOT = Path(__file__).resolve().parents[1]
RECIPES_KT = REPO_ROOT / verifier.BUILTIN_RECIPES_REL
SCRIPT = Path(__file__).resolve().parent / "verify_all_shaders_glslang.py"

EXPECTED_RECIPE_IDS = [
    "crt_scanlines",
    "chromatic_split",
    "vignette_film",
    "halftone_dots",
    "vhs_tracking",
    "kaleidoscope",
    "neon_edge",
    "thermal_vision",
    "radial_zoom_blur",
    "pixelate_mosaic",
]


class BuiltinRecipeExtractionTest(unittest.TestCase):
    def test_extracts_all_ten_recipes_in_order(self):
        recipes = verifier.extract_builtin_recipes(RECIPES_KT.read_text(encoding="utf-8"))
        self.assertEqual([r[0] for r in recipes], EXPECTED_RECIPE_IDS)

    def test_ignores_glslrecipe_data_class_declaration(self):
        text = (
            'data class GlslRecipe(val id: String, val source: String)\n'
            'val ALL = listOf(GlslRecipe(id = "one", source = """\nvoid main() {}\n""".trimIndent()))\n'
        )
        self.assertEqual([r[0] for r in verifier.extract_builtin_recipes(text)], ["one"])

    def test_wrapped_recipes_carry_canonical_header_and_pass_static_checks(self):
        recipes = verifier.extract_builtin_recipes(RECIPES_KT.read_text(encoding="utf-8"))
        for recipe_id, source in recipes:
            wrapped = verifier.wrap_builtin_recipe(source)
            self.assertTrue(wrapped.startswith("#version 300 es\n"), recipe_id)
            self.assertIn("precision highp float;", wrapped)
            self.assertIn("out vec4 fragColor;", wrapped)
            self.assertEqual(
                verifier.check_es300_shader("recipes", recipe_id, "frag", wrapped, None), [], recipe_id
            )
            self.assertEqual(verifier.find_dynamic_sampler_indexing(wrapped), [], recipe_id)
            self.assertEqual(verifier.find_inverted_smoothstep(wrapped), [], recipe_id)


class DynamicSamplerIndexingTest(unittest.TestCase):
    def test_variable_index_rejected(self):
        src = "uniform sampler2D uSampler[4];\nvoid main() { fragColor = texture(uSampler[i], vUv); }\n"
        self.assertEqual(len(verifier.find_dynamic_sampler_indexing(src)), 1)

    def test_expression_index_rejected(self):
        src = "uniform sampler2D uSampler[4];\nvoid main() { fragColor = texture(uSampler[idx + 1], vUv); }\n"
        self.assertEqual(len(verifier.find_dynamic_sampler_indexing(src)), 1)

    def test_constant_history_indices_accepted(self):
        lines = ["uniform sampler2D uHistory[15];", "vec4 sampleHistory(int idx, vec2 uv) {"]
        lines += [f"  if (idx == {i}) return texture(uHistory[{i}], uv);" for i in range(15)]
        lines += ["  return vec4(0.0);", "}"]
        self.assertEqual(verifier.find_dynamic_sampler_indexing("\n".join(lines)), [])

    def test_non_sampler_array_index_ignored(self):
        src = "uniform float uWeights[4];\nvoid main() { float w = uWeights[i]; }\n"
        self.assertEqual(verifier.find_dynamic_sampler_indexing(src), [])


class InvertedSmoothstepTest(unittest.TestCase):
    def test_symbolic_subtraction_rejected(self):
        src = "float dotv = smoothstep(radius, radius - 0.05, d);"
        self.assertEqual(len(verifier.find_inverted_smoothstep(src)), 1)

    def test_symbolic_subtraction_with_whitespace_rejected(self):
        src = "float m = smoothstep(x , x  -  1.0, t);"
        self.assertEqual(len(verifier.find_inverted_smoothstep(src)), 1)

    def test_numeric_literal_pairs_not_rejected(self):
        src = "float a = smoothstep(0.5, 0.0, d);\nfloat b = smoothstep(0.02, 0.0, d);\n"
        self.assertEqual(verifier.find_inverted_smoothstep(src), [])

    def test_ordered_edges_not_rejected(self):
        src = (
            "float a = smoothstep(radius - 0.05, radius + 0.05, d);\n"
            "float b = smoothstep(max(radius - 0.05, 0.0), radius + 1e-4, d);\n"
        )
        self.assertEqual(verifier.find_inverted_smoothstep(src), [])

    def test_zero_or_negative_subtrahend_not_rejected(self):
        src = "float a = smoothstep(x, x - 0.0, d);\nfloat b = smoothstep(x, x - -0.25, d);\n"
        self.assertEqual(verifier.find_inverted_smoothstep(src), [])


class MainGateTest(unittest.TestCase):
    def test_gate_reports_fifty_five_checked_and_zero_violations(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "report.json"
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--repo-root", str(REPO_ROOT), "--json-out", str(out)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
            report = json.loads(out.read_text(encoding="utf-8"))
        self.assertGreaterEqual(report["es300_checked"], 55)
        self.assertEqual(report["violation_count"], 0)


if __name__ == "__main__":
    unittest.main()
