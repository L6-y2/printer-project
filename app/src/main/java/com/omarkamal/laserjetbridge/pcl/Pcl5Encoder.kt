package com.omarkamal.laserjetbridge.pcl

import android.graphics.Bitmap
import android.graphics.Color
import com.omarkamal.laserjetbridge.model.PrintOptions
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Encodes monochrome Bitmaps into HP PCL 5 Raster Graphics with TIFF PackBits compression.
 * Compatible with HP LaserJet 1010 and standard PCL 5 printers.
 */
object Pcl5Encoder {

    private const val ESC = "\u001B"
    private const val UEL = "\u001B%-12345X"

    fun writeJobHeader(out: OutputStream, options: PrintOptions) {
        val sb = StringBuilder()
        sb.append(UEL)
        sb.append("@PJL JOB NAME=\"LaserJetBridge\"\r\n")
        sb.append("@PJL ENTER LANGUAGE = PCL\r\n")
        sb.append("${ESC}E") // Reset printer
        sb.append("${ESC}&l${options.paperSize.pclCode}A") // Paper size
        sb.append("${ESC}&l0O") // Portrait (landscape handled in bitmap rotation)
        sb.append("${ESC}&l0E") // Top margin = 0
        sb.append("${ESC}&l${options.copies.coerceIn(1, 99)}X") // Number of copies
        sb.append("${ESC}*t${options.dpi}R") // Raster resolution (300 or 600 DPI)
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    fun writePage(out: OutputStream, bitmap: Bitmap, options: PrintOptions) {
        val width = bitmap.width
        val height = bitmap.height
        val rowBytes = (width + 7) / 8

        out.write("${ESC}*p0x0Y".toByteArray(Charsets.US_ASCII))
        out.write("${ESC}*r1A".toByteArray(Charsets.US_ASCII)) // Start raster graphics
        out.write("${ESC}*b2M".toByteArray(Charsets.US_ASCII)) // TIFF PackBits compression

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val luma = IntArray(width * height)
        val threshold = (128 + options.contrast.thresholdOffset).coerceIn(40, 220)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        val rawRow = ByteArray(rowBytes)
        val compressedBuf = ByteArrayOutputStream(rowBytes + 32)

        for (y in 0 until height) {
            rawRow.fill(0)
            val rowOffset = y * width

            for (x in 0 until width) {
                val idx = rowOffset + x
                val oldPixel = luma[idx].coerceIn(0, 255)
                val isBlack = oldPixel < threshold
                if (isBlack) {
                    rawRow[x shr 3] = (rawRow[x shr 3].toInt() or (0x80 shr (x and 7))).toByte()
                }

                if (options.dithering) {
                    val newPixel = if (isBlack) 0 else 255
                    val error = oldPixel - newPixel
                    if (x + 1 < width) {
                        luma[idx + 1] += (error * 7) shr 4
                    }
                    if (y + 1 < height) {
                        val nextRow = idx + width
                        if (x > 0) luma[nextRow - 1] += (error * 3) shr 4
                        luma[nextRow] += (error * 5) shr 4
                        if (x + 1 < width) luma[nextRow + 1] += error shr 4
                    }
                }
            }

            compressedBuf.reset()
            packBits(rawRow, compressedBuf)
            val packed = compressedBuf.toByteArray()
            out.write("${ESC}*b${packed.size}W".toByteArray(Charsets.US_ASCII))
            out.write(packed)
        }

        out.write("${ESC}*rC".toByteArray(Charsets.US_ASCII)) // End raster graphics
        out.write(0x0C) // Form feed
    }

    fun writeJobFooter(out: OutputStream) {
        out.write("${ESC}E${UEL}@PJL EOJ\r\n${UEL}".toByteArray(Charsets.US_ASCII))
    }

    fun buildSimpleTextTest(): ByteArray {
        val text = "${UEL}@PJL JOB NAME=\"QuickTest\"\r\n@PJL ENTER LANGUAGE = PCL\r\n" +
            "${ESC}E\r\n\r\n" +
            "   LaserJet Bridge - Direct USB OTG Test\r\n" +
            "   HP LaserJet 1010 Connected Successfully!\r\n" +
            "   Copyright (c) Omar Mahmoud Kamal\r\n" +
            "\u000C${ESC}E${UEL}@PJL EOJ\r\n${UEL}"
        return text.toByteArray(Charsets.US_ASCII)
    }

    /**
     * TIFF PackBits RLE encoder for PCL 5 compression mode 2.
     */
    private fun packBits(input: ByteArray, out: ByteArrayOutputStream) {
        var i = 0
        val n = input.size
        while (i < n) {
            // Check for run of identical bytes (at least 2)
            var runLen = 1
            while (i + runLen < n && runLen < 128 && input[i + runLen] == input[i]) {
                runLen++
            }

            if (runLen >= 2) {
                out.write((257 - runLen) and 0xFF)
                out.write(input[i].toInt() and 0xFF)
                i += runLen
            } else {
                // Literal run
                val start = i
                var litLen = 0
                while (i < n && litLen < 128) {
                    if (i + 1 < n && input[i] == input[i + 1]) {
                        // Break before a run of 3+ identical bytes
                        if (i + 2 < n && input[i] == input[i + 2]) break
                    }
                    i++
                    litLen++
                }
                out.write((litLen - 1) and 0xFF)
                out.write(input, start, litLen)
            }
        }
    }
}
