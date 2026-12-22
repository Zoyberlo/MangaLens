package mihon.feature.translate.saved

/**
 * The names of a saved page's files, which tell all the button shows: whose they
 * are and how many lines they hold. A page is `chapterId:pageIndex`, as in the
 * overlay cache. Android-free, covered by `SavedPageNamesTest`.
 */
object SavedPageNames {

    /** A page's [image][extension]: "1234-7.jpg". */
    fun image(page: String, extension: String) = "${stem(page)}.$extension"

    /** Its translation number [number], in which [lines] lines were read: "1234-7.t1.26.json". */
    fun trace(page: String, number: Int, lines: Int) = "${stem(page)}.t$number.$lines.json"

    /** Its frames, [count] of them: "1234-7.f.2.json". */
    fun frames(page: String, count: Int) = "${stem(page)}.f.$count.json"

    fun isOf(page: String, name: String) = name.startsWith("${stem(page)}.")

    fun isFrames(name: String) = COUNTED.matchEntire(name)?.groupValues?.get(3) == "f"

    /**
     * The saved pages among a folder's files, each with its lines, a frame
     * counting as one. An image alone is no saved page: it is written first and
     * removed last.
     */
    fun linesByPage(names: List<String>): Map<String, Int> = names
        .mapNotNull(COUNTED::matchEntire)
        .groupingBy { "${it.groupValues[1]}:${it.groupValues[2]}" }
        .fold(0) { lines, name -> lines + (name.groupValues[4].toIntOrNull() ?: 0) }

    private fun stem(page: String) = page.replace(':', '-')

    private val COUNTED = Regex("""(\d+)-(\d+)\.(t\d+|f)\.(\d+)\.json""")
}
