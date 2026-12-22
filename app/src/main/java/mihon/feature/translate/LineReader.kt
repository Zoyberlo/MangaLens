package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

/**
 * A line as ML Kit found it: its [box], its reading, and its text's [corners]:
 * x, y pairs, clockwise from where the text starts.
 */
class FoundLine(val box: TextBox, val corners: List<Float>?, val mlKit: String)

/**
 * A line as it was read. [box] takes in what ML Kit's missed; [found] is the
 * index of the line it was, or null for one ML Kit did not find. [first] and
 * [second] are the recognizers' own readings, [second] null when it was not
 * asked, or for a [text] taken from ink beside the line both of the wider crop.
 */
class ReadLine(
    val box: TextBox,
    val text: String,
    val found: Int?,
    val first: LineReading?,
    val second: LineReading?,
)

/**
 * Reads the English lines of a page: where ML Kit found them, with two line
 * recognizers, deciding word by word between all three.
 *
 * 1. Each line is cut out, laid flat if it leans, and read by [first].
 * 2. Where that differs from ML Kit's reading or holds an uncommon word,
 *    [second] reads the line too and [WordVote] decides.
 * 3. Letters beside a line that its box misses ([MissedInk]) are read with it,
 *    and rows of them as lines of their own, when both the reading and its words
 *    are good.
 *
 * Android-free: `RereadPagesTest` runs it on the regression set's images.
 */
class LineReader(
    private val costs: WordCosts,
    private val first: (Pixels) -> LineScores?,
    private val second: (List<Pixels>) -> List<LineScores?>,
) {
    private val vote = WordVote(costs)

    /** The lines, how many [second] read, and for the log what took how long. */
    class Result(val lines: List<ReadLine>, val readTwice: Int, val times: String)

    /** Reads [lines] on [page], in whose pixels their boxes are. */
    fun read(page: Pixels, lines: List<FoundLine>): Result {
        val times = StringBuilder()
        fun <T> timed(what: String, block: () -> T): T {
            val started = System.nanoTime()
            return block().also { times.append("$what ${(System.nanoTime() - started) / 1_000_000}, ") }
        }

        val leans = lines.map { line -> line.corners?.takeIf { abs(angleOf(it)) >= MIN_ANGLE } }
        val crops = timed("crops") {
            lines.mapIndexed { index, line ->
                leans[index]?.let(page::straightened)
                    ?: OcrLayout.lineCrop(line.box, page.width, page.height)?.let(page::crop)
            }
        }
        val firsts = timed("first reader") { crops.map { crop -> crop?.let(first) } }
        val doubtful = lines.indices.filter { index ->
            val reading = firsts[index]?.best?.text ?: return@filter crops[index] != null
            vote.needsSecond(reading, lines[index].mlKit)
        }
        val seconds = timed("second") { doubtful.zip(second(doubtful.map { crops[it]!! })).toMap() }
        val read = timed("vote") {
            lines.mapIndexed { index, line ->
                ReadLine(
                    box = line.box,
                    text = choose(firsts[index], seconds[index], line),
                    found = index,
                    first = firsts[index]?.best,
                    second = seconds[index]?.best,
                )
            }
        }
        val ink = timed("ink") { MissedInk.find(Luma.of(page), lines.map { it.box }) }
        val (all, again) = timed("its reading") { readMissedInk(page, lines, read, leans.map { it != null }, ink) }
        return Result(all, doubtful.size + again, times.removeSuffix(", ").toString())
    }

    private fun choose(first: LineScores?, second: LineScores?, line: FoundLine): String {
        val text = when {
            first != null && second != null -> vote.decide(first, second, line.mlKit)
            second != null -> second.best.text
            // Without a second opinion a much shorter answer is no answer
            first != null && OcrText.isLongEnough(first.best.text, line.mlKit) -> first.best.text
            else -> ""
        }
        if (text.isBlank()) return line.mlKit
        return listOfNotNull(line.mlKit, first?.best?.text).fold(text) { chosen, other ->
            OcrText.withCapitalsOf(other, chosen)
        }
    }

    private fun readMissedInk(
        page: Pixels,
        lines: List<FoundLine>,
        read: List<ReadLine>,
        leans: List<Boolean>,
        ink: MissedInk.Found,
    ): Pair<List<ReadLine>, Int> {
        val wider = ink.widened.filter { (index, box) ->
            val line = lines[index].box
            !leans[index] && max(line.left - box.left, box.right - line.right) > MIN_GROWTH * line.height
        }.toList()
        val boxes = wider.map { it.second } + ink.rows
        if (boxes.isEmpty()) return read to 0

        val crops = boxes.map { box ->
            // Less room at the ends than a line gets: these reach to their last letter
            OcrLayout.lineCrop(box, page.width, page.height, side = INK_SIDE_ROOM)!!.let(page::crop)
        }
        val firsts = crops.map(first)
        val seconds = second(crops)
        fun readingOf(at: Int, mlKit: String): Pair<String, LineReading>? {
            val sure = seconds[at] ?: return null
            val text = firsts[at]?.let { vote.decide(it, sure, mlKit) } ?: sure.best.text
            return (text to sure.best).takeIf { sure.best.confidence >= MIN_INK_CONFIDENCE }
        }

        val result = read.toMutableList()
        wider.forEachIndexed { at, (index, box) ->
            val before = read[index]
            val (text, sure) = readingOf(at, lines[index].mlKit) ?: return@forEachIndexed
            val moreLetters = text.count(Char::isLetterOrDigit) > before.text.count(Char::isLetterOrDigit)
            if (moreLetters && dearest(text) <= max(WordCosts.RARE, dearest(before.text))) {
                result[index] = ReadLine(box, text, index, firsts[at]?.best, sure)
            }
        }
        ink.rows.forEachIndexed { row, box ->
            val at = wider.size + row
            val (text, sure) = readingOf(at, mlKit = "") ?: return@forEachIndexed
            val words = text.split(' ').filter { word -> word.any(Char::isLetter) }
            if (text.count(Char::isLetter) >= 2 && words.all { costs.of(it) <= WordCosts.RARE }) {
                result += ReadLine(box, text, found = null, firsts[at]?.best, sure)
            }
        }
        return result to boxes.size
    }

    private fun dearest(text: String) =
        text.split(' ').filter { it.isNotEmpty() }.maxOfOrNull(costs::of) ?: Double.MAX_VALUE

    companion object {
        /** A line leaning less than this, in degrees, is cut out as it stands. */
        private const val MIN_ANGLE = 3f
        private const val INK_SIDE_ROOM = 0.35f

        /** A box that grew by less, in its line's heights, took in no letter. */
        private const val MIN_GROWTH = 0.45
        private const val MIN_INK_CONFIDENCE = 0.85f

        /** Which way a line's text runs, in degrees clockwise from left to right. */
        fun angleOf(corners: List<Float>): Float = Math.toDegrees(
            atan2(
                (corners[3] - corners[1] + corners[5] - corners[7]).toDouble(),
                (corners[2] - corners[0] + corners[4] - corners[6]).toDouble(),
            ),
        ).toFloat()
    }
}
