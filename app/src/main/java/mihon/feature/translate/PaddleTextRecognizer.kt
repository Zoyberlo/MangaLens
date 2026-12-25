package mihon.feature.translate

import android.content.Context
import android.graphics.Bitmap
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
 * **Recognition only.** It takes a crop that already holds one line of text:
 * ML Kit finds those boxes, and [PaddleTextDetector] the few it misses.
 *
 * The model itself is run by [PaddleReader].
 */
@Inject
@SingleIn(AppScope::class)
class PaddleTextRecognizer(private val context: Context, private val chip: ChipModels) {

    private val onChip = ChipRun { size, input -> chip.run(ChipModels.Model.LINES, size, input) }

    init {
        chip.offer(
            ChipModels.Model.LINES,
            lineTrial(onChip = ChipLines::readFirst, onProcessor = { reader?.read(it) }),
        )
    }

    private val reader: PaddleReader? by lazy {
        try {
            PaddleReader(
                dictionary = context.assets.open(DICT_ASSET).bufferedReader().use { it.readLines() },
                idleMs = { chip.idleMsBeside(ChipModels.Model.LINES) },
            ) { context.assets.open(MODEL_ASSET).use { it.readBytes() } }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "PaddleOCR model unavailable" }
            null
        }
    }

    val isAvailable: Boolean get() = reader?.isUsable == true

    /** Loads the model off the critical path, where the graphics chip won't do the work; safe to call repeatedly. */
    fun preload() {
        if (!chip.isReady(ChipModels.Model.LINES)) loadAhead { reader?.prepare() }
    }

    /**
     * What it makes of [lines], each one line of text cut out of a page; null
     * for an unusable crop, and for all when the model is unavailable or fails.
     * Callers keep the ML Kit reading in that case, so a failure only costs
     * quality.
     */
    fun recognize(lines: List<Pixels>): List<LineScores?> = try {
        reader?.let { reader ->
            val chipReads = { some: List<Pixels> -> ChipLines.readFirst(some, onChip) }
            val isChipReady = chip.isReady(ChipModels.Model.LINES)
            onChipOr(lines, ChipLines::fitsFirst, chipReads.takeIf { isChipReady }, reader::read)
        }
    } catch (e: Throwable) {
        // Out of memory too: ML Kit's reading is still there
        logcat(LogPriority.WARN, e) { "PaddleOCR recognition failed" }
        null
    } ?: lines.map { null }

    private companion object {
        const val MODEL_ASSET = "paddle_rec_en.onnx"
        const val DICT_ASSET = "paddle_rec_en_dict.txt"
    }
}

/** A word drawn as many times as the first reader takes lines at once. */
internal fun lineTrial(
    onChip: (List<Pixels>, ChipRun) -> List<LineScores?>,
    onProcessor: (List<Pixels>) -> Unit,
): ChipModels.Trial {
    val lines by lazy { List(ChipLines.TOGETHER) { PaddleSelfTest.pixelsOf(TRIAL_WORD) } }
    return ChipModels.Trial(
        expected = List(ChipLines.TOGETHER) { TRIAL_WORD }.joinToString(" "),
        onChip = { chip -> onChip(lines, chip).joinToString(" ") { it?.best?.text.orEmpty() } },
        onProcessor = { onProcessor(lines) },
    )
}

private const val TRIAL_WORD = "LEARNED"

/** This bitmap's pixels, for the recognizers. */
fun Bitmap.toPixels(): Pixels {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return Pixels(pixels, width, height)
}
