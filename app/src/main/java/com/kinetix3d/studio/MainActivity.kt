/*
 * Kinetix3D Studio — thin application shell.
 * All engine/UI work lives in the library modules; this class only boots the
 * studio surface hosted by :ui-studio and forwards the Application-owned live
 * device profile / crash-guard state.
 */

package com.kinetix3d.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ProjectState
import com.kinetix3d.platform.ops.DiagnosticReportBuilder
import com.kinetix3d.platform.project.ArchiveStreamSource
import com.kinetix3d.platform.project.FileArchiveStreamSource
import com.kinetix3d.platform.project.ImportArchiveResult
import com.kinetix3d.platform.project.PortableProjectArchive
import com.kinetix3d.platform.project.ProjectCatalog
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.platform.project.UriArchiveStreamSource
import com.kinetix3d.platform.wal.AndroidWalJournal
import com.kinetix3d.ui.DebugAutomationConfig
import com.kinetix3d.ui.ExportRequest
import com.kinetix3d.ui.KinetixStudioApp
import com.kinetix3d.ui.PermissionFlowController
import com.kinetix3d.ui.PermissionGuideState
import com.kinetix3d.ui.PermissionKind
import com.kinetix3d.ui.PermissionSnapshot
import com.kinetix3d.ui.demoMediaPath
import com.kinetix3d.ui.emptyProjectState
import com.kinetix3d.ui.setTestFixtureAutoloadAllowed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MainActivity : ComponentActivity() {
    private val debugAutomationState = MutableStateFlow<DebugAutomationConfig?>(null)

    private val _pendingDeepLinkUri = MutableStateFlow<String?>(null)
    val pendingDeepLinkUri: StateFlow<String?> = _pendingDeepLinkUri

    fun consumePendingDeepLink() {
        _pendingDeepLinkUri.value = null
    }

    private fun captureDeepLink(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val isFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        val sanitized = DeepLinkUriSanitizer.sanitize(intent.dataString, isFromHistory) ?: return
        _pendingDeepLinkUri.value = sanitized
    }

    private val isDebuggable: Boolean
        get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onResume() {
        super.onResume()
        (application as KinetixApplication).proxyPreemptionController.onForegroundResumed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
        if (isDebuggable) {
            // TASK-008E P0-1: reset on every intent so a stale true never leaks
            // across warm relaunches into a clean-start launch.
            setTestFixtureAutoloadAllowed(intent.getBooleanExtra("kinetix_autoload_test_fixture", false))
            debugAutomationState.value = parseDebugAutomation(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) captureDeepLink(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // FIX-005: full-bleed decor behind system bars/cutouts (zero pure-black bands).
        // LayoutParams cutout modes are NewApi-guarded for minSdk 26 / :app:lintDebug.
        window.decorView.setBackgroundColor(0xFF090B0E.toInt())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes =
                window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        } else {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                }
        }
        if (isDebuggable) {
            setTestFixtureAutoloadAllowed(intent.getBooleanExtra("kinetix_autoload_test_fixture", false))
            debugAutomationState.value = parseDebugAutomation(intent)
        }

        val kinetix = application as KinetixApplication
        setContent {
            val deviceProfile by kinetix.deviceProfile.collectAsState()
            val renderGuard by kinetix.renderGuard.collectAsState()
            val quirks by kinetix.quirks.collectAsState()
            val platformApi by kinetix.platformApiFlow.collectAsState()
            LaunchedEffect(quirks) {
                kinetix.proxyPreemptionController.setQuirks(quirks)
            }
            val debugAutomation by debugAutomationState.collectAsState()
            val context = LocalContext.current
            val ioScope = rememberCoroutineScope()
            var activeProjectId by rememberSaveable { mutableStateOf("demo") }
            // TASK-033 §2.4: ProjectStore.init canonicalizes paths and the demo media
            // lookup stats files, so both resolve off-Main (StrictMode DiskReadViolation).
            var startupState by remember { mutableStateOf<StartupState?>(null) }
            var demoMediaResolved by remember { mutableStateOf<String?>(null) }
            var demoMediaLoaded by remember { mutableStateOf(false) }
            LaunchedEffect(context, activeProjectId) {
                val resolved =
                    withContext(Dispatchers.IO) {
                        val projectsRoot = File(context.filesDir, "projects")
                        val media = if (demoMediaLoaded) demoMediaResolved else demoMediaPath(context)
                        StartupState(
                            projectsRoot = projectsRoot,
                            projectStore =
                                ProjectStore(
                                    directory = projectsRoot,
                                    wal = AndroidWalJournal(context.applicationContext, activeProjectId),
                                    projectId = activeProjectId,
                                ),
                            demoMediaPath = media,
                        )
                    }
                demoMediaResolved = resolved.demoMediaPath
                demoMediaLoaded = true
                startupState = resolved
            }
            // ProjectCatalog list/create I/O never runs on the main thread.
            var projects by remember { mutableStateOf(emptyList<com.kinetix3d.platform.project.ProjectSummary>()) }
            // TASK-008C §3: permission state machine + guide overlay. The export
            // request is held ONLY while a permission guide is displayed; every
            // start path consumes and nulls it first (no double start).
            val activity = this@MainActivity
            val lifecycle = this@MainActivity.lifecycle
            var requestedPermissions by remember { mutableStateOf<Set<String>>(emptySet()) }
            var requestedPermissionsLoaded by remember { mutableStateOf(false) }

            suspend fun ensureRequestedPermissionsLoaded(): Set<String> {
                if (requestedPermissionsLoaded) return requestedPermissions
                val loaded =
                    withContext(Dispatchers.IO) {
                        val prefs =
                            context.applicationContext.getSharedPreferences("kinetix_perms", Context.MODE_PRIVATE)
                        PermissionKind.entries
                            .map(::requestedKey)
                            .filter { prefs.getBoolean(it, false) }
                            .toSet()
                    }
                val merged = requestedPermissions + loaded
                requestedPermissions = merged
                requestedPermissionsLoaded = true
                return merged
            }
            LaunchedEffect(Unit) {
                ensureRequestedPermissionsLoaded()
            }
            val permissionSnapshotState = remember { mutableStateOf(readPermissionSnapshot(context)) }
            val permissionGuideState = remember { mutableStateOf(PermissionGuideState.Hidden) }
            val archiveTransferStatusState = remember { mutableStateOf<String?>(null) }
            val archiveErrorMessageState = remember { mutableStateOf<String?>(null) }
            val missingArchiveMediaIdsState = remember { mutableStateOf<List<String>>(emptyList()) }
            val archiveCloseableRef = remember { AtomicReference<Closeable?>(null) }
            val archiveCancelRequested = remember { AtomicBoolean(false) }
            var archiveStateProvider by remember { mutableStateOf<(() -> ProjectState)?>(null) }
            var importedArchiveHandler by remember { mutableStateOf<((ImportArchiveResult) -> Unit)?>(null) }
            val currentProjectStore by rememberUpdatedState(startupState?.projectStore)
            val exportArchiveLauncher =
                rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                    val store = currentProjectStore
                    if (uri == null || store == null) return@rememberLauncherForActivityResult
                    archiveCancelRequested.set(false)
                    archiveTransferStatusState.value = "Exporting project archive\u2026"
                    ioScope.launch {
                        // Never delete a pre-existing SAF document the user chose to overwrite:
                        // only a strictly empty/newly created one may be removed on cancel/error.
                        val preExistingBytes =
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                                        ?: -1L
                                }.getOrDefault(-1L)
                            }
                        try {
                            val state =
                                archiveStateProvider?.invoke()
                                    ?: withContext(Dispatchers.IO) { store.load() }
                                    ?: emptyProjectState(projectId = activeProjectId)
                            withContext(Dispatchers.IO) {
                                PortableProjectArchive.exportArchiveToUri(
                                    context = context.applicationContext,
                                    projectState = state,
                                    outputUri = uri,
                                    includeMedia = true,
                                    isCancelled = { archiveCancelRequested.get() },
                                    onOpenCloseable = { archiveCloseableRef.set(it) },
                                    mediaSourcesByAssetId = archiveMediaSources(context, state),
                                    customAssetSources = archiveCustomAssetSources(context, state),
                                )
                            }
                            archiveTransferStatusState.value = null
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            if (shouldDeleteSafDocument(preExistingBytes)) {
                                runCatching {
                                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                                }
                            }
                            archiveTransferStatusState.value = null
                            throw ce
                        } catch (t: Throwable) {
                            if (shouldDeleteSafDocument(preExistingBytes)) {
                                runCatching {
                                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                                }
                            }
                            archiveErrorMessageState.value = t.message ?: "Archive export failed"
                            archiveTransferStatusState.value = null
                        }
                    }
                }
            val importArchiveLauncher =
                rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    archiveCancelRequested.set(false)
                    archiveTransferStatusState.value = "Importing project archive\u2026"
                    ioScope.launch {
                        var targetDir: File? = null
                        try {
                            val dir =
                                withContext(Dispatchers.IO) {
                                    File(context.filesDir, "projects/imported-${System.currentTimeMillis()}")
                                        .apply { mkdirs() }
                                }
                            targetDir = dir
                            val result =
                                withContext(Dispatchers.IO) {
                                    PortableProjectArchive.importArchiveFromUri(
                                        context = context.applicationContext,
                                        inputUri = uri,
                                        targetProjectDir = dir,
                                        isCancelled = { archiveCancelRequested.get() },
                                        onOpenCloseable = { archiveCloseableRef.set(it) },
                                    )
                                }
                            withContext(Dispatchers.Main) {
                                importedArchiveHandler?.invoke(result)
                            }
                            missingArchiveMediaIdsState.value = result.missingMediaAssetIds
                            archiveTransferStatusState.value = null
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            withContext(Dispatchers.IO) { targetDir?.deleteRecursively() }
                            archiveTransferStatusState.value = null
                            throw ce
                        } catch (t: Throwable) {
                            withContext(Dispatchers.IO) { targetDir?.deleteRecursively() }
                            archiveErrorMessageState.value = t.message ?: "Archive import failed"
                            archiveTransferStatusState.value = null
                        }
                    }
                }
            var pendingPermissionKind by remember { mutableStateOf<PermissionKind?>(null) }
            var pendingExportRequest by remember { mutableStateOf<ExportRequest?>(null) }
            val permissionLauncher =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    val kind = pendingPermissionKind
                    pendingPermissionKind = null
                    if (kind != null) {
                        val key = requestedKey(kind)
                        requestedPermissions = requestedPermissions + key
                        ioScope.launch(Dispatchers.IO) {
                            context.applicationContext
                                .getSharedPreferences("kinetix_perms", Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean(key, true)
                                .apply()
                        }
                        permissionSnapshotState.value = readPermissionSnapshot(context)
                        if (granted) {
                            permissionGuideState.value = PermissionGuideState.Hidden
                            val pending = pendingExportRequest
                            pendingExportRequest = null
                            if (pending != null) ExportForegroundService.start(context, pending)
                        } else {
                            val stage =
                                PermissionFlowController.decide(
                                    granted = false,
                                    hasRequestedBefore = true,
                                    shouldShowRationale =
                                        ActivityCompat.shouldShowRequestPermissionRationale(
                                            activity,
                                            manifestPermission(kind),
                                        ),
                                )
                            permissionGuideState.value =
                                PermissionGuideState(
                                    kind = kind,
                                    stage = stage,
                                    hasPendingExport = pendingExportRequest != null,
                                )
                        }
                    }
                }
            // TASK-008C §3: ON_RESUME refreshes the snapshot, dismisses a now-granted
            // guide and auto-resumes the held export. Uses this Activity's Lifecycle
            // (never LocalLifecycleOwner.current).
            DisposableEffect(lifecycle) {
                val observer =
                    LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            val snapshot = readPermissionSnapshot(context)
                            permissionSnapshotState.value = snapshot
                            val guide = permissionGuideState.value
                            val kind = guide.kind
                            if (kind != null && snapshot.isGranted(kind)) {
                                permissionGuideState.value = PermissionGuideState.Hidden
                                val pending = pendingExportRequest
                                pendingExportRequest = null
                                if (pending != null) ExportForegroundService.start(context, pending)
                            }
                        }
                    }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            val resolved = startupState
            if (resolved == null) {
                Box(Modifier.fillMaxSize().background(Color(0xFF0A0A0D)))
                return@setContent
            }
            val catalog = remember(resolved.projectsRoot) { ProjectCatalog(resolved.projectsRoot) }
            LaunchedEffect(catalog) {
                projects = withContext(Dispatchers.IO) { catalog.list() }
            }
            DisposableEffect(resolved.projectStore) {
                onDispose { resolved.projectStore.close() }
            }
            KinetixStudioApp(
                deviceProfile = deviceProfile,
                renderGuard = renderGuard,
                projectStore = resolved.projectStore,
                platformApi = platformApi,
                mediaPath = resolved.demoMediaPath,
                exportStateFlow = ExportForegroundService.state,
                onExport = { request ->
                    val missing =
                        PermissionFlowController.missingExportPermission(
                            Build.VERSION.SDK_INT,
                            permissionSnapshotState.value,
                        )
                    if (missing == null) {
                        ExportForegroundService.start(context, request)
                    } else {
                        pendingExportRequest = request
                        val showGuide: (Set<String>) -> Unit = { reqSet ->
                            val stage =
                                PermissionFlowController.decide(
                                    granted = false,
                                    hasRequestedBefore = requestedKey(missing) in reqSet,
                                    shouldShowRationale =
                                        ActivityCompat.shouldShowRequestPermissionRationale(
                                            activity,
                                            manifestPermission(missing),
                                        ),
                                )
                            permissionGuideState.value =
                                PermissionGuideState(
                                    kind = missing,
                                    stage = stage,
                                    hasPendingExport = true,
                                )
                        }
                        if (requestedPermissionsLoaded) {
                            showGuide(requestedPermissions)
                        } else {
                            ioScope.launch { showGuide(ensureRequestedPermissionsLoaded()) }
                        }
                    }
                },
                permissionGuideState = permissionGuideState,
                permissionSnapshotState = permissionSnapshotState,
                onAllowPermission = { kind ->
                    pendingPermissionKind = kind
                    permissionLauncher.launch(manifestPermission(kind))
                },
                onOpenAppSettings = { openAppSettings(context) },
                onDismissPermissionGuide = { kind, continueWithout ->
                    permissionGuideState.value = PermissionGuideState.Hidden
                    val pending = pendingExportRequest
                    pendingExportRequest = null
                    // First denial / Continue Without is non-blocking for notifications.
                    if (pending != null && continueWithout && kind == PermissionKind.EXPORT_NOTIFICATIONS) {
                        ExportForegroundService.start(context, pending)
                    }
                },
                onRequestPermission = { kind ->
                    val dispatchRequest: (Set<String>) -> Unit = { reqSet ->
                        if (requestedKey(kind) in reqSet &&
                            !ActivityCompat.shouldShowRequestPermissionRationale(activity, manifestPermission(kind))
                        ) {
                            openAppSettings(context)
                        } else {
                            pendingPermissionKind = kind
                            permissionLauncher.launch(manifestPermission(kind))
                        }
                    }
                    if (requestedPermissionsLoaded) {
                        dispatchRequest(requestedPermissions)
                    } else {
                        ioScope.launch { dispatchRequest(ensureRequestedPermissionsLoaded()) }
                    }
                },
                onCancelExport = { ExportForegroundService.cancel(context) },
                onOpenExport = { uri ->
                    ExportUriHelper.buildViewIntent(context, uri)?.let { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                },
                onShareExport = { uri ->
                    ExportUriHelper.buildShareIntent(context, uri)?.let { intent ->
                        runCatching {
                            context.startActivity(Intent.createChooser(intent, "Share export"))
                        }
                    }
                },
                projects = projects,
                onShareDiagnostics = {
                    ioScope.launch {
                        val zipFile =
                            withContext(Dispatchers.IO) {
                                val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)

                                @Suppress("DEPRECATION")
                                val versionName = packageInfo.versionName ?: "unknown"
                                val versionCode =
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                        packageInfo.longVersionCode.toInt()
                                    } else {
                                        @Suppress("DEPRECATION")
                                        packageInfo.versionCode
                                    }
                                val exportsDir = File(context.filesDir, "exports")
                                DiagnosticReportBuilder
                                    .buildZip(
                                        outputFile =
                                            File(
                                                exportsDir,
                                                "kinetix-diag-${System.currentTimeMillis()}.zip",
                                            ),
                                        profile = deviceProfile,
                                        quirks = quirks,
                                        remoteConfig = kinetix.remoteConfigStore.config.value,
                                        renderGuard = renderGuard,
                                        events = kinetix.diagnosticRingBuffer.snapshot(),
                                        appVersionName = versionName,
                                        appVersionCode = versionCode,
                                    ).also { pruneOldDiagnosticZips(exportsDir) }
                            }
                        ExportUriHelper.buildShareIntent(context, Uri.fromFile(zipFile).toString())?.let { intent ->
                            runCatching {
                                context.startActivity(Intent.createChooser(intent, "Share Diagnostics"))
                            }
                        }
                    }
                },
                onOpenProject = { projectId ->
                    activeProjectId = projectId
                    ioScope.launch {
                        val listed = withContext(Dispatchers.IO) { catalog.list() }
                        projects = listed
                    }
                },
                onNewProject = {
                    val projectId = "project-${System.currentTimeMillis()}"
                    activeProjectId = projectId
                    ioScope.launch {
                        val listed =
                            withContext(Dispatchers.IO) {
                                catalog.create(projectId, emptyProjectState(projectId = projectId))
                                catalog.list()
                            }
                        projects = listed
                    }
                },
                decoderPool = kinetix.decoderPool,
                onRegisterRenderView = kinetix.proxyPreemptionController::registerRenderView,
                onUnregisterRenderView = kinetix.proxyPreemptionController::unregisterRenderView,
                onRegisterProxyWorker = kinetix.proxyPreemptionController::registerProxyWorker,
                onUnregisterProxyWorker = kinetix.proxyPreemptionController::unregisterProxyWorker,
                canStartProxy = kinetix.proxyPreemptionController::canStartProxy,
                debugAutomation = debugAutomation,
                quirks = quirks,
                pendingDeepLinkUri = pendingDeepLinkUri,
                onConsumePendingDeepLink = ::consumePendingDeepLink,
                archiveTransferStatusState = archiveTransferStatusState,
                archiveErrorMessageState = archiveErrorMessageState,
                missingArchiveMediaIdsState = missingArchiveMediaIdsState,
                onCancelArchiveTransfer = {
                    archiveCancelRequested.set(true)
                    runCatching { archiveCloseableRef.get()?.close() }
                    archiveTransferStatusState.value = null
                },
                onDismissArchiveError = { archiveErrorMessageState.value = null },
                onDismissMissingArchiveMedia = { missingArchiveMediaIdsState.value = emptyList() },
                onOpenMediaPoolForRelink = { missingArchiveMediaIdsState.value = emptyList() },
                onExportProjectArchive = { exportArchiveLauncher.launch("kinetix-project.kproj.zip") },
                onImportProjectArchive = {
                    importArchiveLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                },
                onRegisterArchiveStateProvider = { provider -> archiveStateProvider = provider },
                onRegisterImportedArchiveHandler = { handler -> importedArchiveHandler = handler },
            )
        }
    }

    private fun parseDebugAutomation(intent: Intent): DebugAutomationConfig? {
        val importPath = intent.getStringExtra("kinetix_import_path")
        val autoPlay = intent.getBooleanExtra("kinetix_autoplay", false)
        val fullscreen = intent.getBooleanExtra("kinetix_fullscreen", false)
        val exportInUs = intent.getLongExtra("kinetix_export_in_us", -1L)
        val exportOutUs = intent.getLongExtra("kinetix_export_out_us", -1L)
        val cancelAfterMs = intent.getLongExtra("kinetix_cancel_after_ms", -1L)
        // strict snake-case Intent extras, strictly gated by FLAG_DEBUGGABLE (isDebuggable)
        val openTrackpad = intent.getBooleanExtra("kinetix_open_trackpad", false)
        val openGraphEditor = intent.getBooleanExtra("kinetix_open_graph_editor", false)
        val enableOnionSkin = intent.getBooleanExtra("kinetix_enable_onion_skin", false)
        val enablePolygonPen = intent.getBooleanExtra("kinetix_enable_polygon_pen", false)
        // Phase 5D strict snake-case extras, FLAG_DEBUGGABLE-gated (zero collision with existing keys)
        val openNodeStudio = intent.getBooleanExtra("kinetix_open_node_studio", false)
        val openOperatorSearch = intent.getBooleanExtra("kinetix_open_operator_search", false)
        val enableViewerSplit = intent.getBooleanExtra("kinetix_enable_viewer_split", false)
        // Phase 6D: 4 unique FLAG_DEBUGGABLE-gated snake-case extras.
        val openExportSheet = intent.getBooleanExtra("kinetix_open_export_sheet", false)
        val openStage3D = intent.getBooleanExtra("kinetix_open_stage3d", false)
        val openGlslEditor = intent.getBooleanExtra("kinetix_open_glsl_editor", false)
        val exportFormat = intent.getStringExtra("kinetix_export_format")
        // TASK-006F: deterministic paused-frame extras for the uncheatable FX gate.
        val debugFx = intent.getStringExtra("kinetix_debug_fx")
        val seekUs = intent.getLongExtra("kinetix_seek_us", -1L)
        // TASK-008E P0-1: real SAF content:// import (exercises handleImportUri).
        val importUri = intent.getStringExtra("kinetix_import_uri")
        // TASK-009A §3.4: "append" imports a second V1 clip instead of rebinding.
        val importMode = intent.getStringExtra("kinetix_import_mode")
        val openProjects = intent.getBooleanExtra("kinetix_open_projects", false)
        val openSettings = intent.getBooleanExtra("kinetix_open_settings", false)
        val detectBeats = intent.getBooleanExtra("kinetix_detect_beats", false)
        val simulateThermalLevel = intent.getStringExtra("kinetix_simulate_thermal")
        val sidePanelTab =
            intent
                .takeIf { it.hasExtra("kinetix_side_panel_tab") }
                ?.getIntExtra("kinetix_side_panel_tab", -1)
                ?.takeIf { it >= 0 }
        // TASK-012A: 5 isDebuggable-gated extras (glb/audio/track/matte/fx-sheet).
        val importGlbPath = intent.getStringExtra("kinetix_import_glb")
        val applyAudioReactivePreset = intent.getStringExtra("kinetix_audio_preset")
        val runMotionTrack = intent.getStringExtra("kinetix_track_motion")
        val runSubjectMatte = intent.getBooleanExtra("kinetix_auto_cutout", false)
        val openFxSheet = intent.getBooleanExtra("kinetix_open_fx_sheet", false)
        // TASK-012B: 5 isDebuggable-gated extras (blend/transition/reverse/freeze/timing-card).
        val applyBlendMode = intent.getStringExtra("kinetix_apply_blend_mode")
        val applyTransition = intent.getStringExtra("kinetix_apply_transition")
        val toggleReverse = intent.getBooleanExtra("kinetix_toggle_reverse", false)
        val insertFreeze = intent.getBooleanExtra("kinetix_insert_freeze", false)
        val expandTimingCard = intent.getBooleanExtra("kinetix_expand_timing_card", false)
        val hasAny =
            importPath != null ||
                autoPlay ||
                fullscreen ||
                exportInUs >= 0L ||
                exportOutUs >= 0L ||
                cancelAfterMs >= 0L ||
                openTrackpad ||
                openGraphEditor ||
                enableOnionSkin ||
                enablePolygonPen ||
                openNodeStudio ||
                openOperatorSearch ||
                enableViewerSplit ||
                openExportSheet ||
                openStage3D ||
                openGlslEditor ||
                exportFormat != null ||
                debugFx != null ||
                seekUs >= 0L ||
                importUri != null ||
                importMode != null ||
                openProjects ||
                openSettings ||
                detectBeats ||
                simulateThermalLevel != null ||
                sidePanelTab != null ||
                importGlbPath != null ||
                applyAudioReactivePreset != null ||
                runMotionTrack != null ||
                runSubjectMatte ||
                openFxSheet ||
                applyBlendMode != null ||
                applyTransition != null ||
                toggleReverse ||
                insertFreeze ||
                expandTimingCard
        if (!hasAny) return null
        return DebugAutomationConfig(
            importPath = importPath,
            autoPlay = autoPlay,
            fullscreen = fullscreen,
            exportInUs = exportInUs,
            exportOutUs = exportOutUs,
            cancelAfterMs = cancelAfterMs,
            openTrackpad = openTrackpad,
            openGraphEditor = openGraphEditor,
            enableOnionSkin = enableOnionSkin,
            enablePolygonPen = enablePolygonPen,
            openNodeStudio = openNodeStudio,
            openOperatorSearch = openOperatorSearch,
            enableViewerSplit = enableViewerSplit,
            openExportSheet = openExportSheet,
            openStage3D = openStage3D,
            openGlslEditor = openGlslEditor,
            exportFormat = exportFormat,
            debugFx = debugFx,
            seekUs = seekUs,
            importUri = importUri,
            importMode = importMode,
            openProjects = openProjects,
            openSettings = openSettings,
            detectBeats = detectBeats,
            simulateThermalLevel = simulateThermalLevel,
            sidePanelTab = sidePanelTab,
            importGlbPath = importGlbPath,
            applyAudioReactivePreset = applyAudioReactivePreset,
            runMotionTrack = runMotionTrack,
            runSubjectMatte = runSubjectMatte,
            openFxSheet = openFxSheet,
            applyBlendMode = applyBlendMode,
            applyTransition = applyTransition,
            toggleReverse = toggleReverse,
            insertFreeze = insertFreeze,
            expandTimingCard = expandTimingCard,
            nonce = System.nanoTime(),
        )
    }
}

private data class StartupState(
    val projectsRoot: File,
    val projectStore: ProjectStore,
    val demoMediaPath: String?,
)

// ---------------------------------------------------------------------------
// TASK-008C §3: pure permission helpers (no new manifest permissions)
// ---------------------------------------------------------------------------

private fun requestedKey(kind: PermissionKind): String = "requested_${kind.name}"

private fun manifestPermission(kind: PermissionKind): String =
    when (kind) {
        PermissionKind.EXPORT_NOTIFICATIONS -> Manifest.permission.POST_NOTIFICATIONS
        PermissionKind.LEGACY_STORAGE -> Manifest.permission.WRITE_EXTERNAL_STORAGE
    }

private fun readPermissionSnapshot(context: Context): PermissionSnapshot {
    val sdkInt = Build.VERSION.SDK_INT
    val notificationsApplicable = PermissionFlowController.isNotificationsApplicable(sdkInt)
    val legacyStorageApplicable = PermissionFlowController.isLegacyStorageApplicable(sdkInt)
    return PermissionSnapshot(
        notificationsGranted =
            notificationsApplicable &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        notificationsApplicable = notificationsApplicable,
        legacyStorageGranted =
            legacyStorageApplicable &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED,
        legacyStorageApplicable = legacyStorageApplicable,
    )
}

private fun openAppSettings(context: Context) {
    val intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // A missing settings handler must never crash the permission flow.
    runCatching { context.startActivity(intent) }
}

/** Only a strictly empty (newly created) SAF document may be deleted on cancel/error. */
internal fun shouldDeleteSafDocument(preExistingBytes: Long): Boolean = preExistingBytes == 0L

/**
 * Custom-asset detection for archive export: a literal is a custom asset when
 * its path carries a .glb/.cube suffix or, for content:// SAF URIs whose
 * extension only exists in DISPLAY_NAME/MIME, when [resolvedExtension] says so.
 */
internal fun isCustomAssetLiteral(
    literal: String,
    resolvedExtension: String?,
): Boolean {
    val lower = literal.lowercase()
    if (lower.endsWith(".glb") || lower.endsWith(".cube")) return true
    val extension = resolvedExtension?.trim()?.lowercase()?.removePrefix(".") ?: return false
    return extension == "glb" || extension == "cube"
}

/** Keeps only the [keep] newest kinetix-diag-*.zip files so diagnostics never grow unbounded. */
internal fun pruneOldDiagnosticZips(
    directory: File,
    keep: Int = 5,
) {
    val zips =
        directory
            .listFiles { file -> file.isFile && file.name.startsWith("kinetix-diag-") && file.name.endsWith(".zip") }
            ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            ?: return
    zips.drop(keep).forEach { runCatching { it.delete() } }
}

private fun archiveSourceFor(
    context: Context,
    uriString: String,
): ArchiveStreamSource =
    if (uriString.startsWith("content://")) {
        UriArchiveStreamSource(context.applicationContext, Uri.parse(uriString))
    } else {
        FileArchiveStreamSource(File(uriString.removePrefix("file://")))
    }

/**
 * content:// custom assets often carry their extension only in DISPLAY_NAME or
 * the MIME type, so ask [UriArchiveStreamSource] for its resolved extension.
 */
private fun isCustomAssetUri(
    context: Context,
    literal: String,
): Boolean {
    if (!literal.startsWith("content://")) return isCustomAssetLiteral(literal, null)
    val extension =
        runCatching {
            UriArchiveStreamSource(context.applicationContext, Uri.parse(literal)).extension
        }.getOrNull()
    return isCustomAssetLiteral(literal, extension)
}

private fun archiveMediaSources(
    context: Context,
    state: ProjectState,
): Map<String, ArchiveStreamSource> =
    state.mediaPool.values.associate { asset ->
        asset.assetId to archiveSourceFor(context, asset.uri)
    }

private fun archiveCustomAssetSources(
    context: Context,
    state: ProjectState,
): Map<String, ArchiveStreamSource> {
    val sources = mutableMapOf<String, ArchiveStreamSource>()

    fun scanGraph(
        compId: String,
        ownerId: String,
        graph: NodeGraph,
    ) {
        graph.nodes.forEach { (nodeId, node) ->
            node.inputs.forEach { (inputKey, input) ->
                val literal = (input as? NodeInput.Literal)?.value ?: return@forEach
                if (isCustomAssetUri(context, literal)) {
                    val key = PortableProjectArchive.customAssetKey(compId, ownerId, nodeId, inputKey)
                    sources[key] = archiveSourceFor(context, literal)
                }
            }
        }
    }
    state.compositions.forEach { (compId, comp) ->
        comp.clips.values.forEach { clip -> scanGraph(compId, clip.clipId, clip.nodeGraph) }
        comp.transitions.forEach { transition ->
            scanGraph(compId, transition.transitionId, transition.nodeGraph)
        }
    }
    return sources
}
