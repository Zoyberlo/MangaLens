package mihon.feature.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Renders a line of text, has [PaddleTextDetector] find it, and reads it back
 * with both on-device recognizers, [PaddleTextRecognizer] and
 * [OpenOcrTextRecognizer].
 *
 * This exists because the model was verified on a desktop and the ONNX plumbing
 * only ever compiled — the device it ships to blocks instrumentation tests, and
 * this feature has already shipped silently doing nothing twice. One tap in
 * settings is the difference between "it should work" and knowing.
 */
class PaddleSelfTest(
    private val detector: PaddleTextDetector,
    private val recognizer: PaddleTextRecognizer,
    private val second: OpenOcrTextRecognizer,
) {

    data class Result(val expected: String, val actual: String?, val engineAvailable: Boolean) {
        val passed: Boolean get() = actual == expected
    }

    fun run(): Result {
        if (!recognizer.isAvailable) return Result(SAMPLE, null, engineAvailable = false)
        val line = pixelsOf(SAMPLE)
        if (detector.find(line).isEmpty()) return Result(SAMPLE, null, engineAvailable = true)
        // The one that fails is the one to show
        val readings = listOf(recognizer.recognize(listOf(line)).single(), second.recognize(listOf(line)).single())
            .map { it?.best?.text }
        return Result(SAMPLE, readings.firstOrNull { it != SAMPLE } ?: readings.last(), engineAvailable = true)
    }

    internal companion object {
        // The bubble ML Kit turned into "YOU COULVE duST VEARNED SWOLDS-
        // MANSHEP INSTEAD", apostrophe and all
        private const val SAMPLE = "YOU COULD'VE JUST LEARNED SWORDSMANSHIP INSTEAD"
        private const val TEXT_SIZE_PX = 64f
        private const val PADDING_PX = 20

        /** [text] in black on white, like a speech balloon. */
        fun pixelsOf(text: String): Pixels {
            val bitmap = render(text)
            return try {
                bitmap.toPixels()
            } finally {
                bitmap.recycle()
            }
        }

        private fun render(text: String): Bitmap {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.SERIF
                textSize = TEXT_SIZE_PX
                color = Color.BLACK
            }
            val metrics = paint.fontMetrics
            val width = paint.measureText(text).toInt() + 2 * PADDING_PX
            val height = (metrics.bottom - metrics.top).toInt() + 2 * PADDING_PX
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                Canvas(bitmap).apply {
                    drawColor(Color.WHITE)
                    drawText(text, PADDING_PX.toFloat(), PADDING_PX - metrics.top, paint)
                }
            }
        }
    }
}
