package com.makriq.iris.node

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Renders compact UTF-8 half-block QR codes directly into the terminal.
 */
object QrTerminal {

    fun render(content: String): String {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 1,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val width = matrix.width
        val height = matrix.height
        return buildString {
            var y = 0
            while (y < height) {
                for (x in 0 until width) {
                    val top = matrix[x, y]
                    val bottom = if (y + 1 < height) matrix[x, y + 1] else false
                    append(
                        when {
                            top && bottom -> '█'
                            top && !bottom -> '▀'
                            !top && bottom -> '▄'
                            else -> ' '
                        },
                    )
                }
                append('\n')
                y += 2
            }
        }
    }
}
