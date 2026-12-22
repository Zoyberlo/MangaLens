package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

/**
 * A line as ML Kit found it: its [box], its reading, and its text's [corners]:
 * x, y pairs, clockwise from where the text starts. [words] with their boxes,
 * when known.
 */
class FoundLine(
    val box: TextBox,
    val corners: List<Float>?,
    val mlKit: String,
    val words: List<FoundWord> = emptyList(),
)

/**
 * A line as it was read. [box] takes in what ML Kit's missed; [found] is the
 * line as ML Kit gave it, or null for one it did not find. [first] and
 * [second] are the recognizers' own readings, [second] null when it was not
 * asked, or for a [text] taken from ink beside the line both of the wider crop.
 */
class ReadLine(
    val box: TextBox,
    val text: String,
    val found: FoundLine?,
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

    /** Reads the lines [found] on [page], in whose pixels their boxes are. */
    fun read(page: Pixels, found: List<FoundLine>): Result {
        val grey by lazy { Luma.of(page) }
        val lines = joinHalves(LineCuts.cut(found) { grey })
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
                    found = line,
                    first = firsts[index]?.best,
                    second = seconds[index]?.best,
                )
            }
        }
        val ink = timed("ink") { MissedInk.find(grey, lines.map { it.box }) }
        // Letters the box cuts off but the crop reached were read already: the box takes them in,
        // or the bubble search takes them for ink and draws the shape round them
        val whole = read.mapIndexed { index, line ->
            ink.widened[index]
                ?.takeIf { leans[index] == null && growthOf(line.box, it) <= OcrLayout.CROP_SIDE_PADDING }
                ?.let { ReadLine(it, line.text, line.found, line.first, line.second) }
                ?: line
        }
        val (all, again) = timed("its reading") { readMissedInk(page, lines, whole, leans.map { it != null }, ink) }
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
            !leans[index] && growthOf(lines[index].box, box) > MIN_GROWTH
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
                result[index] = ReadLine(box, text, lines[index], firsts[at]?.best, sure)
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

    /** How much further [wider] reaches than [box] at one end, in the box's heights. */
    private fun growthOf(box: TextBox, wider: TextBox): Double =
        max(box.left - wider.left, wider.right - box.right).toDouble() / box.height.coerceAtLeast(1)

    private fun dearest(text: String) =
        text.split(' ').filter { it.isNotEmpty() }.maxOfOrNull(costs::of) ?: Double.MAX_VALUE

    companion object {
        /**
         * [lines] with those ML Kit cut in two made whole: two boxes on one row
         * that overlap. Read apart, each crop would take in letters of the
         * other: "DIDN" and "T HE" came back as "DIDN'T DN'T HE".
         */
        internal fun joinHalves(lines: List<FoundLine>): List<FoundLine> {
            val joined = mutableListOf<FoundLine>()
            for (line in lines) {
                val at = joined.indexOfFirst { areHalves(it.box, line.box) }
                if (at < 0) {
                    joined += line
                    continue
                }
                val (left, right) = listOf(joined[at], line).sortedBy { it.box.left }
                joined[at] = FoundLine(
                    box = left.box.union(right.box),
                    // Its start from the left one, its end from the right one
                    corners = left.corners?.let { start ->
                        right.corners?.let { end -> start.take(2) + end.subList(2, 6) + start.takeLast(2) }
                    },
                    mlKit = "${left.mlKit} ${right.mlKit}",
                )
            }
            return joined
        }

        private fun areHalves(a: TextBox, b: TextBox): Boolean {
            val smaller = minOf(a.height, b.height)
            val sameRow = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > 0.7 * smaller
            // How far they overlap, in heights: two boxes of the same text overlap far more
            val overlap = (minOf(a.right, b.right) - maxOf(a.left, b.left)).toDouble() / smaller
            val flat = a.width > a.height && b.width > b.height
            return flat && sameRow && maxOf(a.height, b.height) < 1.5 * smaller && overlap > 0 && overlap < 1
        }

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
