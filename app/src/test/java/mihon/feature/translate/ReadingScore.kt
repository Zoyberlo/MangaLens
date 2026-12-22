package mihon.feature.translate

import mihon.feature.translate.debug.TranslationTrace

/**
 * How many expected blocks were read right: every word of the block's lines,
 * joined in order, as written. Punctuation, case and hyphenated line breaks
 * aside, so it scores the reading and nothing after it; how the lines were
 * grouped does not matter either.
 */
object ReadingScore {

    private data class Block(
        val page: String,
        val number: Int,
        val expected: String,
        val first: String,
        val both: String,
    )

    fun report(fixtures: List<Pair<String, TranslationTrace>>, isWord: (String) -> Boolean): String = buildString {
        val blocks = fixtures.flatMap { (name, trace) ->
            trace.expected.mapIndexed { index, block ->
                fun read(secondReader: Boolean) =
                    block.lines.joinToString(" ") { trace.lines[it].text(isWord, secondReader) }
                Block(name, index + 1, block.text, read(secondReader = false), read(secondReader = true))
            }
        }
        val lines = fixtures.flatMap { it.second.lines }
        fun right(text: String, block: Block) = words(text) == words(block.expected)
        fun repaired(text: String) =
            OcrText.repairLetterConfusions(OcrText.repairDigitConfusions(text, isWord), isWord)

        appendLine("Reading: expected blocks with every word right, of ${blocks.size}")
        appendLine(
            "Total: ${blocks.count { right(it.first, it) }} by PaddleOCR alone, " +
                "${blocks.count { right(it.both, it) }} with the second reader; after the dictionary repair " +
                "${blocks.count {
                    right(repaired(it.first), it)
                }} and ${blocks.count { right(repaired(it.both), it) }}",
        )
        val again = lines.count { it.isDoubtful(isWord) }
        appendLine("Read twice: $again of ${lines.size} lines (${again * 100 / lines.size.coerceAtLeast(1)}%)")
        val changed = blocks.filter { right(it.first, it) != right(it.both, it) }
        listOf(true to "Right only with the second reader", false to "Wrong only with the second reader")
            .forEach { (better, title) ->
                val group = changed.filter { right(it.both, it) == better }
                appendLine("$title: ${group.size}")
                group.forEach { appendLine("    ${it.page} #${it.number}: '${it.first}' -> '${it.both}'") }
            }
        val wrong = blocks.filterNot { right(it.both, it) }
        appendLine("Still wrong: ${wrong.size}")
        wrong.forEach { appendLine("    ${it.page} #${it.number}: '${it.both}', should be '${it.expected}'") }
    }

    /** The words of [text], as compared: upper case, no punctuation, a word broken at a line's end joined. */
    fun words(text: String): List<String> = text
        .replace(NOT_LATIN, " ")
        .replace(HYPHEN, "")
        .replace(APOSTROPHE, "")
        .replace(PUNCTUATION, " ")
        .uppercase()
        .replace('É', 'E')
        .split(' ')
        .filter { it.isNotEmpty() }

    private val NOT_LATIN = Regex("[\\u3000-\\u30ff\\u3400-\\u9fff\\uac00-\\ud7af\\uff00-\\uffef·]")
    private val HYPHEN = Regex("[-—–]\\s*")
    private val APOSTROPHE = Regex("['’‘´`]")
    private val PUNCTUATION = Regex("[^\\p{L}\\p{Nd}_]+")
}
