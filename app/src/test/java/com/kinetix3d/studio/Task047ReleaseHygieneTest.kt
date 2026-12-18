package com.kinetix3d.studio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertNotNull

/**
 * TASK-047 WS-1: pure-JVM release hygiene checks (R8 log stripping, backup/transfer
 * exclusions, externalized export-notification strings). No Robolectric.
 */
class Task047ReleaseHygieneTest {
    private val repoRoot: File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
            ?: error("repository root not found from ${System.getProperty("user.dir")}")

    private fun read(relative: String): String = File(repoRoot, relative).readText(encoding = "utf-8")

    private val notificationStringKeys =
        listOf(
            "export_notification_channel_name",
            "export_notification_channel_description",
            "export_notification_title",
            "export_notification_preparing",
            "export_notification_exporting",
            "export_notification_cancel",
            "export_notification_complete_title",
            "export_notification_frames_fmt",
            "export_notification_failed",
            "export_notification_timeout",
            "export_notification_thermal_pause",
        )

    private fun parseXml(relative: String): Element =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(File(repoRoot, relative))
            .documentElement

    private fun stringResources(): Map<String, String> {
        val root = parseXml("app/src/main/res/values/strings.xml")
        val nodes = root.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as Element
            out[element.getAttribute("name")] = element.textContent
        }
        return out
    }

    private fun excludesUnder(
        parent: Element,
        tag: String,
    ): Set<Pair<String, String>> {
        val out = LinkedHashSet<Pair<String, String>>()
        val nodes = parent.getElementsByTagName(tag)
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as Element
            if (element.parentNode === parent) {
                out += element.getAttribute("domain") to element.getAttribute("path")
            }
        }
        return out
    }

    @Test
    fun proguard_strips_verbose_and_debug_logs() {
        val rules = read("app/proguard-rules.pro")
        val block = rules.substringAfter("-assumenosideeffects class android.util.Log {")
        val body = block.substringBefore("}")
        assertTrue("expected v(...) stripping in $body", body.contains("public static int v(...);"))
        assertTrue("expected d(...) stripping in $body", body.contains("public static int d(...);"))
    }

    @Test
    fun proguard_isloggable_returns_false() {
        val rules = read("app/proguard-rules.pro")
        val block = rules.substringAfter("-assumevalues class android.util.Log {")
        assertTrue(
            "expected isLoggable(...) return false in $block",
            block.contains("public static boolean isLoggable(java.lang.String, int) return false;"),
        )
    }

    @Test
    fun proguard_preserves_info_warn_error_logs() {
        val rules = read("app/proguard-rules.pro")
        val stripBlocks =
            rules.lines().filter {
                it.contains("int i(...)") || it.contains("int w(...)") ||
                    it.contains("int e(...)")
            }
        assertTrue("Log.i/w/e must never be stripped: $stripBlocks", stripBlocks.isEmpty())
        assertFalse(rules.contains("public static int i(...)"))
        assertFalse(rules.contains("public static int w(...)"))
        assertFalse(rules.contains("public static int e(...)"))
    }

    @Test
    fun existing_keep_rules_intact() {
        val mediaRules = read("engine-media/consumer-rules.pro")
        assertTrue(mediaRules.contains("com.kinetix3d.media.KinetixAudioNative"))
        val renderRules = read("engine-render/consumer-rules.pro")
        assertTrue(renderRules.contains("com.google.android.filament"))
        val modelRules = read("core-model/src/main/resources/META-INF/proguard/core-model.pro")
        listOf(
            "com.kinetix3d.model.**\$\$serializer",
            "CodecMatrixSerializer",
            "PersistentMapSerializer",
            "PersistentListSerializer",
        ).forEach { token -> assertTrue("core-model.pro missing $token", modelRules.contains(token)) }
    }

    @Test
    fun backup_and_transfer_exclusions() {
        val expected =
            setOf(
                "file" to "exports/",
                "file" to "wal/",
                "file" to "device_profile.pb",
                "file" to "device_profile.key",
            )
        val extraction = parseXml("app/src/main/res/xml/data_extraction_rules.xml")
        val cloudBackup = extraction.getElementsByTagName("cloud-backup").item(0) as Element
        val deviceTransfer = extraction.getElementsByTagName("device-transfer").item(0) as Element
        val legacyBackup = parseXml("app/src/main/res/xml/backup_rules.xml")
        listOf(
            "cloud-backup" to excludesUnder(cloudBackup, "exclude"),
            "device-transfer" to excludesUnder(deviceTransfer, "exclude"),
            "full-backup-content" to excludesUnder(legacyBackup, "exclude"),
        ).forEach { (label, actual) ->
            expected.forEach { pair -> assertTrue("$label missing exclusion $pair", pair in actual) }
            // Existing exclusions must be preserved too.
            assertTrue("$label lost proxies/ exclusion", ("file" to "proxies/") in actual)
            assertTrue("$label lost kinetix_perms.xml exclusion", ("sharedpref" to "kinetix_perms.xml") in actual)
        }
    }

    @Test
    fun notification_strings_exist_and_are_studio_branded() {
        val strings = stringResources()
        notificationStringKeys.forEach { key ->
            val value = strings[key]
            assertNotNull("missing string resource $key", value)
            assertTrue("string resource $key is empty", !value.isNullOrBlank())
        }
        assertTrue(strings.getValue("export_notification_title").contains("Kinetix3D Studio"))
        assertTrue(strings.getValue("export_notification_channel_description").contains("Kinetix3D Studio"))
        assertFalse(strings.getValue("export_notification_title").contains("Kinetix3D export"))
    }

    @Test
    fun export_service_uses_notification_strings() {
        val source = read("app/src/main/java/com/kinetix3d/studio/ExportForegroundService.kt")
        notificationStringKeys.forEach { key ->
            assertTrue("ExportForegroundService.kt missing R.string.$key", source.contains("R.string.$key"))
        }
        assertTrue(source.contains("getString(R.string.export_notification_frames_fmt, frames)"))
        assertTrue(source.contains("channel.description ="))
        assertFalse(source.contains("\"Export time limit reached\""))
        assertFalse(source.contains("\"Paused to cool down"))
    }
}
