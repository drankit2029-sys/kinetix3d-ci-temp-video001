package com.kinetix3d.studio

import android.content.ComponentCallbacks2
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * TASK-029 WS-2 guards: host-aware release ABI override, onTrimMemory propagation to the
 * GL-thread-safe render trim registry, Filament Box R8 keep rule, and the Roborazzi golden
 * pin on the two captured sheets that must never be touched by 48.dp layout edits.
 */
class Task029AppHardeningTest {
    @Test
    fun engineRenderConsumerRulesKeepFilamentBox() {
        val rules = File(repoRoot(), "engine-render/consumer-rules.pro").readText()
        assertTrue(
            rules.contains("-keep class com.google.android.filament.Box { *; }"),
            "engine-render/consumer-rules.pro must keep com.google.android.filament.Box for GltfModelLoader",
        )
    }

    @Test
    fun appBuildWiresHostAwareReleaseAbiOverride() {
        val text = File(repoRoot(), "app/build.gradle.kts").readText()
        val normalized = text.replace(Regex("\\s+"), " ")
        assertTrue(text.contains("findProperty(\"kinetixReleaseAbis\")"), "missing -PkinetixReleaseAbis override")
        assertTrue(
            normalized.contains("if (isX86_64Host) { add(\"armeabi-v7a\")"),
            "armeabi-v7a must stay gated behind the x86_64 host check",
        )
        assertTrue(
            normalized.contains("if (includeX86Abis) { add(\"x86_64\") }"),
            "x86_64 must stay gated behind includeX86Abis",
        )
        assertTrue(
            normalized.contains("add(\"arm64-v8a\")"),
            "arm64-v8a must be the always-present baseline ABI",
        )
        val releaseSelection =
            "val releaseAbis = if (explicitReleaseAbis.isNotEmpty()) " +
                "explicitReleaseAbis else defaultReleaseAbis"
        assertTrue(
            normalized.contains(releaseSelection),
            "releaseAbis must prefer the explicit override and fall back to the host-aware default",
        )
        assertTrue(normalized.contains("abiFilters += releaseAbis"), "release abiFilters must consume releaseAbis")
    }

    @Test
    fun shouldTrimOnMemoryLevelFollowsComponentCallbacksThreshold() {
        // TRIM_MEMORY_RUNNING_LOW is the real threshold (10); anything below it must not trim.
        assertFalse(KinetixApplication.shouldTrimOnMemoryLevel(0))
        assertFalse(KinetixApplication.shouldTrimOnMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse(KinetixApplication.shouldTrimOnMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW - 1))
        assertTrue(KinetixApplication.shouldTrimOnMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(10, ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(KinetixApplication.shouldTrimOnMemoryLevel(15))
        assertTrue(KinetixApplication.shouldTrimOnMemoryLevel(80))
    }

    @Test
    fun applicationPropagatesTrimToRenderExecutor() {
        val source = File(repoRoot(), "app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt").readText()
        assertTrue(
            source.contains("import com.kinetix3d.render.DagRenderExecutor"),
            "KinetixApplication must import DagRenderExecutor",
        )
        val body =
            source
                .substringAfter("override fun onTrimMemory(level: Int)")
                .substringBefore("override fun onTerminate")
        assertTrue(body.contains("super.onTrimMemory(level)"), "onTrimMemory must delegate to super first")
        assertTrue(
            body.contains("offscreenReaderCache.closeAsync()"),
            "onTrimMemory must close the offscreen reader cache",
        )
        assertTrue(
            body.contains("DagRenderExecutor.requestTrimAll()"),
            "onTrimMemory must propagate the trim to DagRenderExecutor.requestTrimAll()",
        )
        assertTrue(
            body.indexOf("closeAsync") < body.indexOf("requestTrimAll"),
            "offscreen cache must be released before the GL-thread trim request",
        )
    }

    @Test
    fun roborazziCapturedSheetsStayByteIdentical() {
        val pins =
            mapOf(
                "ui-studio/src/main/kotlin/com/kinetix3d/ui/LiveGlslEditorSheet.kt" to
                    "1ff4d9203ca2148751c4fa99ef51b0d49413ba9437ffcd6ca58ddcd103bf967d",
                "ui-studio/src/main/kotlin/com/kinetix3d/ui/OmniTrackpadDeck.kt" to
                    "0d2aa505ddfd23d00ced237247eb6f4a862d525c52eef813c76a352fc345fd26",
            )
        pins.forEach { (path, expected) ->
            val file = File(repoRoot(), path)
            assertTrue(file.isFile, "missing Roborazzi-pinned source: $path")
            assertEquals(
                expected,
                sha256(file.readBytes()),
                "$path is captured in a Roborazzi golden; layout edits require regenerating the 93 PNGs and re-pinning",
            )
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun repoRoot(): File {
        var directory: File? = File("").absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile && File(directory, "gradle/libs.versions.toml").isFile) {
                return directory
            }
            directory = directory.parentFile
        }
        fail("repository root not found above ${File("").absoluteFile}")
    }
}
