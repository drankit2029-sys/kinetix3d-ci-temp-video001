package com.kinetix3d.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * TASK-012C: the 3 curated dark themes. [storageKey] is the persisted StudioPreferencesStore
 * value; [displayName]/[subtitle] feed the Settings -> Appearance swatch cards.
 */
enum class StudioThemeId(
    val storageKey: String,
    val displayName: String,
    val subtitle: String,
) {
    OBSIDIAN_PRO("obsidian_pro", "Obsidian Pro", "Pure OLED · Cool Blue"),
    GRAPHITE_MONO("graphite_mono", "Graphite Mono", "Colorist · Achromatic"),
    CINEMA_TUNGSTEN("cinema_tungsten", "Cinema Tungsten", "Warm Darkroom · Amber"),
    ;

    companion object {
        fun fromStorageKey(key: String?): StudioThemeId = entries.firstOrNull { it.storageKey == key } ?: OBSIDIAN_PRO
    }
}

/**
 * TASK-012C: complete 2026 OLED design-token palette (144/144 WCAG 2.1 AA verified across
 * 48 pairs x 3 themes by StudioThemeContrastTest).
 */
@Immutable
data class StudioThemePalette(
    val id: StudioThemeId,
    val canvas: Color,
    val surfaceChrome: Color,
    val surfaceElevated: Color,
    val surfaceControl: Color,
    val surfaceHover: Color,
    val glassSurface: Color,
    val dividerHairline: Color,
    val glassBorder: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val rulerTickDecorative: Color,
    val accentPrimary: Color,
    val accentSoft: Color,
    val ctaBackground: Color,
    val ctaInk: Color,
    val onAccent: Color,
    val semanticSuccess: Color,
    val semanticWarn: Color,
    val semanticDanger: Color,
    val vuSafe: Color,
    val vuWarn: Color,
    val vuClip: Color,
    val scrimModal: Color,
    val trackVideo: Color = Color(0xFF1E3A5F),
    val trackAudio: Color = Color(0xFF194338),
    val trackFx: Color = Color(0xFF312659),
    val track3d: Color = Color(0xFF4A2B1D),
)

val ObsidianProPalette =
    StudioThemePalette(
        id = StudioThemeId.OBSIDIAN_PRO,
        canvas = Color(0xFF000000),
        surfaceChrome = Color(0xFF0D0E11),
        surfaceElevated = Color(0xFF15171C),
        surfaceControl = Color(0xFF1E2128),
        surfaceHover = Color(0xFF262A33),
        glassSurface = Color(0xE012141A),
        dividerHairline = Color(0x0FFFFFFF),
        glassBorder = Color(0x21FFFFFF),
        inkPrimary = Color(0xFFF5F7FA),
        inkSecondary = Color(0xFF929AA8),
        inkMuted = Color(0xFF8A92A1),
        rulerTickDecorative = Color(0xFF5B6270),
        accentPrimary = Color(0xFF5E9EFF),
        accentSoft = Color(0x295E9EFF),
        ctaBackground = Color(0xFFF5F7FA),
        ctaInk = Color(0xFF07080A),
        onAccent = Color(0xFF07080A),
        semanticSuccess = Color(0xFF4ADE80),
        semanticWarn = Color(0xFFF2B866),
        semanticDanger = Color(0xFFF07178),
        vuSafe = Color(0xFF34D399),
        vuWarn = Color(0xFFFBBF24),
        vuClip = Color(0xFFF07178),
        scrimModal = Color(0xB8000000),
    )

val GraphiteMonoPalette =
    StudioThemePalette(
        id = StudioThemeId.GRAPHITE_MONO,
        canvas = Color(0xFF07080A),
        surfaceChrome = Color(0xFF101215),
        surfaceElevated = Color(0xFF181B20),
        surfaceControl = Color(0xFF22262D),
        surfaceHover = Color(0xFF2A2F38),
        glassSurface = Color(0xE616181C),
        dividerHairline = Color(0x11FFFFFF),
        glassBorder = Color(0x24FFFFFF),
        inkPrimary = Color(0xFFF3F4F6),
        inkSecondary = Color(0xFF9CA3AF),
        inkMuted = Color(0xFF9098A5),
        rulerTickDecorative = Color(0xFF646B76),
        accentPrimary = Color(0xFFE5E7EB),
        accentSoft = Color(0x1FFFFFFF),
        ctaBackground = Color(0xFFF3F4F6),
        ctaInk = Color(0xFF090A0C),
        onAccent = Color(0xFF090A0C),
        semanticSuccess = Color(0xFF4ADE80),
        semanticWarn = Color(0xFFF2B866),
        semanticDanger = Color(0xFFF07178),
        vuSafe = Color(0xFF34D399),
        vuWarn = Color(0xFFFBBF24),
        vuClip = Color(0xFFF07178),
        scrimModal = Color(0xB807080A),
    )

val CinemaTungstenPalette =
    StudioThemePalette(
        id = StudioThemeId.CINEMA_TUNGSTEN,
        canvas = Color(0xFF070606),
        surfaceChrome = Color(0xFF110F0E),
        surfaceElevated = Color(0xFF1A1715),
        surfaceControl = Color(0xFF24201D),
        surfaceHover = Color(0xFF2E2925),
        glassSurface = Color(0xE0181412),
        dividerHairline = Color(0x11FFF4E8),
        glassBorder = Color(0x21FFF4E8),
        inkPrimary = Color(0xFFF5EFEA),
        inkSecondary = Color(0xFFA89E94),
        inkMuted = Color(0xFF9B9187),
        rulerTickDecorative = Color(0xFF6E655D),
        accentPrimary = Color(0xFFD9A76A),
        accentSoft = Color(0x29D9A76A),
        ctaBackground = Color(0xFFF5EFEA),
        ctaInk = Color(0xFF0B0908),
        onAccent = Color(0xFF0B0908),
        semanticSuccess = Color(0xFF4ADE80),
        semanticWarn = Color(0xFFF2B866),
        semanticDanger = Color(0xFFF07178),
        vuSafe = Color(0xFF34D399),
        vuWarn = Color(0xFFFBBF24),
        vuClip = Color(0xFFF07178),
        scrimModal = Color(0xB8070606),
    )

fun studioPaletteFor(id: StudioThemeId): StudioThemePalette =
    when (id) {
        StudioThemeId.OBSIDIAN_PRO -> ObsidianProPalette
        StudioThemeId.GRAPHITE_MONO -> GraphiteMonoPalette
        StudioThemeId.CINEMA_TUNGSTEN -> CinemaTungstenPalette
    }

val LocalKinetixColors = staticCompositionLocalOf { ObsidianProPalette }
val LocalReduceMotion = compositionLocalOf { false }

object StudioShapeTokens {
    val radiusXs = 4.dp
    val radiusSm = 7.dp
    val radiusMd = 10.dp
    val radiusSlider = 11.dp
    val radiusLg = 13.dp
    val radiusXl = 16.dp
    val radiusPill = 999.dp
}

val KinetixShapes =
    Shapes(
        extraSmall = RoundedCornerShape(StudioShapeTokens.radiusXs),
        small = RoundedCornerShape(StudioShapeTokens.radiusSm),
        medium = RoundedCornerShape(StudioShapeTokens.radiusMd),
        large = RoundedCornerShape(StudioShapeTokens.radiusLg),
        extraLarge = RoundedCornerShape(StudioShapeTokens.radiusXl),
    )

fun buildKinetixTypography(palette: StudioThemePalette): Typography =
    Typography(
        headlineSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                color = palette.inkPrimary,
            ),
        titleMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = palette.inkPrimary,
            ),
        bodyMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = palette.inkPrimary,
            ),
        bodySmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = palette.inkSecondary,
            ),
        labelLarge =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.2.sp,
            ),
        labelMedium =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                letterSpacing = 0.8.sp,
                color = palette.inkSecondary,
            ),
        labelSmall =
            TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                letterSpacing = 0.8.sp,
                color = palette.inkSecondary,
            ),
    )

@Composable
fun studioTimecodeStyle(color: Color = LocalKinetixColors.current.inkPrimary): TextStyle =
    TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
        color = color,
    )

// -------------------------------------------------------------------------
// TEMPORARY WAVE 1-2 COMPILE BRIDGES (DELETED BY WS-D IN WAVE 3)
// -------------------------------------------------------------------------
@Deprecated("Use LocalKinetixColors.current.canvas")
val ObsidianCanvas: Color = ObsidianProPalette.canvas

@Deprecated("Use LocalKinetixColors.current.surfaceChrome")
val ObsidianPanel: Color = ObsidianProPalette.surfaceChrome

@Deprecated("Use LocalKinetixColors.current.surfaceElevated")
val ObsidianCard: Color = ObsidianProPalette.surfaceElevated

@Deprecated("Use LocalKinetixColors.current.surfaceControl")
val ObsidianElevated: Color = ObsidianProPalette.surfaceControl

@Deprecated("Use LocalKinetixColors.current.dividerHairline")
val ObsidianHairline: Color = ObsidianProPalette.dividerHairline

@Deprecated("Use LocalKinetixColors.current.accentPrimary")
val KinetixCyan: Color = ObsidianProPalette.accentPrimary

@Deprecated("Use LocalKinetixColors.current.onAccent")
val KinetixOnCyan: Color = ObsidianProPalette.onAccent

@Deprecated("Use LocalKinetixColors.current.semanticWarn")
val KinetixAmber: Color = ObsidianProPalette.semanticWarn

@Deprecated("Use LocalKinetixColors.current.semanticDanger")
val KinetixDanger: Color = ObsidianProPalette.semanticDanger

@Deprecated("Use LocalKinetixColors.current.inkPrimary")
val InkPrimary: Color = ObsidianProPalette.inkPrimary

@Deprecated("Use LocalKinetixColors.current.inkSecondary")
val InkSecondary: Color = ObsidianProPalette.inkSecondary

@Deprecated("Use LocalKinetixColors.current.inkMuted")
val InkMuted: Color = ObsidianProPalette.inkMuted

@Deprecated("Use studioTimecodeStyle()")
val KinetixTimecodeStyle =
    TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
        color = ObsidianProPalette.inkPrimary,
    )
// -------------------------------------------------------------------------

object StudioMotion {
    val StandardEasing = CubicBezierEasing(0.22f, 1.00f, 0.36f, 1.00f)
    val EnterEasing = CubicBezierEasing(0.05f, 0.70f, 0.10f, 1.00f)
    val ExitEasing = CubicBezierEasing(0.30f, 0.00f, 0.80f, 0.15f)

    fun <T> tactilePressSpring(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = Spring.StiffnessMedium)

    fun <T> spatialReflowSpring(): SpringSpec<T> = spring(dampingRatio = 0.92f, stiffness = Spring.StiffnessMediumLow)

    // Reserved strictly for non-Viewport BSP splits (downstream BSP task); Viewport splits use a
    // 1-frame snap to avoid EGLSurface resize storms.
    fun <T> sashResetSpring(): SpringSpec<T> = spring(dampingRatio = 0.95f, stiffness = 300f)

    fun <T> detentSpring(): SpringSpec<T> = spring(dampingRatio = 1.0f, stiffness = Spring.StiffnessMedium)

    const val MICRO_MS = 90
    const val SHORT_MS = 150
    const val MEDIUM_MS = 180
    const val SHEET_IN_MS = 240
    const val SHEET_OUT_MS = 180
}

@Composable
fun <T> studioMotionSpec(normalSpec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
    if (LocalReduceMotion.current) snap() else normalSpec

private fun StudioThemePalette.toMaterialColorScheme() =
    darkColorScheme(
        primary = accentPrimary,
        onPrimary = onAccent,
        primaryContainer = surfaceControl,
        onPrimaryContainer = inkPrimary,
        secondary = semanticWarn,
        onSecondary = onAccent,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = inkPrimary,
        tertiary = accentPrimary,
        onTertiary = onAccent,
        background = canvas,
        onBackground = inkPrimary,
        surface = surfaceChrome,
        onSurface = inkPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = inkSecondary,
        surfaceContainer = surfaceElevated,
        surfaceContainerHigh = surfaceControl,
        surfaceContainerHighest = surfaceHover,
        surfaceContainerLow = surfaceChrome,
        surfaceContainerLowest = canvas,
        outline = dividerHairline,
        outlineVariant = dividerHairline,
        error = semanticDanger,
        onError = onAccent,
        errorContainer = semanticDanger.copy(alpha = 0.16f),
        onErrorContainer = inkPrimary,
        inverseSurface = ctaBackground,
        inverseOnSurface = ctaInk,
        inversePrimary = accentPrimary,
        scrim = scrimModal,
    )

@Composable
fun KinetixTheme(
    themeId: StudioThemeId = StudioThemeId.OBSIDIAN_PRO,
    reduceMotionOverride: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val palette = remember(themeId) { studioPaletteFor(themeId) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val osReduceMotionState =
        remember(context) {
            mutableStateOf(readAnimatorDurationScaleZero(context))
        }
    DisposableEffect(context, lifecycleOwner) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    osReduceMotionState.value = readAnimatorDurationScaleZero(context)
                }
            }
        runCatching { resolver.registerContentObserver(uri, false, observer) }
        val lifeObserver =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    osReduceMotionState.value = readAnimatorDurationScaleZero(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(lifeObserver)
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
            lifecycleOwner.lifecycle.removeObserver(lifeObserver)
        }
    }
    val effectiveReduceMotion = reduceMotionOverride ?: osReduceMotionState.value
    val colorScheme = remember(palette) { palette.toMaterialColorScheme() }
    val typography = remember(palette) { buildKinetixTypography(palette) }
    CompositionLocalProvider(
        LocalKinetixColors provides palette,
        LocalReduceMotion provides effectiveReduceMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = KinetixShapes,
            content = content,
        )
    }
}

internal fun readAnimatorDurationScaleZero(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)
