package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.round

/**
 * A picture as ARGB [pixels], row by row: a page, or a line cut out of it.
 * Android-free, so the recognizers read the same pixels on the phone and in the
 * JVM tests; covered by `PixelsTest`.
 */
class Pixels(val pixels: IntArray, val width: Int, val height: Int) {

    init {
        require(pixels.size == width * height) { "${pixels.size} pixels for $width x $height" }
    }

    /** The part of this picture in [box], which lies inside it. */
    fun crop(box: TextBox): Pixels {
        val cut = IntArray(box.width * box.height)
        for (y in 0 until box.height) {
            pixels.copyInto(cut, y * box.width, (box.top + y) * width + box.left, (box.top + y) * width + box.right)
        }
        return Pixels(cut, box.width, box.height)
    }

    /**
     * A line that leans, or runs up or down the page, cut out along its
     * [corners] (x, y of its text's top left, top right, bottom right and
     * bottom left) and laid flat, with the room of [OcrLayout.lineCrop] around
     * it measured along the text. Null when the corners span nothing.
     */
    fun straightened(
        corners: List<Float>,
        side: Float = OcrLayout.CROP_SIDE_PADDING,
        above: Float = OcrLayout.CROP_VERTICAL_PADDING,
    ): Pixels? {
        // Along the text, and down across it: the mean of the two opposite sides
        val alongX = (corners[2] - corners[0] + corners[4] - corners[6]) / 2
        val alongY = (corners[3] - corners[1] + corners[5] - corners[7]) / 2
        val downX = (corners[6] - corners[0] + corners[4] - corners[2]) / 2
        val downY = (corners[7] - corners[1] + corners[5] - corners[3]) / 2
        val length = hypot(alongX, alongY)
        val size = hypot(downX, downY)
        if (length < 2 || size < 2) return null

        val halfWidth = length / 2 + OcrLayout.sideRoom(size, side)
        val halfHeight = size / 2 + OcrLayout.roomAbove(size, above)
        val outWidth = round(2 * halfWidth).toInt()
        val outHeight = round(2 * halfHeight).toInt()
        val centreX = (corners[0] + corners[2] + corners[4] + corners[6]) / 4
        val centreY = (corners[1] + corners[3] + corners[5] + corners[7]) / 4
        val flat = IntArray(outWidth * outHeight)
        for (y in 0 until outHeight) {
            val down = 2 * halfHeight * y / outHeight - halfHeight
            for (x in 0 until outWidth) {
                val along = 2 * halfWidth * x / outWidth - halfWidth
                flat[y * outWidth + x] = between(
                    centreX + alongX / length * along + downX / size * down,
                    centreY + alongY / length * along + downY / size * down,
                )
            }
        }
        return Pixels(flat, outWidth, outHeight)
    }

    /**
     * Resized to [toWidth] × [toHeight], the aspect ratio ignored, each pixel
     * from the nearest four: how PaddleOCR's lines were scaled when it was
     * measured.
     */
    fun resizedBilinear(toWidth: Int, toHeight: Int): Pixels {
        val resized = IntArray(toWidth * toHeight)
        // Every row takes its pixels from the same columns
        val lefts = IntArray(toWidth)
        val rights = IntArray(toWidth)
        val shares = FloatArray(toWidth)
        for (x in 0 until toWidth) {
            val fromX = (x + 0.5f) * width / toWidth - 0.5f
            val left = floor(fromX).toInt()
            lefts[x] = left.coerceIn(0, width - 1)
            rights[x] = (left + 1).coerceIn(0, width - 1)
            shares[x] = fromX - left
        }
        for (y in 0 until toHeight) {
            val fromY = (y + 0.5f) * height / toHeight - 0.5f
            val top = floor(fromY).toInt()
            val upper = top.coerceIn(0, height - 1) * width
            val lower = (top + 1).coerceIn(0, height - 1) * width
            for (x in 0 until toWidth) {
                resized[y * toWidth + x] = mixed(
                    pixels[upper + lefts[x]],
                    pixels[upper + rights[x]],
                    pixels[lower + lefts[x]],
                    pixels[lower + rights[x]],
                    shares[x],
                    fromY - top,
                )
            }
        }
        return Pixels(resized, toWidth, toHeight)
    }

    /** The colour at ([x], [y]), pixel centres at whole numbers, mixed from the four around; past an edge, its own. */
    private fun between(x: Float, y: Float): Int {
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val across = x - left
        val down = y - top
        val x0 = left.coerceIn(0, width - 1)
        val x1 = (left + 1).coerceIn(0, width - 1)
        val y0 = top.coerceIn(0, height - 1) * width
        val y1 = (top + 1).coerceIn(0, height - 1) * width
        return mixed(pixels[y0 + x0], pixels[y0 + x1], pixels[y1 + x0], pixels[y1 + x1], across, down)
    }

    /** Four pixels as one: [a] and [b] above, [c] and [d] below, the second of each by its share [across]. */
    private fun mixed(a: Int, b: Int, c: Int, d: Int, across: Float, down: Float): Int =
        (level(a shr 16, b shr 16, c shr 16, d shr 16, across, down) shl 16) or
            (level(a shr 8, b shr 8, c shr 8, d shr 8, across, down) shl 8) or
            level(a, b, c, d, across, down)

    private fun level(a: Int, b: Int, c: Int, d: Int, across: Float, down: Float): Int {
        val upper = (a and 0xFF) * (1 - across) + (b and 0xFF) * across
        val lower = (c and 0xFF) * (1 - across) + (d and 0xFF) * across
        return (upper * (1 - down) + lower * down + 0.5f).toInt().coerceIn(0, 255)
    }

    /**
     * Resized to [toWidth] × [toHeight], the aspect ratio ignored, with the
     * bicubic filter of Pillow, to the last bit: OpenOCRv2 was trained and
     * measured on lines resized by it. Shrinking, the filter widens to take in
     * every pixel, which `Bitmap.createScaledBitmap` does not. Alpha is dropped.
     */
    fun resizedBicubic(toWidth: Int, toHeight: Int): Pixels {
        val across = Coefficients(width, toWidth)
        val narrow = IntArray(toWidth * height)
        for (y in 0 until height) {
            for (x in 0 until toWidth) {
                narrow[y * toWidth + x] = across.mix(x) { pixels[y * width + it] }
            }
        }
        val down = Coefficients(height, toHeight)
        val resized = IntArray(toWidth * toHeight)
        for (y in 0 until toHeight) {
            for (x in 0 until toWidth) {
                resized[y * toWidth + x] = down.mix(y) { narrow[it * toWidth + x] }
            }
        }
        return Pixels(resized, toWidth, toHeight)
    }

    /** Which source pixels make each of [to] output ones along one axis, and in what shares (fixed point). */
    private class Coefficients(from: Int, to: Int) {
        private val first = IntArray(to)
        private val shares: Array<IntArray>

        init {
            val scale = from.toDouble() / to
            val filterScale = max(scale, 1.0)
            val reach = SUPPORT * filterScale
            shares = Array(to) { index ->
                val centre = (index + 0.5) * scale
                val start = (centre - reach + 0.5).toInt().coerceAtLeast(0)
                val end = (centre + reach + 0.5).toInt().coerceAtMost(from)
                first[index] = start
                val weights = DoubleArray(end - start) { cubic((start + it - centre + 0.5) / filterScale) }
                val total = weights.sum()
                IntArray(weights.size) {
                    val share = weights[it] / total * (1 shl PRECISION)
                    (if (share < 0) share - 0.5 else share + 0.5).toInt()
                }
            }
        }

        inline fun mix(index: Int, pixelAt: (Int) -> Int): Int {
            var r = 1 shl (PRECISION - 1)
            var g = r
            var b = r
            val start = first[index]
            val share = shares[index]
            for (i in share.indices) {
                val pixel = pixelAt(start + i)
                r += (pixel shr 16 and 0xFF) * share[i]
                g += (pixel shr 8 and 0xFF) * share[i]
                b += (pixel and 0xFF) * share[i]
            }
            return (level(r) shl 16) or (level(g) shl 8) or level(b)
        }

        fun level(sum: Int) = (sum shr PRECISION).coerceIn(0, 255)
    }

    private companion object {
        const val PRECISION = 32 - 8 - 2
        const val SUPPORT = 2.0
        const val SHARPNESS = -0.5

        fun cubic(distance: Double): Double {
            val x = abs(distance)
            return when {
                x < 1 -> ((SHARPNESS + 2) * x - (SHARPNESS + 3)) * x * x + 1
                x < 2 -> (((x - 5) * x + 8) * x - 4) * SHARPNESS
                else -> 0.0
            }
        }
    }
}
