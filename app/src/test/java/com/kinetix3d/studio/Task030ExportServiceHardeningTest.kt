package com.kinetix3d.studio

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * TASK-030 WS-2 guards: shared export frame-count rounding, retriever source
 * classification, filesDir-only projects resolution, and Media3 R8 keep rules.
 * Pure JVM (source/string checks only; no Android runtime types).
 */
class Task030ExportServiceHardeningTest {
    @Test
    fun computeTotalExportFramesRoundsAndClamps() {
        // 29.97 fps * 1_000_000 us must round to 30 (not truncate to 29).
        assertEquals(30, computeTotalExportFrames(durationUs = 1_000_000L, fps = 29.97))
        assertEquals(1, computeTotalExportFrames(durationUs = 1L, fps = 0.1))
        assertEquals(5, computeTotalExportFrames(durationUs = 1_000_000L, fps = 30.0, maxFrames = 5))
        assertEquals(1, computeTotalExportFrames(durationUs = 1_000_000L, fps = Double.NaN))
    }

    @Test
    fun classifyRetrieverSourcePathDistinguishesKinds() {
        assertEquals(RetrieverSourceKind.BLANK, classifyRetrieverSourcePath(""))
        assertEquals(RetrieverSourceKind.BLANK, classifyRetrieverSourcePath("   "))
        assertEquals(RetrieverSourceKind.CONTENT_URI, classifyRetrieverSourcePath("content://media/external/video/1"))
        assertEquals(RetrieverSourceKind.CONTENT_URI, classifyRetrieverSourcePath("CONTENT://media/external/video/2"))
        assertEquals(RetrieverSourceKind.FILE_PATH, classifyRetrieverSourcePath("/data/local/tmp/in.mp4"))
    }

    @Test
    fun exportServiceUsesFilesDirProjectsAndNoDataDirConcat() {
        val source = serviceSource()
        assertTrue(
            source.contains("File(filesDir, \"projects\")"),
            "ExportForegroundService must resolve projects via File(filesDir, \"projects\")",
        )
        assertFalse(
            source.contains("applicationInfo.dataDir"),
            "ExportForegroundService must not concatenate applicationInfo.dataDir for projects",
        )
    }

    @Test
    fun proguardKeepsMedia3ExtractorRules() {
        val rules = File(repoRoot(), "app/proguard-rules.pro").readText()
        assertTrue(rules.contains("-dontwarn androidx.media3.**"), "missing media3 dontwarn")
        assertTrue(
            rules.contains("-keep class androidx.media3.extractor.Extractor { *; }"),
            "missing media3 Extractor keep rule",
        )
    }

    @Test
    fun exportServiceGuardsRetrieverAndFrames() {
        val source = serviceSource()
        assertTrue(source.contains("configureRetrieverDataSource(retriever, request.sourcePath)"))
        assertTrue(source.contains("Unable to configure retriever for export source"))
        assertTrue(source.contains("check(frames > 0) { \"Export produced no frames\" }"))
        assertTrue(source.contains("stopSelf()"))
    }

    private fun serviceSource(): String = File(repoRoot(), SERVICE_PATH).readText()

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "app/proguard-rules.pro").isFile) return dir
            dir = dir.parentFile
        }
        fail("repository root not found above ${File("").absoluteFile}")
    }

    private companion object {
        const val SERVICE_PATH = "app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt"
    }
}
