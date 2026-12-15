package com.kinetix3d.studio

import com.kinetix3d.media.AllIntraProxyWorker
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.platform.api.ThermalAndMemoryApiManager
import com.kinetix3d.platform.api.ThermalStatus
import com.kinetix3d.platform.api.TrimReason
import com.kinetix3d.render.KinetixRenderView
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ProxyPreemptionController(
    private val thermalApiProvider: () -> ThermalAndMemoryApiManager,
) {
    private val renderViews = CopyOnWriteArrayList<WeakReference<KinetixRenderView>>()
    private val workers = CopyOnWriteArraySet<AllIntraProxyWorker>()
    private val throttled = AtomicBoolean(false)
    private val exportActive = ExportPreemptionCounter()

    @Volatile private var quirks: GpuCodecQuirks = GpuCodecQuirks()

    /** Applies live GPU/codec quirks; a disabled proxy worker is cancelled immediately. */
    fun setQuirks(quirks: GpuCodecQuirks) {
        this.quirks = quirks
        if (quirks.disableProxyWorker) {
            workers.forEach { it.cancel() }
        }
    }

    fun registerRenderView(view: KinetixRenderView) {
        // Drop dead references and the same view registered twice; only one live ref per view.
        renderViews.removeAll { ref -> ref.get() == null || ref.get() === view }
        renderViews.add(WeakReference(view))
    }

    fun unregisterRenderView(view: KinetixRenderView) {
        renderViews.removeAll { ref -> ref.get() == null || ref.get() === view }
    }

    fun registerProxyWorker(worker: AllIntraProxyWorker) {
        workers.add(worker)
    }

    fun unregisterProxyWorker(worker: AllIntraProxyWorker) {
        workers.remove(worker)
    }

    fun onTrimReason(reason: TrimReason) {
        when (reason) {
            TrimReason.THERMAL -> {
                throttled.set(true)
                workers.forEach { it.cancel() }
            }

            TrimReason.LOW_MEMORY -> {
                throttled.set(true)
                workers.forEach { it.cancel() }
                // flush Onion Skinning snapshots + unused FBOs on every live render view
                for (ref in renderViews) {
                    ref.get()?.trimMemory()
                }
            }

            TrimReason.UI_HIDDEN,
            TrimReason.BACKGROUND,
            TrimReason.FOREGROUND,
            TrimReason.UNKNOWN,
            -> {
                Unit
            }
        }
    }

    fun canStartProxy(): Boolean {
        if (quirks.disableProxyWorker || exportActive.isActive()) return false
        return when (thermalApiProvider().currentThermalStatus()) {
            ThermalStatus.NONE, ThermalStatus.LIGHT, ThermalStatus.UNKNOWN -> {
                throttled.set(false)
                true
            }

            else -> {
                throttled.set(true)
                false
            }
        }
    }

    fun isThermalOrMemoryThrottled(): Boolean = throttled.get()

    fun onForegroundResumed() {
        when (thermalApiProvider().currentThermalStatus()) {
            ThermalStatus.NONE, ThermalStatus.LIGHT, ThermalStatus.UNKNOWN -> throttled.set(false)
            else -> throttled.set(true)
        }
    }

    suspend fun beginExportPreemption(timeoutMs: Long = 1_500L) {
        exportActive.acquire()
        workers.forEach { it.cancel() }
        withTimeoutOrNull(timeoutMs) {
            workers.forEach { it.await() }
        }
        for (ref in renderViews) {
            val view = ref.get() ?: continue
            view.pauseForExport(timeoutMs)
        }
    }

    fun endExportPreemption() {
        // Only the last overlapping export resumes the paused render views.
        if (exportActive.release() != 0) return
        for (ref in renderViews) {
            val view = ref.get() ?: continue
            view.resumeAfterExport()
        }
    }
}

/**
 * Ref-counted export preemption: overlapping begin/end pairs keep the state
 * active until the last export releases, so an early finish can never
 * un-pause render views still needed by a concurrent export.
 */
internal class ExportPreemptionCounter {
    private val count = AtomicInteger(0)

    fun acquire(): Int = count.incrementAndGet()

    fun release(): Int = count.updateAndGet { (it - 1).coerceAtLeast(0) }

    fun isActive(): Boolean = count.get() > 0
}
