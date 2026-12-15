/*
 * Kinetix3D Studio — engine-render
 * Phase 6B Filament glTF/GLB loader (gltfio). Lazy; original-source only.
 * [GlbValidator] UGC ceilings run on every path before assetLoader.createAsset:
 * 15 MB, 100k verts, 100k triangles, 2048px textures, 16 meshes/materials,
 * and external/traversal URI rejection.
 */

package com.kinetix3d.render.stage3d

import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.io.File
import java.nio.ByteBuffer

/** A loaded glTF/GLB model added to a scene. */
data class LoadedModel(
    val asset: FilamentAsset,
    val renderableEntities: IntArray,
    val boundingBoxCenter: FloatArray,
    val boundingBoxHalfExtent: FloatArray,
) {
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

class GltfModelLoader(
    private val engine: Engine,
    private val materialProvider: MaterialProvider = UbershaderProvider(engine),
    private val entityManager: EntityManager = EntityManager.get(),
) {
    private val assetLoader = AssetLoader(engine, materialProvider, entityManager)
    private val resourceLoader = ResourceLoader(engine)
    private val loaded = ArrayList<FilamentAsset>()
    private var released = false

    /** Load a validated GLB byte buffer. */
    fun loadGlb(
        bytes: ByteArray,
        maxTriangles: Long = GlbValidator.MAX_TRIANGLES,
    ): LoadedModel? {
        val validation = GlbValidator.validate(bytes)
        if (!validation.ok || validation.triangleCount > maxTriangles) return null
        val buffer =
            ByteBuffer.allocateDirect(bytes.size).order(java.nio.ByteOrder.nativeOrder()).put(bytes).apply {
                position(0)
            }
        return createAsset(buffer)
    }

    /** Load + validate a GLB file from disk (original source, not proxy). */
    fun loadGlbFile(
        file: File,
        maxTriangles: Long = GlbValidator.MAX_TRIANGLES,
    ): LoadedModel? {
        if (!file.isFile) return null
        // Reject oversized files before reading them into memory.
        if (file.length() > GlbValidator.MAX_BYTES) return null
        val bytes =
            try {
                file.readBytes()
            } catch (_: java.io.IOException) {
                return null
            }
        return loadGlb(bytes, maxTriangles = maxTriangles)
    }

    /** Load a glTF JSON (self-contained; external URIs are rejected by [GlbValidator]). */
    fun loadGltf(
        jsonBytes: ByteArray,
        maxTriangles: Long = GlbValidator.MAX_TRIANGLES,
    ): LoadedModel? {
        val validation = GlbValidator.validateJson(jsonBytes)
        if (!validation.ok || validation.triangleCount > maxTriangles) return null
        val buffer =
            ByteBuffer
                .allocateDirect(
                    jsonBytes.size,
                ).order(java.nio.ByteOrder.nativeOrder())
                .put(jsonBytes)
                .apply {
                    position(0)
                }
        return createAsset(buffer)
    }

    /** Add external buffer/image resource data keyed by URI. */
    fun addResourceData(
        uri: String,
        data: ByteBuffer,
    ) {
        resourceLoader.addResourceData(uri, data)
    }

    private fun createAsset(buffer: ByteBuffer): LoadedModel? {
        val asset = assetLoader.createAsset(buffer) ?: return null
        try {
            resourceLoader.loadResources(asset)
        } catch (t: Throwable) {
            runCatching { assetLoader.destroyAsset(asset) }
            throw t
        }
        asset.releaseSourceData()
        loaded.add(asset)
        val box = asset.boundingBox
        val center = box.center
        val half = box.halfExtent
        return LoadedModel(
            asset = asset,
            renderableEntities = asset.renderableEntities,
            boundingBoxCenter = floatArrayOf(center[0], center[1], center[2]),
            boundingBoxHalfExtent = floatArrayOf(half[0], half[1], half[2]),
        )
    }

    /** Add a loaded model's renderables to [scene]. */
    fun addToScene(
        model: LoadedModel,
        scene: Scene,
    ) {
        scene.addEntities(model.renderableEntities)
        scene.addEntity(model.asset.root)
    }

    /** Destroy one loaded model (removes from [loaded], destroys the FilamentAsset). */
    fun destroyModel(model: LoadedModel) {
        loaded.remove(model.asset)
        runCatching { assetLoader.destroyAsset(model.asset) }
    }

    fun removeFromScene(
        model: LoadedModel,
        scene: Scene,
    ) {
        scene.removeEntities(model.renderableEntities)
        scene.remove(model.asset.root)
    }

    fun release() {
        if (released) return
        released = true
        loaded.forEach { runCatching { assetLoader.destroyAsset(it) } }
        loaded.clear()
        runCatching { resourceLoader.destroy() }
        runCatching { assetLoader.destroy() }
        runCatching { materialProvider.destroy() }
    }
}
