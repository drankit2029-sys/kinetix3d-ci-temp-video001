/*
 * Kinetix3D Studio — engine-render (Phase 5B)
 * Polymorphic #version 300 es distort & style kernels.
 *
 * Inline shaders, reuse FullscreenQuadEs3, premultiplied alpha (un-premultiply
 * max(a,1e-5), re-multiply on exit), release() deletes all GL resources.
 * Parameters pre-resolved by DagRenderExecutor via DagParamResolver.resolve/resolveY.
 */

package com.kinetix3d.render.kernels

import android.opengl.GLES20
import com.kinetix3d.render.FullscreenQuadEs3

class DistortAndStyleKernels {
    private val tilesQuad = FullscreenQuadEs3()
    private val oscillateQuad = FullscreenQuadEs3()
    private val vectorifyQuad = FullscreenQuadEs3()
    private val copyBackgroundQuad = FullscreenQuadEs3()
    private val layerStyleQuad = FullscreenQuadEs3()
    private val cornerPinQuad = FullscreenQuadEs3()
    private val opticsQuad = FullscreenQuadEs3()

    fun initialize(): Boolean {
        val ok =
            tilesQuad.create(TILES_FRAG) &&
                oscillateQuad.create(OSCILLATE_FRAG) &&
                vectorifyQuad.create(VECTORIFY_FRAG) &&
                copyBackgroundQuad.create(COPY_BACKGROUND_FRAG) &&
                layerStyleQuad.create(LAYER_STYLE_FRAG) &&
                cornerPinQuad.create(CORNER_PIN_FRAG) &&
                opticsQuad.create(OPTICS_FRAG)
        if (!ok) release()
        return ok
    }

    /** Non-finite floats become [fallback] so NaN never reaches a uniform. */
    private fun finite(
        v: Float,
        fallback: Float = 0f,
    ): Float = if (v.isFinite()) v else fallback

    // ===================== tiles =====================
    enum class TileMode { MIRROR, REPEAT, KALEIDOSCOPE, BRICK, HEX, REPEATER }

    fun renderTiles(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        gridX: Float,
        gridY: Float,
        angleDegrees: Float,
        offsetVertically: Boolean,
        phase: Float,
        mode: TileMode,
    ) {
        bind(inputTexture, outputFramebuffer, width, height, tilesQuad)
        val p = tilesQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(p, "uGrid"),
            finite(gridX, 1f).coerceAtLeast(1f),
            finite(gridY, 1f).coerceAtLeast(1f),
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uAngle"),
            Math.toRadians(finite(angleDegrees).toDouble()).toFloat(),
        )
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uOffsetVertically"), if (offsetVertically) 1 else 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uPhase"), finite(phase))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        tilesQuad.draw()
        unbind()
    }

    // ===================== oscillate / warp =====================
    enum class OscillateMode { OSCILLATE, WAVE, PENDULUM, PERLIN, BEAT, Z_BOUNCE, AUTO_SHAKE }

    fun renderOscillate(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        amplitude: Float,
        frequency: Float,
        seed: Float,
        timeSeconds: Float,
        mode: OscillateMode,
        axisLock: Int = 0,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        bind(inputTexture, outputFramebuffer, safeW, safeH, oscillateQuad)
        val p = oscillateQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uAmplitude"), finite(amplitude))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFrequency"), finite(frequency, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uSeed"), finite(seed))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTime"), finite(timeSeconds))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uAxisLock"), axisLock)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / safeW, 1f / safeH)
        oscillateQuad.draw()
        unbind()
    }

    // ===================== vectorify =====================
    enum class VectorifyMode { CEL, HALFTONE, SOBEL, MOSAIC, OKLAB, STYLIZE, POSTERIZE }

    fun renderVectorify(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        levels: Int,
        mode: VectorifyMode,
        edgeThreshold: Float = 0.2f,
        dotScale: Float = 0.01f,
        smoothRadiusPx: Float = 0f,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        bind(inputTexture, outputFramebuffer, safeW, safeH, vectorifyQuad)
        val p = vectorifyQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uLevels"), levels.coerceIn(2, 32))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uEdgeThreshold"),
            finite(edgeThreshold, 0.2f).coerceIn(0f, 1f),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uDotScale"), finite(dotScale, 0.01f).coerceAtLeast(1e-4f))
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uSmoothRadius"),
            finite(smoothRadiusPx).coerceAtLeast(0f),
        )
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / safeW, 1f / safeH)
        vectorifyQuad.draw()
        unbind()
    }

    // ===================== copy-background =====================

    /** All 4 declared kinetix.copy-background modes; ordinal is bound to the shader's uMode. */
    enum class CopyBackgroundMode {
        COPY_BACKGROUND,
        LIQUID,
        ACRYLIC,
        LOUPE,
    }

    /**
     * Samples [underlyingCompositeTextureId], falling back to [currentTexture] when 0.
     * [mode] selects one of the 4 ES 3.00 branches; [blurRadiusPx] is the COMP_HEIGHT_NORM
     * radius resolved against the viewport height, and [tileOffsetX]/[tileScaleX] project
     * tile-local UVs into composition space.
     */
    fun renderCopyBackground(
        currentTexture: Int,
        underlyingCompositeTextureId: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        blurRadius: Float,
        tint: Float,
        mode: CopyBackgroundMode = CopyBackgroundMode.COPY_BACKGROUND,
        ior: Float = 1.15f,
        fresnel: Float = 0.35f,
        blurRadiusPx: Float = resolveCopyBackgroundBlurRadiusPx(blurRadius, height),
        tileOffsetX: Float = 0f,
        tileOffsetY: Float = 0f,
        tileScaleX: Float = 1f,
        tileScaleY: Float = 1f,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, safeW, safeH)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, currentTexture)
        val underlying = if (underlyingCompositeTextureId != 0) underlyingCompositeTextureId else currentTexture
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, underlying)
        val p = copyBackgroundQuad.programId
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uCurrent"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uUnderlying"), 1)
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uBlurRadius"),
            finite(blurRadius).coerceIn(0f, MAX_COPY_BACKGROUND_BLUR_RADIUS),
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uBlurRadiusPx"),
            finite(blurRadiusPx).coerceIn(0f, MAX_COPY_BACKGROUND_BLUR_RADIUS_PX),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTint"), finite(tint))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uIor"), finite(ior, 1.15f).coerceAtLeast(1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFresnel"), finite(fresnel, 0.35f).coerceIn(0f, 1f))
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / safeW, 1f / safeH)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTileOffset"), finite(tileOffsetX), finite(tileOffsetY))
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(p, "uTileScale"),
            finite(tileScaleX, 1f).takeIf { it > 0f } ?: 1f,
            finite(tileScaleY, 1f).takeIf { it > 0f } ?: 1f,
        )
        copyBackgroundQuad.draw()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    // ===================== layer-style =====================
    enum class LayerStyleMode { STROKE, BEVEL, SHADOW, TRIM, LONG_SHADOW }

    fun renderLayerStyle(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        widthPx: Float,
        softness: Float,
        colorR: Float,
        colorG: Float,
        colorB: Float,
        colorA: Float,
        dashOffset: Float,
        angleDegrees: Float,
        mode: LayerStyleMode,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        bind(inputTexture, outputFramebuffer, safeW, safeH, layerStyleQuad)
        val p = layerStyleQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uWidth"), finite(widthPx).coerceAtLeast(0f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uSoftness"), finite(softness).coerceAtLeast(0f))
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uColor"),
            finite(colorR),
            finite(colorG),
            finite(colorB),
            finite(colorA, 1f),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uDashOffset"), finite(dashOffset))
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uAngle"),
            Math.toRadians(finite(angleDegrees).toDouble()).toFloat(),
        )
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / safeW, 1f / safeH)
        layerStyleQuad.draw()
        unbind()
    }

    // ===================== corner-pin =====================
    enum class CornerPinMode { CORNER_PIN, CARD3D, PAGE_PEEL, ISOMETRIC }

    fun renderCornerPin(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        inverseMatrix3x3: FloatArray,
        mode: CornerPinMode,
        perspective: Float,
        foldAngleDegrees: Float,
        foldProgress: Float,
    ) {
        if (inverseMatrix3x3.size < 9) return
        bind(inputTexture, outputFramebuffer, width, height, cornerPinQuad)
        val p = cornerPinQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(p, "uInvH"), 1, false, inverseMatrix3x3, 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uPerspective"), finite(perspective, 1f))
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(p, "uFoldAngle"),
            Math.toRadians(finite(foldAngleDegrees).toDouble()).toFloat(),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFoldProgress"), finite(foldProgress).coerceIn(0f, 1f))
        cornerPinQuad.draw()
        unbind()
    }

    // ===================== optics =====================
    enum class OpticsMode { GOD_RAYS, ANAMORPHIC, CHROMATIC_ABERRATION, BARREL, FISHEYE, SWEEP }

    fun renderOptics(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        strength: Float,
        length: Float,
        threshold: Float,
        tintR: Float,
        tintG: Float,
        tintB: Float,
        lightOriginX: Float,
        lightOriginY: Float,
        mode: OpticsMode,
    ) {
        bind(inputTexture, outputFramebuffer, width, height, opticsQuad)
        val p = opticsQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uStrength"), finite(strength, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uLength"), finite(length, 0.1f).coerceAtLeast(0f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uThreshold"), finite(threshold).coerceIn(0f, 1f))
        GLES20.glUniform3f(
            GLES20.glGetUniformLocation(p, "uTint"),
            finite(tintR, 1f),
            finite(tintG, 1f),
            finite(tintB, 1f),
        )
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(p, "uLightOrigin"),
            finite(lightOriginX, 0.5f),
            finite(lightOriginY, 0.5f),
        )
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        opticsQuad.draw()
        unbind()
    }

    // ===================== helpers =====================
    private fun bind(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        quad: FullscreenQuadEs3,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        GLES20.glUseProgram(quad.programId)
    }

    private fun unbind() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    fun release() {
        tilesQuad.release()
        oscillateQuad.release()
        vectorifyQuad.release()
        copyBackgroundQuad.release()
        layerStyleQuad.release()
        cornerPinQuad.release()
        opticsQuad.release()
    }

    companion object {
        const val DEFAULT_COPY_BACKGROUND_BLUR_RADIUS: Float = 0.015f
        const val MAX_COPY_BACKGROUND_BLUR_RADIUS: Float = 0.06f
        const val MAX_COPY_BACKGROUND_BLUR_RADIUS_PX: Float = 64f
        const val DEFAULT_VECTORIFY_SMOOTH_RADIUS: Float = 0.004f
        const val MAX_VECTORIFY_SMOOTH_RADIUS: Float = 0.03f

        /** COMP_HEIGHT_NORM -> pixels for copy-background, clamped to [0, 64] px. */
        fun resolveCopyBackgroundBlurRadiusPx(
            rawBlurRadius: Float,
            viewportHeight: Int,
        ): Float {
            if (!rawBlurRadius.isFinite()) return 0f
            return (rawBlurRadius.coerceIn(0f, MAX_COPY_BACKGROUND_BLUR_RADIUS) * viewportHeight.coerceAtLeast(1))
                .coerceIn(0f, MAX_COPY_BACKGROUND_BLUR_RADIUS_PX)
        }

        /** COMP_HEIGHT_NORM -> pixels for vectorify's bilateral pre-smooth. */
        fun resolveVectorifySmoothRadiusPx(
            rawSmoothRadius: Float,
            viewportHeight: Int,
        ): Float {
            if (!rawSmoothRadius.isFinite()) return 0f
            return rawSmoothRadius.coerceIn(0f, MAX_VECTORIFY_SMOOTH_RADIUS) * viewportHeight.coerceAtLeast(1)
        }

        private const val COMMON = """precision highp float;
in vec2 vUv;
out vec4 fragColor;
vec4 unpremul(vec4 c){ return vec4(c.rgb / max(c.a, 1e-5), c.a); }
vec4 premul(vec3 rgb, float a){ return vec4(rgb * a, a); }
"""

        // ---- tiles: brick, hex, repeater, kaleidoscope, offsetVertically, phase ----
        private const val TILES_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec2 uGrid;
uniform float uAngle;
uniform int uOffsetVertically;
uniform float uPhase;
uniform int uMode;
vec2 rot(vec2 p, float a){ float s=sin(a); float c=cos(a); return vec2(p.x*c-p.y*s, p.x*s+p.y*c); }
void main(){
  vec2 uv = rot(vUv - 0.5, uAngle) + 0.5;
  vec2 g = max(uGrid, vec2(1.0));
  vec2 cell = uv * g;
  vec2 id = floor(cell);
  vec2 f = fract(cell + uPhase);
  vec2 outUv;
  if (uMode == 3) { // BRICK
    float rowOff = mod(id.y, 2.0) * 0.5;
    f.x = fract(cell.x + rowOff + uPhase);
    outUv = f;
  } else if (uMode == 4) { // HEX
    float hx = cell.x + mod(id.y, 2.0) * 0.5;
    vec2 h = vec2(hx, cell.y);
    vec2 hf = fract(h + uPhase);
    outUv = hf;
  } else if (uMode == 5) { // REPEATER
    outUv = f;
  } else if (uMode == 2) { // KALEIDOSCOPE
    float segs = max(g.x, 2.0);
    float r = length(f - 0.5);
    float a = r > 1e-5 ? atan(f.y - 0.5, f.x - 0.5) : 0.0;
    float seg = 6.2831853 / segs;
    a = mod(a + uPhase * 6.2831853, seg);
    a = abs(a - seg * 0.5);
    outUv = vec2(cos(a), sin(a)) * r + 0.5;
  } else if (uMode == 1) { // REPEAT
    outUv = f;
  } else { // MIRROR
    outUv = abs(mod(cell + uPhase, 2.0) - 1.0);
  }
  if (uOffsetVertically == 1) {
    outUv.y = fract(outUv.y + mod(id.x, 2.0) * 0.5);
  }
  fragColor = texture(uTexture, clamp(outUv, 0.0, 1.0));
}
"""

        // ---- oscillate / warp ----
        private const val OSCILLATE_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform float uAmplitude;
uniform float uFrequency;
uniform float uSeed;
uniform float uTime;
uniform int uMode;
uniform int uAxisLock;
uniform vec2 uTexel;
float hash(vec2 p){ return fract(sin(dot(p, vec2(127.1, 311.7)) + uSeed) * 43758.5453); }
float noise(vec2 p){
  vec2 i = floor(p); vec2 f = fract(p);
  float a = hash(i); float b = hash(i + vec2(1.0, 0.0));
  float c = hash(i + vec2(0.0, 1.0)); float d = hash(i + vec2(1.0, 1.0));
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}
void main(){
  float t = uTime * uFrequency * 6.2831853;
  vec2 offset = vec2(0.0);
  int m = uMode;
  if (m == 1) {            // WAVE
    offset.x = sin(vUv.y * uFrequency * 6.2831853 + uTime + uSeed) * uAmplitude;
  } else if (m == 2) {     // PENDULUM
    offset.x = sin(t + uSeed) * uAmplitude;
    offset.y = cos(t + uSeed) * uAmplitude * 0.25;
  } else if (m == 3) {     // PERLIN
    offset = (vec2(noise(vUv * uFrequency + uTime + uSeed), noise(vUv * uFrequency + 13.1 + uTime)) * 2.0 - 1.0) * uAmplitude;
  } else if (m == 4) {     // BEAT
    float beat = pow(max(sin(t * 0.5), 0.0), 4.0);
    offset = (vec2(sin(t + uSeed), cos(t + uSeed)) * (0.4 + 0.6 * beat)) * uAmplitude;
  } else if (m == 5) {     // Z_BOUNCE (scale emulate)
    float z = abs(sin(t + uSeed));
    vec2 centered = vUv - 0.5;
    vec2 uv = centered / max(1.0 + z * uAmplitude * 4.0, 1e-4) + 0.5;
    fragColor = texture(uTexture, clamp(uv, 0.0, 1.0));
    return;
  } else {                 // OSCILLATE / AUTO_SHAKE
    offset = vec2(sin(t + uSeed), cos(t + uSeed * 1.7)) * uAmplitude;
  }
  // axis lock 1=x-only 2=y-only 3=none... (0=free)
  if (uAxisLock == 1) offset.y = 0.0;
  else if (uAxisLock == 2) offset.x = 0.0;
  fragColor = texture(uTexture, clamp(vUv + offset, 0.0, 1.0));
}
"""

        // ---- vectorify: cel, halftone, sobel, mosaic, Oklab quantization ----
        internal const val VECTORIFY_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform int uLevels;
uniform int uMode;
uniform float uEdgeThreshold;
uniform float uDotScale;
uniform float uSmoothRadius;
uniform vec2 uTexel;
vec3 srgbToLinear(vec3 c){ return pow(max(c, 0.0), vec3(2.2)); }
vec3 linearToSrgb(vec3 c){ return pow(max(c, 0.0), vec3(1.0 / 2.2)); }
vec3 linearToOklab(vec3 c){
  float l = 0.4122214708 * c.r + 0.5363325363 * c.g + 0.0514459929 * c.b;
  float m = 0.2119034982 * c.r + 0.6806995451 * c.g + 0.1073969566 * c.b;
  float s = 0.0883024619 * c.r + 0.2817188376 * c.g + 0.6299787005 * c.b;
  l = pow(max(l, 0.0), 1.0 / 3.0); m = pow(max(m, 0.0), 1.0 / 3.0); s = pow(max(s, 0.0), 1.0 / 3.0);
  return vec3(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
              1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
              0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
}
vec3 oklabToLinear(vec3 lab){
  float l = lab.x + 0.3963377774 * lab.y + 0.2158037573 * lab.z;
  float m = lab.x - 0.1055613458 * lab.y - 0.0638541728 * lab.z;
  float s = lab.x - 0.0894841775 * lab.y - 1.2914855480 * lab.z;
  l = l * l * l; m = m * m * m; s = s * s * s;
  return vec3(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
             -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
             -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s);
}
float luma(vec3 c){ return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
void main(){
  vec4 src = unpremul(texture(uTexture, vUv));
  vec3 rgb = src.rgb;
  float a = src.a;
  int levels = max(uLevels, 2);
  if (uMode == 0) { // CEL
    float l = floor(luma(rgb) * float(levels) + 0.5) / float(levels);
    // edge darken
    float edge = 0.0;
    edge += luma(unpremul(texture(uTexture, clamp(vUv + vec2(uTexel.x, 0.0), 0.0, 1.0))).rgb);
    edge += luma(unpremul(texture(uTexture, clamp(vUv - vec2(uTexel.x, 0.0), 0.0, 1.0))).rgb);
    edge += luma(unpremul(texture(uTexture, clamp(vUv + vec2(0.0, uTexel.y), 0.0, 1.0))).rgb);
    edge += luma(unpremul(texture(uTexture, clamp(vUv - vec2(0.0, uTexel.y), 0.0, 1.0))).rgb);
    edge = abs(edge * 0.25 - luma(rgb));
    vec3 cel = rgb * (l / max(luma(rgb), 1e-4));
    if (edge > uEdgeThreshold) cel *= 0.0;
    fragColor = premul(clamp(cel, 0.0, 1.0), a);
    return;
  } else if (uMode == 1) { // HALFTONE
    vec2 cell = fract(vUv / max(uDotScale, 1e-4));
    float d = distance(cell, vec2(0.5));
    float radius = clamp((1.0 - luma(rgb)) * 0.5, 0.0, 0.5);
    float dotv = 1.0 - smoothstep(max(radius - 0.05, 0.0), radius + 1e-4, d);
    fragColor = premul(vec3(dotv), a);
    return;
  } else if (uMode == 2) { // SOBEL
    float tl = luma(unpremul(texture(uTexture, clamp(vUv + vec2(-uTexel.x, -uTexel.y), 0.0, 1.0))).rgb);
    float t  = luma(unpremul(texture(uTexture, clamp(vUv + vec2(0.0, -uTexel.y), 0.0, 1.0))).rgb);
    float tr = luma(unpremul(texture(uTexture, clamp(vUv + vec2( uTexel.x, -uTexel.y), 0.0, 1.0))).rgb);
    float l  = luma(unpremul(texture(uTexture, clamp(vUv + vec2(-uTexel.x, 0.0), 0.0, 1.0))).rgb);
    float r  = luma(unpremul(texture(uTexture, clamp(vUv + vec2( uTexel.x, 0.0), 0.0, 1.0))).rgb);
    float bl = luma(unpremul(texture(uTexture, clamp(vUv + vec2(-uTexel.x,  uTexel.y), 0.0, 1.0))).rgb);
    float b  = luma(unpremul(texture(uTexture, clamp(vUv + vec2(0.0,  uTexel.y), 0.0, 1.0))).rgb);
    float br = luma(unpremul(texture(uTexture, clamp(vUv + vec2( uTexel.x,  uTexel.y), 0.0, 1.0))).rgb);
    float gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
    float gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
    float e = length(vec2(gx, gy));
    fragColor = premul(vec3(e > uEdgeThreshold ? 1.0 : 0.0), a);
    return;
  } else if (uMode == 3) { // MOSAIC
    vec2 cell = floor(vUv / max(uDotScale, 1e-4)) * max(uDotScale, 1e-4) + max(uDotScale, 1e-4) * 0.5;
    vec4 m = unpremul(texture(uTexture, clamp(cell, 0.0, 1.0)));
    fragColor = premul(m.rgb, m.a);
    return;
  }
  // STYLIZE (uMode == 5): edge-preserving bilateral pre-smooth before Oklab quantization.
  // POSTERIZE (uMode == 6) and OKLAB (uMode == 4) stay unsmoothed so stylize and posterize remain distinct.
  if (uMode == 5 && uSmoothRadius > 0.001) {
    vec3 smoothed = vec3(0.0);
    float wsum = 0.0;
    for (int iy = -1; iy <= 1; iy++) {
      for (int ix = -1; ix <= 1; ix++) {
        vec2 offset = vec2(float(ix), float(iy)) * uTexel * uSmoothRadius;
        vec3 samp = unpremul(texture(uTexture, clamp(vUv + offset, 0.0, 1.0))).rgb;
        vec3 diff = samp - rgb;
        float w = exp(-dot(diff, diff) * 18.0);
        smoothed += samp * w;
        wsum += w;
      }
    }
    rgb = smoothed / max(wsum, 1e-4);
  }
  // OKLAB quantization (and stylize/posterize fallback)
  vec3 lab = linearToOklab(srgbToLinear(rgb));
  float lv = float(levels);
  lab.x = floor(lab.x * lv + 0.5) / lv;
  lab.y = floor(lab.y * lv + 0.5) / lv;
  lab.z = floor(lab.z * lv + 0.5) / lv;
  vec3 outRgb = clamp(linearToSrgb(oklabToLinear(lab)), 0.0, 1.0);
  fragColor = premul(outRgb, a);
}
"""

        // ---- copy-background: copy_background, liquid, acrylic, loupe ----
        internal const val COPY_BACKGROUND_FRAG = """#version 300 es
$COMMON
uniform sampler2D uCurrent;
uniform sampler2D uUnderlying;
uniform float uBlurRadius;
uniform float uBlurRadiusPx;
uniform float uTint;
uniform int uMode;
uniform float uIor;
uniform float uFresnel;
uniform vec2 uTexel;
uniform vec2 uTileOffset;
uniform vec2 uTileScale;
void main(){
  vec4 cur = unpremul(texture(uCurrent, vUv));
  vec2 compUv = uTileOffset + vUv * uTileScale;
  vec2 centered = compUv - 0.5;
  if (uMode == 1) { // LIQUID: alpha-surface gradient refraction + composition-space fresnel rim
    float h = cur.a;
    vec2 normal = vec2(dFdx(h), dFdy(h));
    float ior = max(uIor, 1.0);
    vec2 refractOffset = normal * (1.0 / ior - 1.0);
    vec2 uv = vUv + refractOffset * 0.1;
    float fres = pow(1.0 - clamp(length(centered) * 2.0, 0.0, 1.0), 3.0) * uFresnel;
    vec3 base = unpremul(texture(uUnderlying, clamp(uv, 0.0, 1.0))).rgb;
    vec3 outRgb = mix(base, vec3(1.0), fres);
    float outA = cur.a;
    fragColor = vec4(outRgb * outA, outA);
    return;
  }
  if (uMode == 2) { // ACRYLIC: frosted Gaussian 5x5 (apron-safe stride), saturation boost, micro-grain
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    for (int i = -2; i <= 2; i++) {
      for (int j = -2; j <= 2; j++) {
        vec2 o = vec2(float(i), float(j)) * uTexel * (uBlurRadiusPx * 0.5);
        float w = exp(-dot(vec2(float(i), float(j)), vec2(float(i), float(j))) * 0.25);
        acc += unpremul(texture(uUnderlying, clamp(vUv + o, 0.0, 1.0))).rgb * w;
        wsum += w;
      }
    }
    vec3 frosted = acc / max(wsum, 1e-4);
    float gray = dot(frosted, vec3(0.2126, 0.7152, 0.0722));
    frosted = mix(vec3(gray), frosted, 1.15);
    float grain = fract(sin(dot(vUv, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
    frosted += grain * 0.035;
    frosted += vec3(0.08 + uTint * 0.5);
    frosted = clamp(frosted, 0.0, 1.0);
    vec3 outRgb = mix(frosted, cur.rgb, cur.a);
    float outA = cur.a;
    fragColor = vec4(outRgb * outA, outA);
    return;
  }
  if (uMode == 3) { // LOUPE: magnifying lens with spherical pincushion in composition space
    float zoom = 1.0 + clamp(uBlurRadius * 25.0 + 0.5, 0.25, 2.5);
    float r2 = dot(centered, centered);
    vec2 zoomedCompUv = centered / zoom * (1.0 - 0.08 * r2) + 0.5;
    vec2 safeScale = max(uTileScale, vec2(1e-5));
    vec2 sampleUv = clamp((zoomedCompUv - uTileOffset) / safeScale, 0.0, 1.0);
    vec3 lensRgb = unpremul(texture(uUnderlying, sampleUv)).rgb;
    float rim = smoothstep(0.4, 0.5, length(centered)) * (1.0 - smoothstep(0.5, 0.6, length(centered)));
    lensRgb += vec3(rim * 0.18);
    lensRgb = mix(lensRgb, lensRgb + vec3(uTint), clamp(abs(uTint), 0.0, 1.0));
    vec3 outRgb = mix(lensRgb, cur.rgb, cur.a);
    float outA = cur.a;
    fragColor = vec4(outRgb * outA, outA);
    return;
  }
  // COPY_BACKGROUND: 5x5 box blur backdrop with COMP_HEIGHT_NORM pixel-scaled stride
  vec3 acc = vec3(0.0);
  float total = 0.0;
  for (int i = -2; i <= 2; i++) {
    for (int j = -2; j <= 2; j++) {
      vec2 o = vec2(float(i), float(j)) * uTexel * (uBlurRadiusPx * 0.5);
      acc += unpremul(texture(uUnderlying, clamp(vUv + o, 0.0, 1.0))).rgb;
      total += 1.0;
    }
  }
  vec3 backdrop = acc / max(total, 1.0);
  vec3 outRgb = mix(backdrop, backdrop + vec3(uTint), clamp(abs(uTint), 0.0, 1.0));
  float outA = cur.a;
  outRgb = mix(outRgb, cur.rgb, cur.a);
  fragColor = vec4(outRgb * outA, outA);
}
"""

        // ---- layer-style: trim, long_shadow (+ stroke/bevel/shadow) ----
        internal const val LAYER_STYLE_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform float uWidth;
uniform float uSoftness;
uniform vec4 uColor;
uniform float uDashOffset;
uniform float uAngle;
uniform int uMode;
uniform vec2 uTexel;
void main(){
  vec4 c = unpremul(texture(uTexture, vUv));
  float a = c.a;
  float w = max(uWidth, 0.0);
  vec2 tx = uTexel * (w * 4.0 + 1.0);
  float edge = 0.0;
  edge += texture(uTexture, clamp(vUv + vec2(tx.x, 0.0), 0.0, 1.0)).a;
  edge += texture(uTexture, clamp(vUv - vec2(tx.x, 0.0), 0.0, 1.0)).a;
  edge += texture(uTexture, clamp(vUv + vec2(0.0, tx.y), 0.0, 1.0)).a;
  edge += texture(uTexture, clamp(vUv - vec2(0.0, tx.y), 0.0, 1.0)).a;
  edge *= 0.25;
  float outline = clamp(edge - a, 0.0, 1.0);
  float soft = max(uSoftness, 1e-4);
  if (uMode == 3) { // TRIM
    float dash = step(0.5, fract((vUv.x + vUv.y) * max(w, 1.0) + uDashOffset));
    float trimmed = a * dash;
    fragColor = premul(c.rgb, trimmed);
    return;
  } else if (uMode == 4) { // LONG_SHADOW
    vec2 dir = vec2(cos(uAngle), sin(uAngle));
    float shadow = 0.0;
    int steps = 16;
    for (int i = 1; i <= 16; i++){
      float t = float(i) / float(steps) * w * 16.0;
      shadow = max(shadow, texture(uTexture, clamp(vUv - dir * uTexel * t, 0.0, 1.0)).a * (1.0 - float(i) / float(steps)));
    }
    vec3 outRgb = mix(c.rgb, uColor.rgb, shadow * uColor.a);
    float outA = clamp(a + shadow * uColor.a * (1.0 - a), 0.0, 1.0);
    outRgb = mix(outRgb, c.rgb, a);
    fragColor = vec4(outRgb * outA, outA);
    return;
  } else if (uMode == 0) { // STROKE
    vec3 outRgb = mix(c.rgb, uColor.rgb, outline * uColor.a);
    float outA = clamp(a + outline * uColor.a, 0.0, 1.0);
    outRgb = mix(uColor.rgb, outRgb, a);
    fragColor = vec4(outRgb * outA, outA);
    return;
  } else if (uMode == 1) { // BEVEL
    float light = clamp(0.5 + (texture(uTexture, clamp(vUv + tx, 0.0, 1.0)).a - texture(uTexture, clamp(vUv - tx, 0.0, 1.0)).a) * 2.0, 0.0, 1.0);
    fragColor = premul(c.rgb * (0.7 + light * 0.6), a);
    return;
  }
  // SHADOW: multi-tap offset shadow + premultiplied Porter-Duff source-over-shadow
  vec2 sdir = -vec2(cos(uAngle), sin(uAngle)) * uTexel * (w * 4.0 + 1.0);
  float shadowSample = 0.0;
  float tapTotal = 0.0;
  for (int i = 0; i < 8; i++){
    float k = (float(i) + 0.5) / 8.0;
    float tapW = exp(-k * k / max(soft * soft, 1e-4));
    shadowSample += texture(uTexture, clamp(vUv + sdir * k, 0.0, 1.0)).a * tapW;
    tapTotal += tapW;
  }
  shadowSample /= max(tapTotal, 1e-4);
  float shadowA = clamp(shadowSample * uColor.a, 0.0, 1.0);
  float outA = clamp(a + shadowA * (1.0 - a), 0.0, 1.0);
  vec3 premulOut = c.rgb * a + uColor.rgb * shadowA * (1.0 - a);
  fragColor = vec4(clamp(premulOut, 0.0, outA), outA);
}
"""

        // ---- corner-pin ----
        private const val CORNER_PIN_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform mat3 uInvH;
uniform int uMode;
uniform float uPerspective;
uniform float uFoldAngle;
uniform float uFoldProgress;
void main(){
  vec2 srcUv = vUv;
  if (uMode == 2) { // PAGE_PEEL
    float prog = clamp(uFoldProgress, 0.0, 1.0);
    float fold = uFoldAngle;
    vec2 foldDir = vec2(cos(fold), sin(fold));
    float d = dot(vUv - 0.5, foldDir) + prog - 0.5;
    if (d > 0.0) {
      // peeled region reflected back
      vec2 refl = vUv - 2.0 * d * foldDir;
      srcUv = clamp(refl, 0.0, 1.0);
    }
  } else if (uMode == 3) { // ISOMETRIC
    float prog = clamp(uFoldProgress, 0.0, 1.0);
    vec2 centered = vUv - 0.5;
    float ang = uFoldAngle * prog;
    // isometric-ish shear
    float sx = centered.x * cos(ang) - centered.y * sin(ang) * 0.5;
    float sy = centered.x * sin(ang) * 0.5 + centered.y * cos(ang);
    srcUv = clamp(vec2(sx, sy) + 0.5, 0.0, 1.0);
  }
  vec3 p = uInvH * vec3(srcUv, 1.0);
  if (p.z <= 1e-5) {
    fragColor = vec4(0.0);
    return;
  }
  vec2 src = p.xy / max(p.z, 1e-5);
  if (src.x < 0.0 || src.x > 1.0 || src.y < 0.0 || src.y > 1.0) {
    fragColor = vec4(0.0, 0.0, 0.0, 0.0);
  } else {
    fragColor = texture(uTexture, src);
  }
}
"""

        // ---- optics ----
        internal const val OPTICS_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform float uStrength;
uniform float uLength;
uniform float uThreshold;
uniform vec3 uTint;
uniform vec2 uLightOrigin;
uniform int uMode;
void main(){
  vec2 centered = vUv - 0.5;
  if (uMode == 3) { // BARREL
    float r2 = dot(centered, centered);
    vec2 uv = centered * (1.0 + uStrength * r2 * 4.0) + 0.5;
    fragColor = texture(uTexture, clamp(uv, 0.0, 1.0));
    return;
  } else if (uMode == 4) { // FISHEYE
    float r = length(centered);
    float theta = atan(r) * (1.0 + uStrength);
    float s = r > 1e-5 ? sin(theta) / r : 1.0;
    vec2 uv = centered * s + 0.5;
    fragColor = texture(uTexture, clamp(uv, 0.0, 1.0));
    return;
  } else if (uMode == 5) { // SWEEP
    float r = length(centered);
    float ang = r > 1e-5 ? atan(centered.y, centered.x) : 0.0;
    float sweep = sin(ang * 4.0 + r * uStrength * 10.0);
    vec2 uv = vUv + vec2(cos(ang), sin(ang)) * sweep * uLength * 0.1;
    fragColor = texture(uTexture, clamp(uv, 0.0, 1.0));
    return;
  }
  vec4 c = unpremul(texture(uTexture, vUv));
  if (uMode == 2) { // CHROMATIC_ABERRATION: per-channel unpremul, premultiplied output
    vec2 dir = centered * uLength * 4.0;
    vec4 tapR = texture(uTexture, clamp(vUv + dir, 0.0, 1.0));
    vec4 tapG = texture(uTexture, clamp(vUv, 0.0, 1.0));
    vec4 tapB = texture(uTexture, clamp(vUv - dir, 0.0, 1.0));
    float a = tapG.a;
    float r = tapR.a > 1e-4 ? tapR.r / max(tapR.a, 1e-4) : 0.0;
    float g = tapG.a > 1e-4 ? tapG.g / max(tapG.a, 1e-4) : 0.0;
    float b = tapB.a > 1e-4 ? tapB.b / max(tapB.a, 1e-4) : 0.0;
    fragColor = vec4(vec3(r, g, b) * a, a);
    return;
  }
  // GOD_RAYS / ANAMORPHIC
  vec3 sum = vec3(0.0); int steps = 16;
  vec2 toLight = uLightOrigin - vUv;
  for (int i = 0; i < 16; i++){
    float t = float(i) / float(steps) * uLength * 4.0;
    vec2 tapUv = vUv + toLight * t;
    if (uMode == 1) tapUv = vUv + vec2(toLight.x, 0.0) * t; // ANAMORPHIC: horizontal flare only
    vec4 s = texture(uTexture, clamp(tapUv, 0.0, 1.0));
    float luma = dot(s.rgb, vec3(0.2126, 0.7152, 0.0722));
    if (luma > uThreshold) sum += s.rgb * (1.0 - float(i) / float(steps));
  }
  sum /= float(steps);
  float gain = uMode == 1 ? max(uStrength, 0.0) : 1.0;
  vec3 outRgb = c.rgb + sum * uTint * gain;
  fragColor = premul(outRgb, c.a);
}
"""
    }
}
