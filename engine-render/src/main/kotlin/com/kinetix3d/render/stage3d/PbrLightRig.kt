/*
 * Kinetix3D Studio — engine-render
 * Phase 6B Filament PBR light rig: directional sun + ambient + image-based
 * lighting (IndirectLight) + Skybox, with adjustable IBL intensity and an
 * [AutoIblProbe]. Filament-backed; constructed lazily on the GL thread.
 */

package com.kinetix3d.render.stage3d

import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sqrt

/** Pure-Kotlin luminance probe used to auto-set IBL intensity. */
class AutoIblProbe {
    /**
     * Average linear luminance of [rgbSamples] (interleaved r,g,b in 0..1).
     * Returns a recommended IBL intensity multiplier in [0, [MAX_IBL]].
     */
    fun probeLuminance(rgbSamples: FloatArray): Float {
        if (rgbSamples.isEmpty()) return DEFAULT_IBL_INTENSITY
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 2 < rgbSamples.size) {
            val r = rgbSamples[i]
            val g = rgbSamples[i + 1]
            val b = rgbSamples[i + 2]
            if (!r.isFinite() || !g.isFinite() || !b.isFinite()) {
                i += 3
                continue
            }
            // Rec.709 luma on linear values.
            sum += 0.2126 * r.coerceIn(0f, 1f) + 0.7152 * g.coerceIn(0f, 1f) + 0.0722 * b.coerceIn(0f, 1f)
            count++
            i += 3
        }
        if (count == 0) return DEFAULT_IBL_INTENSITY
        val avg = (sum / count).toFloat().coerceAtLeast(1e-4f)
        // Brighter environments need less IBL boost; keep a sane band.
        return (1.0f / avg).coerceIn(MIN_IBL, MAX_IBL)
    }

    /** Fill [out] with a neutral 6-face gray cube sample for a flat environment. */
    fun neutralCubeSamples(
        level: Float = 0.5f,
        faces: Int = 6,
        out: FloatArray = FloatArray(faces * 3),
    ): FloatArray {
        val l = (if (level.isFinite()) level else 0.5f).coerceIn(0f, 1f)
        var i = 0
        while (i + 2 < out.size) {
            out[i] = l
            out[i + 1] = l
            out[i + 2] = l
            i += 3
        }
        return out
    }

    companion object {
        const val DEFAULT_IBL_INTENSITY: Float = 1.0f
        const val MIN_IBL: Float = 0.05f
        const val MAX_IBL: Float = 4.0f
    }
}

/** Builds + owns Filament lighting entities. */
class PbrLightRig(
    private val engine: Engine,
    private val scene: Scene,
) {
    private var sunEntity: Int = 0
    private var ambientEntity: Int = 0
    private var rimEntity: Int = 0
    private var indirectLight: IndirectLight? = null
    private var skybox: Skybox? = null
    private var studioCubemap: Texture? = null
    private val autoIblProbe = AutoIblProbe()

    private var lastKey: Float = Float.NaN
    private var lastFill: Float = Float.NaN
    private var lastRim: Float = Float.NaN

    /** IBL intensity multiplier; getter returns the raw multiplier. */
    var iblIntensity: Float = AutoIblProbe.DEFAULT_IBL_INTENSITY
        set(value) {
            field =
                if (value.isFinite()) {
                    value.coerceAtLeast(0f)
                } else {
                    AutoIblProbe.DEFAULT_IBL_INTENSITY
                }
            indirectLight?.intensity = field * IBL_LUX_SCALE
        }

    /** Build 3-point studio lights + IBL softbox cubemap + Skybox. */
    fun build(
        iblIntensity: Float = AutoIblProbe.DEFAULT_IBL_INTENSITY,
        sunDirectionX: Float = -0.5f,
        sunDirectionY: Float = -1.0f,
        sunDirectionZ: Float = -0.5f,
        sunIntensity: Float = 100_000f,
        ambientIntensity: Float = 30_000f,
        showSkybox: Boolean = false,
        skyboxColorR: Float = 0.05f,
        skyboxColorG: Float = 0.05f,
        skyboxColorB: Float = 0.06f,
    ) {
        // A second build() must not leak the previous entities/textures.
        if (sunEntity != 0 || indirectLight != null || skybox != null) release()
        this.iblIntensity = iblIntensity
        val (sunX, sunY, sunZ) = sanitizeSunDirection(sunDirectionX, sunDirectionY, sunDirectionZ)
        val entities = IntArray(3)
        EntityManager.get().create(entities)
        sunEntity = entities[0]
        ambientEntity = entities[1]
        rimEntity = entities[2]

        // Key light: warm 5500K, front-top-right.
        LightManager
            .Builder(LightManager.Type.SUN)
            .color(1.0f, 0.955f, 0.887f)
            .intensity(sunIntensity.coerceAtLeast(0f))
            .direction(sunX, sunY, sunZ)
            .castShadows(true)
            .build(engine, sunEntity)
        scene.addEntity(sunEntity)

        // Fill light: cool 6800K, front-left.
        LightManager
            .Builder(LightManager.Type.SUN)
            .color(0.918f, 0.965f, 1.0f)
            .intensity(ambientIntensity.coerceAtLeast(0f))
            .direction(0.6f, -0.7f, -0.4f)
            .castShadows(false)
            .build(engine, ambientEntity)
        scene.addEntity(ambientEntity)

        // Rim light: crisp 7200K, rear-top-left.
        LightManager
            .Builder(LightManager.Type.SUN)
            .color(0.90f, 0.95f, 1.0f)
            .intensity(65_000f)
            .direction(-0.4f, -0.8f, 0.6f)
            .castShadows(false)
            .build(engine, rimEntity)
        scene.addEntity(rimEntity)
        lastKey = 1f
        lastFill = ambientIntensity / 45_000f
        lastRim = 1f

        // Image-based lighting: procedural studio softbox cubemap + 3-band SH.
        studioCubemap = buildStudioCubemap()
        indirectLight =
            IndirectLight
                .Builder()
                .irradiance(3, STUDIO_SH_IRRADIANCE.copyOf())
                .apply { studioCubemap?.let { reflections(it) } }
                .intensity(this.iblIntensity * IBL_LUX_SCALE)
                .build(engine)
        scene.indirectLight = indirectLight

        if (showSkybox) {
            skybox =
                Skybox
                    .Builder()
                    .color(skyboxColorR, skyboxColorG, skyboxColorB, 1.0f)
                    .build(engine)
            scene.skybox = skybox
        }
    }

    /** Live 3-point + IBL update without reallocating entities (rebuilds components on change). */
    fun updateLighting(
        keyLight: Float,
        fillLight: Float,
        rimLight: Float,
        iblMultiplier: Float,
    ) {
        val key = keyLight.finiteOr(1f).coerceIn(0f, 4f)
        val fill = fillLight.finiteOr(1f).coerceIn(0f, 4f)
        val rim = rimLight.finiteOr(1f).coerceIn(0f, 4f)
        if (key != lastKey && sunEntity != 0) {
            LightManager
                .Builder(LightManager.Type.SUN)
                .color(1.0f, 0.955f, 0.887f)
                .intensity(110_000f * key)
                .direction(-0.5f, -1.0f, -0.5f)
                .castShadows(true)
                .build(engine, sunEntity)
            lastKey = key
        }
        if (fill != lastFill && ambientEntity != 0) {
            LightManager
                .Builder(LightManager.Type.SUN)
                .color(0.918f, 0.965f, 1.0f)
                .intensity(45_000f * fill)
                .direction(0.6f, -0.7f, -0.4f)
                .castShadows(false)
                .build(engine, ambientEntity)
            lastFill = fill
        }
        if (rim != lastRim && rimEntity != 0) {
            LightManager
                .Builder(LightManager.Type.SUN)
                .color(0.90f, 0.95f, 1.0f)
                .intensity(65_000f * rim)
                .direction(-0.4f, -0.8f, 0.6f)
                .castShadows(false)
                .build(engine, rimEntity)
            lastRim = rim
        }
        iblIntensity = iblMultiplier.finiteOr(1f).coerceIn(0f, 4f)
    }

    /** NaN/Inf-safe sun direction: non-finite or zero-length falls back to the studio key. */
    private fun sanitizeSunDirection(
        x: Float,
        y: Float,
        z: Float,
    ): Triple<Float, Float, Float> {
        val len = sqrt(x * x + y * y + z * z)
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !len.isFinite() || len < 1e-6f) {
            return Triple(-0.5f, -1.0f, -0.5f)
        }
        return Triple(x, y, z)
    }

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    private fun buildStudioCubemap(): Texture? =
        runCatching {
            val tex =
                Texture
                    .Builder()
                    .width(CUBEMAP_SIZE)
                    .height(CUBEMAP_SIZE)
                    .levels(CUBEMAP_LEVELS)
                    .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                    .format(Texture.InternalFormat.RGBA8)
                    .usage(Texture.Usage.DEFAULT)
                    .build(engine)
            for (level in 0 until CUBEMAP_LEVELS) {
                val size = maxOf(1, CUBEMAP_SIZE shr level)
                for (face in 0 until 6) {
                    // Endian-independent RGBA byte order (no Int packing / R-B swap).
                    val bytes = studioFaceRgbaBytes(face, size)
                    val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { position(0) }
                    val descriptor =
                        Texture.PixelBufferDescriptor(
                            buffer,
                            Texture.Format.RGBA,
                            Texture.Type.UBYTE,
                            size,
                            size,
                            0,
                        )
                    val (xOffset, yOffset, zOffset) = cubemapFaceOffset(face)
                    tex.setImage(engine, level, xOffset, yOffset, zOffset, size, size, 1, descriptor)
                }
            }
            tex
        }.getOrNull()

    /** Apply auto IBL intensity from environment samples. */
    fun applyAutoIbl(samples: FloatArray) {
        iblIntensity = autoIblProbe.probeLuminance(samples)
        indirectLight?.intensity = max(0f, iblIntensity) * IBL_LUX_SCALE
    }

    val probe: AutoIblProbe get() = autoIblProbe

    fun release() {
        if (sunEntity != 0) scene.remove(sunEntity)
        if (ambientEntity != 0) scene.remove(ambientEntity)
        if (rimEntity != 0) scene.remove(rimEntity)
        scene.indirectLight = null
        scene.skybox = null
        for (entity in intArrayOf(sunEntity, ambientEntity, rimEntity)) {
            if (entity != 0) {
                engine.destroy(entity)
                EntityManager.get().destroy(entity)
            }
        }
        indirectLight?.let { engine.destroy(it) }
        studioCubemap?.let { engine.destroy(it) }
        skybox?.let { engine.destroy(it) }
        indirectLight = null
        studioCubemap = null
        skybox = null
        sunEntity = 0
        ambientEntity = 0
        rimEntity = 0
        lastKey = Float.NaN
        lastFill = Float.NaN
        lastRim = Float.NaN
    }

    companion object {
        internal fun cubemapFaceOffset(face: Int): Triple<Int, Int, Int> = Triple(0, 0, face)

        /** Per-face studio tint: 0 +X, 1 -X, 2 +Y (overhead key), 3 -Y (dark floor), 4 +Z, 5 -Z. */
        internal fun studioFaceRgb(face: Int): Triple<Float, Float, Float> =
            when (face) {
                2 -> Triple(1.0f, 0.97f, 0.90f)
                3 -> Triple(0.08f, 0.07f, 0.06f)
                0 -> Triple(0.55f, 0.60f, 0.68f)
                1 -> Triple(0.85f, 0.90f, 1.0f)
                4 -> Triple(0.70f, 0.70f, 0.72f)
                else -> Triple(0.38f, 0.40f, 0.46f)
            }

        /**
         * RGBA8 bytes for one cubemap face in memory order [r, g, b, 0xFF].
         * Endian-independent (unlike packing 0xAARRGGBB into an IntArray).
         */
        internal fun studioFaceRgbaBytes(
            face: Int,
            size: Int,
        ): ByteArray {
            val n = size.coerceAtLeast(1)
            val (r, g, b) = studioFaceRgb(face)
            val out = ByteArray(n * n * 4)
            var idx = 0
            for (y in 0 until n) {
                for (x in 0 until n) {
                    // Cosine softbox falloff toward face edges (blurred by mip levels).
                    val u = (x + 0.5f) / n * 2f - 1f
                    val v = (y + 0.5f) / n * 2f - 1f
                    val falloff = 0.55f + 0.45f * maxOf(0f, 1f - ((u * u + v * v) / 2f).coerceAtMost(1f))
                    out[idx++] = ((r * falloff).coerceIn(0f, 1f) * 255f).toInt().toByte()
                    out[idx++] = ((g * falloff).coerceIn(0f, 1f) * 255f).toInt().toByte()
                    out[idx++] = ((b * falloff).coerceIn(0f, 1f) * 255f).toInt().toByte()
                    out[idx++] = 0xFF.toByte()
                }
            }
            return out
        }

        /** Lux scale applied to the unit IBL multiplier (matches build()). */
        const val IBL_LUX_SCALE: Float = 30_000f

        const val CUBEMAP_SIZE: Int = 64
        const val CUBEMAP_LEVELS: Int = 7

        /**
         * Studio SH irradiance (3 bands, 27 floats): warm overhead key lobe,
         * cool side fill, dark floor bounce. Coefficient order per Filament:
         * L0(1), L1(3: Y, Z, X), L2 Y0, Y1m, Y1p, Y2m, Y2p, Z2... stored as
         * the standard 27-float SH set used by IndirectLight.irradiance(3, ...).
         */
        val STUDIO_SH_IRRADIANCE: FloatArray =
            floatArrayOf(
                0.90f,
                0.86f,
                0.80f,
                0.55f,
                0.52f,
                0.47f,
                0.05f,
                0.05f,
                0.05f,
                0.12f,
                0.12f,
                0.12f,
                0.20f,
                0.19f,
                0.17f,
                0.02f,
                0.02f,
                0.02f,
                0.02f,
                0.02f,
                0.02f,
                0.10f,
                0.11f,
                0.13f,
                0.06f,
                0.06f,
                0.06f,
            )
    }
}
