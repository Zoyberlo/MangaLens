package mihon.feature.translate.saved

import android.graphics.RectF
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.translate.PageTranslationBinder
import mihon.feature.translate.TextBox
import mihon.feature.translate.pageImageOf
import mihon.feature.translate.translationGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import kotlin.math.roundToInt

/**
 * The reader's half of the save button: what a tap and a frame do to the page a
 * holder shows, and what the reader is told. [scope] is the activity's, not the
 * holder's: a page turned at once must not stop its saving.
 */
class PageSaver(private val activity: ReaderActivity, private val scope: CoroutineScope) {

    private val savedPages by lazy { activity.translationGraph.savedPages }

    /** Call once, when the reader opens. */
    fun start() {
        scope.launch(Dispatchers.IO) { savedPages.refresh() }
    }

    /** Saves the page of [holder] with what its translations saw, or removes it if it is saved. */
    fun toggle(holder: PageTranslationBinder) {
        val page = holder.savedPage ?: return
        scope.launch(Dispatchers.IO) {
            if (page in savedPages.linesByPage.value) {
                report(savedPages.remove(page), MR.strings.saved_page_removed)
            } else if (!savedPages.isTranslated(page)) {
                tell(activity.stringResource(MR.strings.saved_page_translate_first))
            } else {
                val image = imageOf(holder, page)
                report(image != null && savedPages.save(page, image), MR.strings.saved_page_saved)
            }
        }
    }

    /** Saves [viewRect], in the page view's coordinates, as text that was not found on the page of [holder]. */
    fun saveFrame(holder: PageTranslationBinder, viewRect: RectF) {
        val page = holder.savedPage ?: return
        val (rect, sourceWidth) = holder.toSource(viewRect) ?: return
        val title = holder.describePlace()
        scope.launch(Dispatchers.IO) {
            val image = imageOf(holder, page)
            val (width, height) = image?.let(::sizeOf) ?: (0 to 0)
            if (image == null || width <= 0) return@launch report(false, MR.strings.saved_page_saved)
            val scale = width.toFloat() / sourceWidth
            val frame = TextBox(
                (rect.left * scale).roundToInt().coerceIn(0, width),
                (rect.top * scale).roundToInt().coerceIn(0, height),
                (rect.right * scale).roundToInt().coerceIn(0, width),
                (rect.bottom * scale).roundToInt().coerceIn(0, height),
            )
            report(
                savedPages.addFrame(SavedFrames.of(page, title, width, height, frame), image),
                MR.strings.saved_page_saved,
            )
        }
    }

    private fun sizeOf(image: ByteArray): Pair<Int, Int>? = try {
        pageImageOf(image).use { it.width to it.height }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "The page to save could not be decoded" }
        null
    }

    /** Null as well when the holder shows another page by now. */
    private suspend fun imageOf(holder: PageTranslationBinder, page: String): ByteArray? = try {
        holder.image().takeIf { holder.savedPage == page }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Could not read page $page to save it" }
        null
    }

    private suspend fun report(isDone: Boolean, done: StringResource) {
        val lines = savedPages.linesByPage.value
        tell(
            if (isDone) {
                activity.stringResource(done, lines.size, lines.values.sum(), SavedPages.TARGET_LINES)
            } else {
                activity.stringResource(MR.strings.saved_page_failed)
            },
        )
    }

    private suspend fun tell(text: String) {
        withContext(Dispatchers.Main) { activity.toast(text) }
    }
}
