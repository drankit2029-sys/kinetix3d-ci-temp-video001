package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.platform.project.PortableProjectArchive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task046HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 5) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_046_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun importFails(
        zipBytes: ByteArray,
        name: String,
    ) {
        val target =
            ctx.cacheDir.resolve("wave046_$name").apply {
                deleteRecursively()
                mkdirs()
            }
        try {
            PortableProjectArchive.importArchiveFromStream(
                inputStream = ByteArrayInputStream(zipBytes),
                targetProjectDir = target,
                uriReadable = { false },
            )
            throw AssertionError("$name: import unexpectedly succeeded")
        } catch (e: Throwable) {
            if (e is AssertionError) throw e
            assertNotNull(e.message)
        }
        assertTrue(
            "$name: target dir leaked files: ${target.listFiles()?.toList()}",
            target.listFiles().isNullOrEmpty(),
        )
    }

    @Test
    fun portable_archive_rejects_zip_slip() {
        importFails(
            zipOf(
                mapOf(
                    "../../evil.txt" to "pwned".toByteArray(),
                    PortableProjectArchive.PROJECT_ENTRY to "{}".toByteArray(),
                ),
            ),
            "zip_slip",
        )
        verifiedChecks += "portable_archive_rejects_zip_slip"
    }

    @Test
    fun portable_archive_rejects_corrupt_json() {
        importFails(
            zipOf(mapOf(PortableProjectArchive.PROJECT_ENTRY to "{not_valid_json!!!".toByteArray())),
            "bad_json",
        )
        verifiedChecks += "portable_archive_rejects_corrupt_json"
    }

    @Test
    fun portable_archive_rejects_missing_kproj() {
        importFails(zipOf(mapOf("readme.txt" to "no project here".toByteArray())), "missing_kproj")
        verifiedChecks += "portable_archive_rejects_missing_kproj"
    }

    @Test
    fun portable_archive_rejects_over_256_entries() {
        val entries = (0..256).associate { "entry_%03d.txt".format(it) to "x".toByteArray() }
        val target =
            ctx.cacheDir.resolve("wave046_too_many").apply {
                deleteRecursively()
                mkdirs()
            }
        var rejected = false
        try {
            PortableProjectArchive.importArchiveFromStream(
                inputStream = ByteArrayInputStream(zipOf(entries)),
                targetProjectDir = target,
                uriReadable = { false },
            )
        } catch (e: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        verifiedChecks += "portable_archive_rejects_over_256_entries"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
