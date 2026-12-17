package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.ui.inspector.StudioMediaPoolSlot
import com.kinetix3d.ui.state.StatusBannerEvent
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-042 WS-2: status-banner live region + media-pool row 48.dp/labels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task042StatusBannerAndMediaPoolA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config[SemanticsActions.OnClick].label == label
        }

    private fun holderWithPool(): StudioStateHolder {
        val holder = StudioStateHolder(demoProjectState())
        val asset =
            MediaAssetDescriptor(
                assetId = "asset-1",
                uri = "content://media/clip-1.mp4",
                mimeType = "video/mp4",
                sizeBytes = 1024L,
                kind = AssetKind.VIDEO,
                name = "clip-1.mp4",
            )
        holder.timeline.demoState =
            holder.timeline.demoState.copy(mediaPool = persistentMapOf(asset.assetId to asset))
        return holder
    }

    private fun setMediaPool(width: Int) {
        val holder = holderWithPool()
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(width.dp).fillMaxSize()) {
                    StudioMediaPoolSlot(
                        modifier = Modifier.fillMaxSize(),
                        holder = holder,
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
    }

    @Test
    fun `status banner is a polite live-region button with dismiss label and 48dp floor`() {
        val banner = mutableStateOf<StatusBannerEvent?>(StatusBannerEvent(seq = 1L, message = "Saved"))
        composeRule.setContent {
            KinetixTheme { StudioStatusBanner(bannerEventState = banner) }
        }
        composeRule
            .onNodeWithText("Saved")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(hasOnClickLabel("Dismiss status message"))
    }

    @Test
    fun `status banner dismiss clears the message`() {
        val banner = mutableStateOf<StatusBannerEvent?>(StatusBannerEvent(seq = 2L, message = "Exported"))
        composeRule.setContent {
            KinetixTheme { StudioStatusBanner(bannerEventState = banner) }
        }
        composeRule.onNodeWithText("Exported").performClick()
        composeRule.onNodeWithText("Exported").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp-420dpi")
    fun `status banner keeps its 48dp target at 360dp square`() {
        val banner = mutableStateOf<StatusBannerEvent?>(StatusBannerEvent(seq = 3L, message = "Compact"))
        composeRule.setContent {
            KinetixTheme { StudioStatusBanner(bannerEventState = banner) }
        }
        composeRule.onNodeWithText("Compact").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun `media pool row exposes preview label and 48dp height at 360dp`() {
        setMediaPool(360)
        composeRule
            .onNodeWithText("clip-1")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Preview clip-1"))
    }

    @Test
    fun `media pool row exposes preview label and 48dp height at 840dp`() {
        setMediaPool(840)
        composeRule
            .onNodeWithText("clip-1")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Preview clip-1"))
    }
}
