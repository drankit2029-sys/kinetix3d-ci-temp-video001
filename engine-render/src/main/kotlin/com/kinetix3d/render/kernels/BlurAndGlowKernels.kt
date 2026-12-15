/*
 * Kinetix3D Studio — engine-render (Phase 5B)
 * Polymorphic #version 300 es blur & glow kernels.
 *
 * ALL shaders are inline Kotlin #version 300 es strings (zero assets, zero
 * Context/AssetManager). Reuses Phase 4 FullscreenQuadEs3 (layout(location=0) in
 * vec2 aPosition; out vec2 vUv; / in vec2 vUv; out vec4 fragColor;).
 *
 * Premultiplied alpha end-to-end: un-premultiply with max(a, 1e-5) for
 * non-spatial color math, re-multiply on exit. Every kernel implements release()
 * deleting all GL programs/buffers/textures. All operator parameters are
 * pre-resolved by DagRenderExecutor via DagParamResolver.resolve / resolveY.
 */

package com.kinetix3d.render.kernels

import android.opengl.GLES20
import com.kinetix3d.render.FullscreenQuadEs3
import com.kinetix3d.render.ReferenceCountedFboPool

class BlurAndGlowKernels {
    // --- programs ---
    private val copyQuad = FullscreenQuadEs3()
    private val kawaseDownQuad = FullscreenQuadEs3()
    private val kawaseUpQuad = FullscreenQuadEs3()
    private val blurQuad = FullscreenQuadEs3()
    private val bokehQuad = FullscreenQuadEs3()
    private val glowExtractQuad = FullscreenQuadEs3()
    private val glowCombineQuad = FullscreenQuadEs3()

    private var ready = false

    fun initialize(): Boolean {
        val ok =
            copyQuad.create(COPY_FRAG) &&
                kawaseDownQuad.create(KAWASE_DOWN_FRAG) &&
                kawaseUpQuad.create(KAWASE_UP_FRAG) &&
                blurQuad.create(DIRECTIONAL_FRAG) &&
                bokehQuad.create(BOKEH_FRAG) &&
                glowExtractQuad.create(GLOW_EXTRACT_FRAG) &&
                glowCombineQuad.create(GLOW_COMBINE_FRAG)
        ready = ok
        return ok
    }

    // ===================== Kawase dual-filter mip pyramid =====================

    /** kawase: Dual-Kawase mip pyramid, mipLevels clamped 1..6; each intermediate FBO released immediately. */
    fun renderKawase(
        inputTexture: Int,
        outputFramebuffer: Int,
        pool: ReferenceCountedFboPool,
        width: Int,
        height: Int,
        radiusPx: Float,
        mipLevels: Int,
        stretchX: Float = 1f,
        stretchY: Float = 1f,
    ): Boolean {
        val levels = mipLevels.coerceIn(1, 6)
        val sx = stretchX.coerceAtLeast(0.05f)
        val sy = stretchY.coerceAtLeast(0.05f)
        var srcTex = inputTexture
        var srcW = width
        var srcH = height
        val acquired = ArrayList<ReferenceCountedFboPool.Handle>(levels)
        val downscaled = ArrayList<ReferenceCountedFboPool.Handle>(levels)

        // ---- downsample chain ----
        for (level in 1..levels) {
            val w = (srcW / 2).coerceAtLeast(1)
            val h = (srcH / 2).coerceAtLeast(1)
            val h2 =
                pool.acquire(w, h) ?: run {
                    releaseAll(pool, acquired + downscaled)
                    return false
                }
            kawaseDown(
                srcTex,
                h2.framebufferId,
                w,
                h,
                offset = 0.5f + radiusPx * 0.5f * level / levels,
                halfPixelX = 1f / (srcW * 2f) * sx,
                halfPixelY = 1f / (srcH * 2f) * sy,
            )
            downscaled += h2
            acquired += h2
            srcTex = h2.textureId
            srcW = w
            srcH = h
        }

        // ---- upsample chain back; return each intermediate FBO immediately ----
        var upSrc = srcTex
        var upW = srcW
        var upH = srcH
        var prevUp: ReferenceCountedFboPool.Handle? = null
        for (level in (levels - 1) downTo 0) {
            val targetW: Int
            val targetH: Int
            if (level == 0) {
                targetW = width
                targetH = height
            } else {
                targetW = downscaled[level - 1].width
                targetH = downscaled[level - 1].height
            }
            val halfX = 1f / (upW * 2f) * sx
            val halfY = 1f / (upH * 2f) * sy
            val off = 0.5f + radiusPx * 0.5f * (level + 1) / levels
            if (level == 0) {
                kawaseUp(upSrc, outputFramebuffer, targetW, targetH, off, halfX, halfY)
            } else {
                val up =
                    pool.acquire(targetW, targetH) ?: run {
                        prevUp?.let { pool.release(it) }
                        releaseAll(pool, acquired)
                        return false
                    }
                kawaseUp(upSrc, up.framebufferId, targetW, targetH, off, halfX, halfY)
                // read from `up` next; return the previously-created up intermediate immediately
                prevUp?.let { pool.release(it) }
                upSrc = up.textureId
                upW = targetW
                upH = targetH
                prevUp = up
            }
        }
        prevUp?.let { pool.release(it) }

        // release downscaled intermediates
        releaseAll(pool, downscaled)
        return true
    }

    // ===================== directional / radial / zoom / surface =====================

    enum class BlurMode { DIRECTIONAL, RADIAL, ZOOM, SURFACE, BOX }

    fun renderDirectional(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        radiusPx: Float,
        angleDegrees: Float,
        mode: BlurMode,
        quality: Int,
    ) {
        drawBlur(
            inputTexture,
            outputFramebuffer,
            width,
            height,
            radiusPx = radiusPx,
            dirX = kotlin.math.cos(Math.toRadians(angleDegrees.toDouble())).toFloat(),
            dirY = kotlin.math.sin(Math.toRadians(angleDegrees.toDouble())).toFloat(),
            mode = mode,
            samples = (quality.coerceIn(1, 4)) * 4 + 1,
            edgeThreshold = 0.1f,
        )
    }

    fun renderRadial(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        radiusPx: Float,
        mode: BlurMode,
        quality: Int,
    ) {
        drawBlur(
            inputTexture,
            outputFramebuffer,
            width,
            height,
            radiusPx = radiusPx,
            dirX = 0f,
            dirY = 0f,
            mode = mode,
            samples = (quality.coerceIn(1, 4)) * 4 + 1,
            edgeThreshold = 0.1f,
        )
    }

    fun renderSurface(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        radiusPx: Float,
        edgeThreshold: Float,
        quality: Int,
    ) {
        drawBlur(
            inputTexture,
            outputFramebuffer,
            width,
            height,
            radiusPx = radiusPx,
            dirX = 0f,
            dirY = 0f,
            mode = BlurMode.SURFACE,
            samples = (quality.coerceIn(1, 4)) * 4 + 1,
            edgeThreshold = edgeThreshold,
        )
    }

    private fun drawBlur(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        radiusPx: Float,
        dirX: Float,
        dirY: Float,
        mode: BlurMode,
        samples: Int,
        edgeThreshold: Float,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val p = blurQuad.programId
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / width, 1f / height)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uRadius"), radiusPx)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uDirection"), dirX, dirY)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uSamples"), samples.coerceAtLeast(1))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uEdgeThreshold"), edgeThreshold)
        blurQuad.draw()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    // ===================== lens bokeh (bokeh_dof) =====================

    /** apertureBlades 5..8; 24 taps preview / 48 taps export. */
    fun renderBokeh(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        radiusPx: Float,
        apertureBlades: Int,
        export: Boolean,
        focusDistance: Float = 0.5f,
        apertureSize: Float = 1f,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val p = bokehQuad.programId
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / width, 1f / height)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uRadius"), radiusPx * apertureSize)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uApertureBlades"), apertureBlades.coerceIn(5, 8))
        GLES20.glUniform1i(
            GLES20.glGetUniformLocation(p, "uTaps"),
            if (export) BOKEH_TAPS_EXPORT else BOKEH_TAPS_PREVIEW,
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uFocus"), focusDistance)
        bokehQuad.draw()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    // ===================== optical mip glow =====================

    /** All 6 declared kinetix.glow modes; ordinal is bound to the shader's uMode. */
    enum class GlowMode {
        OPTICAL_MIP,
        OUTER_EDGE,
        INNER,
        SABER,
        ANAMORPHIC_STREAK,
        FILM_HALATION,
    }

    /** Glow with mipLevels + tint; [mode] selects one of the 6 ES 3.00 shader branches. */
    fun renderGlow(
        inputTexture: Int,
        outputFramebuffer: Int,
        pool: ReferenceCountedFboPool,
        width: Int,
        height: Int,
        threshold: Float,
        intensity: Float,
        radiusPx: Float,
        mipLevels: Int,
        tintR: Float,
        tintG: Float,
        tintB: Float,
        tintA: Float,
        mode: GlowMode = GlowMode.OPTICAL_MIP,
    ): Boolean {
        val bright = pool.acquire(width, height) ?: return false
        // extract bright pixels (resolution-scaled texel step keeps edge/streak taps stable at 720p..4K)
        val texelScale = maxOf(1f, height.toFloat() / 1080f)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bright.framebufferId)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val ep = glowExtractQuad.programId
        GLES20.glUseProgram(ep)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(ep, "uTexture"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(ep, "uThreshold"), threshold)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(ep, "uMode"), mode.ordinal)
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(ep, "uTexel"),
            texelScale / width.coerceAtLeast(1),
            texelScale / height.coerceAtLeast(1),
        )
        glowExtractQuad.draw()

        // blur the bright buffer with kawase mip pyramid
        val blurred = pool.acquire(width, height)
        if (blurred == null) {
            pool.release(bright)
            return false
        }
        val ok =
            renderKawase(
                inputTexture = bright.textureId,
                outputFramebuffer = blurred.framebufferId,
                pool = pool,
                width = width,
                height = height,
                radiusPx = radiusPx,
                mipLevels = mipLevels,
                stretchX = if (mode == GlowMode.ANAMORPHIC_STREAK) 3.0f else 1.0f,
                stretchY = if (mode == GlowMode.ANAMORPHIC_STREAK) 0.25f else 1.0f,
            )
        if (!ok) {
            pool.release(bright)
            pool.release(blurred)
            return false
        }

        // combine
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurred.textureId)
        val cp = glowCombineQuad.programId
        GLES20.glUseProgram(cp)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uBase"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uGlow"), 1)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(cp, "uIntensity"), intensity)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(cp, "uTint"), tintR, tintG, tintB, tintA)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uMode"), mode.ordinal)
        glowCombineQuad.draw()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        pool.release(bright)
        pool.release(blurred)
        return true
    }

    // ===================== helpers =====================

    private fun kawaseDown(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        offset: Float,
        halfPixelX: Float,
        halfPixelY: Float,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val p = kawaseDownQuad.programId
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uHalfPixel"), halfPixelX, halfPixelY)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uOffset"), offset)
        kawaseDownQuad.draw()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun kawaseUp(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        offset: Float,
        halfPixelX: Float,
        halfPixelY: Float,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val p = kawaseUpQuad.programId
        GLES20.glUseProgram(p)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uHalfPixel"), halfPixelX, halfPixelY)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uOffset"), offset)
        kawaseUpQuad.draw()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun releaseAll(
        pool: ReferenceCountedFboPool,
        handles: List<ReferenceCountedFboPool.Handle>,
    ) {
        for (h in handles) pool.release(h)
    }

    fun release() {
        copyQuad.release()
        kawaseDownQuad.release()
        kawaseUpQuad.release()
        blurQuad.release()
        bokehQuad.release()
        glowExtractQuad.release()
        glowCombineQuad.release()
        ready = false
    }

    companion object {
        const val BOKEH_TAPS_PREVIEW = 24
        const val BOKEH_TAPS_EXPORT = 48
        const val MAX_MIP_LEVELS = 6

        private const val COMMON = """precision highp float;
in vec2 vUv;
out vec4 fragColor;
vec4 unpremul(vec4 c){ return vec4(c.rgb / max(c.a, 1e-5), c.a); }
vec4 premul(vec3 rgb, float a){ return vec4(rgb * a, a); }
"""

        private const val COPY_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
void main(){ fragColor = texture(uTexture, vUv); }
"""

        private const val KAWASE_DOWN_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec2 uHalfPixel;
uniform float uOffset;
void main(){
  vec2 o = uHalfPixel * uOffset;
  vec4 sum = texture(uTexture, vUv) * 4.0;
  sum += texture(uTexture, vUv + vec2(-o.x, -o.y));
  sum += texture(uTexture, vUv + vec2( o.x, -o.y));
  sum += texture(uTexture, vUv + vec2(-o.x,  o.y));
  sum += texture(uTexture, vUv + vec2( o.x,  o.y));
  fragColor = sum / 8.0;
}
"""

        private const val KAWASE_UP_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec2 uHalfPixel;
uniform float uOffset;
void main(){
  vec2 o = uHalfPixel * uOffset;
  vec4 sum = vec4(0.0);
  sum += texture(uTexture, vUv + vec2(-o.x * 2.0, 0.0));
  sum += texture(uTexture, vUv + vec2( o.x * 2.0, 0.0));
  sum += texture(uTexture, vUv + vec2(0.0, -o.y * 2.0));
  sum += texture(uTexture, vUv + vec2(0.0,  o.y * 2.0));
  sum += texture(uTexture, vUv + vec2(-o.x,  o.y)) * 2.0;
  sum += texture(uTexture, vUv + vec2( o.x,  o.y)) * 2.0;
  sum += texture(uTexture, vUv + vec2(-o.x, -o.y)) * 2.0;
  sum += texture(uTexture, vUv + vec2( o.x, -o.y)) * 2.0;
  fragColor = sum / 12.0;
}
"""

        // mode 0=DIRECTIONAL 1=RADIAL 2=ZOOM 3=SURFACE 4=BOX
        private const val DIRECTIONAL_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec2 uTexel;
uniform float uRadius;
uniform vec2 uDirection;
uniform int uMode;
uniform int uSamples;
uniform float uEdgeThreshold;
void main(){
  vec4 center = texture(uTexture, vUv);
  vec3 centerRgb = unpremul(center).rgb;
  vec4 sum = vec4(0.0);
  float total = 0.0;
  int n = max(uSamples, 1);
  vec2 centered = vUv - 0.5;
  for (int i = 0; i < 128; i++){
    if (i >= n) break;
    float t = (n == 1) ? 0.0 : (float(i) / float(n - 1) - 0.5) * 2.0;
    vec2 off;
    if (uMode == 0) {            // DIRECTIONAL
      off = uDirection * uTexel * uRadius * t;
    } else if (uMode == 1) {     // RADIAL (spin)
      float ang = t * uRadius * 0.01;
      float s = sin(ang); float c = cos(ang);
      off = vec2(centered.x * c - centered.y * s, centered.x * s + centered.y * c) + 0.5 - vUv;
    } else if (uMode == 2) {     // ZOOM
      off = -centered * t * uRadius * uTexel * 4.0;
    } else if (uMode == 4) {     // BOX
      vec2 d = vec2(t, 0.0);
      off = (i % 2 == 0 ? d : vec2(0.0, t)) * uTexel * uRadius;
    } else {                     // SURFACE (bilateral)
      off = uDirection * uTexel * uRadius * t;
    }
    vec4 samp = texture(uTexture, clamp(vUv + off, 0.0, 1.0));
    float w = 1.0;
    if (uMode == 3) {            // edge-preserving range weight
      float d = distance(unpremul(samp).rgb, centerRgb);
      w = 1.0 / (1.0 + (d / max(uEdgeThreshold, 1e-4)) * (d / max(uEdgeThreshold, 1e-4)));
    }
    sum += samp * w;
    total += w;
  }
  fragColor = sum / max(total, 1e-4);
}
"""

        // bokeh: polygonal aperture disk sampling
        private const val BOKEH_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec2 uTexel;
uniform float uRadius;
uniform int uApertureBlades;
uniform int uTaps;
uniform float uFocus;
void main(){
  int blades = clamp(uApertureBlades, 5, 8);
  int taps = max(uTaps, 1);
  vec4 sum = vec4(0.0);
  float total = 0.0;
  float twoPi = 6.2831853;
  // aperture shaping factor: polygon radius vs circle
  for (int i = 0; i < 64; i++){
    if (i >= taps) break;
    float fi = float(i);
    float ang = fi * twoPi / float(taps);
    float r = sqrt(fi / float(taps));
    // polygonal aperture (rounded polygon)
    float seg = twoPi / float(blades);
    float a = mod(ang, seg);
    float poly = cos(seg * 0.5) / cos(a - seg * 0.5);
    float rr = r * mix(1.0, poly, 0.5);
    vec2 off = vec2(cos(ang), sin(ang)) * rr * uRadius * uTexel;
    vec4 samp = texture(uTexture, clamp(vUv + off, 0.0, 1.0));
    sum += samp;
    total += 1.0;
  }
  fragColor = sum / max(total, 1.0);
}
"""

        internal const val GLOW_EXTRACT_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform float uThreshold;
uniform int uMode;
uniform vec2 uTexel;
const vec3 LUMA_W = vec3(0.2126, 0.7152, 0.0722);
float lumaAt(vec2 off){
  return dot(unpremul(texture(uTexture, clamp(vUv + off, 0.0, 1.0))).rgb, LUMA_W);
}
void main(){
  vec4 c = texture(uTexture, vUv);
  vec3 rgb = unpremul(c).rgb;
  float lumaV = dot(rgb, LUMA_W);
  float a = c.a;
  // mode 0 OPTICAL_MIP: soft luminance knee, premultiplied output
  float mask = smoothstep(uThreshold, uThreshold + 0.2, lumaV);
  if (uMode == 1) {          // OUTER_EDGE: 4-tap alpha silhouette gradient + luma-edge fallback
    float avgA = 0.25 * (
        texture(uTexture, clamp(vUv + vec2(uTexel.x, 0.0), 0.0, 1.0)).a +
        texture(uTexture, clamp(vUv - vec2(uTexel.x, 0.0), 0.0, 1.0)).a +
        texture(uTexture, clamp(vUv + vec2(0.0, uTexel.y), 0.0, 1.0)).a +
        texture(uTexture, clamp(vUv - vec2(0.0, uTexel.y), 0.0, 1.0)).a);
    float lumaGrad = abs(lumaAt(vec2(uTexel.x, 0.0)) - lumaAt(vec2(-uTexel.x, 0.0)))
                   + abs(lumaAt(vec2(0.0, uTexel.y)) - lumaAt(vec2(0.0, -uTexel.y)));
    float edge = max(abs(a - avgA) * 2.5, lumaGrad);
    mask = smoothstep(uThreshold * 0.25, uThreshold * 0.25 + 0.2, edge);
  } else if (uMode == 2) {   // INNER: interior boundary energy with opaque inverse-edge fallback
    float minA = min(
        min(texture(uTexture, clamp(vUv + vec2(uTexel.x, 0.0), 0.0, 1.0)).a,
            texture(uTexture, clamp(vUv - vec2(uTexel.x, 0.0), 0.0, 1.0)).a),
        min(texture(uTexture, clamp(vUv + vec2(0.0, uTexel.y), 0.0, 1.0)).a,
            texture(uTexture, clamp(vUv - vec2(0.0, uTexel.y), 0.0, 1.0)).a));
    float lumaMin = min(
        min(lumaAt(vec2(uTexel.x, 0.0)), lumaAt(vec2(-uTexel.x, 0.0))),
        min(lumaAt(vec2(0.0, uTexel.y)), lumaAt(vec2(0.0, -uTexel.y))));
    float invEdge = max(1.0 - minA, max(0.0, lumaV - lumaMin));
    mask = clamp(invEdge, 0.0, 1.0) * a;
  } else if (uMode == 3) {   // SABER: tight neon knee + 4-tap luma rim boost
    mask = smoothstep(uThreshold, uThreshold + 0.05, lumaV);
    float rim = abs(lumaAt(vec2(uTexel.x, 0.0)) - lumaAt(vec2(-uTexel.x, 0.0)))
              + abs(lumaAt(vec2(0.0, uTexel.y)) - lumaAt(vec2(0.0, -uTexel.y)));
    mask = max(mask, clamp(rim * 1.5, 0.0, 1.0));
  } else if (uMode == 4) {   // ANAMORPHIC_STREAK: 5-tap horizontal highlight pre-gather
    float gather = 0.0;
    for (int i = -2; i <= 2; i++) {
      gather += smoothstep(uThreshold, uThreshold + 0.12, lumaAt(vec2(float(i) * uTexel.x, 0.0)));
    }
    mask = gather * 0.2;
  } else if (uMode == 5) {   // FILM_HALATION: highlight isolation into 35mm backscatter
    float hi = smoothstep(uThreshold, uThreshold + 0.15, lumaV);
    mask = hi;
    rgb = rgb * vec3(1.0, 0.32, 0.08);
  }
  float outA = a * clamp(mask, 0.0, 1.0);
  fragColor = premul(rgb, outA);
}
"""

        internal const val GLOW_COMBINE_FRAG = """#version 300 es
$COMMON
uniform sampler2D uBase;
uniform sampler2D uGlow;
uniform float uIntensity;
uniform vec4 uTint;
uniform int uMode;
void main(){
  vec4 base = texture(uBase, vUv);
  vec4 glow = texture(uGlow, vUv);
  vec3 baseRgb = unpremul(base).rgb;
  vec3 glowRgb = unpremul(glow).rgb * uTint.rgb;
  float glowA = glow.a * uTint.a;
  if (uMode == 1) {          // OUTER_EDGE: attenuate core, boost exterior halo, expand alpha
    vec3 premulOut = base.rgb * (1.0 - 0.35 * base.a * glowA) + glowRgb * uIntensity * glowA * 1.25;
    float outA = clamp(base.a + glowA * uIntensity * (1.0 - base.a), 0.0, 1.0);
    fragColor = vec4(premulOut, outA);
    return;
  }
  if (uMode == 2) {          // INNER: strictly clipped inside base.a
    vec3 premulOut = base.rgb + glowRgb * uIntensity * glowA * base.a;
    fragColor = vec4(premulOut, base.a);
    return;
  }
  if (uMode == 3) {          // SABER: white-hot core + saturated halo
    vec3 core = mix(glowRgb, vec3(1.0), clamp(glowA * 1.5, 0.0, 0.85));
    vec3 premulOut = base.rgb + core * uIntensity * glowA;
    float outA = clamp(base.a + glowA * uIntensity, 0.0, 1.0);
    fragColor = vec4(premulOut, outA);
    return;
  }
  if (uMode == 4) {          // ANAMORPHIC_STREAK: cool cinema tint with screen-blend anti-clipping
    vec3 streakTint = vec3(0.85, 0.95, 1.15);
    vec3 streak = glowRgb * streakTint * uIntensity;
    vec3 screenOut = 1.0 - (1.0 - clamp(baseRgb, 0.0, 1.0)) * (1.0 - clamp(streak, 0.0, 1.0));
    vec3 premulOut = mix(base.rgb + streak * glowA, screenOut, 0.55);
    float outA = clamp(base.a + glowA * uIntensity * (1.0 - base.a), 0.0, 1.0);
    fragColor = vec4(premulOut, outA);
    return;
  }
  if (uMode == 5) {          // FILM_HALATION: warm red-orange backscatter composite
    vec3 halation = vec3(1.0, 0.32, 0.08) * glowA * uIntensity;
    vec3 premulOut = base.rgb + halation * (1.0 - base.rgb * 0.35);
    float outA = clamp(base.a + glowA * uIntensity * (1.0 - base.a), 0.0, 1.0);
    fragColor = vec4(premulOut, outA);
    return;
  }
  // OPTICAL_MIP: additive optical bloom preserving base alpha
  vec3 outRgb = baseRgb + glowRgb * uIntensity * glowA;
  fragColor = premul(outRgb, base.a);
}
"""
    }
}
