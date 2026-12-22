package mihon.feature.translate

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.scale
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * PP-OCRv5 English text recognition, on device and offline.
 *
 * ML Kit reads hand-lettered comic fonts badly and systematically — L as V, R
 * as Z — and no amount of dictionary repair fixes a word whose misreading is
 * itself a word. This model reads that lettering; verified before it was
 * written, by running the same preprocessing and CTC decode against text
 * rendered in a handwritten face, which came back exactly right where ML Kit
 * would have mangled it.
 *
 * **Recognition only.** It takes a crop that already holds one line of text —
 * ML Kit finds those boxes perfectly well, and it is the reading that fails, so
 * there is no reason to carry PP-OCR's detection stage too.
 *
 * The model itself is run by [PaddleReader].
 */
@Inject
@SingleIn(AppScope::class)
class PaddleTextRecognizer(private val context: Context) {

    private val reader: PaddleReader? by lazy {
        try {
            PaddleReader(
                model = context.assets.open(MODEL_ASSET).use { it.readBytes() },
                dictionary = context.assets.open(DICT_ASSET).bufferedReader().use { it.readLines() },
            )
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "PaddleOCR model unavailable" }
            null
        }
    }

    val isAvailable: Boolean get() = reader != null

    /** Builds the session off the critical path; safe to call repeatedly. */
    fun preload() {
        reader
    }

    /**
     * Reads a single line of text out of [line], or null when the model is
     * unavailable or the crop is unusable. Callers keep the ML Kit reading in
     * that case, so a failure only costs quality.
     */
    fun recognize(line: Bitmap): LineReading? {
        val reader = this.reader ?: return null
        if (line.width < MIN_CROP_PX || line.height < MIN_CROP_PX) return null

        return try {
            val width = PaddleReader.widthFor(line.width, line.height)
            val scaled = line.scale(width, PaddleReader.HEIGHT)
            val pixels = IntArray(width * PaddleReader.HEIGHT)
            try {
                scaled.getPixels(pixels, 0, width, 0, 0, width, PaddleReader.HEIGHT)
            } finally {
                if (scaled !== line) scaled.recycle()
            }
            reader.read(pixels, width).takeIf { it.text.isNotBlank() }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "PaddleOCR recognition failed" }
            null
        }
    }

    private companion object {
        const val MODEL_ASSET = "paddle_rec_en.onnx"
        const val DICT_ASSET = "paddle_rec_en_dict.txt"
        const val MIN_CROP_PX = 4
    }
}
