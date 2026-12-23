package mihon.feature.reader

import android.content.Context
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import java.net.URI

/**
 * Whether a series with no reading mode of its own should be read as a
 * webtoon, judged from the first pages of the chapter being opened.
 *
 * Pages 1 to 5 vote; page 0 is often a cover or a credits page, of any shape,
 * and never does. It takes [TALL_VOTES] tall voters to switch, and one page
 * wider than tall among them vetoes it: that is a manga spread. A single tall
 * page proves nothing, since manga chapters carry long credits pages,
 * recruitment banners and illustrations, and one switch is for good: the
 * series' mode is saved. So a chapter of one or two pages never switches, not
 * even a webtoon stitched into one giant image (`decisions.md`).
 *
 * One source needs no vote: WEBTOON has strips only, and cuts them into slices
 * too short to count as tall ([isStripSource], [switchedBySource]).
 *
 * Pure, so the rule is tested without a device; `ReaderViewModel` measures the
 * pages and calls [decide] once every voter has loaded or failed.
 */
object WebtoonDetection {

    /** A page at least this many times taller than wide is a strip. */
    const val TALL_RATIO = 2.5

    /** Tall voters it takes to switch. */
    const val TALL_VOTES = 2

    private val VOTERS = 1..5

    private const val WEBTOON_HOST = "webtoons.com"

    /** Whether a source at [address] has strips only: WEBTOON, by the host, not by the name it goes by. */
    fun isStripSource(address: String?): Boolean {
        val host = address?.let { runCatching { URI(it.trim()).host }.getOrNull() }?.lowercase() ?: return false
        return host == WEBTOON_HOST || host.endsWith(".$WEBTOON_HOST")
    }

    /**
     * Whether a series from a source at [address] opens as a strip before a page
     * is seen: only while it has no reading mode of its own ([ownMode]) and the
     * [defaultMode] is by pages, so that a choice by hand always wins.
     */
    fun opensAsStrip(address: String?, ownMode: Int, defaultMode: Int): Boolean =
        ReadingMode.fromPreference(ownMode) == ReadingMode.DEFAULT &&
            ReadingMode.isPagerType(defaultMode) && isStripSource(address)

    /**
     * The indices of the pages that vote in a chapter of [pageCount] pages;
     * empty when there are too few for a decision.
     */
    fun voters(pageCount: Int): List<Int> {
        val present = VOTERS.filter { it < pageCount }
        return if (present.size >= TALL_VOTES) present else emptyList()
    }

    /** Sizes of pages outside [voters], and unknown ones, are ignored. */
    fun decide(pages: List<PageSize>): WebtoonVerdict {
        val known = pages.filter { it.index in VOTERS && it.isKnown }
        return when {
            known.any { it.isWide } -> WebtoonVerdict.WIDE_PAGE
            known.count { it.isTall } >= TALL_VOTES -> WebtoonVerdict.WEBTOON
            else -> WebtoonVerdict.PAGED
        }
    }

    /** One INFO line under this object's name: [describe]. */
    fun log(title: String?, pages: List<PageSize>, verdict: WebtoonVerdict) {
        logcat(LogPriority.INFO) { describe(title, pages, verdict) }
    }

    /** The same for a series switched by its source, at [address]. */
    fun log(title: String?, address: String) {
        logcat(LogPriority.INFO) { describe(title, address) }
    }

    /** Its log line. */
    fun describe(title: String?, address: String): String =
        "${WebtoonVerdict.WEBTOON.outcome}; ${title.orEmpty()}; source $address"

    /** The log line: the outcome and every voter's size, so the log shows why. */
    fun describe(title: String?, pages: List<PageSize>, verdict: WebtoonVerdict): String {
        val sizes = pages.joinToString { page ->
            val size = if (page.isKnown) "${page.width}x${page.height}" else "unknown"
            val shape = when {
                !page.isKnown -> ""
                page.isWide -> " wide"
                page.isTall -> " tall"
                else -> ""
            }
            "${page.index}: $size$shape"
        }
        return "${verdict.outcome}; ${title.orEmpty()}; pages $sizes"
    }

    private val PageSize.isKnown get() = width > 0 && height > 0
    private val PageSize.isTall get() = height >= width * TALL_RATIO
    private val PageSize.isWide get() = width > height
}

/** A page's size in pixels; 0 when it failed to load or decode. */
data class PageSize(val index: Int, val width: Int, val height: Int)

enum class WebtoonVerdict(val outcome: String) {
    WEBTOON("switched to webtoon"),
    PAGED("stayed paged"),
    WIDE_PAGE("stayed paged, vetoed by a wide page"),
}

/**
 * Tells the reader the series was switched, since the switch is saved and
 * changes how every later chapter opens. Through the application context, so
 * `ReaderViewModel` needs no event for it.
 */
fun announceWebtoonSwitch(context: Context) {
    context.toast(MR.strings.reader_webtoon_auto_switched)
}

/**
 * [manga], switched to webtoon mode for good when its [source] has nothing but
 * strips ([WebtoonDetection.opensAsStrip]). To be called before the reader learns
 * of the series, so that no page of it shows in paged mode first.
 */
suspend fun switchedBySource(
    context: Context,
    manga: Manga,
    source: Source,
    defaultMode: Int,
    setMangaViewerFlags: SetMangaViewerFlags,
    getManga: GetManga,
): Manga {
    val address = (source as? HttpSource)?.baseUrl
    if (!WebtoonDetection.opensAsStrip(address, manga.readingMode.toInt(), defaultMode)) return manga
    setMangaViewerFlags.awaitSetReadingMode(manga.id, ReadingMode.WEBTOON.flagValue.toLong())
    WebtoonDetection.log(manga.title, address.orEmpty())
    withContext(Dispatchers.Main) { announceWebtoonSwitch(context) }
    return getManga.await(manga.id) ?: manga
}
