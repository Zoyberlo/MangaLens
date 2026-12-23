package mihon.feature.translate

import android.content.Context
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
class PaddleTextDetector(private val context: Context) {

    private val reader: RegionReader? by lazy {
        try {
            RegionReader(context.assets.open(MODEL_ASSET).use { it.readBytes() })
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Text detection model unavailable" }
            null
        }
    }

    /** Builds the session off the critical path; safe to call repeatedly. */
    fun preload() {
        reader
    }

    /** Where on [page] there are lines of text; empty when the model is unavailable or fails: ML Kit's are enough. */
    fun find(page: Pixels, stripWidth: Int? = null, selection: TextBox? = null): List<TextRegion> = try {
        reader?.find(page, stripWidth, selection)
    } catch (e: Throwable) {
        // Out of memory too
        logcat(LogPriority.WARN, e) { "Text detection failed" }
        null
    }.orEmpty()

    private companion object {
        const val MODEL_ASSET = "paddle_det.onnx"
    }
}
