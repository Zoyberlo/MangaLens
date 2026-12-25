package mihon.feature.translate

import android.content.Context
import android.graphics.Color
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * The second finder of lines beside ML Kit, on device and offline, for English
 * pages: PP-OCRv6's small detector, run by [RegionReader].
 */
@Inject
@SingleIn(AppScope::class)
class PaddleTextDetector(private val context: Context, private val chip: ChipModels) {

    private val onChip = ChipRun { size, input -> chip.run(modelOf(size), size, input) }

    init {
        for (size in RegionReader.sizes) {
            chip.offer(
                modelOf(size.name),
                // The page is drawn anew each time: one kept is 5 to 9 MB
                ChipModels.Trial(
                    expected = "1 line",
                    onChip = { run -> "${reader?.find(samplePage(size), size.stripWidth, chip = run)?.size} line" },
                    onProcessor = { reader?.find(samplePage(size), size.stripWidth) },
                ),
            )
        }
    }

    private val reader: RegionReader? by lazy {
        try {
            RegionReader(idleMs = { chip.idleMsBeside(ChipModels.Model.PAGE) }) {
                context.assets.open(MODEL_ASSET).use { it.readBytes() }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Text detection model unavailable" }
            null
        }
    }

    /** Loads the model off the critical path, where the graphics chip won't do the work; safe to call repeatedly. */
    fun preload() {
        if (!chip.isReady(ChipModels.Model.PAGE)) loadAhead { reader?.prepare() }
    }

    /** Where on [page] there are lines of text; empty when the model is unavailable or fails: ML Kit's are enough. */
    fun find(page: Pixels, stripWidth: Int? = null, selection: TextBox? = null): List<TextRegion> = try {
        reader?.find(page, stripWidth, selection, onChip)
    } catch (e: Throwable) {
        // Out of memory too
        logcat(LogPriority.WARN, e) { "Text detection failed" }
        null
    }.orEmpty()

    private fun modelOf(size: String) = ChipModels.Model.valueOf(size.uppercase())

    /** A white page with one line of text, as large as [size] takes it. */
    private fun samplePage(size: RegionReader.Size): Pixels {
        val line = PaddleSelfTest.pixelsOf("LEARNED")
        val width = size.stripWidth ?: size.width
        val pixels = IntArray(width * size.height) { Color.WHITE }
        for (y in 0 until line.height) {
            line.pixels.copyInto(pixels, (size.height / 2 + y) * width, y * line.width, (y + 1) * line.width)
        }
        return Pixels(pixels, width, size.height)
    }

    private companion object {
        const val MODEL_ASSET = "paddle_det.onnx"
    }
}
