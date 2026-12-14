package com.kinetix3d.ui.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object StudioIcons {
    // Core (material-icons-core only)
    val PlayArrow: ImageVector = Icons.Rounded.PlayArrow
    val Add: ImageVector = Icons.Rounded.Add
    val Delete: ImageVector = Icons.Rounded.Delete
    val Close: ImageVector = Icons.Rounded.Close
    val Settings: ImageVector = Icons.Rounded.Settings
    val Check: ImageVector = Icons.Rounded.Check
    val MoreVert: ImageVector = Icons.Rounded.MoreVert
    val Search: ImageVector = Icons.Rounded.Search
    val Info: ImageVector = Icons.Rounded.Info
    val Warning: ImageVector = Icons.Rounded.Warning

    // TASK-012C: unified dropdown / disclosure chevron (rounded 1.9f stroke, 24.dp viewport).
    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 9.5f)
                lineTo(12f, 15f)
                lineTo(17.5f, 9.5f)
            }
        }
    }

    // Custom NLE glyphs (24dp viewport)
    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 5f)
                lineTo(10f, 5f)
                lineTo(10f, 19f)
                lineTo(6f, 19f)
                close()
                moveTo(14f, 5f)
                lineTo(18f, 5f)
                lineTo(18f, 19f)
                lineTo(14f, 19f)
                close()
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        icon("VolumeUp") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 9f)
                lineTo(7f, 9f)
                lineTo(12f, 4f)
                lineTo(12f, 20f)
                lineTo(7f, 15f)
                lineTo(3f, 15f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                moveTo(15f, 9f)
                curveTo(16.5f, 10.5f, 16.5f, 13.5f, 15f, 15f)
                moveTo(18f, 6.5f)
                curveTo(20.5f, 9f, 20.5f, 15f, 18f, 17.5f)
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 9f)
                lineTo(7f, 9f)
                lineTo(12f, 4f)
                lineTo(12f, 20f)
                lineTo(7f, 15f)
                lineTo(3f, 15f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(15f, 9f)
                lineTo(21f, 15f)
                moveTo(21f, 9f)
                lineTo(15f, 15f)
            }
        }
    }

    val Fullscreen: ImageVector by lazy {
        icon("Fullscreen") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 9f)
                lineTo(4f, 4f)
                lineTo(9f, 4f)
                moveTo(15f, 4f)
                lineTo(20f, 4f)
                lineTo(20f, 9f)
                moveTo(20f, 15f)
                lineTo(20f, 20f)
                lineTo(15f, 20f)
                moveTo(9f, 20f)
                lineTo(4f, 20f)
                lineTo(4f, 15f)
            }
        }
    }

    val FullscreenExit: ImageVector by lazy {
        icon("FullscreenExit") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 4f)
                lineTo(9f, 9f)
                lineTo(4f, 9f)
                moveTo(15f, 9f)
                lineTo(20f, 9f)
                lineTo(20f, 4f)
                moveTo(20f, 15f)
                lineTo(15f, 15f)
                lineTo(15f, 20f)
                moveTo(4f, 15f)
                lineTo(9f, 15f)
                lineTo(9f, 20f)
            }
        }
    }

    val ZoomIn: ImageVector by lazy {
        icon("ZoomIn") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(11f, 5f)
                lineTo(11f, 13f)
                moveTo(7f, 9f)
                lineTo(15f, 9f)
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
                moveTo(11f, 3f)
                curveTo(14.3f, 3f, 17f, 5.7f, 17f, 9f)
                curveTo(17f, 12.3f, 14.3f, 15f, 11f, 15f)
                curveTo(7.7f, 15f, 5f, 12.3f, 5f, 9f)
                curveTo(5f, 5.7f, 7.7f, 3f, 11f, 3f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(15.5f, 13.5f)
                lineTo(20f, 18f)
            }
        }
    }

    val ZoomOut: ImageVector by lazy {
        icon("ZoomOut") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(7f, 9f)
                lineTo(15f, 9f)
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f) {
                moveTo(11f, 3f)
                curveTo(14.3f, 3f, 17f, 5.7f, 17f, 9f)
                curveTo(17f, 12.3f, 14.3f, 15f, 11f, 15f)
                curveTo(7.7f, 15f, 5f, 12.3f, 5f, 9f)
                curveTo(5f, 5.7f, 7.7f, 3f, 11f, 3f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(15.5f, 13.5f)
                lineTo(20f, 18f)
            }
        }
    }

    val FitScreen: ImageVector by lazy {
        icon("FitScreen") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 7f)
                lineTo(3f, 5f)
                lineTo(6f, 5f)
                moveTo(18f, 5f)
                lineTo(21f, 5f)
                lineTo(21f, 7f)
                moveTo(21f, 17f)
                lineTo(21f, 19f)
                lineTo(18f, 19f)
                moveTo(6f, 19f)
                lineTo(3f, 19f)
                lineTo(3f, 17f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 8f)
                lineTo(17f, 8f)
                lineTo(17f, 16f)
                lineTo(7f, 16f)
                close()
            }
        }
    }

    val Scissors: ImageVector by lazy {
        icon("Scissors") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                moveTo(7.5f, 7.5f)
                lineTo(20f, 17f)
                moveTo(7.5f, 16.5f)
                lineTo(20f, 7f)
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f) {
                moveTo(5.5f, 5f)
                curveTo(6.9f, 5f, 8f, 6.1f, 8f, 7.5f)
                curveTo(8f, 8.9f, 6.9f, 10f, 5.5f, 10f)
                curveTo(4.1f, 10f, 3f, 8.9f, 3f, 7.5f)
                curveTo(3f, 6.1f, 4.1f, 5f, 5.5f, 5f)
                close()
                moveTo(5.5f, 14f)
                curveTo(6.9f, 14f, 8f, 15.1f, 8f, 16.5f)
                curveTo(8f, 17.9f, 6.9f, 19f, 5.5f, 19f)
                curveTo(4.1f, 19f, 3f, 17.9f, 3f, 16.5f)
                curveTo(3f, 15.1f, 4.1f, 14f, 5.5f, 14f)
                close()
            }
        }
    }

    val DetachAudio: ImageVector by lazy {
        icon("DetachAudio") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 6f)
                lineTo(13f, 6f)
                lineTo(13f, 13f)
                lineTo(3f, 13f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(16f, 9f)
                lineTo(18f, 9f)
                lineTo(18f, 16f)
                lineTo(16f, 16f)
                close()
                moveTo(18f, 9f)
                lineTo(21f, 8f)
                lineTo(21f, 10f)
                lineTo(18f, 11f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(14.5f, 16f)
                curveTo(14.5f, 17.1f, 15.4f, 18f, 16.5f, 18f)
                curveTo(17.6f, 18f, 18.5f, 17.1f, 18.5f, 16f)
                curveTo(18.5f, 14.9f, 17.6f, 14f, 16.5f, 14f)
                curveTo(15.4f, 14f, 14.5f, 14.9f, 14.5f, 16f)
                close()
            }
        }
    }

    val MarkerFlag: ImageVector by lazy {
        icon("MarkerFlag") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 4f)
                lineTo(6f, 20f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 5f)
                lineTo(18f, 5f)
                lineTo(15f, 9f)
                lineTo(18f, 13f)
                lineTo(6f, 13f)
                close()
            }
        }
    }

    val Undo: ImageVector by lazy {
        icon("Undo") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8f, 7f)
                lineTo(4f, 11f)
                lineTo(8f, 15f)
                moveTo(4f, 11f)
                lineTo(14f, 11f)
                curveTo(17f, 11f, 20f, 13f, 20f, 16f)
                curveTo(20f, 19f, 17.5f, 20f, 15f, 20f)
            }
        }
    }

    val Redo: ImageVector by lazy {
        icon("Redo") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16f, 7f)
                lineTo(20f, 11f)
                lineTo(16f, 15f)
                moveTo(20f, 11f)
                lineTo(10f, 11f)
                curveTo(7f, 11f, 4f, 13f, 4f, 16f)
                curveTo(4f, 19f, 6.5f, 20f, 9f, 20f)
            }
        }
    }

    val TrimIn: ImageVector by lazy {
        icon("TrimIn") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(7f, 5f)
                lineTo(7f, 19f)
                moveTo(11f, 9f)
                lineTo(15f, 12f)
                lineTo(11f, 15f)
                moveTo(15f, 12f)
                lineTo(20f, 12f)
            }
        }
    }

    val TrimOut: ImageVector by lazy {
        icon("TrimOut") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(17f, 5f)
                lineTo(17f, 19f)
                moveTo(13f, 9f)
                lineTo(9f, 12f)
                lineTo(13f, 15f)
                moveTo(9f, 12f)
                lineTo(4f, 12f)
            }
        }
    }

    val Layers: ImageVector by lazy {
        icon("Layers") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 4f)
                lineTo(21f, 9f)
                lineTo(12f, 14f)
                lineTo(3f, 9f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 13f)
                lineTo(12f, 17f)
                lineTo(19f, 13f)
                moveTo(5f, 16.5f)
                lineTo(12f, 20.5f)
                lineTo(19f, 16.5f)
            }
        }
    }

    val Sliders: ImageVector by lazy {
        icon("Sliders") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 7f)
                lineTo(20f, 7f)
                moveTo(4f, 12f)
                lineTo(20f, 12f)
                moveTo(4f, 17f)
                lineTo(20f, 17f)
            }
            path(fill = SolidColor(Color.Black)) {
                circle(8f, 7f, 2f)
                circle(15f, 12f, 2f)
                circle(10f, 17f, 2f)
            }
        }
    }

    val Filmstrip: ImageVector by lazy {
        icon("Filmstrip") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 5f)
                lineTo(21f, 5f)
                lineTo(21f, 19f)
                lineTo(3f, 19f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(5f, 7f)
                lineTo(7f, 7f)
                lineTo(7f, 9f)
                lineTo(5f, 9f)
                close()
                moveTo(5f, 11f)
                lineTo(7f, 11f)
                lineTo(7f, 13f)
                lineTo(5f, 13f)
                close()
                moveTo(5f, 15f)
                lineTo(7f, 15f)
                lineTo(7f, 17f)
                lineTo(5f, 17f)
                close()
                moveTo(17f, 7f)
                lineTo(19f, 7f)
                lineTo(19f, 9f)
                lineTo(17f, 9f)
                close()
                moveTo(17f, 11f)
                lineTo(19f, 11f)
                lineTo(19f, 13f)
                lineTo(17f, 13f)
                close()
                moveTo(17f, 15f)
                lineTo(19f, 15f)
                lineTo(19f, 17f)
                lineTo(17f, 17f)
                close()
            }
        }
    }

    val ExportShare: ImageVector by lazy {
        icon("ExportShare") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(12f, 14f)
                moveTo(8f, 7f)
                lineTo(12f, 3f)
                lineTo(16f, 7f)
                moveTo(5f, 14f)
                lineTo(5f, 19f)
                lineTo(19f, 19f)
                lineTo(19f, 14f)
            }
        }
    }

    val CpuChip: ImageVector by lazy {
        icon("CpuChip") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7f, 7f)
                lineTo(17f, 7f)
                lineTo(17f, 17f)
                lineTo(7f, 17f)
                close()
                moveTo(9.5f, 9.5f)
                lineTo(14.5f, 9.5f)
                lineTo(14.5f, 14.5f)
                lineTo(9.5f, 14.5f)
                close()
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.4f, strokeLineCap = StrokeCap.Round) {
                moveTo(10f, 4f)
                lineTo(10f, 7f)
                moveTo(14f, 4f)
                lineTo(14f, 7f)
                moveTo(10f, 17f)
                lineTo(10f, 20f)
                moveTo(14f, 17f)
                lineTo(14f, 20f)
                moveTo(4f, 10f)
                lineTo(7f, 10f)
                moveTo(4f, 14f)
                lineTo(7f, 14f)
                moveTo(17f, 10f)
                lineTo(20f, 10f)
                moveTo(17f, 14f)
                lineTo(20f, 14f)
            }
        }
    }

    val SkipPrevious: ImageVector by lazy {
        icon("SkipPrevious") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 5f)
                lineTo(8f, 5f)
                lineTo(8f, 19f)
                lineTo(6f, 19f)
                close()
                moveTo(19f, 5f)
                lineTo(9f, 12f)
                lineTo(19f, 19f)
                close()
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        icon("SkipNext") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(16f, 5f)
                lineTo(18f, 5f)
                lineTo(18f, 19f)
                lineTo(16f, 19f)
                close()
                moveTo(5f, 5f)
                lineTo(15f, 12f)
                lineTo(5f, 19f)
                close()
            }
        }
    }

    // TASK-009A §2.3: distinct clipboard glyphs so every action pill reads uniquely.
    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Back document.
                moveTo(8f, 8f)
                lineTo(8f, 4f)
                lineTo(19f, 4f)
                lineTo(19f, 15f)
                lineTo(15f, 15f)
                // Front document.
                moveTo(5f, 9f)
                lineTo(5f, 20f)
                lineTo(15f, 20f)
                lineTo(15f, 9f)
                close()
            }
        }
    }

    val Paste: ImageVector by lazy {
        icon("Paste") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Clipboard sheet.
                moveTo(6f, 5f)
                lineTo(18f, 5f)
                lineTo(18f, 21f)
                lineTo(6f, 21f)
                close()
                // Clip at the top.
                moveTo(9f, 3f)
                lineTo(15f, 3f)
                lineTo(15f, 7f)
                lineTo(9f, 7f)
                close()
                // Pasted sheet lines.
                moveTo(9f, 12f)
                lineTo(15f, 12f)
                moveTo(9f, 16f)
                lineTo(15f, 16f)
            }
        }
    }

    // TASK-010 P0-C glyphs.
    val TextTitle: ImageVector by lazy {
        icon("TextTitle") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                lineTo(20f, 5f)
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(8f, 19f)
                lineTo(16f, 19f)
            }
        }
    }

    val EyeOpen: ImageVector by lazy {
        icon("EyeOpen") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(2f, 12f)
                curveTo(6f, 5.5f, 18f, 5.5f, 22f, 12f)
                curveTo(18f, 18.5f, 6f, 18.5f, 2f, 12f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                circle(12f, 12f, 3f)
            }
        }
    }

    val EyeClosed: ImageVector by lazy {
        icon("EyeClosed") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(2f, 12f)
                curveTo(6f, 5.5f, 18f, 5.5f, 22f, 12f)
                curveTo(18f, 18.5f, 6f, 18.5f, 2f, 12f)
                close()
                moveTo(4f, 4f)
                lineTo(20f, 20f)
            }
        }
    }

    val Reset: ImageVector by lazy {
        icon("Reset") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                arcTo(7f, 7f, 0f, false, true, -7f, 7f)
                arcTo(7f, 7f, 0f, false, true, 7f, -7f)
                moveTo(19f, 5f)
                lineTo(19f, 10f)
                lineTo(14f, 10f)
            }
        }
    }

    val KeyframeDiamond: ImageVector by lazy {
        icon("KeyframeDiamond") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(21f, 12f)
                lineTo(12f, 21f)
                lineTo(3f, 12f)
                close()
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        icon("ArrowUp") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 19f)
                lineTo(12f, 5f)
                moveTo(5f, 12f)
                lineTo(12f, 5f)
                lineTo(19f, 12f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        icon("ArrowDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(12f, 19f)
                lineTo(19f, 12f)
            }
        }
    }

    val ShareCard: ImageVector by lazy {
        icon("ShareCard") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 3f)
                lineTo(20f, 3f)
                lineTo(20f, 21f)
                lineTo(4f, 21f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 6f)
                lineTo(11f, 6f)
                lineTo(11f, 10f)
                lineTo(7f, 10f)
                close()
                moveTo(13f, 6f)
                lineTo(17f, 6f)
                lineTo(17f, 10f)
                lineTo(13f, 10f)
                close()
                moveTo(7f, 12f)
                lineTo(11f, 12f)
                lineTo(11f, 16f)
                lineTo(7f, 16f)
                close()
                moveTo(13f, 12f)
                lineTo(17f, 12f)
                lineTo(17f, 16f)
                lineTo(13f, 16f)
                close()
            }
        }
    }

    val SplitCompare: ImageVector by lazy {
        icon("SplitCompare") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 5f)
                lineTo(21f, 5f)
                lineTo(21f, 19f)
                lineTo(3f, 19f)
                close()
                moveTo(12f, 5f)
                lineTo(12f, 19f)
            }
            path(fill = SolidColor(Color.Black)) {
                circle(7.5f, 12f, 1.8f)
                circle(16.5f, 12f, 1.8f)
            }
        }
    }

    val Code: ImageVector by lazy {
        icon("Code") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8f, 6f)
                lineTo(3f, 12f)
                lineTo(8f, 18f)
                moveTo(16f, 6f)
                lineTo(21f, 12f)
                lineTo(16f, 18f)
                moveTo(13.5f, 4f)
                lineTo(10.5f, 20f)
            }
        }
    }

    // TASK-012D: hierarchy disclosure + BSP workspace chrome glyphs (24dp viewport).
    val ArrowRight: ImageVector by lazy {
        icon("ArrowRight") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 12f)
                lineTo(19f, 12f)
                moveTo(12f, 5f)
                lineTo(19f, 12f)
                lineTo(12f, 19f)
            }
        }
    }

    val SplitHorizontal: ImageVector by lazy {
        icon("SplitHorizontal") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                lineTo(20f, 5f)
                lineTo(20f, 19f)
                lineTo(4f, 19f)
                close()
                moveTo(12f, 5f)
                lineTo(12f, 19f)
            }
        }
    }

    val SplitVertical: ImageVector by lazy {
        icon("SplitVertical") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                lineTo(20f, 5f)
                lineTo(20f, 19f)
                lineTo(4f, 19f)
                close()
                moveTo(4f, 12f)
                lineTo(20f, 12f)
            }
        }
    }

    val JoinPane: ImageVector by lazy {
        icon("JoinPane") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                lineTo(20f, 5f)
                lineTo(20f, 19f)
                lineTo(4f, 19f)
                close()
                moveTo(12f, 5f)
                lineTo(12f, 19f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(9.5f, 12f)
                lineTo(6.5f, 10f)
                lineTo(6.5f, 14f)
                close()
                moveTo(14.5f, 12f)
                lineTo(17.5f, 10f)
                lineTo(17.5f, 14f)
                close()
            }
        }
    }

    val ResetLayout: ImageVector by lazy {
        icon("ResetLayout") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                lineTo(20f, 5f)
                lineTo(20f, 19f)
                lineTo(4f, 19f)
                close()
                moveTo(12f, 5f)
                lineTo(12f, 12f)
                moveTo(12f, 12f)
                lineTo(20f, 12f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 16.5f)
                curveTo(8.2f, 13.8f, 10.4f, 11.8f, 13f, 12.2f)
                moveTo(13f, 12.2f)
                lineTo(11.4f, 9.9f)
                moveTo(13f, 12.2f)
                lineTo(10.8f, 13.4f)
            }
        }
    }

    val WorkspaceGrid: ImageVector by lazy {
        icon("WorkspaceGrid") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 4f)
                lineTo(10.5f, 4f)
                lineTo(10.5f, 10.5f)
                lineTo(4f, 10.5f)
                close()
                moveTo(13.5f, 4f)
                lineTo(20f, 4f)
                lineTo(20f, 10.5f)
                lineTo(13.5f, 10.5f)
                close()
                moveTo(4f, 13.5f)
                lineTo(10.5f, 13.5f)
                lineTo(10.5f, 20f)
                lineTo(4f, 20f)
                close()
                moveTo(13.5f, 13.5f)
                lineTo(20f, 13.5f)
                lineTo(20f, 20f)
                lineTo(13.5f, 20f)
                close()
            }
        }
    }

    // TASK-013C D-03/D-06/D-07: timeline lock / shy / snap / loop / speed / reorder glyphs.
    val Lock: ImageVector by lazy {
        icon("Lock") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(8f, 10f)
                lineTo(8f, 7.5f)
                curveTo(8f, 5.3f, 9.8f, 3.5f, 12f, 3.5f)
                curveTo(14.2f, 3.5f, 16f, 5.3f, 16f, 7.5f)
                lineTo(16f, 10f)
                moveTo(5.5f, 10f)
                lineTo(18.5f, 10f)
                lineTo(18.5f, 20f)
                lineTo(5.5f, 20f)
                close()
            }
            path(fill = SolidColor(Color.Black)) { circle(12f, 14.5f, 1.4f) }
        }
    }

    val LockOpen: ImageVector by lazy {
        icon("LockOpen") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(8f, 10f)
                lineTo(8f, 7.5f)
                curveTo(8f, 5.3f, 9.8f, 3.5f, 12f, 3.5f)
                curveTo(14.2f, 3.5f, 16f, 5.3f, 16f, 7.5f)
                moveTo(5.5f, 10f)
                lineTo(18.5f, 10f)
                lineTo(18.5f, 20f)
                lineTo(5.5f, 20f)
                close()
            }
            path(fill = SolidColor(Color.Black)) { circle(12f, 14.5f, 1.4f) }
        }
    }

    val Magnet: ImageVector by lazy {
        icon("Magnet") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 4f)
                lineTo(6f, 12f)
                curveTo(6f, 15.3f, 8.7f, 18f, 12f, 18f)
                curveTo(15.3f, 18f, 18f, 15.3f, 18f, 12f)
                lineTo(18f, 4f)
                moveTo(6f, 8f)
                lineTo(9f, 8f)
                moveTo(15f, 8f)
                lineTo(18f, 8f)
            }
        }
    }

    val Loop: ImageVector by lazy {
        icon("Loop") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(7f, 9f)
                curveTo(7f, 5.7f, 9.7f, 4f, 12f, 4f)
                lineTo(17f, 4f)
                moveTo(14.5f, 1.5f)
                lineTo(17f, 4f)
                lineTo(14.5f, 6.5f)
                moveTo(17f, 14f)
                curveTo(17f, 17.3f, 14.3f, 19f, 12f, 19f)
                lineTo(7f, 19f)
                moveTo(9.5f, 16.5f)
                lineTo(7f, 19f)
                lineTo(9.5f, 21.5f)
            }
        }
    }

    val Speed: ImageVector by lazy {
        icon("Speed") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 17f)
                curveTo(4f, 12.6f, 7.6f, 9f, 12f, 9f)
                curveTo(16.4f, 9f, 20f, 12.6f, 20f, 17f)
                moveTo(12f, 17f)
                lineTo(16f, 12.5f)
            }
            path(fill = SolidColor(Color.Black)) { circle(12f, 17f, 1.5f) }
        }
    }

    val DragHandle: ImageVector by lazy {
        icon("DragHandle") {
            path(fill = SolidColor(Color.Black)) {
                circle(10f, 6f, 1.6f)
                circle(14f, 6f, 1.6f)
                circle(10f, 12f, 1.6f)
                circle(14f, 12f, 1.6f)
                circle(10f, 18f, 1.6f)
                circle(14f, 18f, 1.6f)
            }
        }
    }
}

private fun icon(
    name: String,
    block: ImageVector.Builder.() -> Unit,
): ImageVector =
    ImageVector
        .Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block)
        .build()

private fun androidx.compose.ui.graphics.vector.PathBuilder.circle(
    cx: Float,
    cy: Float,
    r: Float,
) {
    moveTo(cx - r, cy)
    curveTo(cx - r, cy - r * 0.5523f, cx - r * 0.5523f, cy - r, cx, cy - r)
    curveTo(cx + r * 0.5523f, cy - r, cx + r, cy - r * 0.5523f, cx + r, cy)
    curveTo(cx + r, cy + r * 0.5523f, cx + r * 0.5523f, cy + r, cx, cy + r)
    curveTo(cx - r * 0.5523f, cy + r, cx - r, cy + r * 0.5523f, cx - r, cy)
    close()
}
