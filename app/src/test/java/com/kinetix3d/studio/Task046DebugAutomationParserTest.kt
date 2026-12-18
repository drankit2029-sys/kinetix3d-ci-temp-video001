package com.kinetix3d.studio

import com.kinetix3d.ui.DebugAutomationConfig
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-JVM coverage for [parseDebugAutomationFromMap]: TASK-046 extras parse
 * without instantiating android.content.Intent (no Robolectric in :app).
 */
class Task046DebugAutomationParserTest {
    @Test
    fun emptyExtrasReturnNull() {
        assertNull(parseDebugAutomationFromMap(emptyMap()))
    }

    @Test
    fun addText2dParses() {
        val cfg = parseDebugAutomationFromMap(mapOf("kinetix_add_text2d" to "CUJ4 Title"))
        assertNotNull(cfg)
        assertEquals("CUJ4 Title", cfg.addText2d)
        assertFalse(cfg.splitAtPlayhead)
        assertNull(cfg.trimEndUs)
        assertNull(cfg.importArchivePath)
    }

    @Test
    fun splitAtPlayheadParses() {
        val cfg = parseDebugAutomationFromMap(mapOf("kinetix_split_at_playhead" to true))
        assertNotNull(cfg)
        assertTrue(cfg.splitAtPlayhead)
    }

    @Test
    fun trimEndUsParsesAndNegativeIsIgnored() {
        assertEquals(3_000_000L, parseDebugAutomationFromMap(mapOf("kinetix_trim_end_us" to 3_000_000L))?.trimEndUs)
        assertNull(parseDebugAutomationFromMap(mapOf("kinetix_trim_end_us" to -5L)))
        assertNull(parseDebugAutomationFromMap(mapOf("kinetix_trim_end_us" to -1L)))
    }

    @Test
    fun importArchivePathParses() {
        val cfg =
            parseDebugAutomationFromMap(
                mapOf("kinetix_import_archive_path" to "/sdcard/Android/data/com.kinetix3d.studio/files/fuzz.zip"),
            )
        assertNotNull(cfg)
        assertEquals("/sdcard/Android/data/com.kinetix3d.studio/files/fuzz.zip", cfg.importArchivePath)
    }

    @Test
    fun existingExtrasRemainIntact() {
        val cfg =
            parseDebugAutomationFromMap(
                mapOf(
                    "kinetix_import_path" to "/media/clip.mp4",
                    "kinetix_import_mode" to "replace",
                    "kinetix_open_graph_editor" to true,
                    "kinetix_seek_us" to 1_500_000L,
                    "kinetix_export_in_us" to 0L,
                    "kinetix_export_out_us" to 2_000_000L,
                    "kinetix_export_format" to "MP4_H264",
                    "kinetix_side_panel_tab" to 8,
                ),
                nonce = 42L,
            )
        assertNotNull(cfg)
        assertEquals("/media/clip.mp4", cfg.importPath)
        assertEquals("replace", cfg.importMode)
        assertTrue(cfg.openGraphEditor)
        assertEquals(1_500_000L, cfg.seekUs)
        assertEquals(0L, cfg.exportInUs)
        assertEquals(2_000_000L, cfg.exportOutUs)
        assertEquals("MP4_H264", cfg.exportFormat)
        assertEquals(8, cfg.sidePanelTab)
        assertEquals(42L, cfg.nonce)
        assertEquals(DebugAutomationConfig().addText2d, cfg.addText2d)
    }
}
