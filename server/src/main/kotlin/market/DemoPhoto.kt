package market

import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Local demo fixtures require no personal photos or network access. */
internal fun demoPhoto(index: Int): ByteArray {
    val image = BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
        g.color = Color.getHSBColor((index * 0.18f) % 1f, 0.55f, 0.70f)
        g.fillRect(0, 0, 640, 480)
        g.color = Color.WHITE
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 42)
        g.drawString("CAMPUS MARKET", 44, 100)
        g.font = g.font.deriveFont(160f)
        g.drawString("#" + (index + 1).toString().padStart(2, '0'), 40, 402)
    } finally {
        g.dispose()
    }
    return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
}
