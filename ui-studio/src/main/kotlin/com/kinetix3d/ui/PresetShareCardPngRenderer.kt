/*
 * Kinetix3D Studio — :ui-studio
 * Branded Obsidian 1080x1350 preset share-card PNG renderer. Writes to
 * cacheDir/share_cards/ (P0-0 file_paths.xml) and shares via FileProvider
 * ACTION_SEND (image/png). No new permissions.
 */

package com.kinetix3d.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.core.content.FileProvider
import com.kinetix3d.model.QrMatrix
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

object PresetShareCardPngRenderer {
    const val CARD_WIDTH: Int = 1080
    const val CARD_HEIGHT: Int = 1350
    private const val QR_AREA_PX: Int = 680
    private const val QUIET_MODULES: Int = 4

    fun renderCardBitmap(
        context: Context,
        matrix: QrMatrix,
        title: String,
        creatorHandle: String,
        shareUrl: String,
    ): File {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val cardFile =
            try {
                val canvas = Canvas(bitmap)
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF090B0E.toInt() }
                canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), bgPaint)

                val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF22D3EE.toInt() }
                canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), 10f, accentPaint)

                val titlePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFFF1F5F9.toInt()
                        textSize = 54f
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    }
                val handlePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFF22D3EE.toInt()
                        textSize = 36f
                        typeface = Typeface.SANS_SERIF
                    }
                val safeTitle = title.ifBlank { "Untitled preset" }
                drawFittedText(canvas, safeTitle, 64f, 110f, CARD_WIDTH - 128f, titlePaint)
                drawFittedText(canvas, creatorHandle, 64f, 168f, CARD_WIDTH - 128f, handlePaint)

                drawQr(canvas, matrix)

                val footerPaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFF64748B.toInt()
                        textSize = 30f
                        typeface = Typeface.SANS_SERIF
                    }
                val footer = "KINETIX3D STUDIO"
                val footerW = footerPaint.measureText(footer)
                canvas.drawText(footer, (CARD_WIDTH - footerW) / 2f, CARD_HEIGHT - 64f, footerPaint)

                val dir = File(context.cacheDir, "share_cards")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "kinetix_preset_${System.currentTimeMillis()}.png")
                try {
                    val ok =
                        file.outputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    if (!ok) throw IOException("Failed to compress share card PNG")
                } catch (t: Throwable) {
                    runCatching { file.delete() }
                    throw t
                }
                file
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        Log.i("KinetixWorkflow", "share_card_png_exported url=$shareUrl")
        return cardFile
    }

    fun shareCardPng(
        context: Context,
        file: File,
    ) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        context.startActivity(Intent.createChooser(intent, "Share preset card"))
    }

    private fun drawQr(
        canvas: Canvas,
        matrix: QrMatrix,
    ) {
        val qrLeft = (CARD_WIDTH - QR_AREA_PX) / 2
        val qrTop = 240
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        canvas.drawRect(
            qrLeft.toFloat(),
            qrTop.toFloat(),
            (qrLeft + QR_AREA_PX).toFloat(),
            (qrTop + QR_AREA_PX).toFloat(),
            white,
        )
        val black = Paint().apply { color = 0xFF000000.toInt() }
        val totalModules = matrix.size + 2 * QUIET_MODULES
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix[x, y]) continue
                val x0 = qrLeft + ((x + QUIET_MODULES) * QR_AREA_PX.toFloat() / totalModules).roundToInt()
                val x1 = qrLeft + ((x + QUIET_MODULES + 1) * QR_AREA_PX.toFloat() / totalModules).roundToInt()
                val y0 = qrTop + ((y + QUIET_MODULES) * QR_AREA_PX.toFloat() / totalModules).roundToInt()
                val y1 = qrTop + ((y + QUIET_MODULES + 1) * QR_AREA_PX.toFloat() / totalModules).roundToInt()
                canvas.drawRect(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), black)
            }
        }
    }

    private fun drawFittedText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint,
    ) {
        var rendered = text
        while (rendered.isNotEmpty() && paint.measureText(rendered) > maxWidth) {
            rendered = rendered.dropLast(1)
        }
        if (rendered.length < text.length && rendered.isNotEmpty()) {
            rendered = rendered.dropLast(1) + "…"
        }
        canvas.drawText(rendered, x, y, paint)
    }
}
