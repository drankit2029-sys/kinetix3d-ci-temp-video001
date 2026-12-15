/*
 * Kinetix3D Studio — engine-render (Phase 5B)
 * Polymorphic #version 300 es color & time kernels.
 *
 * color-suite (duotone shadowColor/highlightColor), keyer (difference,
 * color_range, choke), time-fx (motion_blur, strobe, slit_scan, shutterAngle)
 * + datamosh, backed by pure-Kotlin [TimeFxBudgetPolicy].
 *
 * Inline shaders, reuse FullscreenQuadEs3, premultiplied alpha (un-premultiply
 * max(a,1e-5), re-multiply on exit), release() deletes all GL resources,
 * trimCaches() flushes TimeFX ring buffer + datamosh FBOs.
 */

package com.kinetix3d.render.kernels

import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.FullscreenQuadEs3
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ColorAndTimeKernels(
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
) {
    // color-suite
    private val colorSuiteQuad = FullscreenQuadEs3()

    // keyer
    private val keyerQuad = FullscreenQuadEs3()

    // time-fx + datamosh
    private val timeFxQuad = FullscreenQuadEs3()
    private val datamoshQuad = FullscreenQuadEs3()
    private val copyQuad = FullscreenQuadEs3()

    // ---- TimeFX temporal ring buffer (RGBA8 history, pre-allocated circular slots) ----
    private val historyTex = IntArray(MAX_HISTORY_UNITS)
    private val historyFbos = IntArray(MAX_HISTORY_UNITS)
    private var historyCount = 0
    private var historyHead = 0
    private var ringSlots = 0
    private var ringWidth = 0
    private var ringHeight = 0
    private var lastTimeFxMode: TimeFxMode? = null

    // ---- datamosh persistent ping-pong FBO pair ----
    private val datamoshFbos = IntArray(2)
    private val datamoshTextures = IntArray(2)
    private var datamoshWriteIdx = 0
    private var datamoshSeeded = false
    private var datamoshW = 0
    private var datamoshH = 0

    // ---- color-suite LUT textures (unit 1 = curves 2D, unit 2 = 3D LUT) ----
    private var curvesLutTex = 0
    private var curvesCacheKey = ""
    private var lut3dTex = 0
    private var lut3dSize = 0
    private var lut3dPreset = -1
    private var lastCubeText: String? = null
    private var lutDomainMin = floatArrayOf(0f, 0f, 0f)
    private var lutDomainMax = floatArrayOf(1f, 1f, 1f)

    // ---- cached KMAT subject-matte texture (texture unit 1) ----
    private var cachedMattePath: String? = null
    private var cachedMatteMtime: Long = 0L
    private var matteTextureId: Int = 0

    /** Non-finite floats become [fallback] so NaN never reaches a uniform or a persistent buffer. */
    private fun finite(
        v: Float,
        fallback: Float = 0f,
    ): Float = if (v.isFinite()) v else fallback

    fun initialize(): Boolean {
        val ok =
            colorSuiteQuad.create(COLOR_SUITE_FRAG) &&
                keyerQuad.create(KEYER_FRAG) &&
                timeFxQuad.create(TIME_FX_FRAG) &&
                datamoshQuad.create(DATA_MOSH_FRAG) &&
                copyQuad.create(COPY_FRAG)
        if (!ok) release()
        return ok
    }

    // ===================== color-suite =====================
    enum class ColorSuiteMode { CDL, CURVES, LUT, HSL, DUOTONE }

    fun renderColorSuite(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        contrast: Float,
        saturation: Float,
        temperature: Float,
        exposure: Float,
        mode: ColorSuiteMode,
        shadowColorR: Float = 0f,
        shadowColorG: Float = 0f,
        shadowColorB: Float = 0f,
        shadowColorA: Float = 1f,
        highlightColorR: Float = 1f,
        highlightColorG: Float = 1f,
        highlightColorB: Float = 1f,
        highlightColorA: Float = 1f,
        tint: Float = 0f,
        liftR: Float = 0f,
        liftG: Float = 0f,
        liftB: Float = 0f,
        liftA: Float = 1f,
        gammaR: Float = 0.5f,
        gammaG: Float = 0.5f,
        gammaB: Float = 0.5f,
        gammaA: Float = 1f,
        gainR: Float = 1f,
        gainG: Float = 1f,
        gainB: Float = 1f,
        gainA: Float = 1f,
        offset: Float = 0f,
        lutPreset: Int = 0,
        lutIntensity: Float = 1f,
        curveShadows: Float = 0.25f,
        curveMidtones: Float = 0.5f,
        curveHighlights: Float = 0.75f,
        hueShift: Float = 0f,
        lumaShift: Float = 0f,
        lutCubeText: String? = null,
    ) {
        bind(inputTexture, outputFramebuffer, width, height, colorSuiteQuad)
        val p = colorSuiteQuad.programId
        if (mode == ColorSuiteMode.CURVES) {
            ensureCurvesLutTex(
                finite(curveShadows, 0.25f),
                finite(curveMidtones, 0.5f),
                finite(curveHighlights, 0.75f),
            )
        } else {
            // No CURVES upload outside CURVES mode; bind unit 1 to texture 0.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        if (mode == ColorSuiteMode.LUT) {
            ensureLut3dTex(lutPreset, lutCubeText)
        } else {
            // sampler3D must never see a GL_TEXTURE_2D binding: unbind the 3D unit.
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uCurvesLut"), 1)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uLut3d"), 2)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uContrast"), finite(contrast, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uSaturation"), finite(saturation, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTemperature"), finite(temperature))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTint"), finite(tint))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uExposure"), finite(exposure))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uShadowColor"),
            finite(shadowColorR),
            finite(shadowColorG),
            finite(shadowColorB),
            finite(shadowColorA, 1f),
        )
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uHighlightColor"),
            finite(highlightColorR, 1f),
            finite(highlightColorG, 1f),
            finite(highlightColorB, 1f),
            finite(highlightColorA, 1f),
        )
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uLift"),
            finite(liftR),
            finite(liftG),
            finite(liftB),
            finite(liftA, 1f),
        )
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uGamma"),
            finite(gammaR, 0.5f),
            finite(gammaG, 0.5f),
            finite(gammaB, 0.5f),
            finite(gammaA, 1f),
        )
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uGain"),
            finite(gainR, 1f),
            finite(gainG, 1f),
            finite(gainB, 1f),
            finite(gainA, 1f),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uOffset"), finite(offset))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uLutIntensity"), finite(lutIntensity, 1f).coerceIn(0f, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uHueShift"), finite(hueShift))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uLumaShift"), finite(lumaShift))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uLutSize"), lut3dSize.coerceAtLeast(1).toFloat())
        GLES20.glUniform3f(
            GLES20.glGetUniformLocation(p, "uLutDomainMin"),
            finite(lutDomainMin[0]),
            finite(lutDomainMin[1]),
            finite(lutDomainMin[2]),
        )
        GLES20.glUniform3f(
            GLES20.glGetUniformLocation(p, "uLutDomainMax"),
            finite(lutDomainMax[0], 1f),
            finite(lutDomainMax[1], 1f),
            finite(lutDomainMax[2], 1f),
        )
        colorSuiteQuad.draw()
        unbind()
    }

    private fun ensureCurvesLutTex(
        shadowsY: Float,
        midtonesY: Float,
        highlightsY: Float,
    ) {
        val key = "$shadowsY|$midtonesY|$highlightsY"
        if (curvesLutTex != 0 && curvesCacheKey == key) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curvesLutTex)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            return
        }
        if (curvesLutTex == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            curvesLutTex = ids[0]
        }
        val bytes = ColorCurvesLutBuilder.buildRgba8Lut256(shadowsY, midtonesY, highlightsY)
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes)
        buf.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curvesLutTex)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            256,
            1,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            buf,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        curvesCacheKey = key
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun ensureLut3dTex(
        preset: Int,
        cubeText: String?,
    ) {
        val builtinPreset = preset.coerceIn(0, 6)
        val cacheHit =
            lut3dTex != 0 &&
                if (cubeText != null) {
                    // Content equality, not hashCode(): no collision can serve the wrong LUT.
                    lastCubeText == cubeText
                } else {
                    lastCubeText == null && lut3dPreset == builtinPreset
                }
        if (cacheHit) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lut3dTex)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            return
        }
        if (lut3dTex == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            lut3dTex = ids[0]
        }
        val lut =
            if (cubeText != null) {
                CubeLutParser.parse(cubeText).getOrNull() ?: CubeLutParser.builtinLut(builtinPreset)
            } else {
                CubeLutParser.builtinLut(builtinPreset)
            }
        lut3dSize = lut.size
        lutDomainMin = lut.domainMin.copyOf()
        lutDomainMax = lut.domainMax.copyOf()
        val bytes = lut.toRgba8Bytes()
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes)
        buf.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lut3dTex)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            buf,
        )
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES20.GL_CLAMP_TO_EDGE)
        lut3dPreset = builtinPreset
        lastCubeText = cubeText
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    // ===================== keyer =====================
    enum class KeyerMode { CHROMA, POLYHEDRAL, LUMA, DIFFERENCE, COLOR_RANGE }

    fun renderKeyer(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        keyColorR: Float,
        keyColorG: Float,
        keyColorB: Float,
        keyColorA: Float,
        tolerance: Float,
        softness: Float,
        despill: Float,
        choke: Float,
        mode: KeyerMode,
        matteView: Int = 0,
        matteTextureId: Int = 0,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        bind(inputTexture, outputFramebuffer, safeW, safeH, keyerQuad)
        val p = keyerQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1i(
            GLES20.glGetUniformLocation(p, "uHasMatte"),
            if (matteTextureId != 0) 1 else 0,
        )
        if (matteTextureId != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, matteTextureId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMatteTex"), 1)
        } else {
            GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMatteTex"), 0)
        }
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(p, "uKeyColor"),
            finite(keyColorR),
            finite(keyColorG),
            finite(keyColorB),
            finite(keyColorA, 1f),
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTolerance"), finite(tolerance).coerceIn(0f, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uSoftness"), finite(softness).coerceIn(0f, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uDespill"), finite(despill).coerceIn(0f, 1f))
        // choke in texels
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "uTexel"), 1f / safeW, 1f / safeH)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uChoke"), finite(choke).coerceIn(0f, 1f))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMatteView"), matteView.coerceIn(0, 2))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        keyerQuad.draw()
        if (matteTextureId != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        unbind()
    }

    /**
     * Resolves [mattePath] to a cached GL_R8 texture id on unit 1, or 0 when
     * the path is blank, missing, oversized, or not a valid KMAT sidecar.
     * The file size is rejected before any bytes are read into memory.
     */
    fun resolveMatteTexture(mattePath: String?): Int {
        val normalized = mattePath?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val file = File(normalized)
        if (!file.isFile) return 0
        val mtime = file.lastModified()
        if (matteTextureId != 0 && cachedMattePath == normalized && cachedMatteMtime == mtime) {
            return matteTextureId
        }
        // Reject oversized/undersized files BEFORE readBytes (UGC guard).
        if (file.length() !in 17L..(16L + 1024L * 1024L)) return 0
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return 0
        val (width, height, alphaBytes) = parseKmatHeader(bytes) ?: return 0
        val texId =
            if (matteTextureId != 0) {
                matteTextureId
            } else {
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                ids[0]
            }
        if (texId == 0) return 0
        val buf = ByteBuffer.allocateDirect(alphaBytes.size).order(ByteOrder.nativeOrder())
        buf.put(alphaBytes)
        buf.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        try {
            GLES30.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES30.GL_R8,
                width,
                height,
                0,
                GLES30.GL_RED,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
        } finally {
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        matteTextureId = texId
        cachedMattePath = normalized
        cachedMatteMtime = mtime
        return texId
    }

    private fun clearMatteCache() {
        if (matteTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(matteTextureId), 0)
        }
        matteTextureId = 0
        cachedMattePath = null
        cachedMatteMtime = 0L
    }

    // ===================== time-fx =====================
    enum class TimeFxMode { ECHO, FREEZE, MOTION_BLUR, STROBE, SLIT_SCAN }

    fun renderTimeFx(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        mode: TimeFxMode,
        shutterAngle: Float,
        stepSeconds: Float,
        echoCount: Int,
        timeSeconds: Float,
        tier: HardwareTier = profile.tier,
    ) {
        if (!ensureRing(width, height, tier)) return
        val slots = ringSlots
        // FREEZE captures the incoming frame once on entry; every other mode draws from t-1 first.
        if (mode == TimeFxMode.FREEZE && (lastTimeFxMode != TimeFxMode.FREEZE || historyCount == 0)) {
            pushHistory(inputTexture)
        }

        bind(inputTexture, outputFramebuffer, width, height, timeFxQuad)
        val p = timeFxQuad.programId
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTexture"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uMode"), mode.ordinal)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uShutterAngle"), finite(shutterAngle, 180f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uStepSeconds"), finite(stepSeconds, 0.1f))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uEchoCount"), echoCount.coerceIn(1, slots))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "uTime"), finite(timeSeconds))
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uSlots"), slots)
        // bind history frames to texture units 1.. (uHistory[0] is the previous frame)
        val historyCountToBind = historyCount.coerceAtMost(slots).coerceAtMost(MAX_HISTORY_UNITS)
        for (i in 0 until historyCountToBind) {
            val ringIdx = (historyHead - i + ringSlots) % ringSlots
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTex[ringIdx])
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uHistoryCount"), historyCountToBind)
        // uHistory sampler array -> contiguous units
        val units = IntArray(MAX_HISTORY_UNITS) { if (it < historyCountToBind) it + 1 else 0 }
        GLES20.glUniform1iv(GLES20.glGetUniformLocation(p, "uHistory"), units.size, units, 0)
        timeFxQuad.draw()
        // unbind history
        for (i in 0 until historyCountToBind) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        unbind()

        if (mode != TimeFxMode.FREEZE) pushHistory(inputTexture)
        lastTimeFxMode = mode
    }

    // ===================== datamosh =====================
    fun renderDatamosh(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        intensity: Float,
        seed: Float,
    ) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        if (!ensureDatamosh(safeW, safeH)) return
        val writeIdx = datamoshWriteIdx
        val readIdx = 1 - writeIdx
        if (!datamoshSeeded) {
            // seed the read buffer so the first frame has valid history
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, datamoshFbos[readIdx])
            GLES20.glViewport(0, 0, safeW, safeH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
            val cp = copyQuad.programId
            GLES20.glUseProgram(cp)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uTexture"), 0)
            copyQuad.draw()
            datamoshSeeded = true
        }

        // draw into the write buffer, sampling current + previous (never the attached texture)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, datamoshFbos[writeIdx])
        GLES20.glViewport(0, 0, safeW, safeH)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, datamoshTextures[readIdx])
        val dp = datamoshQuad.programId
        GLES20.glUseProgram(dp)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(dp, "uCurrent"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(dp, "uPrevious"), 1)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dp, "uIntensity"), finite(intensity).coerceIn(0f, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dp, "uSeed"), finite(seed))
        GLES20.glUniform2f(GLES20.glGetUniformLocation(dp, "uTexel"), 1f / safeW, 1f / safeH)
        datamoshQuad.draw()

        // copy the fresh result to output, then flip the ping-pong pair
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, safeW, safeH)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, datamoshTextures[writeIdx])
        val cp = copyQuad.programId
        GLES20.glUseProgram(cp)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uTexture"), 0)
        copyQuad.draw()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        datamoshWriteIdx = readIdx
    }

    // ===================== trim / release =====================

    /** Flush TimeFX ring buffer + datamosh FBOs + cached KMAT matte texture. */
    fun trimCaches() {
        clearHistory()
        deleteDatamosh()
        clearMatteCache()
    }

    fun release() {
        trimCaches()
        if (curvesLutTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(curvesLutTex), 0)
            curvesLutTex = 0
            curvesCacheKey = ""
        }
        if (lut3dTex != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(lut3dTex), 0)
            lut3dTex = 0
            lut3dSize = 0
            lut3dPreset = -1
            lastCubeText = null
        }
        colorSuiteQuad.release()
        keyerQuad.release()
        timeFxQuad.release()
        datamoshQuad.release()
        copyQuad.release()
    }

    // ===================== internals =====================
    private fun ensureRing(
        width: Int,
        height: Int,
        tier: HardwareTier = profile.tier,
    ): Boolean {
        val (w, h) = TimeFxBudgetPolicy.clampFrame(tier, width, height)
        val slots =
            TimeFxBudgetPolicy
                .maxSlots(tier, export = false, width = w, height = h)
                .coerceIn(1, MAX_HISTORY_UNITS)
        if (ringWidth == w && ringHeight == h && ringSlots == slots && historyTex[0] != 0) return true
        clearHistory()
        ringWidth = w
        ringHeight = h
        ringSlots = slots
        GLES20.glGenTextures(slots, historyTex, 0)
        GLES20.glGenFramebuffers(slots, historyFbos, 0)
        for (i in 0 until slots) {
            if (historyTex[i] == 0 || historyFbos[i] == 0) {
                clearHistory()
                return false
            }
            if (!createRgba8Target(historyFbos[i], historyTex[i], w, h)) {
                clearHistory()
                return false
            }
        }
        historyCount = 0
        historyHead = 0
        return true
    }

    /** Allocates an RGBA8 CLAMP_TO_EDGE texture attached to [fbo]; false when incomplete. */
    private fun createRgba8Target(
        fbo: Int,
        tex: Int,
        width: Int,
        height: Int,
    ): Boolean {
        val fmt = GLES20.GL_RGBA
        val type = GLES20.GL_UNSIGNED_BYTE
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, fmt, width, height, 0, fmt, type, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        val attach = GLES20.GL_COLOR_ATTACHMENT0
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, attach, GLES20.GL_TEXTURE_2D, tex, 0)
        val complete = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return complete
    }

    private fun pushHistory(inputTexture: Int) {
        if (ringSlots <= 0 || ringWidth <= 0 || ringHeight <= 0) return
        val idx = (historyHead + 1) % ringSlots
        // snapshot the incoming frame into the next pre-allocated ring slot
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbos[idx])
        GLES20.glViewport(0, 0, ringWidth, ringHeight)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        val cp = copyQuad.programId
        GLES20.glUseProgram(cp)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cp, "uTexture"), 0)
        copyQuad.draw()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        historyHead = idx
        historyCount = (historyCount + 1).coerceAtMost(ringSlots)
    }

    private fun clearHistory() {
        if (ringSlots > 0) {
            GLES20.glDeleteTextures(ringSlots, historyTex, 0)
            GLES20.glDeleteFramebuffers(ringSlots, historyFbos, 0)
            for (i in 0 until ringSlots) {
                historyTex[i] = 0
                historyFbos[i] = 0
            }
        }
        historyCount = 0
        historyHead = 0
        ringSlots = 0
        ringWidth = 0
        ringHeight = 0
        lastTimeFxMode = null
    }

    private fun ensureDatamosh(
        width: Int,
        height: Int,
    ): Boolean {
        if (datamoshFbos[0] != 0 && datamoshW == width && datamoshH == height) return true
        deleteDatamosh()
        GLES20.glGenFramebuffers(2, datamoshFbos, 0)
        GLES20.glGenTextures(2, datamoshTextures, 0)
        for (i in 0 until 2) {
            if (datamoshFbos[i] == 0 || datamoshTextures[i] == 0) {
                deleteDatamosh()
                return false
            }
            if (!createRgba8Target(datamoshFbos[i], datamoshTextures[i], width, height)) {
                deleteDatamosh()
                return false
            }
        }
        datamoshW = width
        datamoshH = height
        datamoshWriteIdx = 0
        datamoshSeeded = false
        return true
    }

    private fun deleteDatamosh() {
        for (i in 0 until 2) {
            if (datamoshFbos[i] != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(datamoshFbos[i]), 0)
            if (datamoshTextures[i] != 0) GLES20.glDeleteTextures(1, intArrayOf(datamoshTextures[i]), 0)
            datamoshFbos[i] = 0
            datamoshTextures[i] = 0
        }
        datamoshW = 0
        datamoshH = 0
        datamoshWriteIdx = 0
        datamoshSeeded = false
    }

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
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    companion object {
        internal const val MAX_HISTORY_UNITS = 15

        /** KMAT sidecar magic `0x4B4D4154` = ASCII "KMAT" (big-endian header). */
        const val KMAT_MAGIC: Int = 0x4B4D4154

        /** KMAT sidecar format version. */
        const val KMAT_VERSION: Int = 1

        /** KMAT header size: magic(4) + version(4) + width(4) + height(4). */
        const val KMAT_HEADER_BYTES: Int = 16

        /** Max KMAT width/height in pixels. */
        const val KMAT_MAX_DIMENSION: Int = 1024

        /**
         * Pure-JVM KMAT header parser: returns (width, height, alphaBytes) or
         * null when magic/version/dimensions/payload length are invalid. The
         * payload must be exactly `width * height` unsigned alpha bytes.
         */
        fun parseKmatHeader(bytes: ByteArray): Triple<Int, Int, ByteArray>? {
            if (bytes.size < KMAT_HEADER_BYTES + 1) return null
            if (be32(bytes, 0) != KMAT_MAGIC) return null
            if (be32(bytes, 4) != KMAT_VERSION) return null
            val width = be32(bytes, 8)
            val height = be32(bytes, 12)
            if (width !in 1..KMAT_MAX_DIMENSION || height !in 1..KMAT_MAX_DIMENSION) return null
            if (bytes.size.toLong() != KMAT_HEADER_BYTES.toLong() + width.toLong() * height.toLong()) return null
            return Triple(width, height, bytes.copyOfRange(KMAT_HEADER_BYTES, bytes.size))
        }

        private fun be32(
            bytes: ByteArray,
            offset: Int,
        ): Int =
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)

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

        // ---- color-suite ----
        internal const val COLOR_SUITE_FRAG = """#version 300 es
precision highp float;
precision highp sampler3D;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTexture;
uniform sampler2D uCurvesLut;
uniform sampler3D uLut3d;
uniform float uContrast;
uniform float uSaturation;
uniform float uTemperature;
uniform float uTint;
uniform float uExposure;
uniform int uMode;
uniform vec4 uShadowColor;
uniform vec4 uHighlightColor;
uniform vec4 uLift;
uniform vec4 uGamma;
uniform vec4 uGain;
uniform float uOffset;
uniform float uLutIntensity;
uniform float uHueShift;
uniform float uLumaShift;
uniform float uLutSize;
uniform vec3 uLutDomainMin;
uniform vec3 uLutDomainMax;
vec4 unpremul(vec4 c){ return vec4(c.rgb / max(c.a, 1e-5), c.a); }
vec4 premul(vec3 rgb, float a){ return vec4(rgb * a, a); }
float luma(vec3 c){ return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 applySaturation(vec3 rgb, float s){
  float l = luma(rgb);
  return mix(vec3(l), rgb, s);
}
vec3 applyContrast(vec3 rgb, float c){
  return (rgb - 0.5) * c + 0.5;
}
vec3 rgbToHsl(vec3 c){
  float mx = max(c.r, max(c.g, c.b));
  float mn = min(c.r, min(c.g, c.b));
  float l = (mx + mn) * 0.5;
  float d = mx - mn;
  if (d < 1e-6) { return vec3(0.0, 0.0, l); }
  float s = l > 0.5 ? d / (2.0 - mx - mn) : d / (mx + mn);
  float h;
  if (mx == c.r) { h = (c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0); }
  else if (mx == c.g) { h = (c.b - c.r) / d + 2.0; }
  else { h = (c.r - c.g) / d + 4.0; }
  return vec3(h / 6.0, clamp(s, 0.0, 1.0), l);
}
float hueToRgb(float p, float q, float t){
  float tt = fract(t);
  if (tt < 1.0 / 6.0) return p + (q - p) * 6.0 * tt;
  if (tt < 0.5) return q;
  if (tt < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - tt) * 6.0;
  return p;
}
vec3 hslToRgb(vec3 hsl){
  float h = hsl.x; float s = hsl.y; float l = hsl.z;
  if (s < 1e-6) { return vec3(l); }
  float q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
  float p = 2.0 * l - q;
  return vec3(
    hueToRgb(p, q, h + 1.0 / 3.0),
    hueToRgb(p, q, h),
    hueToRgb(p, q, h - 1.0 / 3.0));
}
void main(){
  vec4 src = unpremul(texture(uTexture, vUv));
  vec3 rgb = src.rgb;
  float a = src.a;
  if (uMode == 0) { // CDL: exposure, temperature/tint, ASC-CDL slope/offset/power
    rgb *= pow(2.0, uExposure);
    rgb += vec3(uTemperature * 0.12, uTint * 0.08, -uTemperature * 0.12);
    vec3 slope = max(uGain.rgb, vec3(0.01));
    vec3 off = uLift.rgb * 0.5 + vec3(uOffset);
    vec3 pwr = clamp(vec3(1.0) / max(uGamma.rgb * 2.0, vec3(0.1)), vec3(0.2), vec3(5.0));
    rgb = pow(max(rgb * slope + off, vec3(1e-6)), pwr);
    rgb = applyContrast(rgb, uContrast);
    rgb = applySaturation(rgb, uSaturation);
  } else if (uMode == 1) { // CURVES: per-channel 256x1 LUT with half-texel inset
    float uR = (clamp(rgb.r, 0.0, 1.0) * 255.0 + 0.5) / 256.0;
    float uG = (clamp(rgb.g, 0.0, 1.0) * 255.0 + 0.5) / 256.0;
    float uB = (clamp(rgb.b, 0.0, 1.0) * 255.0 + 0.5) / 256.0;
    rgb = vec3(texture(uCurvesLut, vec2(uR, 0.5)).r, texture(uCurvesLut, vec2(uG, 0.5)).g, texture(uCurvesLut, vec2(uB, 0.5)).b);
    rgb = applyContrast(rgb, uContrast);
    rgb = applySaturation(rgb, uSaturation);
  } else if (uMode == 2) { // LUT: 3D LUT with domain normalize + half-texel inset
    vec3 coord = clamp(
      (rgb - uLutDomainMin) / max(uLutDomainMax - uLutDomainMin, vec3(1e-5)),
      0.0, 1.0);
    vec3 insetCoord = (coord * (uLutSize - 1.0) + 0.5) / uLutSize;
    vec3 lutRgb = texture(uLut3d, insetCoord).rgb;
    rgb = mix(rgb, lutRgb, clamp(uLutIntensity, 0.0, 1.0));
    rgb = applySaturation(rgb, uSaturation);
  } else if (uMode == 3) { // HSL: hue shift, saturation scale, luma shift, temperature
    vec3 hsl = rgbToHsl(rgb);
    hsl.x = fract(hsl.x + uHueShift / 360.0);
    hsl.y = clamp(hsl.y * uSaturation, 0.0, 1.0);
    hsl.z = clamp(hsl.z + uLumaShift * 0.5, 0.0, 1.0);
    rgb = hslToRgb(hsl);
    rgb += vec3(uTemperature * 0.12, uTint * 0.08, -uTemperature * 0.12);
  } else { // DUOTONE
    float t = clamp(luma(rgb), 0.0, 1.0);
    vec3 shadow = uShadowColor.rgb;
    vec3 highlight = uHighlightColor.rgb;
    rgb = mix(shadow, highlight, t);
    a = a * mix(uShadowColor.a, uHighlightColor.a, t);
  }
  fragColor = premul(clamp(rgb, 0.0, 1.0), clamp(a, 0.0, 1.0));
}
"""

        // ---- keyer ----
        private const val KEYER_FRAG = """#version 300 es
$COMMON
uniform sampler2D uTexture;
uniform vec4 uKeyColor;
uniform float uTolerance;
uniform float uSoftness;
uniform float uDespill;
uniform vec2 uTexel;
uniform float uChoke;
uniform int uMode;
uniform int uMatteView;
uniform int uHasMatte;
uniform sampler2D uMatteTex;
float luma(vec3 c){ return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 rgbToYCbCr(vec3 c){
  float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
  return vec3(y, (c.b - y) * 0.5389, (c.r - y) * 0.6350);
}
vec3 yCbCrToRgb(vec3 ycc){
  float r = ycc.x + 1.5748 * ycc.z;
  float b = ycc.x + 1.8556 * ycc.y;
  float g = (ycc.x - 0.2126 * r - 0.0722 * b) / 0.7152;
  return vec3(r, g, b);
}
float computeKeyAlpha(vec3 c, vec3 keyRgb, vec3 keyYcc, int mode, float tol, float soft){
  float d;
  if (mode == 2) {          // LUMA
    d = abs(luma(c) - luma(keyRgb));
  } else if (mode == 3) {   // DIFFERENCE
    d = distance(c, keyRgb);
  } else if (mode == 4) {   // COLOR_RANGE
    d = distance(c, keyRgb);
  } else if (mode == 1) {   // POLYHEDRAL (weighted RGB distance)
    d = length((c - keyRgb) * vec3(1.0, 1.4, 1.4));
  } else {                  // CHROMA: YCbCr chroma-plane distance (grays sit at zero)
    vec3 ycc = rgbToYCbCr(c);
    d = distance(ycc.yz, keyYcc.yz);
  }
  return smoothstep(tol, tol + max(soft, 1e-4), d);
}
void main(){
  vec4 src = unpremul(texture(uTexture, vUv));
  vec3 rgb = src.rgb;
  float a = src.a;
  vec3 keyYcc = rgbToYCbCr(uKeyColor.rgb);
  float matte = 0.0;
  if (uHasMatte != 0) {
    matte = texture(uMatteTex, vec2(vUv.x, 1.0 - vUv.y)).r;
  }
  float alpha = 0.0;
  if (uHasMatte != 0 && uTolerance <= 0.0) {
    // Auto Subject Cutout: choke/softness remap the matte ramp only; chroma
    // distance and the 5-tap erosion below never apply in this mode.
    float lo = clamp(uChoke * 4.0, 0.0, 0.45);
    float hi = clamp(1.0 - max(uSoftness, 1e-4), lo + 0.05, 1.0);
    alpha = smoothstep(lo, hi, matte);
  } else {
    alpha = computeKeyAlpha(rgb, uKeyColor.rgb, keyYcc, uMode, uTolerance, uSoftness);
    // 5-tap keyed-matte choke: erode against the minimum neighbour key alpha.
    if (uChoke > 0.0) {
      vec2 off = uTexel * clamp(uChoke * 60.0, 1.0, 4.0);
      float minNeighborAlpha = alpha;
      vec3 nR = unpremul(texture(uTexture, clamp(vUv + vec2(off.x, 0.0), 0.0, 1.0))).rgb;
      vec3 nL = unpremul(texture(uTexture, clamp(vUv - vec2(off.x, 0.0), 0.0, 1.0))).rgb;
      vec3 nU = unpremul(texture(uTexture, clamp(vUv + vec2(0.0, off.y), 0.0, 1.0))).rgb;
      vec3 nD = unpremul(texture(uTexture, clamp(vUv - vec2(0.0, off.y), 0.0, 1.0))).rgb;
      minNeighborAlpha = min(minNeighborAlpha, computeKeyAlpha(nR, uKeyColor.rgb, keyYcc, uMode, uTolerance, uSoftness));
      minNeighborAlpha = min(minNeighborAlpha, computeKeyAlpha(nL, uKeyColor.rgb, keyYcc, uMode, uTolerance, uSoftness));
      minNeighborAlpha = min(minNeighborAlpha, computeKeyAlpha(nU, uKeyColor.rgb, keyYcc, uMode, uTolerance, uSoftness));
      minNeighborAlpha = min(minNeighborAlpha, computeKeyAlpha(nD, uKeyColor.rgb, keyYcc, uMode, uTolerance, uSoftness));
      alpha = min(alpha, mix(alpha, minNeighborAlpha, clamp(uChoke * 40.0, 0.0, 1.0)));
    }
    if (uHasMatte != 0) {
      alpha *= matte;
    }
  }
  // Achromatic-safe arbitrary-hue despill in the YCbCr chroma plane.
  if (uDespill > 0.0 && (uHasMatte == 0 || uTolerance > 0.0)) {
    float keyLen = length(keyYcc.yz);
    vec2 keyDir = keyLen > 1e-4 ? (keyYcc.yz / keyLen) : vec2(0.0);
    if (keyLen > 1e-4) {
      vec3 srcYcc = rgbToYCbCr(rgb);
      srcYcc.yz -= max(dot(srcYcc.yz, keyDir), 0.0) * uDespill * keyDir;
      rgb = clamp(yCbCrToRgb(srcYcc), 0.0, 1.0);
    }
  }
  float outA = clamp(a * alpha, 0.0, 1.0);
  if (uMatteView == 1) {
    fragColor = vec4(vec3(outA), 1.0);
  } else if (uMatteView == 2) {
    if (outA < 0.02) {
      fragColor = vec4(0.0, 0.0, 0.0, 1.0);
    } else if (outA > 0.98) {
      fragColor = vec4(1.0, 1.0, 1.0, 1.0);
    } else {
      fragColor = vec4(1.0, 0.72, 0.15, 1.0);
    }
  } else {
    fragColor = vec4(rgb * outA, outA);
  }
}
"""

        // ---- time-fx ----
        // Strict drivers (e.g. c2.exynos on SM-M366B) only allow sampler arrays to be
        // indexed by a constant integral expression, so dynamic indices go through
        // this unrolled helper instead of texture(uHistory[i], uv).
        private val HISTORY_SAMPLER_FN: String =
            buildString {
                appendLine("vec4 sampleHistory(int idx, vec2 uv) {")
                for (i in 0 until MAX_HISTORY_UNITS) {
                    appendLine("  if (idx == $i) return texture(uHistory[$i], uv);")
                }
                appendLine("  return vec4(0.0);")
                append("}")
            }

        internal val TIME_FX_FRAG = """#version 300 es
$COMMON
precision highp sampler2D;
uniform sampler2D uTexture;
uniform int uMode;
uniform float uShutterAngle;
uniform float uStepSeconds;
uniform int uEchoCount;
uniform float uTime;
uniform int uSlots;
uniform int uHistoryCount;
uniform sampler2D uHistory[$MAX_HISTORY_UNITS];
$HISTORY_SAMPLER_FN
void main(){
  vec4 cur = texture(uTexture, vUv);
  int hist = clamp(uHistoryCount, 0, $MAX_HISTORY_UNITS);
  if (uMode == 0) { // ECHO
    vec4 acc = cur; float total = 1.0;
    int n = clamp(uEchoCount, 1, hist + 1);
    for (int i = 0; i < $MAX_HISTORY_UNITS; i++){
      if (i >= n - 1) break;
      if (i < hist) { acc += sampleHistory(i, vUv); total += 1.0; }
    }
    fragColor = acc / total;
    return;
  } else if (uMode == 1) { // FREEZE
    fragColor = hist > 0 ? texture(uHistory[0], vUv) : cur;
    return;
  } else if (uMode == 2) { // MOTION_BLUR (shutterAngle)
    vec4 acc = cur; float total = 1.0;
    float shutter = clamp(uShutterAngle / 360.0, 0.0, 1.0);
    int n = clamp(int(ceil(shutter * float(max(hist, 1)))) + 1, 1, hist + 1);
    for (int i = 0; i < $MAX_HISTORY_UNITS; i++){
      if (i >= n - 1) break;
      if (i < hist) { acc += sampleHistory(i, vUv); total += 1.0; }
    }
    fragColor = acc / total;
    return;
  } else if (uMode == 3) { // STROBE
    float stepSec = max(uStepSeconds, 1e-4);
    bool on = mod(floor(uTime / stepSec), 2.0) < 0.5;
    fragColor = on ? cur : vec4(0.0, 0.0, 0.0, cur.a);
    return;
  }
  // SLIT_SCAN
  float y = vUv.y;
  int idx = clamp(int(y * float(max(hist, 1))), 0, max(hist - 1, 0));
  fragColor = hist > 0 ? sampleHistory(idx, vUv) : cur;
}
"""

        // ---- datamosh ----
        private const val DATA_MOSH_FRAG = """#version 300 es
$COMMON
uniform sampler2D uCurrent;
uniform sampler2D uPrevious;
uniform float uIntensity;
uniform float uSeed;
uniform vec2 uTexel;
float hash(vec2 p){ return fract(sin(dot(p, vec2(127.1, 311.7)) + uSeed) * 43758.5453); }
void main(){
  vec4 cur = texture(uCurrent, vUv);
  vec4 prev = texture(uPrevious, vUv);
  // residual (motion vector proxy) drives smearing; keep P-frame smear
  vec2 motion = (cur.rg - prev.rg);
  float smear = clamp(uIntensity, 0.0, 1.0);
  vec2 uv = vUv - motion * smear * 0.5;
  vec4 smeared = texture(uPrevious, clamp(uv, 0.0, 1.0));
  // datamosh: retain previous P-frame data, blend current partially
  vec4 outColor = mix(smeared, cur, 1.0 - smear * 0.5);
  // residual artifact noise, scaled by alpha so it never exceeds the frame's coverage
  float n = hash(vUv * 100.0 + uSeed) * smear * 0.05 * outColor.a;
  outColor.rgb += vec3(n);
  outColor.rgb = clamp(outColor.rgb, 0.0, outColor.a);
  fragColor = outColor;
}
"""
    }
}
