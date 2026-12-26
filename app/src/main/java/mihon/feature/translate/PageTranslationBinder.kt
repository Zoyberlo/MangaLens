package mihon.feature.translate

import android.graphics.Rect
import android.graphics.RectF
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.translate.debug.FixtureWriter
import mihon.feature.translate.debug.TraceRecorder
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.saved.PageHalf
import mihon.feature.translate.saved.SavedPageNames
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.lang.ref.SoftReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Everything a reader page holder does for translation.
 *
 * Both holders — paged and webtoon — had their own copy of this: ~140 lines
 * each, identical apart from where the image view lives and how the page bytes
 * are read. Two copies of the same logic drifted, and both sat inside files
 * upstream edits, so every one of those lines was a merge waiting to happen.
 *
 * The holders now supply the four things that genuinely differ and delegate the
 * rest, which puts about a dozen of our lines in each of their files instead of
 * a hundred and forty.
 *
 * @param view the image view the overlay is drawn on. The paged holder *is*
 * one; the webtoon holder owns one in a field.
 * @param page the page the holder is bound to, or null when it is to none.
 * @param half which half of a double page it shows, or null when all of it.
 * @param pageBytes the decoded page, already run through the holder's own image
 * processing — which is private to it, and differs between the two.
 */
class PageTranslationBinder(
    private val scope: CoroutineScope,
    private val view: ReaderPageImageView,
    private val activity: () -> ReaderActivity,
    private val page: () -> ReaderPage?,
    private val half: () -> PageHalf? = { null },
    private val pageBytes: suspend () -> ByteArray?,
) {

    private val pageTranslator by lazy { view.context.translationGraph.pageTranslator }
    private val translationPreferences by lazy { view.context.translationGraph.translationPreferences }
    private val savedPages by lazy { view.context.translationGraph.savedPages }

    /** What the page it shows is saved as; null when it shows none. Read on the main thread. */
    val savedPage: String?
        get() {
            val page = page() ?: return null
            return activity().viewModel.manga?.let { SavedPageNames.page(it, page.chapter.chapter, page.index, half()) }
        }

    /**
     * The page for the overlay cache. The halves of a double page have one index, and each its own boxes;
     * without its borders ("Crop borders") a page has all of them elsewhere.
     */
    private fun pageKey(): String? =
        page()?.let {
            "${it.chapter.chapter.id}:${it.index}${half()?.mark.orEmpty()}${if (view.isCropped) "c" else ""}"
        }

    /** [bytes] as the page is shown, in whose pixels the view's coordinates are. */
    private fun imageOf(bytes: ByteArray, isCropped: Boolean): PageImage =
        if (isCropped) CroppedPageImage(view.context, bytes) else pageImageOf(bytes)

    /** What [image] gave the last time, and for which page. */
    @Volatile
    private var lastImage: SoftReference<Pair<String, ByteArray>>? = null

    /**
     * The page as recognition reads it, or null when it has not loaded. Kept while there is memory: half of a double
     * page, or one turned to fit, is decoded and written as a JPEG for each request.
     */
    suspend fun image(): ByteArray? = pageKey().let { if (it == null) pageBytes() else image(it) }

    private suspend fun image(key: String): ByteArray? {
        lastImage?.get()?.let { (page, bytes) -> if (page == key) return bytes }
        // A strip's holder may have gone on to another page meanwhile
        return pageBytes()?.also { if (pageKey() == key) lastImage = SoftReference(key to it) }
    }

    /**
     * [viewRect], in [view]'s coordinates, on the image as it is displayed, and
     * that image's width; null when it is not on screen yet.
     */
    fun toSource(viewRect: RectF): Pair<RectF, Int>? {
        val rect = view.viewToSourceRect(viewRect) ?: return null
        return rect to (view.sourceWidth() ?: return null)
    }

    /** Call from the holder's bind. */
    fun bind() = with(view) {
        bound += this@PageTranslationBinder
        lastImage = null
        setTranslation(null)
        onTranslationBlocksChanged = { blocks ->
            pageKey()?.let { pageTranslator.replaceOverlay(it, blocks) }
        }
        onTranslationPhraseSelected = { phrase -> activity().onTranslatePhraseSelected(phrase) }
        onTranslationBlockTranslateRequested = ::translateBlock
        onTranslationBlockEditRequested = ::editBlock
        onTranslationBlockCloudRetryRequested = ::cloudRetryBlock
        translationCloudRetryAvailable = pageTranslator.isRetryEngineUsable
    }

    /**
     * Call from the holder's recycle. The view is about to be reused for
     * another page, and a stale overlay would briefly draw over it.
     */
    fun recycle() {
        bound -= this
        lastImage = null
        view.setTranslation(null)
    }

    /**
     * Draws [translation] on whichever holder shows the page [key] now. That need not be this one: a strip hands
     * its holders on to other pages, and a paged reader makes new ones while a translation is on its way.
     */
    private fun showOn(key: String, translation: PageTranslation) {
        for (holder in bound.toList()) if (holder.pageKey() == key) holder.view.setTranslation(translation)
    }

    /** Call once the image is on screen, to restore what was translated earlier. */
    fun restoreCached() {
        pageKey()?.let { key -> pageTranslator.cachedOverlay(key)?.let(view::setTranslation) }
    }

    /**
     * Translates a user-selected area. [viewRect] is in [view]'s coordinate
     * space, which is what the selection overlay reports. [onDone] gets how it
     * went, on the main thread; null when there was no page to read.
     */
    fun translateRegion(viewRect: RectF, onDone: (RegionTranslateResult?) -> Unit) {
        val key = pageKey() ?: return onDone(null)
        val (sourceRect, sourceWidth) = toSource(viewRect) ?: run {
            logcat(LogPriority.INFO) { "Translate area: page $key is not on screen yet" }
            return onDone(null)
        }
        val where = describePlace()
        val savedPage = savedPage
        val series = page()?.chapter?.chapter?.mangaId?.toString()
        val title = activity().viewModel.manga?.title
        val isCropped = view.isCropped
        // Always: the reader's save button may want it later
        val recorder = TraceRecorder(key, where)
        // Dev builds only: the regression fixture and the debug view
        val saveFixture = BuildConfig.DEBUG && translationPreferences.saveTranslationFixtures.get()
        val debugView = BuildConfig.DEBUG && translationPreferences.showRecognitionDebugView.get()
        scope.launch(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            var firstBoxMs: Long? = null
            var page: ByteArray? = null
            val result = try {
                val bytes = image(key)
                if (bytes == null) {
                    logcat(LogPriority.INFO) { "Translate area: page $key has no image yet" }
                    withContext(Dispatchers.Main) { onDone(null) }
                    return@launch
                }
                page = bytes
                val region = Rect(
                    sourceRect.left.toInt(),
                    sourceRect.top.toInt(),
                    sourceRect.right.toInt(),
                    sourceRect.bottom.toInt(),
                )
                // Each box is drawn the moment its block is final, so one slow
                // block no longer holds up the page. Not under the debug view,
                // which draws once, at the end.
                val onShown: (suspend (PageTranslation) -> Unit)? = if (debugView) {
                    null
                } else {
                    { ready ->
                        withContext(Dispatchers.Main) {
                            if (firstBoxMs == null) firstBoxMs = System.currentTimeMillis() - started
                            showOn(key, pageTranslator.previewOverlay(key, ready))
                        }
                    }
                }
                imageOf(bytes, isCropped).use { image ->
                    pageTranslator.translateRegion(
                        image,
                        region,
                        sourceWidth,
                        trace = recorder,
                        bubbles = true,
                        series = series,
                        title = title,
                        onShown = onShown,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
                RegionTranslateResult.Unread
            }
            logcat(LogPriority.INFO) {
                val firstBox = firstBoxMs?.let { "first box $it ms, " }.orEmpty()
                "Translate area: ${result.describe()}, $firstBox${System.currentTimeMillis() - started} ms; " +
                    "$where, selection ${sourceRect.toShortString()} of $sourceWidth px wide"
            }
            val trace = recorder.build()
            val isRead = result != RegionTranslateResult.Failed && result != RegionTranslateResult.Unread
            if (trace != null && savedPage != null && isRead) {
                savedPages.remember(savedPage, trace)
            }
            if (trace != null && saveFixture) page?.let { FixtureWriter.write(view.context, trace, it) }
            withContext(Dispatchers.Main) {
                showRegionResult(key, result, trace.takeIf { debugView })
                onDone(result)
            }
        }
    }

    /** Read on the main thread, where the reader's state lives. */
    fun describePlace(): String = try {
        activity().describePage(page()?.chapter?.chapter?.id, page()?.index)
    } catch (_: Exception) {
        "page ${pageKey()}"
    }

    /** [debug]: the debug view's trace, drawn on the page in place of the boxes. */
    private fun showRegionResult(key: String, result: RegionTranslateResult, debug: TranslationTrace? = null) {
        if (result is RegionTranslateResult.Success) {
            val activity = activity()
            activity.toastEngineFallback(result)
            if (translationPreferences.translateResultDisplay.get() == TranslateResultDisplay.PANEL) {
                activity.showTranslationResult(result.translation)
            } else {
                val merged = pageTranslator.storeOverlay(key, result.translation)
                if (debug == null) showOn(key, merged)
            }
        }
        if (debug != null && pageKey() == key) {
            view.setTranslation(PageTranslation(debug.imageWidth, debug.imageHeight, emptyList(), debug))
        }
    }

    /** Original-first mode: translates one block in place. */
    private fun translateBlock(block: TranslatedBlock) {
        val key = pageKey() ?: return
        scope.launch(Dispatchers.IO) {
            val translated = pageTranslator.translateSingle(block.sourceText)
            withContext(Dispatchers.Main) {
                if (translated != null) {
                    pageTranslator.updateOverlayBlock(key, block, translated)?.let { showOn(key, it) }
                } else {
                    activity().toast(MR.strings.translate_selection_failed)
                }
            }
        }
    }

    /**
     * Opens the block's recognized text in the bottom panel; whatever the user
     * translates there replaces this block in place.
     */
    private fun editBlock(block: TranslatedBlock) {
        val key = pageKey() ?: return
        activity().openTextEditor(block.sourceText) { source, translation ->
            pageTranslator.updateOverlayBlock(key, block, translation, source)?.let { showOn(key, it) }
        }
    }

    /** Reads one block again with the paid cloud recognizer, on request. */
    private fun cloudRetryBlock(block: TranslatedBlock) {
        val key = pageKey() ?: return
        val isCropped = view.isCropped
        view.setTranslationBusyBlock(block)
        scope.launch(Dispatchers.IO) {
            val result = try {
                val bytes = image(key)
                if (bytes == null) {
                    CloudRetryResult.Failed
                } else {
                    imageOf(bytes, isCropped).use { pageTranslator.retryBlockWithCloud(it, block) }
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
                CloudRetryResult.Failed
            }
            logcat(LogPriority.INFO) {
                val now = when (result) {
                    is CloudRetryResult.Success -> "'${result.sourceText}' -> '${result.translation}'"
                    is CloudRetryResult.RecognizedOnly -> "'${result.sourceText}', not translated"
                    else -> result::class.simpleName
                }
                "Cloud re-read of '${block.sourceText}': $now"
            }
            withContext(Dispatchers.Main) {
                view.setTranslationBusyBlock(null)
                applyCloudRetry(key, block, result)
            }
        }
    }

    private fun applyCloudRetry(key: String, block: TranslatedBlock, result: CloudRetryResult) {
        val activity = activity()
        when (result) {
            is CloudRetryResult.Success ->
                pageTranslator.updateOverlayBlock(key, block, result.translation, result.sourceText)
                    ?.let { showOn(key, it) }
            is CloudRetryResult.RecognizedOnly -> {
                pageTranslator.updateOverlayBlock(key, block, "", result.sourceText)
                    ?.let { showOn(key, it) }
                activity.toast(MR.strings.translate_selection_failed)
            }
            CloudRetryResult.NoText -> activity.toast(MR.strings.translate_selection_no_text)
            CloudRetryResult.NotConfigured -> activity.toast(MR.strings.cloud_ocr_not_configured)
            CloudRetryResult.Failed -> activity.toast(MR.strings.translate_selection_failed)
        }
    }
    private companion object {
        /** Those that show a page, or are about to; only touched on the main thread. Weakly: a paged holder is just let go. */
        val bound: MutableSet<PageTranslationBinder> = Collections.newSetFromMap(WeakHashMap())
    }
}
