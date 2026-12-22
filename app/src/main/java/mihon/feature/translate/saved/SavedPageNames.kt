package mihon.feature.translate.saved

import eu.kanade.tachiyomi.util.lang.Hash
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/** The half of a double page that the pager shows as a page of its own. */
enum class PageHalf(val mark: String) {
    LEFT("l"),
    RIGHT("r"),
    ;

    companion object {
        /** As `splitInHalf` in `PageImageProcessing.kt` picks it. */
        fun of(isSecond: Boolean, isLeftToRight: Boolean, isInverted: Boolean) =
            if ((isLeftToRight != isSecond) != isInverted) LEFT else RIGHT
    }
}

/**
 * The names of a saved page's files, which tell all the button shows: whose they
 * are and how many lines they hold. Android-free, covered by `SavedPageNamesTest`.
 */
object SavedPageNames {

    /**
     * What a page is saved as: "0f3a…-7", or "0f3a…-7l" for half of it. Not by
     * the chapter's id: the folder outlives the installation whose database
     * numbered it, and several installations may share the folder.
     */
    fun page(manga: Manga, chapter: Chapter, index: Int, half: PageHalf? = null): String {
        val place = Hash.sha256("${manga.source}\n${manga.url}\n${chapter.url}").take(HASH_LENGTH)
        return "$place-$index${half?.mark.orEmpty()}"
    }

    /** A page's image: "0f3a…-7.jpg". */
    fun image(page: String, extension: String) = "$page.$extension"

    /** Its translation number [number], in which [lines] lines were read: "0f3a…-7.t1.26.json". */
    fun trace(page: String, number: Int, lines: Int) = "$page.t$number.$lines.json"

    /** Its frames, [count] of them: "0f3a…-7.f.2.json". */
    fun frames(page: String, count: Int) = "$page.f.$count.json"

    fun isOf(page: String, name: String) = name.startsWith("$page.")

    fun isFrames(name: String) = COUNTED.matchEntire(name)?.groupValues?.get(2) == "f"

    /**
     * The saved pages among a folder's files, each with its lines, a frame
     * counting as one. An image alone is no saved page: it is written first and
     * removed last.
     */
    fun linesByPage(names: List<String>): Map<String, Int> = names
        .mapNotNull(COUNTED::matchEntire)
        .groupingBy { it.groupValues[1] }
        .fold(0) { lines, name -> lines + (name.groupValues[3].toIntOrNull() ?: 0) }

    private const val HASH_LENGTH = 16
    private val COUNTED = Regex("""([0-9a-f]{$HASH_LENGTH}-\d+[lr]?)\.(t\d+|f)\.(\d+)\.json""")
}
