/*
 * Kinetix3D Studio — engine-render
 * Phase 7A built-in GLSL recipes. No android.*, no GL. JVM-testable.
 *
 * Ten ORIGINAL, Mali-safe (highp/mediump, zero dynamic sampler indexing,
 * zero unbounded loops) single-pass fragment recipes using the standard
 * Kinetix fullscreen-quad contract:
 *   uniform sampler2D uSource;  (+ uniform float uTime; / uniform vec2 uResolution; when referenced)
 *   in vec2 vUv; out vec4 fragColor;   (emitted by GlslSandboxValidator.wrap)
 *   #version 300 es                     (emitted by GlslSandboxValidator.wrap)
 *
 * Uniforms are EXPLICITLY declared in each recipe because wrap() emits only
 * `#version 300 es`, precision qualifiers, `in vec2 vUv;`, `out vec4 fragColor;`.
 *
 * Every recipe passes SafeGlslPreprocessor.preprocess(...) (Ok) AND
 * GlslSandboxValidator.validate(...) (Valid) with 0 errors.
 *
 * Licensing: all recipes are original works released under MIT (license = "MIT"
 * or "CC0-1.0"); no third-party shader code is bundled.
 */

package com.kinetix3d.render.glsl

/** A named, original, sandbox-safe built-in GLSL recipe. */
data class GlslRecipe(
    val id: String,
    val name: String,
    val category: String,
    /** "MIT" or "CC0-1.0". */
    val license: String,
    val source: String,
)

object BuiltinGlslRecipes {
    val ALL: List<GlslRecipe> =
        listOf(
            GlslRecipe(
                id = "crt_scanlines",
                name = "CRT Scanlines",
                category = "Film",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform vec2 uResolution;

                    // Original CRT scanline + vignette recipe. MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        vec4 color = texture(uSource, uv);
                        float lines = max(uResolution.y, 1.0);
                        float scan = sin(uv.y * lines * 3.14159265);
                        float darken = 0.82 + 0.18 * scan * scan;
                        vec2 centered = uv - vec2(0.5);
                        float vignette = 1.0 - dot(centered, centered) * 0.45;
                        color.rgb *= darken * vignette;
                        fragColor = vec4(color.rgb, color.a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "chromatic_split",
                name = "Chromatic Split",
                category = "Glitch",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform vec2 uResolution;

                    // Original chromatic aberration / channel split. MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        vec2 px = vec2(1.0) / max(uResolution, vec2(1.0));
                        vec2 offset = vec2(2.0 * px.x, 0.0);
                        float r = texture(uSource, clamp(uv + offset, 0.0, 1.0)).r;
                        float g = texture(uSource, uv).g;
                        float b = texture(uSource, clamp(uv - offset, 0.0, 1.0)).b;
                        float a = texture(uSource, uv).a;
                        fragColor = vec4(clamp(vec3(r, g, b), 0.0, a), a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "vignette_film",
                name = "Vignette Film",
                category = "Film",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;

                    // Original vignette + film grain. MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        vec4 color = texture(uSource, uv);
                        vec2 centered = uv - vec2(0.5);
                        float dist = length(centered) * 1.41421356;
                        float vignette = 1.0 - smoothstep(0.25, 0.75, dist);
                        float grain = fract(sin(dot(uv, vec2(12.9898, 78.233))) * 43758.5453);
                        color.rgb *= vignette;
                        color.rgb += (grain - 0.5) * 0.04;
                        color.rgb = clamp(color.rgb, 0.0, color.a);
                        fragColor = vec4(color.rgb, color.a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "halftone_dots",
                name = "Halftone Dots",
                category = "Stylize",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform vec2 uResolution;

                    // Original luminance halftone dot screen. MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        float cells = 48.0;
                        vec2 aspect = vec2(max(uResolution.x / max(uResolution.y, 1.0), 1.0), 1.0);
                        vec2 pixel = uv * cells * aspect;
                        vec2 cell = floor(pixel);
                        vec2 cellCenter = (cell + vec2(0.5)) / (cells * aspect);
                        vec4 color = texture(uSource, clamp(cellCenter, 0.0, 1.0));
                        float luma = dot(color.rgb, vec3(0.299, 0.587, 0.114));
                        vec2 offset = pixel - cell - vec2(0.5);
                        float dist = length(offset);
                        float radius = clamp((1.0 - luma) * 0.5, 0.0, 0.5);
                        float dotMask = 1.0 - smoothstep(max(radius - 0.05, 0.0), radius + 1e-4, dist);
                        vec3 ink = mix(vec3(0.05), color.rgb, 0.15);
                        vec3 rgb = clamp(mix(vec3(0.95), ink, dotMask), 0.0, color.a);
                        fragColor = vec4(rgb, color.a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "vhs_tracking",
                name = "VHS Tracking",
                category = "Glitch",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform float uTime;
                    uniform vec2 uResolution;

                    // Original VHS tracking jitter + chroma bleed + scanlines. MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        float lines = max(uResolution.y, 1.0);
                        float row = floor(uv.y * lines);
                        float jitter = sin(uv.y * 40.0 + uTime * 12.0) * 0.002;
                        float noise = fract(sin(row * 0.5 + uTime * 30.0) * 43758.5453);
                        jitter += (noise - 0.5) * 0.004;
                        vec2 tracked = clamp(uv + vec2(jitter, 0.0), 0.0, 1.0);
                        float r = texture(uSource, clamp(tracked + vec2(0.0015, 0.0), 0.0, 1.0)).r;
                        float g = texture(uSource, tracked).g;
                        float b = texture(uSource, clamp(tracked - vec2(0.0015, 0.0), 0.0, 1.0)).b;
                        float a = texture(uSource, tracked).a;
                        float scan = 0.92 + 0.08 * sin(uv.y * lines * 3.14159265);
                        fragColor = vec4(clamp(vec3(r, g, b) * scan, 0.0, a), a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "kaleidoscope",
                name = "Kaleidoscope",
                category = "Stylize",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform float uTime;

                    const float PI = 3.14159265359;

                    // Original N-fold kaleidoscope. MIT.
                    void main() {
                        vec2 uv = vUv - vec2(0.5);
                        float radius = length(uv);
                        float angle = radius > 1e-5 ? atan(uv.y, uv.x) : 0.0;
                        float segments = 6.0;
                        float seg = 2.0 * PI / segments;
                        angle += uTime * 0.2;
                        angle = mod(angle, seg);
                        angle = abs(angle - seg * 0.5);
                        vec2 mapped = clamp(vec2(cos(angle), sin(angle)) * radius + vec2(0.5), 0.0, 1.0);
                        fragColor = texture(uSource, mapped);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "neon_edge",
                name = "Neon Edge",
                category = "Stylize",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform vec2 uResolution;

                    // Original neon edge glow (luma gradient). MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        vec2 texel = 1.0 / max(uResolution, vec2(1.0));
                        vec3 w = vec3(0.299, 0.587, 0.114);
                        vec4 center = texture(uSource, uv);
                        float lumaC = dot(center.rgb, w);
                        float lumaL = dot(texture(uSource, clamp(uv + vec2(-texel.x, 0.0), 0.0, 1.0)).rgb, w);
                        float lumaR = dot(texture(uSource, clamp(uv + vec2(texel.x, 0.0), 0.0, 1.0)).rgb, w);
                        float lumaU = dot(texture(uSource, clamp(uv + vec2(0.0, -texel.y), 0.0, 1.0)).rgb, w);
                        float lumaD = dot(texture(uSource, clamp(uv + vec2(0.0, texel.y), 0.0, 1.0)).rgb, w);
                        float edge = abs(lumaR - lumaL) + abs(lumaD - lumaU);
                        vec3 neon = vec3(0.1, 0.9, 1.0) * edge * 4.0;
                        vec3 base = center.rgb * 0.25;
                        fragColor = vec4(base + neon + lumaC * 0.02, center.a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "thermal_vision",
                name = "Thermal Vision",
                category = "Color",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;

                    // Original thermal false-color ramp. MIT.
                    vec3 thermalRamp(float t) {
                        t = clamp(t, 0.0, 1.0);
                        vec3 c0 = vec3(0.0, 0.0, 0.2);
                        vec3 c1 = vec3(0.0, 0.4, 1.0);
                        vec3 c2 = vec3(0.0, 1.0, 0.2);
                        vec3 c3 = vec3(1.0, 1.0, 0.0);
                        vec3 c4 = vec3(1.0, 0.3, 0.0);
                        vec3 c5 = vec3(1.0, 1.0, 1.0);
                        if (t < 0.2) return mix(c0, c1, t * 5.0);
                        if (t < 0.4) return mix(c1, c2, (t - 0.2) * 5.0);
                        if (t < 0.6) return mix(c2, c3, (t - 0.4) * 5.0);
                        if (t < 0.8) return mix(c3, c4, (t - 0.6) * 5.0);
                        return mix(c4, c5, (t - 0.8) * 5.0);
                    }

                    void main() {
                        vec4 color = texture(uSource, clamp(vUv, 0.0, 1.0));
                        float luma = dot(color.rgb, vec3(0.299, 0.587, 0.114));
                        vec3 rgb = clamp(thermalRamp(luma), 0.0, color.a);
                        fragColor = vec4(rgb, color.a);
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "radial_zoom_blur",
                name = "Radial Zoom Blur",
                category = "Blur",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;

                    // Original radial zoom blur; bounded for (int i = 0; i < 8; i++). MIT.
                    void main() {
                        vec2 uv = clamp(vUv, 0.0, 1.0);
                        vec2 center = vec2(0.5);
                        vec2 dir = uv - center;
                        vec4 acc = vec4(0.0);
                        float total = 0.0;
                        for (int i = 0; i < 8; i++) {
                            float t = float(i) / 7.0;
                            float scale = 1.0 - t * 0.08;
                            vec2 sampleUv = clamp(center + dir * scale, 0.0, 1.0);
                            acc += texture(uSource, sampleUv);
                            total += 1.0;
                        }
                        fragColor = acc / total;
                    }
                    """.trimIndent(),
            ),
            GlslRecipe(
                id = "pixelate_mosaic",
                name = "Pixelate Mosaic",
                category = "Stylize",
                license = "MIT",
                source =
                    """
                    uniform sampler2D uSource;
                    uniform vec2 uResolution;

                    // Original pixelate / mosaic. MIT.
                    void main() {
                        vec2 res = max(uResolution, vec2(1.0));
                        float blockPx = 12.0;
                        vec2 cell = floor(clamp(vUv, 0.0, 1.0) * res / blockPx);
                        vec2 snapped = clamp((cell * blockPx + blockPx * 0.5) / res, 0.0, 1.0);
                        fragColor = texture(uSource, snapped);
                    }
                    """.trimIndent(),
            ),
        )
}
