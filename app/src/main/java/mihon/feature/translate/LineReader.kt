package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/**
 * A line as ML Kit found it: its [box], its reading, and its text's [corners]:
 * x, y pairs, clockwise from where the text starts. [words] with their boxes,
 * when known. [cutFrom]: the line over two texts, as ML Kit gave it, that this is
 * a piece of ([LineCuts]); two pieces of one are never joined again. [columns]:
 * then those of the page that are its own, up to the middle of the gap.
 */
class FoundLine(
    val box: TextBox,
    val corners: List<Float>?,
    val mlKit: String,
    val words: List<FoundWord> = emptyList(),
    val cutFrom: FoundLine? = null,
    val columns: IntRange = EVERYWHERE,
) {
    /** [room] to read it in, but for what is the other text's: its letters begin close by. */
    fun withinOwn(room: TextBox): TextBox =
        TextBox(max(room.left, columns.first), room.top, min(room.right, columns.last), room.bottom)

    companion object {
        val EVERYWHERE = 0..Int.MAX_VALUE
    }
}

/**
 * A line as it was read. [box] takes in what ML Kit's missed; [found] is the
 * line as ML Kit gave it, or null for one it did not find; [region]: then the
 * place the second finder has it, null for one read from ink. [first] and
 * [second] are the recognizers' own readings, [second] null when it was not
 * asked, or for a [text] taken from ink beside the line both of the wider crop.
 * [isCry]: no list has its words, "AHM!", and only a bubble round it bears it out.
 */
class ReadLine(
    val box: TextBox,
    val text: String,
    val found: FoundLine?,
    val first: LineReading?,
    val second: LineReading?,
    val region: TextRegion? = null,
    val isCry: Boolean = false,
) {
    /** Its text's corners, as [FoundLine.corners], when known. */
    val corners: List<Float>? get() = found?.corners ?: region?.textCorners

    /** Not left out for being off the selection. */
    val isRead: Boolean get() = first != null || second != null

    /** The same line in another [box], or with another [text]. */
    fun withBox(box: TextBox) = ReadLine(box, text, found, first, second, region, isCry)
    fun withText(text: String) = ReadLine(box, text, found, first, second, region, isCry)

    /**
     * Whether this may be no text but the drawing: no two of the three readers
     * have the same letters, and neither recognizer is sure of its own. Or it [isCry].
     */
    val isDoubtful: Boolean
        get() {
            if (isCry) return true
            if (first == null || second == null || max(first.confidence, second.confidence) >= SURE) return false
            val readings = listOf(found?.mlKit.orEmpty(), first.text, second.text)
                .map { plain(TextSlips.lettered(it)) }
                .filter { it.isNotEmpty() }
            return readings.distinct().size == readings.size
        }

    private companion object {
        const val SURE = 0.8f
    }
}

/**
 * Reads the English lines of a page: where ML Kit found them, with two line
 * recognizers, deciding word by word between all three.
 *
 * 1. Each line is cut out, laid flat if it leans, and read by [first].
 * 2. Where that differs from ML Kit's reading or holds an uncommon word,
 *    [second] reads the line too and [WordVote] decides.
 * 3. Letters beside a line that its box misses ([MissedInk]) are read with it.
 * 4. What only the second finder has ([RegionReader]) is read too ([RowSearch]).
 * 5. Rows of letters without a line, and rows of which ML Kit found a scrap, are
 *    read as well ([RowSearch] again).
 *
 * Android-free: `RereadPagesTest` runs it on the regression set's images.
 */
class LineReader(
    private val costs: WordCosts,
    private val first: (List<Pixels>) -> List<LineScores?>,
    private val second: (List<Pixels>) -> List<LineScores?>,
) {
    private val vote = WordVote(costs)

    /** The lines, how many [second] read, and for the log what took how long. */
    class Result(val lines: List<ReadLine>, val readTwice: Int, val times: String)

    /**
     * Reads the lines [found] on [page], in whose pixels their boxes and the
     * second finder's [regions] are; those are asked for once the lines are read.
     * With a [selection], what is too far from it to be of a block it touches is
     * not read: such lines keep ML Kit's reading, for the bubbles and the layout to
     * know them. [find]: the second finder on a piece of the page, for the texts that
     * lean; null leaves them as they are. Name it and [regions]: both are lambdas, and
     * the one passes for the other.
     */
    fun read(
        page: Pixels,
        found: List<FoundLine>,
        selection: TextBox? = null,
        find: ((Pixels) -> List<TextRegion>)?,
        regions: () -> List<TextRegion> = { emptyList() },
    ): Result {
        val grey by lazy { Luma.of(page) }
        val lines = joinHalves(LineCuts.cut(LineCuts.uncrossed(found)) { grey })
        val reach = SelectionReach(selection, lines.map { it.box })
        val times = StringBuilder()
        fun <T> timed(what: String, block: () -> T): T {
            val started = System.nanoTime()
            return block().also { times.append("$what ${(System.nanoTime() - started) / 1_000_000}, ") }
        }

        val leans = lines.map { line -> line.corners?.takeIf { abs(angleOf(it)) >= MIN_ANGLE } }
        val crops = timed("crops") {
            lines.mapIndexed { index, line ->
                if (index !in reach) return@mapIndexed null
                leans[index]?.let(page::straightened)
                    ?: OcrLayout.lineCrop(line.box, page.width, page.height)?.let(line::withinOwn)?.let(page::crop)
            }
        }
        // It needs the boxes and not what they say, and the first recognizer is on the graphics chip meanwhile
        val search = SideBySide.startApart {
            MissedInk(grey).let { ink -> ink to ink.find(lines.map { it.box }).widened }
        }
        val firsts = timed("first reader") {
            val read = first(crops.filterNotNull()).iterator()
            crops.map { crop -> crop?.let { read.next() } }
        }
        val (ink, widened) = timed("ink") { SideBySide.wait(search) }
        fun read(index: Int, second: LineScores?): ReadLine {
            // Letters the box cuts off but the crop reached were read already: the box takes them in,
            // or the bubble search takes them for ink and draws the shape round them
            val box = widened[index]
                ?.takeIf { leans[index] == null && growthOf(lines[index].box, it) <= OcrLayout.CROP_SIDE_PADDING }
            return ReadLine(
                box = box ?: lines[index].box,
                text = choose(firsts[index], second, lines[index]),
                found = lines[index],
                first = firsts[index]?.best,
                second = second?.best,
            )
        }

        var readTwice = 0
        fun readTwice(indexes: List<Int>): Map<Int, ReadLine> {
            readTwice += indexes.size
            return indexes.zip(second(indexes.map { crops[it]!! }))
                .associate { (index, scores) -> index to read(index, scores) }
        }
        val doubtful = lines.indices.filter { index ->
            val reading = firsts[index]?.best ?: return@filter crops[index] != null
            vote.needsSecond(reading, lines[index].mlKit) ||
                TextSlips.hasLostStroke(reading.text, lines[index].mlKit)
        }
        // Those with letters missing are read once more anyway: the second reader gets them only then
        val toWiden = widened.filter { (index, box) ->
            index in reach && leans[index] == null && growthOf(lines[index].box, box) > MIN_GROWTH
        }
        val whole = lines.indices.map { read(it, second = null) }.toMutableList()
        timed("second") { readTwice(doubtful - toWiden.keys) }.forEach { (index, line) -> whole[index] = line }
        timed("its reading") {
            val wider = readWider(page, whole, toWiden)
            readTwice += toWiden.size
            readTwice(doubtful.filter { it in toWiden && it !in wider }) + wider
        }.forEach { (index, line) -> whole[index] = line }

        fun readMore(crops: List<RowCrop>, look: (Int, LineReading?) -> Look) = readCrops(page, crops, look = look)
            .also { readTwice += it.count { reading -> reading?.second != null } }
        val known = timed("waiting", regions).filter { reach.reaches(it.textBox) }
        var pieces = 0
        var findingMs = 0L
        val level = timed("leaning") {
            if (find == null) return@timed whole
            fun findOn(piece: Pixels): List<TextRegion> {
                val started = System.nanoTime()
                return find(piece).also {
                    pieces++
                    findingMs += (System.nanoTime() - started) / 1_000_000
                }
            }
            LeaningTexts(page, costs, ::findOn) { piece, rows, isWorthIt, look ->
                readCrops(piece, rows, isWorthIt = isWorthIt, look = { _, first -> look(first) })
                    .also { readTwice += it.count { reading -> reading?.second != null } }
            }.straightened(whole, known)
        }
        if (pieces > 0) times.append("of it finding $findingMs on $pieces pieces, ")
        val fitted = timed("fitting") { RegionFit(grey, costs, known, ::readMore).fitted(level) }
        val rows = RowSearch(grey, ink, costs, known, reach, ::readMore)
        val withRegions = timed("regions") { fitted + rows.linesOfRegions(fitted) }
        val withRows = timed("rows") { rows.withMissedRows(rows.withWholeRows(withRegions)) }
        val all = timed("tangles") { RegionRows(grey, costs, known, ::readMore).untangled(withRows) }
        val lettered = withFullStops(rows.withoutDoubledLetters(all))
        return Result(lettered, readTwice, times.removeSuffix(", ").toString())
    }

    /**
     * [lines] with the full stop ML Kit has at the end of a text where the recognizers have a comma: many comic fonts
     * draw both slanted. Only on a last line; in the middle of a text the comma is right as a rule.
     */
    private fun withFullStops(lines: List<ReadLine>): List<ReadLine> = lines.map { line ->
        val isStop = line.text.endsWith(',') && line.found?.mlKit?.trimEnd()?.let(FULL_STOP::containsMatchIn) == true
        val box = line.box
        val goesOn = isStop && lines.any { other ->
            other.box.top < box.bottom + box.height && other.box.bottom > box.bottom + box.height / 3 &&
                other.box.left < box.right && other.box.right > box.left && other.box.height < 2 * box.height
        }
        if (isStop && !goesOn) line.withText(line.text.dropLast(1) + ".") else line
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
        val mended = TextSlips.mended(text, line.mlKit, costs)
        val chosen = listOfNotNull(line.mlKit, first?.best?.text).fold(mended) { chosen, other ->
            OcrText.withCapitalsOf(other, chosen)
        }
        return if (hasLostHyphen(chosen, line.mlKit)) "$chosen-" else chosen
    }

    /**
     * Whether [text] breaks off without the hyphen that [mlKit] has after the same letters: "DISCOVER" for
     * "DISCOVER-". A line that ends in another mark has that instead: "HEY~"; a short word is whole: "THE".
     */
    private fun hasLostHyphen(text: String, mlKit: String): Boolean =
        text.takeLastWhile(Char::isLetter).length >= LEAST_BROKEN && mlKit.trimEnd().endsWith('-') &&
            text.filter(Char::isLetterOrDigit).equals(mlKit.filter(Char::isLetterOrDigit), ignoreCase = true)

    /** The lines [widened] past what was [read], by their index, read again; only those that are the better for it. */
    private fun readWider(page: Pixels, read: List<ReadLine>, widened: Map<Int, TextBox>): Map<Int, ReadLine> {
        val wider = widened.toList()
        val readings = readCrops(
            page,
            wider.map { RowCrop(it.second, RowSearch.SIDE_ROOM) },
            wider.map { read[it.first].found!!.mlKit },
        )
        val result = mutableMapOf<Int, ReadLine>()
        for ((line, reading) in wider.zip(readings)) {
            val (index, box) = line
            if (reading == null || reading.confidence < RowSearch.MIN_CONFIDENCE) continue
            val before = read[index]
            val moreLetters = reading.text.count(Char::isLetterOrDigit) > before.text.count(Char::isLetterOrDigit)
            if (moreLetters && dearest(reading.text) <= max(WordCosts.RARE, dearest(before.text))) {
                result[index] = ReadLine(box, reading.text, before.found, reading.first, reading.second)
            }
        }
        return result
    }

    /**
     * [places] of [page], each read by the first recognizer and then as the
     * [look] at that says, given its place's index; null for those dropped, or
     * where the second gave nothing, and for all when the first's texts are not
     * worth going on with.
     */
    private fun readCrops(
        page: Pixels,
        places: List<RowCrop>,
        mlKit: List<String> = places.map { "" },
        isWorthIt: ((List<String>) -> Boolean)? = null,
        look: (Int, LineReading?) -> Look = { _, _ -> Look.ASK },
    ): List<CropReading?> {
        if (places.isEmpty()) return emptyList()
        val crops = places.map { place ->
            place.corners?.takeIf { abs(angleOf(it)) >= MIN_ANGLE }
                ?.let { page.straightened(it, place.sideRoom, place.roomAbove) }
                ?: OcrLayout.lineCrop(place.box, page.width, page.height, place.sideRoom, place.roomAbove)!!
                    .let(page::crop)
        }
        val firsts = first(crops)
        fun mended(text: String, index: Int) = TextSlips.mended(text, mlKit[index], costs)
        if (isWorthIt != null) {
            val glance = firsts.mapIndexedNotNull { index, reading -> reading?.let { mended(it.best.text, index) } }
            if (!isWorthIt(glance)) return places.map { null }
        }
        val looks = firsts.mapIndexed { index, reading -> look(index, reading?.best) }
        val asked = crops.indices.filter { looks[it] == Look.ASK }
        val seconds = asked.zip(second(asked.map(crops::get))).toMap()
        return crops.indices.map { index ->
            if (looks[index] == Look.TAKE) {
                return@map firsts[index]!!.best.let { CropReading(mended(it.text, index), it, null) }
            }
            val sure = seconds[index] ?: return@map null
            val text = firsts[index]?.let { vote.decide(it, sure, mlKit[index]) } ?: sure.best.text
            CropReading(mended(text, index), firsts[index]?.best, sure.best)
        }
    }

    /** How much further [wider] reaches than [box] at one end, in the box's heights. */
    private fun growthOf(box: TextBox, wider: TextBox): Double =
        max(box.left - wider.left, wider.right - box.right).toDouble() / box.height.coerceAtLeast(1)

    private fun dearest(text: String) =
        text.split(' ').filter { it.isNotEmpty() }.maxOfOrNull(costs::of) ?: Double.MAX_VALUE

    companion object {
        private val FULL_STOP = Regex("""\p{L}\.$""")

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
        const val MIN_ANGLE = 3f

        /** Letters before a hyphen that breaks a word at a line's end. */
        private const val LEAST_BROKEN = 4

        /** A box that grew by less, in its line's heights, took in no letter. */
        private const val MIN_GROWTH = 0.45

        /** Which way a line's text runs, in degrees clockwise from left to right. */
        fun angleOf(corners: List<Float>): Float = Math.toDegrees(
            atan2(
                (corners[3] - corners[1] + corners[5] - corners[7]).toDouble(),
                (corners[2] - corners[0] + corners[4] - corners[6]).toDouble(),
            ),
        ).toFloat()
    }
}
