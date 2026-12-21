package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.inspector.PreCompInspectorCard
import com.kinetix3d.ui.state.PreCompNavigationState
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.PreCompBreadcrumbBar
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task061UiSmokeAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_061_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun precomp_breadcrumb_visibility_and_nav() {
        val nav = PreCompNavigationState(rootCompId = "root", rootLabel = "Root")
        var backClicks = 0
        val crumbClicks = mutableListOf<Int>()
        rule.setContent {
            KinetixTheme {
                PreCompBreadcrumbBar(
                    entries = nav.entries,
                    onBackClick = {
                        backClicks++
                        nav.popToParent()
                    },
                    onCrumbClick = { index ->
                        crumbClicks += index
                        nav.jumpToIndex(index)
                    },
                )
            }
        }
        rule.onNodeWithTag("precomp_breadcrumb_bar").assertDoesNotExist()
        nav.enterSubComp("child", "Child", knownCompIds = setOf("root", "child"))
        rule.waitForIdle()
        rule.onNodeWithTag("precomp_breadcrumb_bar").assertExists()
        rule
            .onNodeWithTag("precomp_crumb_1", useUnmergedTree = false)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Child")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current"))
        nav.enterSubComp("grandchild", "Grandchild", knownCompIds = setOf("root", "child", "grandchild"))
        rule.waitForIdle()
        rule.onNodeWithTag("precomp_back_button").performClick()
        rule.waitForIdle()
        assertEquals(1, backClicks)
        assertEquals("child", nav.currentCompId)
        rule.onNodeWithTag("precomp_crumb_0").performClick()
        rule.waitForIdle()
        assertTrue(crumbClicks.contains(0))
        assertEquals("root", nav.currentCompId)
        rule.onNodeWithTag("precomp_breadcrumb_bar").assertDoesNotExist()
        verifiedChecks += "precomp_breadcrumb_visibility_and_nav"
    }

    @Test
    fun precomp_inspector_collapse_and_actions() {
        var collapsed by mutableStateOf(false)
        var largeTargets by mutableStateOf(false)
        var unpacked = 0
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f),
            ) {
                KinetixTheme(largeTouchTargets = largeTargets) {
                    PreCompInspectorCard(
                        clipId = "precomp_clip_1",
                        targetCompId = "sub_comp",
                        targetCompName = "Sub Comp",
                        nestedClipCount = 3,
                        durationUs = 1_500_000L,
                        nestingDepth = 1,
                        collapseTransformations = collapsed,
                        isTargetMissing = false,
                        cycleOrDepthWarning = null,
                        isLocked = false,
                        onToggleCollapse = { collapsed = it },
                        onEnterSubComp = {},
                        onUnpackPreComp = { unpacked++ },
                        onLockedAttempt = {},
                    )
                }
            }
        }
        val switch = rule.onNodeWithTag("precomp_collapse_switch")
        switch
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Collapse Transformations"),
                ),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        switch.performClick()
        rule.waitForIdle()
        assertTrue(collapsed)
        switch.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        rule.onNodeWithTag("precomp_enter_button").assertHeightIsEqualTo(32.dp)
        rule.onNodeWithTag("precomp_unpack_button").assertHeightIsEqualTo(32.dp)
        rule.runOnIdle { largeTargets = true }
        rule.onNodeWithTag("precomp_enter_button").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("precomp_unpack_button").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("precomp_unpack_button").performClick()
        rule.onNodeWithTag("precomp_unpack_confirm_button").assertExists()
        rule.onNodeWithTag("precomp_unpack_cancel_button").performClick()
        rule.onNodeWithTag("precomp_unpack_confirm_button").assertDoesNotExist()
        assertEquals(0, unpacked)
        rule.onNodeWithTag("precomp_unpack_button").performClick()
        rule.onNodeWithTag("precomp_unpack_confirm_button").performClick()
        rule.waitForIdle()
        assertEquals(1, unpacked)
        verifiedChecks += "precomp_inspector_collapse_and_actions"
    }

    @Test
    fun precomp_inspector_warning_and_locked_states() {
        var unlockAttempts = 0
        rule.setContent {
            KinetixTheme {
                PreCompInspectorCard(
                    clipId = "precomp_clip_2",
                    targetCompId = "missing_comp",
                    targetCompName = null,
                    nestedClipCount = 0,
                    durationUs = 0L,
                    nestingDepth = 2,
                    collapseTransformations = false,
                    isTargetMissing = true,
                    cycleOrDepthWarning = "Cycle detected.",
                    isLocked = true,
                    onToggleCollapse = {},
                    onEnterSubComp = {},
                    onUnpackPreComp = {},
                    onLockedAttempt = { unlockAttempts++ },
                )
            }
        }
        rule.onNodeWithTag("precomp_warning_banner").assertExists()
        rule
            .onNodeWithText("Target composition is missing. Unlock the track to remove this clip.", substring = true)
            .assertExists()
        rule.onNodeWithText("Cycle detected.", substring = true).assertExists()
        rule.onNodeWithTag("precomp_unpack_button").assertIsNotEnabled()
        rule.onNodeWithTag("precomp_enter_button").assertIsNotEnabled()
        rule.onNodeWithTag("precomp_remove_missing_button").assertDoesNotExist()
        rule.onNodeWithTag("precomp_collapse_switch").assertIsNotEnabled()
        rule.onNodeWithTag("precomp_unlock_button").performClick()
        rule.waitForIdle()
        assertEquals(1, unlockAttempts)
        verifiedChecks += "precomp_inspector_warning_and_locked_states"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
