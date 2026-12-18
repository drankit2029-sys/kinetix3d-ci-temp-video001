/*
 * Kinetix3D Studio — :app composition root.
 * Application.onCreate resolves the device profile (cached, else conservative
 * Tier-2), wires PlatformApiProvider, then runs the first-boot benchmark and the
 * DirtyRenderLock crash-guard inspection off the main thread. UI modules observe
 * the StateFlows; engine modules consume the PlatformApi façade.
 */

package com.kinetix3d.studio

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.StrictMode
import android.util.Log
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.GpuCodecQuirksRegistry
import com.kinetix3d.platform.HardwareCapabilityProfiler
import com.kinetix3d.platform.PlatformApiProvider
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.platform.ops.DiagnosticRingBuffer
import com.kinetix3d.platform.ops.RemoteConfigStore
import com.kinetix3d.render.DagRenderExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class KinetixApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var platformApiOrNull: PlatformApi? = null

    val decoderPool: DecoderPool =
        DecoderPool(
            capacity = DeviceCapabilityProfile.tier2Default(approximate = true).maxHwDecoders.coerceAtLeast(1),
            reserved = 0,
        )

    val proxyPreemptionController: ProxyPreemptionController =
        ProxyPreemptionController { platformApi.thermalAndMemory }

    /** Process-scoped offscreen export GL session reused across GIF/sequence exports. */
    val offscreenReaderCache: OffscreenReaderCache = OffscreenReaderCache()

    @Volatile
    private var trimRegistration: AutoCloseable? = null

    /**
     * The single OS façade consumed by engine modules. Constructed during
     * [onCreate] around the cached profile, then rebuilt off the main thread when
     * the first-boot benchmark finishes with a different profile.
     */
    val platformApi: PlatformApi
        get() = checkNotNull(platformApiOrNull) { "PlatformApiProvider has not been initialized" }

    private val mutableDeviceProfile =
        MutableStateFlow(DeviceCapabilityProfile.tier2Default(approximate = true))

    /** Live hardware profile; starts conservative and is replaced by the probe result. */
    val deviceProfile: StateFlow<DeviceCapabilityProfile> = mutableDeviceProfile.asStateFlow()

    private val mutableRenderGuard = MutableStateFlow<DirtyRenderLock.Inspection?>(null)

    /**
     * Crash-guard inspection; `null` until the asynchronous startup check
     * completes. [DirtyRenderLock.Inspection.requiresRecovery] arms Safe Recovery
     * Mode for the next render pass.
     */
    val renderGuard: StateFlow<DirtyRenderLock.Inspection?> = mutableRenderGuard.asStateFlow()

    /** Signed kill-switch store backed by the no-backup directory (set in onCreate). */
    lateinit var remoteConfigStore: RemoteConfigStore
        private set

    /** Bounded operational event log consumed by the diagnostics report (set in onCreate). */
    lateinit var diagnosticRingBuffer: DiagnosticRingBuffer
        private set

    /** Live resolved quirks: built-in GPU/SoC rules merged with the signed kill switch. */
    lateinit var quirks: StateFlow<GpuCodecQuirks>
        private set

    private lateinit var mutablePlatformApiFlow: MutableStateFlow<PlatformApi>

    lateinit var platformApiFlow: StateFlow<PlatformApi>
        private set

    override fun onCreate() {
        super.onCreate()
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .penaltyLog()
                    .build(),
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy
                    .Builder()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .penaltyLog()
                    .build(),
            )
        }
        // Context-dependent state is created here: Application property
        // initializers run before attachBaseContext.
        remoteConfigStore =
            RemoteConfigStore(File(File(applicationInfo.dataDir, "no_backup"), "remote_config.json"))
        diagnosticRingBuffer = DiagnosticRingBuffer()
        quirks =
            combine(deviceProfile, remoteConfigStore.config) { profile, killSwitch ->
                GpuCodecQuirksRegistry.resolve(
                    glRenderer = profile.glRenderer,
                    socModel = currentSocModel(),
                    deviceModel = Build.MODEL,
                    killSwitch = killSwitch,
                    sdkInt = Build.VERSION.SDK_INT,
                )
            }.stateIn(appScope, SharingStarted.Eagerly, GpuCodecQuirks())
        val profiler = HardwareCapabilityProfiler(this)
        val initialProfile = DeviceCapabilityProfile.tier2Default(approximate = true)
        mutableDeviceProfile.value = initialProfile
        decoderPool.updateCapacity(initialProfile.maxHwDecoders.coerceAtLeast(1))
        val initialApi = PlatformApiProvider.create(this, initialProfile)
        platformApiOrNull = initialApi
        mutablePlatformApiFlow = MutableStateFlow(initialApi)
        platformApiFlow = mutablePlatformApiFlow.asStateFlow()
        attachThermalListener(initialApi)

        appScope.launch {
            inspectRenderGuard()
            val cachedProfile = withContext(Dispatchers.IO) { profiler.loadCachedProfile() }
            if (cachedProfile != null && cachedProfile != mutableDeviceProfile.value) {
                applyResolvedProfile(cachedProfile)
            }
            if (cachedProfile == null || cachedProfile.approximate) {
                val probedProfile = profiler.runFirstBootBenchmark()
                if (probedProfile != mutableDeviceProfile.value) {
                    applyResolvedProfile(probedProfile)
                }
            }
        }
        appScope.launch {
            // Cached signed config: fail-open to DEFAULT on missing/corrupt/expired.
            withContext(Dispatchers.IO) {
                remoteConfigStore.loadCached(System.currentTimeMillis() / 1000)
            }
        }
        appScope.launch {
            quirks.collect { reconcileDecoderCapacity() }
        }
    }

    private fun currentSocModel(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE

    @Synchronized
    private fun applyResolvedProfile(profile: DeviceCapabilityProfile) {
        mutableDeviceProfile.value = profile
        reconcileDecoderCapacity()
        val newApi = PlatformApiProvider.create(this, profile)
        platformApiOrNull = newApi
        attachThermalListener(newApi)
        mutablePlatformApiFlow.value = newApi
    }

    /**
     * Single serialized capacity reconciliation: the kill-switch override wins
     * while present and clears back to the live profile once it becomes null.
     */
    @Synchronized
    private fun reconcileDecoderCapacity() {
        val capacity =
            (quirks.value.maxHwDecodersOverride ?: mutableDeviceProfile.value.maxHwDecoders).coerceAtLeast(1)
        decoderPool.updateCapacity(capacity)
    }

    @Synchronized
    private fun attachThermalListener(api: PlatformApi) {
        trimRegistration?.close()
        trimRegistration =
            api.thermalAndMemory.registerTrimCallback { reason ->
                proxyPreemptionController.onTrimReason(reason)
            }
    }

    @Synchronized
    private fun detachThermalListener() {
        trimRegistration?.close()
        trimRegistration = null
    }

    private suspend fun inspectRenderGuard() {
        val inspection =
            withContext(Dispatchers.IO) {
                try {
                    val directory = File(filesDir, DirtyRenderLock.DIRECTORY_NAME)
                    DirtyRenderLock(directory).use { lock -> lock.inspect() }
                } catch (throwable: Throwable) {
                    // An unreadable guard must never trigger Safe Recovery Mode;
                    // CORRUPT is the "ignore the record" branch of the contract.
                    Log.w(TAG, "DirtyRenderLock inspection failed", throwable)
                    DirtyRenderLock.Inspection(DirtyRenderLock.State.CORRUPT)
                }
            }
        if (inspection.requiresRecovery) {
            Log.w(
                TAG,
                "Safe Recovery armed: interrupted frame generation=${inspection.generation} " +
                    "nodeIdHash=${inspection.nodeIdHash}",
            )
        }
        mutableRenderGuard.value = inspection
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shouldTrimOnMemoryLevel(level)) {
            offscreenReaderCache.closeAsync()
            DagRenderExecutor.requestTrimAll()
        }
    }

    override fun onTerminate() {
        detachThermalListener()
        offscreenReaderCache.shutdown()
        decoderPool.close()
        appScope.cancel()
        super.onTerminate()
    }

    internal companion object {
        const val TAG = "KinetixApplication"

        internal fun shouldTrimOnMemoryLevel(level: Int): Boolean = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
    }
}
