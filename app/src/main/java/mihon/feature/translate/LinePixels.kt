package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max

/**
 * A line cut out of a page: ARGB [pixels], row by row. Android-free, so the
 * recognizers read the same crop on the phone and in the JVM tests.
 */
class LinePixels(val pixels: IntArray, val width: Int, val height: Int) {

    init {
        require(pixels.size == width * height) { "${pixels.size} pixels for $width x $height" }
    }

    /**
     * Resized to [toWidth] × [toHeight], the aspect ratio ignored, with the
     * bicubic filter of Pillow, to the last bit: OpenOCRv2 was trained and
     * measured on lines resized by it. Shrinking, the filter widens to take in
     * every pixel, which `Bitmap.createScaledBitmap` does not. Alpha is dropped.
     */
    fun resizedBicubic(toWidth: Int, toHeight: Int): LinePixels {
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
        return LinePixels(resized, toWidth, toHeight)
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
