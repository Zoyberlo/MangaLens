package mihon.feature.translate

import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.children
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonPageHolder
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.feature.translate.saved.PageSaver
import mihon.feature.translate.saved.SavePageActions
import mihon.feature.translate.saved.SavedPageNames
import mihon.feature.translate.webgpu.WebGpuPanelTranslation
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import kotlin.math.abs

/**
 * The reader's half of the translation feature: the bottom panel, the
 * rubber-band area selector, and the quota notices.
 *
 * All of this used to sit in ReaderActivity — a file upstream maintains and
 * has already restructured under us once. None of it is about being a reader
 * activity; it needs a container to put views in, a scope, and a way to close
 * the reader menu, and those are what it now asks for.
 *
 * @param currentViewer the reader's live viewer, which decides where a
 * selection is translated. Read on each call, never cached: it changes when
 * the user switches reading mode.
 * @param dictation resolved lazily — the panel owns the editor that dictation
 * writes into, and dictation owns the mic button the panel shows, so one of
 * the two references has to be late.
 */
class ReaderTranslationController(
    private val activity: ReaderActivity,
    /**
     * Resolved on each use, never at construction: the activity holds its
     * binding in a lateinit that only onCreate assigns, so reading it while
     * the activity's fields initialise throws.
     */
    private val container: () -> FrameLayout,
    private val scope: CoroutineScope,
    private val currentViewer: () -> Any?,
    private val closeMenu: () -> Unit,
    private val showHint: (StringResource) -> Unit,
    private val dictation: () -> ReaderDictation,
) {

    private val translationPreferences by lazy { activity.translationGraph.translationPreferences }
    private val textTranslator by lazy { activity.translationGraph.textTranslator }
    private val pageTranslator by lazy { activity.translationGraph.pageTranslator }
    private val quotaNotifier by lazy { activity.translationGraph.quotaNotifier }

    private val pageSaver by lazy { PageSaver(activity, scope) }

    private val webGpu by lazy { WebGpuPanelTranslation(activity, container, scope, ::showTranslationResult) }

    private var panel: WordInspectorView? = null
    private var selector: TranslateSelectionView? = null
    private var lookupJob: Job? = null

    /**
     * Set while the panel's editor was opened from an overlay block, so the
     * corrected text and its translation can be written back into that block.
     */
    private var pendingEditTarget: ((String, String) -> Unit)? = null

    /** The recognized text the editor was opened on, to log what the user changed. */
    private var editOriginal: String? = null

    private var scrollAccumulator = 0f

    /**
     * Call once from the reader's onCreate. Loads the models when the bars
     * with the button on them come up, so the first "translate area" is fast
     * and one who only reads pays nothing, and surfaces metered-service quota
     * news where the user will see it: those services bill their account, not
     * ours.
     */
    fun start() {
        activity.viewModel.state
            .map { it.menuVisible }
            .distinctUntilChanged()
            .filter { it && pageTranslator.wasUsedLately() }
            .onEach { warmUp() }
            .flowOn(Dispatchers.IO)
            .launchIn(scope)
        pageSaver.start()
        quotaNotifier.events
            .onEach { event -> activity.toast(quotaMessage(event)) }
            .launchIn(scope)
    }

    private fun warmUp() {
        scope.launch(Dispatchers.IO) { pageTranslator.warmUp() }
    }

    /** What dictation writes into, or null while the panel is closed. */
    val editor: WordInspectorView?
        get() = panel

    // region Panel

    /**
     * Shows the panel for a word or phrase picked in a translation overlay,
     * with its translation variants. Null hides the panel.
     */
    fun onPhraseSelected(phrase: String?) {
        if (phrase == null) {
            hide("word unpicked")
            return
        }
        logcat(LogPriority.DEBUG) { "Panel: looking up '$phrase'" }
        pendingEditTarget = null
        editOriginal = null
        val panel = ensurePanel()
        scrollAccumulator = 0f
        panel.showLoading(phrase)
        reveal(panel)
        lookupVariants(panel, phrase)
    }

    /**
     * Panel result-display mode: shows a whole selection's translation in the
     * panel instead of overlay boxes.
     */
    fun showTranslationResult(translation: PageTranslation) {
        val original = translation.blocks.joinToString("\n\n") { it.sourceText }
        val translated = translation.blocks
            .mapNotNull { it.translatedText.takeIf(String::isNotBlank) }
            .joinToString("\n\n")
        if (original.isBlank() || translated.isBlank()) return
        logcat(LogPriority.DEBUG) { "Panel: showing the result" }
        pendingEditTarget = null
        editOriginal = null
        val panel = ensurePanel()
        scrollAccumulator = 0f
        panel.showResult(original, translated)
        reveal(panel)
    }

    /**
     * Opens the editor on [initial] — empty for typing or dictating from
     * scratch. [onTranslated] receives the final text and its translation when
     * the editor is confirmed, so the caller can write the result back, e.g.
     * into the overlay block the text came from.
     */
    fun openTextEditor(initial: String, onTranslated: ((String, String) -> Unit)? = null) {
        logcat(LogPriority.DEBUG) {
            if (initial.isEmpty()) "Panel: editor opened empty" else "Panel: editing '$initial'"
        }
        pendingEditTarget = onTranslated
        editOriginal = initial.takeIf { onTranslated != null }
        val panel = ensurePanel()
        lookupJob?.cancel()
        scrollAccumulator = 0f
        reveal(panel)
        panel.startEditing(initial)
    }

    /**
     * Manual entry: opens the editor with nothing in it, for text that is not
     * on the page, or that recognition cannot read.
     */
    fun startManualTranslate() {
        logcat(LogPriority.DEBUG) { "Manual translate" }
        closeMenu()
        openTextEditor("")
    }

    /** The reader calls this when the page changes. */
    fun hidePanel() = hide("page changed")

    private fun hide(reason: String) {
        if (panel?.visibility == View.VISIBLE) logcat(LogPriority.DEBUG) { "Panel hidden: $reason" }
        lookupJob?.cancel()
        dictation().cancel()
        pendingEditTarget = null
        editOriginal = null
        panel?.onHidden()
        panel?.visibility = View.GONE
    }

    /**
     * Called by the webtoon viewer on every scroll: once the reader has moved
     * on — about a third of a screen — the panel is stale, so hide it.
     */
    fun onReaderScrolled(dy: Int) {
        val panel = panel ?: return
        if (panel.visibility != View.VISIBLE) return
        // Never yank the panel away mid-edit
        if (panel.isEditingText) return
        scrollAccumulator += abs(dy)
        if (scrollAccumulator > container().height / 3f) {
            hide("page scrolled")
        }
    }

    private fun reveal(panel: WordInspectorView) {
        panel.visibility = View.VISIBLE
        panel.bringToFront()
    }

    private fun lookupVariants(panel: WordInspectorView, phrase: String) {
        lookupJob?.cancel()
        lookupJob = scope.launch(Dispatchers.IO) {
            val from = translationPreferences.autoTranslateSourceLanguage.get().langCode
            val to = translationPreferences.autoTranslateTargetLanguage.get()
            val variants = textTranslator.lookupVariants(phrase, from, to)
            withContext(Dispatchers.Main) { panel.showVariantsFor(phrase, variants) }
        }
    }

    /** Translates whatever the user typed, dictated or corrected. */
    private fun onEditorTextSubmitted(text: String) {
        val panel = panel ?: return
        // A correction of recognized text is the clearest record of a
        // misreading there is: the user wrote down what it should have been
        val original = editOriginal
        if (original != null && original != text) {
            logcat(LogPriority.INFO) { "Corrected by the user: '$original' -> '$text'" }
        }
        dictation().cancel()
        panel.showTranslating()
        lookupJob?.cancel()
        lookupJob = scope.launch(Dispatchers.IO) {
            val translated = pageTranslator.translateSingle(text)
            withContext(Dispatchers.Main) {
                if (translated.isNullOrBlank()) {
                    activity.toast(MR.strings.translate_selection_failed)
                    panel.startEditing(text)
                } else {
                    panel.showResult(text, translated)
                    pendingEditTarget?.invoke(text, translated)
                }
            }
        }
    }

    private fun ensurePanel(): WordInspectorView {
        return panel ?: WordInspectorView(activity).also { view ->
            view.onDismiss = { hide("dismissed") }
            view.onPhraseTap = { phrase -> lookupVariants(view, phrase) }
            view.onTextSubmitted = ::onEditorTextSubmitted
            view.onVoiceInput = { dictation().toggle() }
            panel = view
            container().addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM,
                ),
            )
        }
    }

    // endregion

    // region Selection

    /** Shows the "translate area" rubber-band selector over the current page. */
    fun startSelection() {
        warmUp()
        select { rect ->
            showHint(MR.strings.translate_in_progress)
            translate(rect)
        }
        // The long-press that translates the whole screen has existed since the
        // beginning and is invisible: nothing on screen suggests a gesture is
        // there. Say so the first few times, then stop nagging.
        val shown = translationPreferences.translateHintsShown.get()
        if (shown < LONG_PRESS_HINTS) {
            translationPreferences.translateHintsShown.set(shown + 1)
            showHint(MR.strings.translate_selection_hint_long_press)
        } else {
            showHint(MR.strings.translate_selection_hint)
        }
    }

    /** Shows the selector; [onRect] gets the area drawn, in [container]'s coordinates, if one is. */
    private fun select(onRect: (RectF) -> Unit) {
        logcat(LogPriority.DEBUG) { "Selection started" }
        closeMenu()
        val selector = selector ?: TranslateSelectionView(activity).also { view ->
            selector = view
            container().addView(
                view,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        selector.onSelectionFinished = { rect ->
            selector.visibility = View.GONE
            logcat(LogPriority.DEBUG) {
                if (rect == null) "Selection cancelled" else "Selection drawn: ${rect.toShortString()}"
            }
            rect?.let(onRect)
        }
        selector.visibility = View.VISIBLE
        selector.bringToFront()
    }

    /**
     * Long-press on the translate button: translate everything currently on
     * screen, without drawing a selection.
     */
    fun translateFullPage() {
        logcat(LogPriority.DEBUG) { "Translate whole screen (long-press)" }
        warmUp()
        closeMenu()
        showHint(MR.strings.translate_in_progress)
        when (val viewer = currentViewer()) {
            // One surface for every page: what is on it, cut to the pages
            is WebGpuViewer -> webGpu.translate(viewer, null)
            is PagerViewer -> viewer.currentPageHolder()?.let { holder ->
                val all = RectF(0f, 0f, holder.width.toFloat(), holder.height.toFloat())
                holder.translation.translateRegion(all, PagesAsked { activity.toast(it) }.ask())
            }
            is WebtoonViewer -> {
                val container = container()
                translate(RectF(0f, 0f, container.width.toFloat(), container.height.toFloat()))
            }
            else -> {}
        }
    }

    /** [rect] is in [container]'s coordinates, which is where the selector draws. */
    private fun translate(rect: RectF) {
        val viewer = currentViewer()
        // Draws every page into one GPU surface, so no holder to hand this
        // to: the result goes to the panel (see decisions.md)
        if (viewer is WebGpuViewer) {
            webGpu.translate(viewer, rect)
        } else {
            val pages = PagesAsked { activity.toast(it) }
            forPagesUnder(rect) { page, area -> page.translateRegion(area, pages.ask()) }
        }
    }

    /** Does [onPage] to every page under [rect], which it gets in that page view's coordinates. */
    private fun forPagesUnder(rect: RectF, onPage: (PageTranslationBinder, RectF) -> Unit) {
        when (val viewer = currentViewer()) {
            is PagerViewer -> viewer.currentPageHolder()?.let { holder ->
                onPage(holder.translation, rect.relativeTo(holder))
            }
            // Takes coordinates in the recycler's parent, as the recycler's own
            // left and top are part of its mapping
            is WebtoonViewer -> (viewer.recycler.parent as? View)?.let { parent ->
                viewer.translateRegionAt(rect.relativeTo(parent), onPage)
            }
            else -> {}
        }
    }

    /**
     * Moves [this] from [container]'s coordinates into [target]'s. Since Mihon
     * draws the reader through Compose the container is the window's content
     * frame, and the viewer inside it is padded by the system bars, so the two
     * no longer share an origin.
     */
    private fun RectF.relativeTo(target: View): RectF {
        val from = IntArray(2).also(container()::getLocationInWindow)
        val to = IntArray(2).also(target::getLocationInWindow)
        return RectF(this).apply { offset((from[0] - to[0]).toFloat(), (from[1] - to[1]).toFloat()) }
    }

    // endregion

    // region Saving misread pages

    /**
     * What the bar's save button does on the page the reader counts as the
     * current one; null in the WebGPU reader, whose pages have no holder.
     */
    fun savePageActions(state: ReaderViewModel.State): SavePageActions? {
        val viewer = currentViewer()
        if (viewer is WebGpuViewer) return null
        val chapter = state.currentChapter?.chapter
        // Of a double page shown in halves, only its holder knows which one is in front
        val page = (viewer as? PagerViewer)?.currentPageHolder()?.translation?.savedPage
            ?: state.manga?.let {
                if (chapter !=
                    null
                ) {
                    SavedPageNames.page(it, chapter, state.currentPage - 1)
                } else {
                    null
                }
            }
        return SavePageActions(
            page = page,
            onClick = { holderOf(page)?.let(pageSaver::toggle) },
            onLongClick = {
                select { rect -> forPagesUnder(rect, pageSaver::saveFrame) }
                showHint(MR.strings.saved_page_frame_hint)
            },
        )
    }

    private fun holderOf(page: String?): PageTranslationBinder? = when (val viewer = currentViewer()) {
        is PagerViewer -> viewer.currentPageHolder()?.translation
        is WebtoonViewer -> with(viewer.recycler) {
            children.mapNotNull { (getChildViewHolder(it) as? WebtoonPageHolder)?.translation }
                .firstOrNull { it.savedPage == page }
        }
        else -> null
    }

    // endregion

    private companion object {
        /** Enough to be noticed, few enough not to become wallpaper. */
        const val LONG_PRESS_HINTS = 5
    }

    /** Which notice a metered service's quota event deserves. */
    fun quotaMessage(event: QuotaEvent): StringResource = when (event.kind) {
        QuotaKind.CLOUD_OCR -> when (event.level) {
            QuotaLevel.APPROACHING -> MR.strings.cloud_ocr_approaching_limit
            QuotaLevel.REACHED -> MR.strings.cloud_ocr_limit_reached
            QuotaLevel.RATE_LIMITED -> MR.strings.cloud_ocr_rate_limited
            QuotaLevel.FAILED -> MR.strings.cloud_ocr_failed
        }
        QuotaKind.AZURE_OCR -> when (event.level) {
            QuotaLevel.APPROACHING -> MR.strings.azure_ocr_approaching_limit
            QuotaLevel.REACHED -> MR.strings.azure_ocr_limit_reached
            QuotaLevel.RATE_LIMITED -> MR.strings.cloud_ocr_rate_limited
            QuotaLevel.FAILED -> MR.strings.azure_ocr_failed
        }
        QuotaKind.GEMINI_OCR -> when (event.level) {
            QuotaLevel.APPROACHING -> MR.strings.gemini_ocr_approaching_limit
            QuotaLevel.REACHED -> MR.strings.gemini_ocr_limit_reached
            QuotaLevel.RATE_LIMITED -> MR.strings.cloud_ocr_rate_limited
            QuotaLevel.FAILED -> MR.strings.gemini_ocr_failed
        }
        QuotaKind.DEEPL -> when (event.level) {
            QuotaLevel.APPROACHING -> MR.strings.deepl_approaching_limit
            QuotaLevel.REACHED -> MR.strings.deepl_limit_reached
            QuotaLevel.RATE_LIMITED -> MR.strings.cloud_ocr_rate_limited
            QuotaLevel.FAILED -> MR.strings.translate_selection_failed
        }
    }
}
