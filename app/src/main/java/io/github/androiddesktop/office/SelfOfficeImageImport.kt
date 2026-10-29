package io.github.androiddesktop.office

import android.graphics.BitmapFactory
import android.util.Xml
import androidx.exifinterface.media.ExifInterface
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream

/**
 * Reads image metadata for an Office insert; Rust still owns the package write.
 *
 * Raster type and size come from BitmapFactory; SVG sizes come from the root element attributes.
 */
internal object SelfOfficeImageImport {
    private const val DEFAULT_WIDTH_PT = 420.0
    private const val SVG_NAMESPACE = "http://www.w3.org/2000/svg"
    private const val PX_TO_PT = 0.75

    class Measurement(val mime: String, val widthPt: Double, val heightPt: Double)

    fun measure(file: File, maxWidthPt: Double): Measurement {
        raster(file)?.let { return scaled(it.first, it.second, maxWidthPt) }
        svg(file)?.let { return scaled("image/svg+xml", it, maxWidthPt) }
        throw IllegalArgumentException("不支持的图片格式或图片已损坏")
    }

    private fun scaled(mime: String, size: Pair<Double, Double>, maxWidthPt: Double): Measurement {
        val width = size.first
        val height = size.second
        if (!width.isFinite() || !height.isFinite() || width <= 0 || height <= 0) {
            throw IllegalArgumentException("图片尺寸无效")
        }
        val limit = maxWidthPt.takeIf { it.isFinite() && it > 0 } ?: DEFAULT_WIDTH_PT
        val scale = if (width > limit) limit / width else 1.0
        return Measurement(mime, width * scale, height * scale)
    }

    private fun raster(file: File): Pair<String, Pair<Double, Double>>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) return null
        val mime = rasterMime(options.outMimeType ?: return null) ?: return null
        val upright = if (mime == "image/jpeg" && exifRotated(file)) height to width else width to height
        return mime to (upright.first * PX_TO_PT to upright.second * PX_TO_PT)
    }

    private fun rasterMime(value: String): String? = when (value.lowercase()) {
        "image/png" -> "image/png"
        "image/jpeg", "image/jpg" -> "image/jpeg"
        "image/gif" -> "image/gif"
        "image/bmp", "image/x-ms-bmp" -> "image/bmp"
        "image/webp" -> "image/webp"
        else -> null
    }

    private fun exifRotated(file: File): Boolean = try {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        ) in 5..8
    } catch (_: Exception) {
        false
    }

    private fun svg(file: File): Pair<Double, Double>? {
        val parser = Xml.newPullParser()
        FileInputStream(file).use { input ->
            parser.setInput(input, null)
            var event = parser.eventType
            while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) {
                event = parser.next()
            }
            if (event != XmlPullParser.START_TAG || parser.name != "svg") return null
            if (parser.namespace != SVG_NAMESPACE) return null
            val width = lengthInPt(parser.getAttributeValue(null, "width"))
            val height = lengthInPt(parser.getAttributeValue(null, "height"))
            if (width != null && height != null) return width to height
            val viewBox = parser.getAttributeValue(null, "viewBox")?.trim()?.split(Regex("\\s+|,"))
            val viewWidth = viewBox?.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            val viewHeight = viewBox?.getOrNull(3)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            return when {
                width != null && viewWidth != null && viewHeight != null -> width to width * viewHeight / viewWidth
                height != null && viewWidth != null && viewHeight != null -> height * viewWidth / viewHeight to height
                viewWidth != null && viewHeight != null -> viewWidth * PX_TO_PT to viewHeight * PX_TO_PT
                else -> null
            }
        }
    }

    private fun lengthInPt(value: String?): Double? {
        val text = value?.trim()?.lowercase() ?: return null
        val number = text.takeWhile { it.isDigit() || it == '.' || it == '-' }.toDoubleOrNull() ?: return null
        if (!number.isFinite() || number <= 0) return null
        return when {
            text.endsWith("px") || text.all { it.isDigit() || it == '.' || it == '-' } -> number * PX_TO_PT
            text.endsWith("pt") -> number
            text.endsWith("mm") -> number * 72 / 25.4
            text.endsWith("cm") -> number * 72 / 2.54
            text.endsWith("in") -> number * 72
            else -> null
        }
    }

}
