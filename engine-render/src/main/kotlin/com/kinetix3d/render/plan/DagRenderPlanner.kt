/*
 * Kinetix3D Studio — engine-render
 * Pure-Kotlin DAG/DoD planner. It never touches EGL/GLES: the GL executor and
 * test kernels consume this plan on the RenderThread.
 */

package com.kinetix3d.render.plan

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.TilingCapability
import com.kinetix3d.model.TopoSortResult
import kotlin.math.max
import kotlin.math.roundToInt

class DagRenderPlanner(
    private val registry: KinetixPluginRegistry = KinetixPluginRegistry.default,
) {
    @Suppress("UNUSED_PARAMETER")
    constructor(catalog: KinetixOperatorCatalog) : this(KinetixPluginRegistry.default)

    companion object {
        /** Minimum internal render scale. */
        const val MIN_INTERNAL_SCALE: Float = 0.05f

        /** Spatial apron params considered for multi-param apron resolution. */
        val SPATIAL_APRON_KEYS: List<String> =
            listOf(
                "radius",
                "blurRadius",
                "width",
                "softness",
                "length",
                "amplitude",
                "smoothRadius",
                "dotScale",
                "edgeThreshold",
            )
    }

    fun plan(
        graph: NodeGraph,
        comp: CompSettings,
        previewScale: Float,
        profile: DeviceCapabilityProfile,
        export: Boolean = false,
    ): RenderPlan {
        require(previewScale.isFinite() && previewScale > 0f) {
            "previewScale must be finite and positive: $previewScale"
        }
        val budget = FboBudget.forProfile(profile)
        val width = if (export) comp.width else max(1, (comp.width * previewScale).roundToInt())
        val height = if (export) comp.height else max(1, (comp.height * previewScale).roundToInt())
        val viewport = DoDRect.full(width, height)
        val sort = graph.topoSort()
        if (sort !is TopoSortResult.Success) {
            val message =
                when (sort) {
                    is TopoSortResult.Cycle -> sort.message
                    is TopoSortResult.InvalidGraph -> sort.message
                    is TopoSortResult.Success -> error("unreachable")
                }
            throw RenderPlanException(message)
        }

        val outputDoDByNode = mutableMapOf<String, DoDRect>()
        val passes = ArrayList<RenderPassPlan>(sort.order.size)
        for (nodeId in sort.order) {
            val node = graph.nodes[nodeId] ?: throw RenderPlanException("Node '$nodeId' is missing")
            val schema = registry.requireById(node.schemaId)
            val tiling = schema.tilingFor(node.modeId)
            val upstream =
                node.inputs.values
                    .filterIsInstance<NodeInput.FromNode>()
                    .mapNotNull { outputDoDByNode[it.nodeId] }
            val upstreamDoD = upstream.reduceOrNull { a, b -> a.union(b) } ?: viewport
            val (outDoD, requiredRoI, barrier) =
                when (tiling) {
                    TilingCapability.PointExact -> {
                        Triple(upstreamDoD, upstreamDoD, false)
                    }

                    is TilingCapability.LocalNeighborhood -> {
                        // Phase 5B: resolve multi-param spatial apron (not just "radius"),
                        // ignoring negative/non-finite authored values (BUG-05).
                        val paramRadius =
                            SPATIAL_APRON_KEYS
                                .mapNotNull { key ->
                                    node.params[key]?.value?.takeIf { it.isFinite() && it >= 0f }?.let {
                                        minOf(it, tiling.radius)
                                    }
                                }.maxOrNull()
                        val actualRadius = (paramRadius ?: tiling.radius).takeIf { it.isFinite() && it >= 0f } ?: 0f
                        val radiusPx = actualRadius * height
                        val expanded = upstreamDoD.expand(radiusPx)
                        Triple(expanded, expanded, false)
                    }

                    TilingCapability.CoordinateRemap -> {
                        Triple(upstreamDoD, upstreamDoD, true)
                    }

                    TilingCapability.GlobalSpatialBarrier -> {
                        Triple(upstreamDoD, upstreamDoD, true)
                    }
                }
            outputDoDByNode[nodeId] = outDoD
            passes +=
                RenderPassPlan(
                    nodeId = nodeId,
                    schemaId = node.schemaId,
                    modeId = node.modeId,
                    tiling = tiling,
                    outputDoD = outDoD,
                    requiredRoI = requiredRoI,
                    isBarrier = barrier || (node.schemaId == "kinetix.copy-background" && node.modeId == "loupe"),
                    usesUnderlyingComposite = schema.readsUnderlyingComposite,
                )
        }

        val finalPass =
            passes.lastOrNull { it.nodeId == graph.outputNodeId }
                ?: passes.lastOrNull()
                ?: throw RenderPlanException("Graph '${graph.outputNodeId}' has no executable nodes")
        val apronPx =
            max(
                0,
                ((finalPass.requiredRoI.width - viewport.width) / 2f).roundToInt(),
            )
        // Phase 5B mip-chain footprints: kawase / optical_mip passes need extra mip pyramid memory.
        val hasMipPyramid = passes.any { isMipPyramidPass(it) }
        // barrier promotion: spatial barriers, global remaps, apron overflow, or mip-chain passes
        val barrier =
            passes.any { it.isBarrier } ||
                passes.any { isGlobalRemapModePass(it) } ||
                apronPx > budget.maxApronPx(export) ||
                hasMipPyramid

        // ---- Phase 5B VRAM-safe internalScale ----
        val budgetBytes = budget.budgetBytes(export)
        val safeSinglePass = budget.safeSinglePassBytes(export)
        val fullFrameBytes = width.toLong() * height.toLong() * budget.format.bytesPerPixel
        // mip-pyramid passes need ~1/3 headroom: budgetBytes(export)/3
        val vramLimit = if (hasMipPyramid) (budgetBytes / 3L) else safeSinglePass
        val internalScale =
            if (fullFrameBytes <= vramLimit || fullFrameBytes <= 0L) {
                1f
            } else {
                kotlin.math
                    .sqrt(vramLimit.toDouble() / fullFrameBytes.toDouble())
                    .toFloat()
                    .coerceIn(MIN_INTERNAL_SCALE, 1f)
            }

        val tiles =
            if (internalScale < 1f) {
                // rebuild tiles against DoDRect.full(scaledW, scaledH); NEVER Viewport(...)
                val scaledW = max(1, (width * internalScale).roundToInt())
                val scaledH = max(1, (height * internalScale).roundToInt())
                val scaledViewport = DoDRect.full(scaledW, scaledH)
                val scaledFinalDoD =
                    DoDRect(
                        left = finalPass.requiredRoI.left * internalScale,
                        top = finalPass.requiredRoI.top * internalScale,
                        right = finalPass.requiredRoI.right * internalScale,
                        bottom = finalPass.requiredRoI.bottom * internalScale,
                    )
                planTiles(
                    scaledViewport,
                    scaledFinalDoD,
                    barrier,
                    (apronPx * internalScale).roundToInt(),
                    budget,
                    export,
                )
            } else {
                planTiles(viewport, finalPass.requiredRoI, barrier, apronPx, budget, export)
            }

        val reducedResolution =
            internalScale < 1f ||
                tiles.any { tile ->
                    tile.requiredRoI.width * tile.requiredRoI.height * budget.format.bytesPerPixel > budgetBytes
                }
        return RenderPlan(
            order = sort.order,
            passes = passes,
            outputDoD = finalPass.outputDoD,
            tiles = tiles,
            format = budget.format,
            budgetBytes = budgetBytes,
            safeSinglePassBytes = safeSinglePass,
            maxApronPx = budget.maxApronPx(export),
            reducedResolution = reducedResolution,
            internalScale = internalScale,
        )
    }

    /** kawase mip pyramid or any kinetix.glow mode (all 6 modes use the 6-level Kawase pyramid). */
    internal fun isMipPyramidPass(pass: RenderPassPlan): Boolean {
        val kawase = pass.schemaId == "kinetix.blur" && (pass.modeId ?: "gaussian") == "kawase"
        val glow = pass.schemaId == "kinetix.glow"
        return kawase || glow
    }

    /** Global UV-remapping mode passes that must run as a single full-frame barrier (matching CoordinateRemap). */
    internal fun isGlobalRemapModePass(pass: RenderPassPlan): Boolean =
        pass.schemaId == "kinetix.copy-background" && pass.modeId == "loupe"

    private fun planTiles(
        viewport: DoDRect,
        finalDoD: DoDRect,
        barrier: Boolean,
        apronPx: Int,
        budget: FboBudget,
        export: Boolean,
    ): List<TilePlan> {
        if (barrier) {
            return listOf(TilePlan(output = viewport, requiredRoI = finalDoD, apronPx = apronPx))
        }
        val outputBytes = viewport.width * viewport.height * budget.format.bytesPerPixel
        if (outputBytes <= budget.safeSinglePassBytes(export)) {
            val roi = viewport.expand(apronPx.toFloat()).intersect(finalDoD) ?: viewport
            return listOf(TilePlan(output = viewport, requiredRoI = roi, apronPx = apronPx))
        }
        val tiles = mutableListOf<TilePlan>()
        var y = viewport.top
        while (y < viewport.bottom) {
            var x = viewport.left
            while (x < viewport.right) {
                val tile =
                    DoDRect(
                        left = x,
                        top = y,
                        right = minOf(x + budget.tileSize, viewport.right),
                        bottom = minOf(y + budget.tileSize, viewport.bottom),
                    )
                val roi = tile.expand(apronPx.toFloat()).intersect(finalDoD) ?: tile
                tiles += TilePlan(output = tile, requiredRoI = roi, apronPx = apronPx)
                x += budget.tileSize
            }
            y += budget.tileSize
        }
        return tiles
    }
}
