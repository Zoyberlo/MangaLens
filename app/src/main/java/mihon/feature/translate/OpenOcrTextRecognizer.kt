package mihon.feature.translate

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * The second reader: OpenOCRv2, on device and offline, for the English lines
 * whose first reading is in doubt ([WordVote.needsSecond]). It reads comic
 * lettering better than [PaddleTextRecognizer] and takes several times as long,
 * so it gets only those (`decisions.md`).
 */
@Inject
@SingleIn(AppScope::class)
class OpenOcrTextRecognizer(private val context: Context, private val chip: ChipModels) {

    private val onChip = ChipRun { size, input -> chip.run(ChipModels.Model.SECOND_LINES, size, input) }

    init {
        chip.offer(
            ChipModels.Model.SECOND_LINES,
            lineTrial(onChip = ChipLines::readSecond, onProcessor = { reader?.read(it) }),
        )
    }

    private val reader: OpenOcrReader? by lazy {
        try {
            OpenOcrReader(idleMs = { chip.idleMsBeside(ChipModels.Model.SECOND_LINES) }) {
                context.assets.open(MODEL_ASSET).use { it.readBytes() }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "OpenOCR model unavailable" }
            null
        }
    }

    /**
     * Loads the model, half a second on the phone, if the processor may be asked for one of [lines], boxes of a
     * page; safe to call repeatedly. Called as a page's reading starts, not in the reader's warm-up: it takes
     * tens of megabytes that someone who never translates should not pay.
     */
    fun preloadFor(lines: List<TextBox>) {
        if (lines.any { !ChipLines.fitsSecond(it.width, it.height) }) load() else preload()
    }

    /** Loads it if the graphics chip is not ready to do the work. */
    fun preload() {
        if (!chip.isReady(ChipModels.Model.SECOND_LINES)) load()
    }

    private fun load() = loadAhead { reader?.prepare() }

    /**
     * Reads [lines]; null for each it could not read, and for all when the
     * model is unavailable or fails. The caller keeps the first reading then.
     */
    fun recognize(lines: List<Pixels>): List<LineScores?> = try {
        val chipReads = { some: List<Pixels> -> ChipLines.readSecond(some, onChip) }
        val isChipReady = chip.isReady(ChipModels.Model.SECOND_LINES)
        onChipOr(lines, ChipLines::fitsSecond, chipReads.takeIf { isChipReady }) { left ->
            reader?.read(left) ?: left.map { null }
        }
    } catch (e: Throwable) {
        // Out of memory too: the first reading is still there
        logcat(LogPriority.WARN, e) { "OpenOCR recognition failed" }
        null
    } ?: lines.map { null }

    private companion object {
        const val MODEL_ASSET = "openocr_rec.onnx"
    }
}
