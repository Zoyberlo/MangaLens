package mihon.feature.translate

import mihon.feature.translate.debug.TraceLine
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toTextBox

/**
 * How many expected blocks were read right: every word of the block's lines,
 * joined in order, as written ([ReadWords]). It scores the reading and nothing
 * after it; how the lines were grouped does not matter either.
 */
object ReadingScore {

    class Block(val page: String, val number: Int, val expected: String, val read: String, val byPaddle: String) {
        val isRight get() = ReadWords.of(read) == ReadWords.of(expected)
    }

    fun blocks(fixtures: List<Pair<String, TranslationTrace>>): List<Block> = fixtures.flatMap { (name, trace) ->
        val rows = missedRows(trace.lines)
        trace.expected.mapIndexed { index, block ->
            val lines = block.lines.flatMap { line ->
                val (above, below) = rows[line].orEmpty().partition { it.middle < trace.lines[line].middle }
                above + trace.lines[line] + below
            }
            Block(
                page = name,
                number = index + 1,
                expected = block.text,
                read = lines.joinToString(" ") { it.text },
                byPaddle = block.lines.joinToString(" ") { trace.lines[it].paddle.orEmpty() },
            )
        }
    }

    /**
     * The lines ML Kit did not find, by the found line each belongs to: the
     * closest one, or that of a missed line which is closer.
     */
    private fun missedRows(lines: List<TraceLine>): Map<Int, List<TraceLine>> {
        val owners = lines.indices.filter { lines[it].mlKit != null }.associateWithTo(mutableMapOf()) { it }
        val missed = lines.indices.filter { lines[it].mlKit == null }.toMutableList()
        val rows = missed.toList()
        while (missed.isNotEmpty() && owners.isNotEmpty()) {
            val (row, line) = missed.flatMap { row -> owners.keys.map { row to it } }
                .minBy { (row, line) -> distance(lines[row].area.toTextBox(), lines[line].area.toTextBox()) }
            owners[row] = owners.getValue(line)
            missed -= row
        }
        return rows.sortedBy { lines[it].middle }.groupBy({ owners[it] ?: it }, lines::get)
    }

    private fun distance(a: TextBox, b: TextBox): Int =
        maxOf(a.top - b.bottom, b.top - a.bottom, 0) + maxOf(a.left - b.right, b.left - a.right, 0)

    private val TraceLine.middle get() = area[1] + area[3]

    fun report(fixtures: List<Pair<String, TranslationTrace>>, isWord: (String) -> Boolean): String = buildString {
        val blocks = blocks(fixtures)
        fun repaired(text: String) =
            OcrText.repairLetterConfusions(OcrText.repairDigitConfusions(text, isWord), isWord)
        fun right(text: String, block: Block) = ReadWords.of(text) == ReadWords.of(block.expected)

        appendLine("Reading: expected blocks with every word right, of ${blocks.size}")
        appendLine(
            "Total: ${blocks.count { it.isRight }} (PaddleOCR alone ${blocks.count { right(it.byPaddle, it) }}); " +
                "${blocks.count { right(repaired(it.read), it) }} after the dictionary repair",
        )
        val lines = fixtures.flatMap { it.second.lines }
        val twice = lines.count { it.second != null }
        appendLine(
            "Read twice: $twice of ${lines.size} lines (${twice * 100 / lines.size.coerceAtLeast(1)}%); " +
                "${lines.count { it.wide != null }} boxes widened, ${lines.count { it.mlKit == null }} lines added",
        )
        for (block in blocks) {
            val after = repaired(block.read)
            if (after != block.read) {
                appendLine("    the repair would change ${block.page} #${block.number}: '${block.read}' -> '$after'")
            }
        }
        val wrong = blocks.filterNot { it.isRight }
        appendLine("Wrong: ${wrong.size}")
        wrong.forEach { appendLine("    ${it.page} #${it.number}: '${it.read}', should be '${it.expected}'") }
    }
}
