package com.kinetix3d.ui.workspace

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkspaceBspModelAndCodecTest {
    // ---------------- form factors ----------------

    @Test
    fun classifyWorkspaceFormFactor_allSevenBucketsAndBoundaries() {
        // all seven buckets, including foldable 756x944dp vs portrait tablets 768x1024dp / 800x1280dp
        assertEquals(WorkspaceFormFactor.COMPACT_PORTRAIT, classifyWorkspaceFormFactor(320, 568))
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, classifyWorkspaceFormFactor(411, 891))
        assertEquals(WorkspaceFormFactor.PHONE_LANDSCAPE, classifyWorkspaceFormFactor(891, 411))
        assertEquals(WorkspaceFormFactor.FOLDABLE_UNFOLDED, classifyWorkspaceFormFactor(756, 944))
        assertEquals(WorkspaceFormFactor.TABLET_PORTRAIT, classifyWorkspaceFormFactor(768, 1024))
        assertEquals(WorkspaceFormFactor.TABLET_PORTRAIT, classifyWorkspaceFormFactor(800, 1280))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(1280, 800))
        assertEquals(WorkspaceFormFactor.DESKTOP_EXPANDED, classifyWorkspaceFormFactor(1600, 900))
        assertEquals(7, WorkspaceFormFactor.entries.size)
        // boundary + degenerate sizes never throw
        assertEquals(WorkspaceFormFactor.COMPACT_PORTRAIT, classifyWorkspaceFormFactor(0, 0))
        assertEquals(WorkspaceFormFactor.COMPACT_PORTRAIT, classifyWorkspaceFormFactor(359, 900))
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, classifyWorkspaceFormFactor(399, 900))
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, classifyWorkspaceFormFactor(400, 520))
        assertEquals(WorkspaceFormFactor.FOLDABLE_UNFOLDED, classifyWorkspaceFormFactor(600, 600))
        assertEquals(WorkspaceFormFactor.TABLET_PORTRAIT, classifyWorkspaceFormFactor(900, 1000))
        assertEquals(WorkspaceFormFactor.PHONE_LANDSCAPE, classifyWorkspaceFormFactor(900, 479))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(900, 480))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(840, 600))
        assertEquals(WorkspaceFormFactor.DESKTOP_EXPANDED, classifyWorkspaceFormFactor(1440, 1440))
        // TASK-020 §3.4: shared parity points with the Studio form-factor classifier.
        assertEquals(WorkspaceFormFactor.STANDARD_PORTRAIT, classifyWorkspaceFormFactor(360, 780))
        assertEquals(WorkspaceFormFactor.PHONE_LANDSCAPE, classifyWorkspaceFormFactor(540, 360))
        assertEquals(WorkspaceFormFactor.FOLDABLE_UNFOLDED, classifyWorkspaceFormFactor(620, 480))
        assertEquals(WorkspaceFormFactor.FOLDABLE_UNFOLDED, classifyWorkspaceFormFactor(673, 841))
        assertEquals(WorkspaceFormFactor.TABLET_LANDSCAPE, classifyWorkspaceFormFactor(900, 490))
    }

    // ---------------- presets ----------------

    @Test
    fun defaultPresets_allSevenValidateAndExposeCanonicalIds() {
        for (formFactor in WorkspaceFormFactor.entries) {
            val tree = defaultWorkspaceBspTree(formFactor)
            assertEquals(tree, tree.validateAndNormalize(), "preset for $formFactor must already be normalized")
            assertNotNull(tree.findLeaf("pane-viewport"), "missing pane-viewport for $formFactor")
            assertNotNull(tree.findLeaf("pane-timeline"), "missing pane-timeline for $formFactor")
            assertNotNull(tree.findSplit("split-root"), "missing split-root for $formFactor")
            val root = tree as WorkspaceBspNode.Split
            assertEquals("split-root", root.splitId)
            assertTrue(root.ratio in BSP_MIN_RATIO..BSP_MAX_RATIO, "root ratio out of window for $formFactor")
            assertTrue(tree.leafCount() in 2..BSP_MAX_LEAVES)
            when (formFactor) {
                WorkspaceFormFactor.COMPACT_PORTRAIT,
                WorkspaceFormFactor.STANDARD_PORTRAIT,
                WorkspaceFormFactor.PHONE_LANDSCAPE,
                -> {
                    assertEquals(2, tree.leafCount())
                }

                WorkspaceFormFactor.FOLDABLE_UNFOLDED,
                WorkspaceFormFactor.TABLET_PORTRAIT,
                WorkspaceFormFactor.TABLET_LANDSCAPE,
                -> {
                    assertNotNull(tree.findLeaf("pane-inspector"), "missing pane-inspector for $formFactor")
                    assertNotNull(tree.findSplit("split-secondary"), "missing split-secondary for $formFactor")
                    assertEquals(3, tree.leafCount())
                }

                WorkspaceFormFactor.DESKTOP_EXPANDED -> {
                    assertNotNull(tree.findLeaf("pane-media"), "missing pane-media for $formFactor")
                    assertNotNull(tree.findSplit("split-secondary"), "missing split-secondary for $formFactor")
                    assertNotNull(tree.findSplit("split-tertiary"), "missing split-tertiary for $formFactor")
                    assertEquals(4, tree.leafCount())
                }
            }
        }
    }

    @Test
    fun defaultPresets_horizontalLandscapeKeepViewportLeftOfTimeline() {
        val container = BspSizeDp(1280f, 800f)
        val landscapeFormFactors =
            listOf(
                WorkspaceFormFactor.PHONE_LANDSCAPE,
                WorkspaceFormFactor.FOLDABLE_UNFOLDED,
                WorkspaceFormFactor.TABLET_LANDSCAPE,
                WorkspaceFormFactor.DESKTOP_EXPANDED,
            )
        for (formFactor in landscapeFormFactors) {
            val root = defaultWorkspaceBspTree(formFactor) as WorkspaceBspNode.Split
            assertEquals(BspSplitAxis.HORIZONTAL, root.axis, "root axis for $formFactor")
            val bounds = defaultWorkspaceBspTree(formFactor).computeLeafBounds(container)
            val viewport = bounds.getValue("pane-viewport")
            val timeline = bounds.getValue("pane-timeline")
            assertTrue(viewport.widthDp > 0f && timeline.widthDp > 0f)
            assertTrue(
                viewport.rightDp <= timeline.leftDp,
                "viewport.right=${viewport.rightDp} must stay <= timeline.left=${timeline.leftDp} for $formFactor",
            )
        }
    }

    @Test
    fun defaultPresets_portraitTreesAreVerticalWithinResizableWindow() {
        for (formFactor in listOf(WorkspaceFormFactor.COMPACT_PORTRAIT, WorkspaceFormFactor.STANDARD_PORTRAIT)) {
            val root = defaultWorkspaceBspTree(formFactor) as WorkspaceBspNode.Split
            assertEquals(BspSplitAxis.VERTICAL, root.axis)
            assertTrue(root.ratio in BSP_PORTRAIT_MIN_RATIO..BSP_PORTRAIT_MAX_RATIO)
            val bounds = defaultWorkspaceBspTree(formFactor).computeLeafBounds(BspSizeDp(411f, 891f))
            val viewport = bounds.getValue("pane-viewport")
            val timeline = bounds.getValue("pane-timeline")
            assertTrue(viewport.bottomDp <= timeline.topDp)
        }
        val tabletRoot = defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_PORTRAIT) as WorkspaceBspNode.Split
        assertEquals(BspSplitAxis.VERTICAL, tabletRoot.axis)
    }

    // ---------------- ratio clamping ----------------

    @Test
    fun clampRatioForBounds_portraitWindowAndInspectorFloor() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT)
        val container = BspSizeDp(411f, 891f)
        assertEquals(
            BSP_PORTRAIT_MIN_RATIO,
            tree.clampRatioForBounds(
                "split-root",
                0.05f,
                container,
                formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
            ),
            0.0001f,
        )
        assertEquals(
            BSP_PORTRAIT_MAX_RATIO,
            tree.clampRatioForBounds(
                "split-root",
                0.95f,
                container,
                formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
            ),
            0.0001f,
        )
        val inspector =
            tree.clampRatioForBounds(
                "split-root",
                0.10f,
                container,
                formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
                inspectorActive = true,
            )
        assertTrue(inspector >= BSP_PORTRAIT_INSPECTOR_MIN_RATIO)
        // without a form factor only the global window applies
        assertEquals(BSP_MIN_RATIO, tree.clampRatioForBounds("split-root", -1f), 0.0001f)
        assertEquals(BSP_MAX_RATIO, tree.clampRatioForBounds("split-root", 2f), 0.0001f)
    }

    @Test
    fun clampRatioForBounds_tightCompactContainerFailsSafe() {
        val portrait = defaultWorkspaceBspTree(WorkspaceFormFactor.COMPACT_PORTRAIT)
        // 320x568dp with a horizontal split: 180dp min pane width > (320 - 32) / 2 -> minBound > maxBound
        val horizontal =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                second = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE),
            )
        val tightWidth =
            horizontal.clampRatioForBounds(
                "split-root",
                0.5f,
                BspSizeDp(320f, 568f),
                formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
            )
        assertTrue(tightWidth.isFinite())
        assertTrue(tightWidth in BSP_MIN_RATIO..BSP_MAX_RATIO)
        // ~260dp usable height: 140dp min pane height crosses the portrait window midpoint
        val tightHeight =
            portrait.clampRatioForBounds(
                "split-root",
                0.5f,
                BspSizeDp(320f, 260f),
                formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
            )
        assertTrue(tightHeight.isFinite())
        assertTrue(tightHeight in BSP_MIN_RATIO..BSP_MAX_RATIO)
        // degenerate containers stay finite and in range
        for (height in listOf(1f, 32f, 100f, 568f)) {
            val value =
                portrait.clampRatioForBounds(
                    "split-root",
                    0.5f,
                    BspSizeDp(320f, height),
                    formFactor = WorkspaceFormFactor.COMPACT_PORTRAIT,
                )
            assertTrue(value in BSP_MIN_RATIO..BSP_MAX_RATIO, "height=$height produced $value")
        }
        // unknown split id is still safe
        assertTrue(
            portrait.clampRatioForBounds("split-missing", 0.5f, BspSizeDp(320f, 568f)) in
                BSP_MIN_RATIO..BSP_MAX_RATIO,
        )
    }

    @Test
    fun clampRatioForBounds_nonFiniteFallsBackSafely() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT)
        val container = BspSizeDp(411f, 891f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val clamped =
                tree.clampRatioForBounds(
                    "split-root",
                    bad,
                    container,
                    formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT,
                )
            assertTrue(clamped.isFinite(), "ratio $bad produced $clamped")
            assertTrue(clamped in BSP_PORTRAIT_MIN_RATIO..BSP_PORTRAIT_MAX_RATIO)
        }
        // updateSplitRatio also guards non-finite input
        val updated = tree.updateSplitRatio("split-root", Float.NaN) as WorkspaceBspNode.Split
        assertEquals(0.5f, updated.ratio)
        assertEquals(BSP_MAX_RATIO, (tree.updateSplitRatio("split-root", 99f) as WorkspaceBspNode.Split).ratio)
    }

    // ---------------- bounds ----------------

    @Test
    fun computeLeafBounds_coversContainerWithoutOverlap() {
        val container = BspSizeDp(1280f, 800f)
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_LANDSCAPE)
        val bounds = tree.computeLeafBounds(container, sashGutterDp = BSP_SASH_TOUCH_DP)
        assertEquals(tree.leafCount(), bounds.size)
        for ((paneId, rect) in bounds) {
            assertTrue(rect.widthDp > 0f, "pane $paneId has no width")
            assertTrue(rect.heightDp > 0f, "pane $paneId has no height")
            assertTrue(rect.leftDp >= 0f && rect.topDp >= 0f)
            assertTrue(rect.rightDp <= container.widthDp + 0.001f)
            assertTrue(rect.bottomDp <= container.heightDp + 0.001f)
        }
        val rects = bounds.entries.toList()
        for (first in rects.indices) {
            for (second in first + 1 until rects.size) {
                val a = rects[first].value
                val b = rects[second].value
                val overlaps =
                    a.leftDp < b.rightDp && b.leftDp < a.rightDp &&
                        a.topDp < b.bottomDp && b.topDp < a.bottomDp
                assertFalse(overlaps, "${rects[first].key} overlaps ${rects[second].key}")
            }
        }
        val leafArea = bounds.values.sumOf { (it.widthDp * it.heightDp).toDouble() }
        assertTrue(leafArea <= container.widthDp.toDouble() * container.heightDp)
    }

    // ---------------- split / join / swap ----------------

    @Test
    fun splitPane_viewportAndTimelineDefaultSiblingToInspector() {
        val viewportBase = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)
        val viewportSplit = viewportBase.splitPane("pane-viewport", BspSplitAxis.VERTICAL) as WorkspaceBspNode.Split
        assertEquals("pane-viewport", (viewportSplit.first as WorkspaceBspNode.Leaf).paneId)
        assertEquals(WorkspacePaneType.INSPECTOR_FX, (viewportSplit.second as WorkspaceBspNode.Leaf).type)

        val timelineBase = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE)
        val timelineSplit = timelineBase.splitPane("pane-timeline", BspSplitAxis.HORIZONTAL) as WorkspaceBspNode.Split
        assertEquals(WorkspacePaneType.INSPECTOR_FX, (timelineSplit.second as WorkspaceBspNode.Leaf).type)

        // splitting a non-defaulted pane keeps its id but applies an explicit type
        val explicit =
            viewportSplit.splitPane(
                paneId = "pane-1",
                axis = BspSplitAxis.HORIZONTAL,
                newType = WorkspacePaneType.AUDIO_MIXER,
            )
        assertEquals(WorkspacePaneType.AUDIO_MIXER, explicit.findLeaf("pane-2")?.type)
    }

    @Test
    fun splitPane_generatesDeterministicCollisionFreeIds() {
        var tree: WorkspaceBspNode = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)
        tree = tree.splitPane("pane-viewport")
        tree = tree.splitPane("pane-1")
        tree = tree.splitPane("pane-2")
        val paneIds = tree.allLeaves().map { it.paneId }
        assertEquals(paneIds.size, paneIds.toSet().size)
        assertEquals(listOf("pane-viewport", "pane-1", "pane-2", "pane-3"), paneIds)
        assertNotNull(tree.findSplit("split-1"))
        assertNotNull(tree.findSplit("split-2"))
        assertNotNull(tree.findSplit("split-3"))
        // explicit ids are honoured when free
        val custom = tree.splitPane("pane-1", newPaneId = "pane-custom", newSplitId = "split-custom")
        assertNotNull(custom.findLeaf("pane-custom"))
        assertNotNull(custom.findSplit("split-custom"))
        // colliding explicit ids fall back to generated collision-free ids
        val collision = custom.splitPane("pane-custom", newPaneId = "pane-2", newSplitId = "split-1")
        assertEquals(
            collision.allLeaves().size,
            collision
                .allLeaves()
                .map { it.paneId }
                .toSet()
                .size,
        )
    }

    @Test
    fun splitPane_stopsAtMaxSixLeaves() {
        var tree: WorkspaceBspNode = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)
        repeat(10) {
            val target = tree.allLeaves().first().paneId
            if (tree.canSplitPane(target)) {
                tree = tree.splitPane(target)
            }
        }
        assertEquals(BSP_MAX_LEAVES, tree.leafCount())
        val target = tree.allLeaves().first().paneId
        assertFalse(tree.canSplitPane(target))
        assertEquals(tree, tree.splitPane(target))
        // a custom maxLeaves guard is honoured too
        val small = WorkspaceBspNode.Leaf("pane-a", WorkspacePaneType.TIMELINE)
        assertFalse(small.canSplitPane("pane-a", maxLeaves = 1))
    }

    @Test
    fun joinPane_collapsesParentSplitAndKeepsSibling() {
        val tree =
            WorkspaceBspNode
                .Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)
                .splitPane("pane-viewport", BspSplitAxis.VERTICAL)
        val joined = tree.joinPane("pane-1")
        assertIs<WorkspaceBspNode.Leaf>(joined)
        assertEquals("pane-viewport", joined.paneId)

        val nested = defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_LANDSCAPE)
        val afterJoin = nested.joinPane("pane-inspector")
        assertEquals(2, afterJoin.leafCount())
        assertNotNull(afterJoin.findLeaf("pane-viewport"))
        assertNotNull(afterJoin.findLeaf("pane-timeline"))
        assertNull(afterJoin.findLeaf("pane-inspector"))
        // unknown pane id returns the identical tree
        assertEquals(nested, nested.joinPane("pane-missing"))
        // a single leaf root cannot be joined away
        val single = WorkspaceBspNode.Leaf("pane-only", WorkspacePaneType.TIMELINE)
        assertEquals(single, single.joinPane("pane-only"))
    }

    @Test
    fun swapPaneType_preservesPaneIdAndUpdatesType() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT)
        val swapped = tree.swapPaneType("pane-timeline", WorkspacePaneType.AUDIO_MIXER)
        assertEquals(WorkspacePaneType.AUDIO_MIXER, swapped.findLeaf("pane-timeline")?.type)
        assertEquals(WorkspacePaneType.VIEWPORT, swapped.findLeaf("pane-viewport")?.type)
        assertEquals(tree.leafCount(), swapped.leafCount())
        assertEquals(tree, tree.swapPaneType("pane-missing", WorkspacePaneType.MEDIA_POOL))
    }

    // ---------------- normalization ----------------

    @Test
    fun validateAndNormalize_capsLeavesClampsRatiosAndDedupesIds() {
        val messy =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 7f,
                first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                second =
                    WorkspaceBspNode.Split(
                        splitId = "split-root",
                        axis = BspSplitAxis.HORIZONTAL,
                        ratio = Float.NaN,
                        first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.TIMELINE),
                        second = WorkspaceBspNode.Leaf("", WorkspacePaneType.MEDIA_POOL),
                    ),
            )
        val normalized = messy.validateAndNormalize()
        assertEquals(3, normalized.leafCount())
        val normalizedRoot = normalized as WorkspaceBspNode.Split
        assertEquals(BSP_MAX_RATIO, normalizedRoot.ratio)
        val normalizedInner = normalizedRoot.second as WorkspaceBspNode.Split
        assertEquals(0.5f, normalizedInner.ratio)
        val paneIds = normalized.allLeaves().map { it.paneId }
        assertEquals(paneIds.size, paneIds.toSet().size)
        assertTrue(paneIds.none { it.isBlank() })

        // 7 leaves collapse to the 6-leaf cap (and to a custom smaller cap)
        var sevenLeaves: WorkspaceBspNode = WorkspaceBspNode.Leaf("pane-0", WorkspacePaneType.VIEWPORT)
        for (index in 1..6) {
            sevenLeaves =
                WorkspaceBspNode.Split(
                    splitId = "split-$index",
                    axis = BspSplitAxis.VERTICAL,
                    ratio = 0.5f,
                    first = sevenLeaves,
                    second = WorkspaceBspNode.Leaf("pane-$index", WorkspacePaneType.TIMELINE),
                )
        }
        assertEquals(7, sevenLeaves.leafCount())
        assertEquals(BSP_MAX_LEAVES, sevenLeaves.validateAndNormalize().leafCount())
        assertEquals(3, sevenLeaves.validateAndNormalize(maxLeaves = 3).leafCount())
    }

    // ---------------- codec ----------------

    @Test
    fun codec_roundTripsAllSevenDefaultPresets() {
        for (formFactor in WorkspaceFormFactor.entries) {
            val tree = defaultWorkspaceBspTree(formFactor)
            val json = encode(formFactor, tree)
            assertTrue(json.contains("\"schemaVersion\":$BSP_SCHEMA_VERSION"))
            assertTrue(json.contains("\"formFactor\":\"${formFactor.name}\""))
            val decoded = decodeOrNull(json)
            assertNotNull(decoded, "decodeOrNull failed for $formFactor")
            assertTrue(treeEquals(tree, decoded), "round-trip mismatch for $formFactor")
            assertEquals(tree, decodeOrDefault(json, formFactor))
            // a layout saved for another form factor falls back to that form factor's preset
            val other = WorkspaceFormFactor.entries.first { it != formFactor }
            assertEquals(defaultWorkspaceBspTree(other), decodeOrDefault(json, other))
        }
        assertEquals(
            defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_PORTRAIT),
            decodeOrDefault(null, WorkspaceFormFactor.TABLET_PORTRAIT),
        )
    }

    @Test
    fun codec_rejectsMalformedJsonAndFallsBackToPreset() {
        val formFactor = WorkspaceFormFactor.STANDARD_PORTRAIT
        val good = encode(formFactor, defaultWorkspaceBspTree(formFactor))
        val malformed =
            listOf(
                "",
                "{",
                good.dropLast(1),
                "$good trailing",
                good.replace("\"ratio\":0.4600", "\"ratio\":0.4600,"),
                """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":{"kind":"leaf","paneId":"pane-x","paneType":"NOT_A_TYPE"}}""",
                """{"schemaVersion":1,"formFactor":"NOT_A_FORM_FACTOR","root":{"kind":"leaf","paneId":"pane-x","paneType":"VIEWPORT"}}""",
                """{"schemaVersion":2,"formFactor":"STANDARD_PORTRAIT","root":{"kind":"leaf","paneId":"pane-x","paneType":"VIEWPORT"}}""",
                """{"formFactor":"STANDARD_PORTRAIT","root":{"kind":"leaf","paneId":"pane-x","paneType":"VIEWPORT"}}""",
                """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":{"kind":"unknown"}}""",
            )
        for (json in malformed) {
            assertNull(decodeOrNull(json), "expected null for: $json")
            assertEquals(defaultWorkspaceBspTree(formFactor), decodeOrDefault(json, formFactor))
        }
        // bad escape sequence, unterminated string, raw control character
        assertNull(
            decodeOrNull(
                """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":{"kind":"leaf","paneId":"a\qb","paneType":"VIEWPORT"}}""",
            ),
        )
        assertNull(
            decodeOrNull(
                """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":{"kind":"leaf","paneId":"unterminated""",
            ),
        )
        assertNull(
            decodeOrNull(
                "{\"schemaVersion\":1,\"formFactor\":\"STANDARD_PORTRAIT\"," +
                    "\"root\":{\"kind\":\"leaf\",\"paneId\":\"a\u0001b\",\"paneType\":\"VIEWPORT\"}}",
            ),
        )
        // a valid document with duplicate ids is normalized rather than rejected
        val duplicated =
            """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":""" +
                """{"kind":"split","splitId":"split-root","axis":"VERTICAL","ratio":0.5,""" +
                """"first":{"kind":"leaf","paneId":"pane-x","paneType":"VIEWPORT"},""" +
                """"second":{"kind":"leaf","paneId":"pane-x","paneType":"TIMELINE"}}}"""
        val normalized = assertNotNull(decodeOrNull(duplicated))
        assertEquals(
            2,
            normalized
                .allLeaves()
                .map { it.paneId }
                .toSet()
                .size,
        )
    }

    @Test
    fun codec_depthGuardRejectsNestingBeyond32() {
        val deep =
            buildString {
                repeat(BSP_JSON_MAX_DEPTH + 2) { append("{\"a\":") }
                append("1")
                repeat(BSP_JSON_MAX_DEPTH + 2) { append('}') }
            }
        assertNull(decodeOrNull(deep))
        assertEquals(
            defaultWorkspaceBspTree(WorkspaceFormFactor.PHONE_LANDSCAPE),
            decodeOrDefault(deep, WorkspaceFormFactor.PHONE_LANDSCAPE),
        )
        assertEquals(emptyList<BspCustomPreset>(), decodeCustomPresets(deep))

        // a schema-valid layout with a 31-split-deep root is rejected by the depth guard
        val tooDeep = layoutWithNestedSplits(31)
        assertNull(decodeOrNull(tooDeep))
        assertEquals(
            defaultWorkspaceBspTree(WorkspaceFormFactor.STANDARD_PORTRAIT),
            decodeOrDefault(tooDeep, WorkspaceFormFactor.STANDARD_PORTRAIT),
        )
        // shallower trees still decode and normalize to the 6-leaf cap
        val decodable = assertNotNull(decodeOrNull(layoutWithNestedSplits(10)))
        assertEquals(BSP_MAX_LEAVES, decodable.leafCount())
    }

    private fun layoutWithNestedSplits(depth: Int): String {
        val root = nestedSplitNode(depth)
        return """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":$root}"""
    }

    private fun nestedSplitNode(depth: Int): String {
        if (depth <= 0) {
            return """{"kind":"leaf","paneId":"pane-deep","paneType":"VIEWPORT"}"""
        }
        return """{"kind":"split","splitId":"split-$depth","axis":"VERTICAL","ratio":0.5,""" +
            """"first":${nestedSplitNode(
                depth - 1,
            )},"second":{"kind":"leaf","paneId":"pane-b-$depth","paneType":"TIMELINE"}}"""
    }

    @Test
    fun codec_writeAtomicPersistsAndReadOrDefaultRestores() {
        val directory = Files.createTempDirectory("bsp-layout-test").toFile()
        try {
            val formFactor = WorkspaceFormFactor.TABLET_PORTRAIT
            val tree = defaultWorkspaceBspTree(formFactor)
            writeAtomic(directory, formFactor, tree)
            val file = layoutFile(directory, formFactor)
            assertEquals("bsp_tablet_portrait.json", file.name)
            assertTrue(file.isFile)
            assertEquals(tree, readOrDefault(directory, formFactor))
            // temp files are cleaned up
            assertEquals(listOf(file.name), directory.list()!!.toList())
            // corrupt content falls back to the canonical preset
            file.writeText("{not json")
            assertEquals(defaultWorkspaceBspTree(formFactor), readOrDefault(directory, formFactor))
            // missing file/directory falls back too
            assertEquals(defaultWorkspaceBspTree(formFactor), readOrDefault(File(directory, "missing"), formFactor))
        } finally {
            directory.deleteRecursively()
        }
    }

    // ---------------- custom saved presets ----------------

    @Test
    fun customPresets_rfc8259RoundTripWithEscapedAndUnicodeNames() {
        val formFactor = WorkspaceFormFactor.PHONE_LANDSCAPE
        val tree = defaultWorkspaceBspTree(formFactor)
        val presets =
            listOf(
                BspCustomPreset("preset-1", "Quote \" and \\ backslash", formFactor, tree, 1000L),
                BspCustomPreset("preset-2", "Ünïcode ✂ 日本語 \n newline", formFactor, tree, 2000L),
                BspCustomPreset("preset-3", "Tab\tname", formFactor, tree, 3000L),
            )
        val json = encodeCustomPresets(presets)
        val decoded = decodeCustomPresets(json)
        assertEquals(3, decoded.size)
        assertEquals(listOf("preset-1", "preset-2", "preset-3"), decoded.map { it.id })
        assertEquals("Quote \" and \\ backslash", decoded[0].name)
        assertTrue(decoded[1].name.contains("日本語"))
        assertTrue(decoded[1].name.contains("✂"))
        assertFalse(decoded[1].name.contains('\n'))
        assertEquals("Tab name", decoded[2].name)
        assertEquals(formFactor, decoded[0].formFactor)
        assertEquals(1000L, decoded[0].savedAtEpochMs)
        assertEquals(3, decodeCustomPresets(json, expectedFormFactor = formFactor).size)
        assertEquals(0, decodeCustomPresets(json, expectedFormFactor = WorkspaceFormFactor.DESKTOP_EXPANDED).size)
        assertEquals(emptyList<BspCustomPreset>(), decodeCustomPresets("{corrupt"))
    }

    @Test
    fun customPresets_skipsCorruptDedupesByIdAndCapsNewest12() {
        val formFactor = WorkspaceFormFactor.TABLET_LANDSCAPE
        val otherFormFactor = WorkspaceFormFactor.DESKTOP_EXPANDED
        val root = defaultWorkspaceBspTree(formFactor)
        val presets =
            buildList {
                add(BspCustomPreset("dup", "old", formFactor, root, 100L))
                add(BspCustomPreset("dup", "new", formFactor, root, 1014L))
                add(BspCustomPreset("", "blank-id", formFactor, root, 600L))
                add(
                    BspCustomPreset(
                        "other-ff",
                        "other",
                        otherFormFactor,
                        defaultWorkspaceBspTree(otherFormFactor),
                        700L,
                    ),
                )
                for (index in 1..13) {
                    add(BspCustomPreset("keep-$index", "Preset $index", formFactor, root, 1000L + index))
                }
            }
        val decoded = decodeCustomPresets(encodeCustomPresets(presets), expectedFormFactor = formFactor)
        assertEquals(BSP_MAX_CUSTOM_PRESETS_PER_FORM_FACTOR, decoded.size)
        assertEquals("new", decoded.first { it.id == "dup" }.name)
        assertTrue(decoded.none { it.id == "other-ff" })
        assertTrue(decoded.none { it.id.isBlank() })
        assertEquals(decoded.map { it.savedAtEpochMs }.sorted(), decoded.map { it.savedAtEpochMs })
        assertEquals("dup", decoded.last().id)

        // corrupt entries are skipped cleanly while valid neighbours survive
        val rootJson = encode(formFactor, root).substringAfter("\"root\":").removeSuffix("}")
        val corrupt = """{"schemaVersion":1,"presets":[
            {"id":"ok","name":"Fine","formFactor":"TABLET_LANDSCAPE","savedAtEpochMs":1,"root":$rootJson},
            {"id":"bad-root","name":"Bad","formFactor":"TABLET_LANDSCAPE","savedAtEpochMs":2,"root":{"kind":"nope"}},
            {"id":"bad-ff","name":"Bad","formFactor":"NOPE","savedAtEpochMs":3,"root":$rootJson},
            {"id":"bad-epoch","name":"Bad","formFactor":"TABLET_LANDSCAPE","root":$rootJson}
        ]}"""
        assertEquals(listOf("ok"), decodeCustomPresets(corrupt).map { it.id })
    }

    @Test
    fun customPresets_atomicWriteWithMissingParentDirPersists() {
        val base = Files.createTempDirectory("bsp-presets-test").toFile()
        try {
            val directory = File(base, "nested/layouts")
            assertFalse(directory.exists())
            val formFactor = WorkspaceFormFactor.FOLDABLE_UNFOLDED
            val presets =
                listOf(
                    BspCustomPreset(
                        "preset-100",
                        "My Layout",
                        formFactor,
                        defaultWorkspaceBspTree(formFactor),
                        100L,
                    ),
                    BspCustomPreset(
                        "preset-200",
                        "Other Layout",
                        formFactor,
                        defaultWorkspaceBspTree(formFactor),
                        200L,
                    ),
                )
            writeCustomPresetsAtomic(directory, formFactor, presets)
            assertTrue(directory.isDirectory)
            val file = customPresetsFile(directory, formFactor)
            assertEquals("bsp_custom_presets_foldable_unfolded.json", file.name)
            assertTrue(file.isFile)
            assertEquals(listOf("preset-100", "preset-200"), readCustomPresets(directory, formFactor).map { it.id })
            // temp files are cleaned up
            assertEquals(listOf(file.name), directory.list()!!.toList())
            // missing file returns an empty list
            assertEquals(emptyList(), readCustomPresets(File(base, "absent"), formFactor))
        } finally {
            base.deleteRecursively()
        }
    }

    // ---------------- TASK-013B WS-1: 7-pane migration, slide-to-merge, split mode ----------------

    @Test
    fun codec_migratesLegacyStage3dGlslLayoutToInspectorFx() {
        val json =
            """{"schemaVersion":1,"formFactor":"STANDARD_PORTRAIT","root":""" +
                """{"kind":"split","splitId":"split-root","axis":"VERTICAL","ratio":0.46,""" +
                """"first":{"kind":"leaf","paneId":"pane-viewport","paneType":"VIEWPORT"},""" +
                """"second":{"kind":"leaf","paneId":"pane-legacy-stage","paneType":"STAGE_3D_GLSL"}}}"""
        val decoded = assertNotNull(decodeOrNull(json), "legacy STAGE_3D_GLSL layout must not be wiped")
        assertEquals(2, decoded.leafCount())
        assertEquals(WorkspacePaneType.INSPECTOR_FX, decoded.findLeaf("pane-legacy-stage")?.type)
        assertEquals(WorkspacePaneType.VIEWPORT, decoded.findLeaf("pane-viewport")?.type)
        // The migrated layout survives decodeOrDefault for its own form factor.
        assertEquals(decoded, decodeOrDefault(json, WorkspaceFormFactor.STANDARD_PORTRAIT))
    }

    @Test
    fun codec_migratesLegacyStage3dGlslCustomPresetToInspectorFx() {
        val json =
            """{"schemaVersion":1,"presets":[{"id":"legacy","name":"Legacy 3D","formFactor":""" +
                """"STANDARD_PORTRAIT","savedAtEpochMs":42,"root":""" +
                """{"kind":"leaf","paneId":"pane-stage","paneType":"STAGE_3D_GLSL"}}]}"""
        val presets = decodeCustomPresets(json, expectedFormFactor = WorkspaceFormFactor.STANDARD_PORTRAIT)
        assertEquals(1, presets.size)
        assertEquals("legacy", presets[0].id)
        assertEquals(WorkspacePaneType.INSPECTOR_FX, presets[0].root.findLeaf("pane-stage")?.type)
    }

    @Test
    fun paneTypes_canonicalCountIsSevenWithoutStage3dGlsl() {
        assertEquals(7, WorkspacePaneType.entries.size)
        assertTrue(WorkspacePaneType.entries.none { it.name == "STAGE_3D_GLSL" })
        assertEquals(
            listOf(
                "VIEWPORT",
                "TIMELINE",
                "INSPECTOR_FX",
                "MEDIA_POOL",
                "NODE_STUDIO",
                "CURVE_EDITOR",
                "AUDIO_MIXER",
            ),
            WorkspacePaneType.entries.map { it.name },
        )
    }

    @Test
    fun collapseSplit_keepFirstDropsSecondLeaf() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.COMPACT_PORTRAIT)
        val collapsed = tree.collapseSplit("split-root", keepFirst = true)
        assertIs<WorkspaceBspNode.Leaf>(collapsed)
        assertEquals("pane-viewport", collapsed.paneId)
        assertEquals(1, collapsed.leafCount())
    }

    @Test
    fun collapseSplit_keepSecondDropsFirstNestedSubtree() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_LANDSCAPE)
        val root = tree as WorkspaceBspNode.Split
        val nested = root.second as WorkspaceBspNode.Split
        val collapsed = tree.collapseSplit("split-root", keepFirst = false)
        assertEquals(nested, collapsed)
        assertEquals(2, collapsed.leafCount())
        assertNull(collapsed.findSplit("split-root"))
        assertNotNull(collapsed.findSplit("split-secondary"))
        assertNull(collapsed.findLeaf("pane-viewport"))
    }

    @Test
    fun collapseSplit_unknownSplitIdLeavesTreeUnchanged() {
        val tree = defaultWorkspaceBspTree(WorkspaceFormFactor.FOLDABLE_UNFOLDED)
        assertEquals(tree, tree.collapseSplit("split-missing", keepFirst = true))
        assertEquals(tree, tree.collapseSplit("split-missing", keepFirst = false))
    }

    @Test
    fun computeRootCoordSashRatio_exactOneToOneTrackingOnSplitAxis() {
        // available = 400 - 40 = 360px: 36px of root delta is exactly 0.1 of the split axis.
        assertEquals(0.5f, computeRootCoordSashRatio(0.4f, 36f, 400f, 40f), 1e-4f)
        assertEquals(0.6f, computeRootCoordSashRatio(0.5f, 36f, 400f, 40f), 1e-4f)
        assertEquals(0.25f, computeRootCoordSashRatio(0.5f, -90f, 400f, 40f), 1e-4f)
        // The sash thickness is excluded from the denominator (36 / 360, never 36 / 400).
        assertNotEquals(0.59f, computeRootCoordSashRatio(0.5f, 36f, 400f, 40f), 1e-4f)
    }

    @Test
    fun computeRootCoordSashRatio_nestedSplitUsesOwnAxisDenominator() {
        // A nested split measures 200px on its own axis: 30px delta over 180px available.
        val nested = computeRootCoordSashRatio(0.5f, 30f, 200f, 20f)
        assertEquals(0.5f + 30f / 180f, nested, 1e-4f)
        // The root container axis (1000px) must never be used for the nested split.
        assertNotEquals(computeRootCoordSashRatio(0.5f, 30f, 1000f, 20f), nested, 1e-4f)
    }

    @Test
    fun computeRootCoordSashRatio_nonFiniteInputsPreserveStartRatio() {
        assertEquals(0.5f, computeRootCoordSashRatio(Float.NaN, 0f, 100f, 10f), 1e-4f)
        assertEquals(0.4f, computeRootCoordSashRatio(0.4f, Float.NaN, 100f, 10f), 1e-4f)
        assertEquals(0.4f, computeRootCoordSashRatio(0.4f, 10f, Float.POSITIVE_INFINITY, 10f), 1e-4f)
        assertEquals(0.4f, computeRootCoordSashRatio(0.4f, 10f, 100f, Float.NaN), 1e-4f)
        // Out-of-window start ratios clamp to the global window before the delta is applied.
        assertEquals(BSP_MAX_RATIO, computeRootCoordSashRatio(2f, 0f, 100f, 0f), 1e-4f)
    }

    @Test
    fun resolveSlideToMergeTarget_triggersAtLowAndHighThresholds() {
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = true),
            resolveSlideToMergeTarget("split-root", BSP_SLIDE_MERGE_LOW_THRESHOLD),
        )
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = true),
            resolveSlideToMergeTarget("split-root", 0f),
        )
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = false),
            resolveSlideToMergeTarget("split-root", BSP_SLIDE_MERGE_HIGH_THRESHOLD),
        )
        assertEquals(
            BspMergePreviewTarget("split-root", collapseFirst = false),
            resolveSlideToMergeTarget("split-root", 1f),
        )
    }

    @Test
    fun resolveSlideToMergeTarget_returnsNullInsideSafeBandAndForNaN() {
        assertNull(resolveSlideToMergeTarget("split-root", 0.1401f))
        assertNull(resolveSlideToMergeTarget("split-root", 0.5f))
        assertNull(resolveSlideToMergeTarget("split-root", 0.8599f))
        assertNull(resolveSlideToMergeTarget("split-root", Float.NaN))
    }

    @Test
    fun resolvePreferredMergeKeepFirst_preservesViewportInSecondChild() {
        val viewportSecond =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE),
                second = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
            )
        assertFalse(resolvePreferredMergeKeepFirst(viewportSecond))
        val viewportFirst =
            viewportSecond.copy(
                first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                second = WorkspaceBspNode.Leaf("pane-timeline", WorkspacePaneType.TIMELINE),
            )
        assertTrue(resolvePreferredMergeKeepFirst(viewportFirst))
        // No viewport at all (or one in each child) keeps the first child.
        assertTrue(
            resolvePreferredMergeKeepFirst(
                viewportSecond.copy(second = WorkspaceBspNode.Leaf("pane-media", WorkspacePaneType.MEDIA_POOL)),
            ),
        )
        assertTrue(resolvePreferredMergeKeepFirst(viewportSecond.copy(first = viewportSecond.second)))
    }

    @Test
    fun resolveSplitModeCut_horizontalDragProducesVerticalCutAtExactRatio() {
        val cut =
            assertNotNull(
                resolveSplitModeCut(
                    startX = 10f,
                    startY = 10f,
                    currentX = 210f,
                    currentY = 20f,
                    leafWidthPx = 400f,
                    leafHeightPx = 300f,
                ),
            )
        assertEquals(BspSplitAxis.HORIZONTAL, cut.axis)
        assertEquals(210f / 400f, cut.ratio, 1e-4f)
    }

    @Test
    fun resolveSplitModeCut_verticalDragProducesHorizontalCutAtExactRatio() {
        val cut =
            assertNotNull(
                resolveSplitModeCut(
                    startX = 10f,
                    startY = 10f,
                    currentX = 20f,
                    currentY = 160f,
                    leafWidthPx = 400f,
                    leafHeightPx = 300f,
                ),
            )
        assertEquals(BspSplitAxis.VERTICAL, cut.axis)
        assertEquals(160f / 300f, cut.ratio, 1e-4f)
    }

    @Test
    fun resolveSplitModeCut_rejectsSubSlopDragAndClampsOutOfBoundsRatio() {
        // Below the 24px slop, non-finite coordinates and degenerate leaves are rejected.
        assertNull(resolveSplitModeCut(0f, 0f, 10f, 10f, 400f, 300f))
        assertNull(resolveSplitModeCut(0f, 0f, Float.NaN, 10f, 400f, 300f))
        assertNull(resolveSplitModeCut(0f, 0f, 100f, 10f, 0f, 300f))
        // Out-of-bounds cuts clamp into the global ratio window.
        val low =
            assertNotNull(resolveSplitModeCut(10f, 10f, 12f, 10f, 400f, 300f, minDragPx = 1f))
        assertEquals(BSP_MIN_RATIO, low.ratio, 1e-4f)
        val high = assertNotNull(resolveSplitModeCut(10f, 10f, 390f, 10f, 400f, 300f))
        assertEquals(BSP_MAX_RATIO, high.ratio, 1e-4f)
    }

    // ---------------- helpers ----------------

    private fun treeEquals(
        first: WorkspaceBspNode,
        second: WorkspaceBspNode,
    ): Boolean =
        when {
            first is WorkspaceBspNode.Leaf && second is WorkspaceBspNode.Leaf -> {
                first == second
            }

            first is WorkspaceBspNode.Split && second is WorkspaceBspNode.Split -> {
                first.splitId == second.splitId &&
                    first.axis == second.axis &&
                    abs(first.ratio - second.ratio) <= 0.0001f &&
                    treeEquals(first.first, second.first) &&
                    treeEquals(first.second, second.second)
            }

            else -> {
                false
            }
        }
}
