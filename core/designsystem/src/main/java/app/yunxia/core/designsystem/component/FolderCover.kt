package app.yunxia.core.designsystem.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap

/**
 * A photo peeking out of a folder. [soft] is what shines through the frosted front: a tiny, heavily
 * blurred copy with feathered edges. Blurring 32 px once is cheaper than a live blur and also works
 * before Android 12.
 */
@Immutable
class FolderCover(val image: ImageBitmap, val soft: ImageBitmap, val id: String = "") {
    companion object {
        /** [source] must be a software bitmap. Call off the main thread. */
        fun of(source: Bitmap, id: String = ""): FolderCover {
            val soft = createBitmap(SoftWidth, SoftHeight)
            val target = RectF(SoftEdge, SoftEdge, SoftWidth - SoftEdge, SoftHeight - SoftEdge)
            Canvas(soft).drawBitmap(source, centerCrop(source, target.width() / target.height()), target, Paint(Paint.FILTER_BITMAP_FLAG))
            val pixels = IntArray(SoftWidth * SoftHeight)
            soft.getPixels(pixels, 0, SoftWidth, 0, 0, SoftWidth, SoftHeight)
            repeat(3) { boxBlur(pixels, SoftWidth, SoftHeight, radius = 2) }
            soft.setPixels(pixels, 0, SoftWidth, 0, 0, SoftWidth, SoftHeight)
            return FolderCover(source.asImageBitmap(), soft.asImageBitmap(), id)
        }

        /** White paper behind frosted glass, for folders that only hold documents. */
        internal val paper: ImageBitmap by lazy {
            val pixels = IntArray(SoftWidth * SoftHeight) { i ->
                val x = i % SoftWidth
                val y = i / SoftWidth
                val inside = x >= SoftEdge && x < SoftWidth - SoftEdge && y >= SoftEdge && y < SoftHeight - SoftEdge
                if (inside) 0xCCFFFFFF.toInt() else 0
            }
            repeat(3) { boxBlur(pixels, SoftWidth, SoftHeight, radius = 2) }
            Bitmap.createBitmap(pixels, SoftWidth, SoftHeight, Bitmap.Config.ARGB_8888).asImageBitmap()
        }

        internal const val SoftWidth = 32
        internal const val SoftHeight = 42
        internal const val SoftEdge = 4f
    }
}

private fun centerCrop(source: Bitmap, ratio: Float): Rect {
    val w = minOf(source.width.toFloat(), source.height * ratio)
    val h = w / ratio
    val x = (source.width - w) / 2f
    val y = (source.height - h) / 2f
    return Rect(x.toInt(), y.toInt(), (x + w).toInt(), (y + h).toInt())
}

/** One horizontal and one vertical pass over ARGB pixels. Weights colour by alpha so edges fade without darkening. */
internal fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int) {
    val line = IntArray(maxOf(width, height))
    fun pass(count: Int, start: Int, step: Int) {
        for (i in 0 until count) line[i] = pixels[start + i * step]
        val n = 2 * radius + 1
        for (i in 0 until count) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (k in -radius..radius) {
                val c = line.getOrElse(i + k) { 0 }.takeIf { i + k < count } ?: 0
                val alpha = c ushr 24
                a += alpha
                r += (c shr 16 and 255) * alpha
                g += (c shr 8 and 255) * alpha
                b += (c and 255) * alpha
            }
            pixels[start + i * step] = if (a == 0) 0
            else (a / n shl 24) or (r / a shl 16) or (g / a shl 8) or (b / a)
        }
    }
    for (y in 0 until height) pass(width, y * width, 1)
    for (x in 0 until width) pass(height, x, width)
}
