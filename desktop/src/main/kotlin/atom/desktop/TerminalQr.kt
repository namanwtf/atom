package atom.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** A QR code drawn with text blocks, two rows per line, dark on light whatever the terminal's colours. */
object TerminalQr {
    fun render(text: String, ansi: Boolean = true): String {
        val m = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L),
        )
        val sb = StringBuilder()
        var y = 0
        while (y < m.height) {
            if (ansi) sb.append("\u001b[30;47m")
            for (x in 0 until m.width) {
                val top = m[x, y]
                val bottom = y + 1 < m.height && m[x, y + 1]
                sb.append(
                    when {
                        top && bottom -> '█'
                        top -> '▀'
                        bottom -> '▄'
                        else -> ' '
                    },
                )
            }
            if (ansi) sb.append("\u001b[0m")
            sb.append('\n')
            y += 2
        }
        return sb.toString()
    }
}
