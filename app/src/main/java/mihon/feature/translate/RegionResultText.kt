package mihon.feature.translate

import android.content.Context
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
    RegionTranslateResult.Failed -> "translation failed"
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
