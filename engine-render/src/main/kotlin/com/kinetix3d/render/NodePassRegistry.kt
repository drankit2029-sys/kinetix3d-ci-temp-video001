/*
 * Kinetix3D Studio — engine-render
 * Phase 7A DAG node-pass dispatch table. The executor builds one immutable
 * schemaId -> [NodePassHandler] map in its init and reuses a single
 * [NodePassContext] for every tile/pass (zero per-frame/per-pass allocations).
 */

package com.kinetix3d.render

import com.kinetix3d.evaluator.DagExpressionContext
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.plan.RenderPassPlan
import com.kinetix3d.render.plan.RenderPlan
import com.kinetix3d.render.plan.TilePlan

/** One schema-specific pass executor. Returns false to abort the frame. */
fun interface NodePassHandler {
    fun execute(ctx: NodePassContext): Boolean
}

/**
 * Canonical schema IDs covered by the DAG executor dispatch table. The executor
 * registers a handler for every entry; the JVM test asserts full coverage.
 */
object NodePassSchemaIds {
    const val GROUP_INPUT: String = NodeSchemaIds.GROUP_INPUT
    const val GROUP_OUTPUT: String = NodeSchemaIds.GROUP_OUTPUT
    const val COLOR_SUITE = "kinetix.color-suite"
    const val TILES = "kinetix.tiles"
    const val BLUR = "kinetix.blur"
    const val GLOW = "kinetix.glow"
    const val WARP = "kinetix.warp"
    const val GLITCH = "kinetix.glitch"
    const val VECTORIFY = "kinetix.vectorify"
    const val KEYER = "kinetix.keyer"
    const val OSCILLATE = "kinetix.oscillate"
    const val OPTICS = "kinetix.optics"
    const val LAYER_STYLE = "kinetix.layer-style"
    const val CORNER_PIN = "kinetix.corner-pin"
    const val COPY_BACKGROUND = "kinetix.copy-background"
    const val TIME_FX = "kinetix.time-fx"
    const val PARTICLES2D = "kinetix.particles2d"
    const val TEXT2D = "kinetix.text2d"
    const val STAGE3D = "kinetix.stage3d"
    const val PARTICLES3D = "kinetix.particles3d"
    const val GLSL_SANDBOX = "kinetix.glsl-sandbox"
    const val COMPOSITE = "kinetix.composite"
    const val POLYGON = "kinetix.polygon"
    const val FOLLOW_PATH = "kinetix.follow-path"

    /** All 24 dispatched schema IDs. */
    val ALL: Set<String> =
        linkedSetOf(
            GROUP_INPUT,
            GROUP_OUTPUT,
            COLOR_SUITE,
            TILES,
            BLUR,
            GLOW,
            WARP,
            GLITCH,
            VECTORIFY,
            KEYER,
            OSCILLATE,
            OPTICS,
            LAYER_STYLE,
            CORNER_PIN,
            COPY_BACKGROUND,
            TIME_FX,
            PARTICLES2D,
            TEXT2D,
            STAGE3D,
            PARTICLES3D,
            GLSL_SANDBOX,
            COMPOSITE,
            POLYGON,
            FOLLOW_PATH,
        )
}

/**
 * Single reusable mutable context allocated once per [DagRenderExecutor].
 * Fields are overwritten per tile/pass; nothing here allocates in the hot loop.
 */
class NodePassContext {
    lateinit var plan: RenderPlan
    lateinit var graph: NodeGraph
    lateinit var pass: RenderPassPlan
    lateinit var tile: TilePlan
    var roiWidth: Int = 0
    var roiHeight: Int = 0
    var offsetX: Float = 0f
    var offsetY: Float = 0f
    var scaleX: Float = 0f
    var scaleY: Float = 0f
    var viewportWidth: Int = 0
    var viewportHeight: Int = 0
    var windowWidth: Int = 0
    var windowHeight: Int = 0
    var ptsUs: Long = 0L
    var overlayPtsUs: Long = 0L
    var targetFboId: Int = 0
    var underlyingCompositeTextureId: Int = 0
    var polygons: Map<String, PolygonShape> = emptyMap()
    var overrides: TransientOverrideMap = TransientOverrideMap.EMPTY
    var audioBass: Float = 0f
    var audioMid: Float = 0f
    var audioHigh: Float = 0f
    var audioRms: Float = 0f

    /** Registry used for schema-aware parameter defaults; overridden by the executor. */
    var pluginRegistry: KinetixPluginRegistry = KinetixPluginRegistry.default

    /** Single reusable expression context; audio bands are synced in [param]/[paramY]. */
    val expressionContext: DagExpressionContext = DagExpressionContext()
    var clipTransform: TransformBlock = TransformBlock()
    var activeClipId: String = ""
    var clipLocalPtsUs: Long = 0L
    var overlayClipTransform: TransformBlock = TransformBlock()
    var overlayClipId: String = ""
    var overlayClipLocalPtsUs: Long = 0L
    lateinit var profile: DeviceCapabilityProfile
    var export: Boolean = false
    var currentTexture: Int = 0
    var currentFramebuffer: Int = 0
    var currentHandle: ReferenceCountedFboPool.Handle? = null

    /** True when the handler intentionally skipped this pass (failed kernel). */
    var skipped: Boolean = false

    /** Resolve a node parameter at the current playhead/overrides. */
    fun param(
        nodeId: String,
        key: String,
        default: Float,
    ): Float {
        syncExpressionAudioBands()
        return DagParamResolver.resolve(
            graph,
            nodeId,
            key,
            default,
            clipLocalPtsUs,
            overrides,
            expressionContext,
            registry = pluginRegistry,
            clampToSchema = true,
        )
    }

    /** Resolve the Y component of a vec2 node parameter. */
    fun paramY(
        nodeId: String,
        key: String,
        default: Float,
    ): Float {
        syncExpressionAudioBands()
        return DagParamResolver.resolveY(
            graph,
            nodeId,
            key,
            default,
            clipLocalPtsUs,
            overrides,
            expressionContext,
            registry = pluginRegistry,
            clampToSchema = true,
        )
    }

    /** Copies the current audio bands into the reusable [expressionContext]. */
    private fun syncExpressionAudioBands() {
        expressionContext.update(
            timeSeconds = clipLocalPtsUs / 1_000_000f,
            baseValue = expressionContext.baseValue,
            audioBass = audioBass,
            audioMid = audioMid,
            audioHigh = audioHigh,
            audioRms = audioRms,
        )
    }
}

/** Immutable schema dispatch table; unknown schema IDs are no-ops. */
class NodePassRegistry(
    handlers: Map<String, NodePassHandler>,
) {
    private val dispatch: Map<String, NodePassHandler> = LinkedHashMap(handlers)

    /** Every registered schema ID. */
    val schemaIds: Set<String> get() = dispatch.keys

    /** Returns a new immutable [NodePassRegistry] combining existing handlers with [extra]. */
    fun withHandlers(extra: Map<String, NodePassHandler>): NodePassRegistry =
        if (extra.isEmpty()) this else NodePassRegistry(dispatch + extra)

    fun handlerFor(schemaId: String): NodePassHandler? = dispatch[schemaId]

    /** Runs the handler for [NodePassContext.pass]; unknown schemas are no-ops (true). */
    fun execute(ctx: NodePassContext): Boolean {
        val handler = dispatch[ctx.pass.schemaId] ?: return true
        return handler.execute(ctx)
    }
}

/**
 * Runs [runTile] for every tile with a per-tile `try/finally` that always releases
 * [NodePassContext.currentHandle] exactly once (early `false` or exception included).
 * The caller owns the outer compareKeep `try/finally`.
 */
inline fun runTilesGuarded(
    tiles: List<TilePlan>,
    ctx: NodePassContext,
    releaseHandle: (ReferenceCountedFboPool.Handle) -> Unit,
    runTile: (TilePlan) -> Boolean,
): Boolean {
    for (tile in tiles) {
        try {
            ctx.tile = tile
            if (!runTile(tile)) return false
        } finally {
            ctx.currentHandle?.let { handle ->
                releaseHandle(handle)
                ctx.currentHandle = null
            }
        }
    }
    return true
}
