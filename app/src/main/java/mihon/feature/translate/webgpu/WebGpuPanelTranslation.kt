package mihon.feature.translate.webgpu

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.widget.FrameLayout
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.translate.GpuDecoderPageImage
import mihon.feature.translate.PageTranslation
import mihon.feature.translate.RegionTranslateResult
import mihon.feature.translate.TranslateResultDisplay
import mihon.feature.translate.describe
import mihon.feature.translate.describePage
import mihon.feature.translate.toastEngineFallback
import mihon.feature.translate.translationGraph
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

/**
 * Translation in the WebGPU reader, which draws every page into one GPU
 * surface: there is no page view to put boxes on, so the result always goes to
 * the bottom panel, whatever the display setting says. Where the pages are is
 * computed once, when the selection is made.
 *
 * The page is read with the decoder the reader draws it with
 * ([GpuDecoderPageImage]), so the selected pixels are the ones the user saw,
 * orientation and format included.
 */
internal class WebGpuPanelTranslation(
    private val activity: ReaderActivity,
    private val container: () -> FrameLayout,
    private val scope: CoroutineScope,
    private val showResult: (PageTranslation) -> Unit,
) {

    private val pageTranslator by lazy { activity.translationGraph.pageTranslator }

    /**
     * Translates [selection], in [container]'s coordinates, or with null all
     * that is on screen. A selection over several pages translates each and
     * shows them together, in reading order.
     */
    fun translate(viewer: WebGpuViewer, selection: RectF?) {
        attempt(viewer, selection, SystemClock.uptimeMillis())
    }

    private fun attempt(viewer: WebGpuViewer, selection: RectF?, since: Long) {
        when (val capture = WebGpuLayout.capture(viewer, container())) {
            is WebGpuLayout.Capture.NotYet -> {
                if (SystemClock.uptimeMillis() - since < RETRY_FOR_MS) {
                    container().postOnAnimation { attempt(viewer, selection, since) }
                } else {
                    logcat(LogPriority.INFO) { "Translate area: gave up, ${capture.reason}" }
                }
            }
            is WebGpuLayout.Capture.Ready -> translateOn(capture.layout, selection)
        }
    }

    private fun translateOn(layout: WebGpuLayout, selection: RectF?) {
        val surface = layout.surface
        val picked = selection?.let { SurfaceBox(it.left, it.top, it.right, it.bottom) } ?: surface
        // Into surface pixels; what lies off the surface (over the system bars) is not on a page
        val onSurface = picked.intersect(surface)?.offset(-surface.left, -surface.top)
        val minSize = MIN_SELECTION_DP * activity.resources.displayMetrics.density
        val regions = onSurface?.let { box ->
            layout.pages.mapNotNull { visible ->
                visible.mapping.imageRegion(box, minSize)?.let { Region(visible, it) }
            }
        }.orEmpty()
        logcat(LogPriority.DEBUG) {
            "WebGPU ${layout.mode}: selection $onSurface on a surface at $surface; pages " +
                layout.pages.joinToString { "${it.page.index + 1} at ${it.mapping.bounds}" }
        }
        if (regions.isEmpty()) {
            // A page still loading, a transition page or the gap between pages:
            // nothing to read, as in the classic readers
            logcat(LogPriority.INFO) {
                "Translate area: nothing translatable under the selection (WebGPU ${layout.mode})"
            }
            return
        }
        val places = regions.map { activity.describePage(it.page.page.chapter.chapter.id, it.page.page.index) }

        scope.launch(Dispatchers.IO) {
            val results = regions.mapIndexed { i, region ->
                val started = System.currentTimeMillis()
                val (result, decoded) = translate(region)
                logcat(LogPriority.INFO) {
                    "Translate area: ${result?.describe() ?: "skipped, animated"}, " +
                        "${System.currentTimeMillis() - started} ms; ${places[i]}, WebGPU ${layout.mode}, " +
                        "selection ${region.imageRect} of ${region.page.imageWidth}x${region.page.imageHeight} px" +
                        (decoded?.let { ", decoded $it" } ?: "")
                }
                result
            }
            withContext(Dispatchers.Main) { show(results.filterNotNull()) }
        }
    }

    /** Null when the page is animated, which is not translated, as in the classic readers. */
    private suspend fun translate(region: Region): Pair<RegionTranslateResult?, String?> = try {
        val bytes = region.page.page.readBytes()
        if (bytes == null) {
            logcat(LogPriority.WARN) { "WebGPU page ${region.page.page.index + 1} has no stream to read" }
            RegionTranslateResult.Failed to null
        } else {
            GpuDecoderPageImage(bytes).use { image ->
                val decoded = "${image.width}x${image.height}"
                if (image.isAnimated) {
                    null to decoded
                } else {
                    val box = region.imageRect
                    pageTranslator.translateRegion(
                        image,
                        Rect(box.left, box.top, box.right, box.bottom),
                        region.page.imageWidth,
                        TranslateResultDisplay.PANEL,
                    ) to decoded
                }
            }
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e)
        RegionTranslateResult.Failed to null
    }

    private fun ReaderPage.readBytes(): ByteArray? = stream?.invoke()?.use { it.readBytes() }

    /**
     * One panel for the whole selection. What one page could not read does not
     * hide what another could; a toast only when nothing was read at all.
     */
    private fun show(results: List<RegionTranslateResult>) {
        val successes = results.filterIsInstance<RegionTranslateResult.Success>()
        if (successes.isEmpty()) {
            when {
                results.isEmpty() -> Unit
                RegionTranslateResult.Failed in results -> activity.toast(MR.strings.translate_selection_failed)
                else -> activity.toast(MR.strings.translate_selection_no_text)
            }
            return
        }
        successes.firstOrNull { it.fellBack }?.let(activity::toastEngineFallback)
        val first = successes.first().translation
        showResult(PageTranslation(first.imageWidth, first.imageHeight, successes.flatMap { it.translation.blocks }))
    }

    private class Region(val page: VisiblePage, val imageRect: ImageBox)

    private companion object {
        /** About thirty frames: long enough for a turn or a fling to settle. */
        const val RETRY_FOR_MS = 500L

        /** Smaller than this, a selection's edge on a neighbouring page is not meant: as in the webtoon reader. */
        const val MIN_SELECTION_DP = 24
    }
}
