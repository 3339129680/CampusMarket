package market

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream

private const val cardEdge = 360

internal fun cardThumbnail(image: ByteArray): ByteArray {
    if (image.size <= 16_384) return image
    return try {
        MemoryCacheImageInputStream(image.inputStream()).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return image
            try {
                reader.input = input
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                val edge = maxOf(width, height)
                val step = (edge / cardEdge).coerceAtLeast(1)
                val params = reader.defaultReadParam
                params.setSourceSubsampling(step, step, 0, 0)
                val source = reader.read(0, params)
                val scale = minOf(1.0, cardEdge.toDouble() / edge)
                val card = BufferedImage(
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1),
                    BufferedImage.TYPE_INT_RGB
                )
                val canvas = card.createGraphics()
                try {
                    canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    canvas.drawImage(source, 0, 0, card.width, card.height, null)
                } finally {
                    canvas.dispose()
                }
                val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
                val buffer = ByteArrayOutputStream()
                try {
                    MemoryCacheImageOutputStream(buffer).use { output ->
                        writer.output = output
                        val settings = writer.defaultWriteParam
                        settings.compressionMode = ImageWriteParam.MODE_EXPLICIT
                        settings.compressionQuality = 0.70f
                        writer.write(null, IIOImage(card, null, null), settings)
                    }
                } finally {
                    writer.dispose()
                }
                val thumbnail = buffer.toByteArray()
                if (thumbnail.size < image.size) thumbnail else image
            } finally {
                reader.dispose()
            }
        }
    } catch (_: IOException) {
        image
    }
}
