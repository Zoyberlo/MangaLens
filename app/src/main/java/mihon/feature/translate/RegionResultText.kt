package mihon.feature.translate

import android.content.Context
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR

/*
 * What a selection's result says, in the log and on screen. Shared by the
 * classic readers' PageTranslationBinder and the WebGPU reader's panel path,
 * so both report a selection the same way.
 */

/** The result in a few words, for the one INFO line per selection. */
internal fun RegionTranslateResult.describe(): String = when (this) {
    is RegionTranslateResult.Success -> buildString {
        append(translation.blocks.size).append(" blocks, read by ").append(usedEngine.displayName)
        if (fellBack) append(" (").append(requestedEngine.displayName).append(" unavailable)")
    }
    RegionTranslateResult.NoText -> "no text recognized"
    RegionTranslateResult.Unread -> "the page could not be read"
    RegionTranslateResult.Failed -> "translation failed"
}

/**
 * What to tell of a request that took in several pages at once, as a screen of a strip does: a failure on any of
 * them, but that there is no text only when none of them had any. A picture without words beside one with them is
 * nothing to tell. Null for a page that had nothing to read yet.
 */
internal fun messageOf(results: List<RegionTranslateResult?>): StringResource? = when {
    RegionTranslateResult.Unread in results -> MR.strings.translate_selection_unread
    RegionTranslateResult.Failed in results -> MR.strings.translate_selection_failed
    results.any { it is RegionTranslateResult.Success } -> null
    RegionTranslateResult.NoText in results -> MR.strings.translate_selection_no_text
    else -> null
}

/** The pages of one request, all asked at once: tells how it went when the last of them is done. Main thread only. */
internal class PagesAsked(private val tell: (StringResource) -> Unit) {
    private val results = mutableListOf<RegionTranslateResult?>()
    private var waiting = 0

    /** Call as a page is asked, and what it gives with that page's result. */
    fun ask(): (RegionTranslateResult?) -> Unit {
        waiting++
        return { result ->
            results += result
            if (--waiting == 0) messageOf(results)?.let(tell)
        }
    }
}

/**
 * "Manga - Chapter 12, page 5": enough to open the same page again and
 * reproduce a reported moment, rather than guess from a screenshot.
 * Read on the main thread, where the reader's state lives.
 */
internal fun ReaderActivity.describePage(chapterId: Long?, pageIndex: Int?): String = try {
    val chapters = viewModel.state.value.viewerChapters
    val chapter = listOfNotNull(chapters?.currChapter, chapters?.prevChapter, chapters?.nextChapter)
        .firstOrNull { it.chapter.id == chapterId }
    val page = pageIndex?.let { "page ${it + 1}" } ?: "page ?"
    "${viewModel.manga?.title} - ${chapter?.chapter?.name ?: "chapter $chapterId"}, $page"
} catch (_: Exception) {
    "page $chapterId:$pageIndex"
}

/**
 * Which engine actually read the page, when it was not the one chosen. Silent
 * fallback to ML Kit is why "I see no difference" was impossible to tell apart
 * from "the engine never ran".
 */
internal fun Context.toastEngineFallback(result: RegionTranslateResult.Success) {
    if (!result.fellBack) return
    toast(
        stringResource(
            MR.strings.translate_engine_fallback,
            result.requestedEngine.displayName,
            result.usedEngine.displayName,
        ),
    )
}
