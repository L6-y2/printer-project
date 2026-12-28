package com.omarkamal.laserjetbridge.pcl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.omarkamal.laserjetbridge.model.FitMode
import com.omarkamal.laserjetbridge.model.Orientation
import com.omarkamal.laserjetbridge.model.PrintOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

object DocumentRenderer {

    private const val MARGIN_INCHES = 0.25

    fun renderToPcl5Stream(
        file: File,
        isPdf: Boolean,
        options: PrintOptions,
        onChunk: (ByteArray) -> Unit
    ): Int {
        val pageWidthPx = ((options.paperSize.widthInches - MARGIN_INCHES * 2) * options.dpi).roundToInt()
        val pageHeightPx = ((options.paperSize.heightInches - MARGIN_INCHES * 2) * options.dpi).roundToInt()

        val headerOut = ByteArrayOutputStream()
        Pcl5Encoder.writeJobHeader(headerOut, options)
        onChunk(headerOut.toByteArray())

        var pagesPrinted = 0

        if (isPdf) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val indices = parsePageRange(options.pageRange, renderer.pageCount)
                    for (pageIndex in indices) {
                        renderer.openPage(pageIndex).use { page ->
                            val isLandscape = options.orientation == Orientation.LANDSCAPE
                            val targetW = if (isLandscape) pageHeightPx else pageWidthPx
                            val targetH = if (isLandscape) pageWidthPx else pageHeightPx

                            val scale = if (options.fitMode == FitMode.FIT_PAGE) {
                                min(targetW.toFloat() / page.width, targetH.toFloat() / page.height)
                            } else {
                                options.dpi / 72f
                            }

                            val renderW = (page.width * scale).roundToInt().coerceAtLeast(1)
                            val renderH = (page.height * scale).roundToInt().coerceAtLeast(1)

                            val rendered = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            rendered.eraseColor(Color.WHITE)

                            val matrix = Matrix().apply {
                                postScale(scale, scale)
                                val dx = ((targetW - renderW) / 2f).coerceAtLeast(0f)
                                val dy = ((targetH - renderH) / 2f).coerceAtLeast(0f)
                                postTranslate(dx, dy)
                            }
                            page.render(rendered, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                            val finalBitmap = if (isLandscape) {
                                rotate90(rendered).also { rendered.recycle() }
                            } else {
                                rendered
                            }

                            val pageOut = ByteArrayOutputStream(64 * 1024)
                            Pcl5Encoder.writePage(pageOut, finalBitmap, options)
                            finalBitmap.recycle()
                            onChunk(pageOut.toByteArray())
                            pagesPrinted++
                        }
                    }
                }
            }
        } else {
            val decoded = decodeSampledBitmap(file, pageWidthPx.coerceAtLeast(pageHeightPx))
                ?: throw IllegalStateException("تعذر قراءة الصورة")

            val isLandscape = options.orientation == Orientation.LANDSCAPE
            val targetW = if (isLandscape) pageHeightPx else pageWidthPx
            val targetH = if (isLandscape) pageWidthPx else pageHeightPx

            val canvasBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            canvasBitmap.eraseColor(Color.WHITE)
            val canvas = Canvas(canvasBitmap)

            val scale = if (options.fitMode == FitMode.FIT_PAGE) {
                min(targetW.toFloat() / decoded.width, targetH.toFloat() / decoded.height)
            } else {
                1f
            }

            val drawW = decoded.width * scale
            val drawH = decoded.height * scale
            val left = (targetW - drawW) / 2f
            val top = (targetH - drawH) / 2f
            canvas.drawBitmap(decoded, null, RectF(left, top, left + drawW, top + drawH), Paint(Paint.FILTER_BITMAP_FLAG))
            decoded.recycle()

            val finalBitmap = if (isLandscape) {
                rotate90(canvasBitmap).also { canvasBitmap.recycle() }
            } else {
                canvasBitmap
            }

            val pageOut = ByteArrayOutputStream(64 * 1024)
            Pcl5Encoder.writePage(pageOut, finalBitmap, options)
            finalBitmap.recycle()
            onChunk(pageOut.toByteArray())
            pagesPrinted = 1
        }

        val footerOut = ByteArrayOutputStream()
        Pcl5Encoder.writeJobFooter(footerOut)
        onChunk(footerOut.toByteArray())

        return pagesPrinted
    }

    fun buildTestPagePcl5(ipAddress: String, port: Int): ByteArray {
        val options = PrintOptions(dpi = 300, dithering = false)
        val w = (7.7 * options.dpi).roundToInt()
        val h = (4.5 * options.dpi).roundToInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val canvas = Canvas(bmp)

        val borderPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawRect(20f, 20f, (w - 20).toFloat(), (h - 20).toFloat(), borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 72f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 44f
        }

        canvas.drawText("LaserJet Bridge - Test Page", 70f, 140f, titlePaint)
        canvas.drawLine(70f, 180f, (w - 70).toFloat(), 180f, borderPaint)
        canvas.drawText("Printer: HP LaserJet 1010 (USB OTG)", 70f, 270f, bodyPaint)
        canvas.drawText("Server IP: $ipAddress:$port", 70f, 350f, bodyPaint)
        canvas.drawText("Status: Connected & Ready (PCL 5)", 70f, 430f, bodyPaint)
        canvas.drawText("Copyright (c) Omar Mahmoud Kamal", 70f, 560f, bodyPaint)

        val out = ByteArrayOutputStream(64 * 1024)
        Pcl5Encoder.writeJobHeader(out, options)
        Pcl5Encoder.writePage(out, bmp, options)
        Pcl5Encoder.writeJobFooter(out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun rotate90(src: Bitmap): Bitmap {
        val m = Matrix().apply { postRotate(90f) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun decodeSampledBitmap(file: File, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while ((bounds.outWidth / sample) > maxDim * 2 || (bounds.outHeight / sample) > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    fun parsePageRange(rangeStr: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = rangeStr.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            return (0 until totalPages).toList()
        }
        val result = linkedSetOf<Int>()
        for (part in trimmed.split(",")) {
            val token = part.trim()
            if (token.isEmpty()) continue
            if (token.contains("-")) {
                val pieces = token.split("-")
                val start = pieces.getOrNull(0)?.trim()?.toIntOrNull()
                val end = pieces.getOrNull(1)?.trim()?.toIntOrNull()
                if (start != null && end != null) {
                    val s = start.coerceIn(1, totalPages)
                    val e = end.coerceIn(1, totalPages)
                    val range = if (s <= e) s..e else e..s
                    for (p in range) result.add(p - 1)
                }
            } else {
                token.toIntOrNull()?.let { p ->
                    if (p in 1..totalPages) result.add(p - 1)
                }
            }
        }
        return if (result.isEmpty()) (0 until totalPages).toList() else result.toList()
    }
}
