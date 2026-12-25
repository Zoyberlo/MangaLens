package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Texts of several rows that lean: their rows' boxes lie over each other, so both
 * finders mix them up. Such a piece of the [page] is turned level and enlarged
 * ([LevelPiece]), its rows are looked for once more, by the second finder ([find]),
 * and read; what comes of it is taken only where it reads better.
 *
 * [read] has the first recognizer read the pieces, asks whether that is worth going
 * on with, and then does as [RowSearch]'s. Android-free; covered by `LeaningTextsTest`.
 */
class LeaningTexts(
    private val page: Pixels,
    private val costs: WordCosts,
    private val find: (Pixels) -> List<TextRegion>,
    private val read: (
        piece: Pixels,
        rows: List<RowCrop>,
        isWorthIt: (List<String>) -> Boolean,
        look: (LineReading?) -> Look,
    ) -> List<CropReading?>,
) {
    private val judge = RowJudge(costs)

    /** What says that a text leans: one of its lines, or a region of the second finder. */
    private class Seed(val corners: List<Float>, val line: ReadLine?) {
        val angle = LineReader.angleOf(corners)
        val box = TextRegion.boxAround(corners)
        val size = hypot(corners[6] - corners[0], corners[7] - corners[1])
        val length = hypot(corners[2] - corners[0], corners[3] - corners[1])

        /** By their middles and lengths: the boxes of leaning rows lie over their neighbours' too. */
        fun isSameRowAs(other: Seed): Boolean {
            val offX = (corners[0] + corners[4] - other.corners[0] - other.corners[4]) / 2
            val offY = (corners[1] + corners[5] - other.corners[1] - other.corners[5]) / 2
            return hypot(offX, offY) < 0.5 * other.size && abs(length - other.length) < 0.2 * other.length &&
                size < TWO_ROWS * other.size
        }
    }

    /** A row as it was found and read level. */
    private class Row(val region: TextRegion, val reading: CropReading, val box: TextBox)

    /** [lines], those of leaning texts as they read level, where that is better. */
    fun straightened(lines: List<ReadLine>, regions: List<TextRegion>): List<ReadLine> {
        fun textsAt(angles: ClosedFloatingPointRange<Float>, among: List<ReadLine>): List<List<Seed>> {
            val seeds = among.filter { it.isRead }.mapNotNull { line -> line.corners?.let { Seed(it, line) } } +
                regions.map { Seed(it.textCorners, line = null) }
            return textsOf(seeds.filter { abs(it.angle) in angles && it.length > it.size })
        }
        val leaning = textsAt(MIN_ANGLE..MAX_ANGLE, lines).fold(lines) { now, text -> readLevel(text, now) ?: now }
        // Those that lean little come second: they may be but the crooked boxes of the others. They do no harm
        // unless the rows' boxes lie over each other
        return textsAt(MIN_SMALL_ANGLE..MIN_ANGLE, leaning).filter(::areOver)
            .fold(leaning) { now, text -> readLevel(text, now) ?: now }
    }

    /** Whether two rows of [text] have boxes that lie over each other. */
    private fun areOver(text: List<Seed>): Boolean {
        val rows = text.filter { it.line != null }.map { it.box }
        return rows.indices.any { i ->
            rows.drop(i + 1).any { other ->
                along(rows[i], other) > 0.3 * min(rows[i].height, other.height) &&
                    across(rows[i], other) > 0.3 * min(rows[i].width, other.width)
            }
        }
    }

    /** The [seeds] that touch and lean alike together, where they may be more than one row. */
    private fun textsOf(seeds: List<Seed>): List<List<Seed>> {
        val left = seeds.toMutableList()
        val texts = mutableListOf<List<Seed>>()
        while (left.isNotEmpty()) {
            val text = mutableListOf(left.removeAt(0))
            while (true) {
                val next = left.filter { seed -> text.any { isNext(it, seed) } }.ifEmpty { break }
                text += next
                left -= next.toSet()
            }
            texts += text
        }
        // One row by itself is read as it is
        return texts.filter { text ->
            val (rows, regions) = text.partition { it.line != null }
            val runsOverTwo = regions.any { it.size > TWO_ROWS * (rows.firstOrNull() ?: it).size }
            if (rows.size < 2) runsOverTwo else !isSettled(rows, regions)
        }
    }

    /** Whether both finders have the same [rows], and all their words are known: there is nothing to win. */
    private fun isSettled(rows: List<Seed>, regions: List<Seed>): Boolean =
        rows.size == regions.size && rows.all { row ->
            val isSure = max(row.line!!.first?.confidence ?: 0f, row.line.second?.confidence ?: 0f) >= SETTLED
            isSure && row.line.text.split(' ').all { costs.of(it) == 0.0 } &&
                regions.count { it.isSameRowAs(row) } == 1
        }

    private fun isNext(a: Seed, b: Seed): Boolean {
        val room = (min(a.size, b.size) * 0.5f).roundToInt()
        return abs(a.angle - b.angle) < MAX_SPREAD && across(a.box, b.box) > -room && along(a.box, b.box) > -room
    }

    /** [lines] with those of one leaning [text] as they read level; null when that is no better. */
    private fun readLevel(text: List<Seed>, lines: List<ReadLine>): List<ReadLine>? {
        val sizes = text.filter { it.line != null }.ifEmpty { text }.map { it.size }.sorted()
        val angle = text.maxBy { it.length }.angle
        val piece = LevelPiece.of(page, text.map { it.corners }, angle, sizes[sizes.size / 2]) ?: return null
        val rows = rowsOf(piece, lines)

        fun isAt(line: ReadLine, row: Row) = coveredOf(piece.boxOf(line), listOf(row)) > MIN_TOUCHED / 2

        // Of the text itself, in a level box: "I had you" of "awesome because I had you", what nobody could read, or
        // what was read across two rows: "And let us too!" of "And let us write | in yours too!"
        fun isScrap(line: ReadLine): Boolean {
            val under = rows.filter { isAt(line, it) }.sortedBy { it.box.top }
            return line.isDoubtful || isInOrder(wordsOf(line.text), under.flatMap { wordsOf(it.reading.text) })
        }
        // Level speech beside it is another text, and what no line has may be the drawing
        val beside = lines.filter {
            !leans(it) && coveredOf(piece.boxOf(it), rows) in MIN_TOUCHED..MIN_COVERED && !isScrap(it)
        }
        val found = rows.filter { row ->
            beside.none { isAt(it, row) } &&
                (lines.any { isAt(it, row) } || (isSurelyText(row.reading) && !piece.isCutOff(row.region)))
        }

        val covered = lines.associateWith { coveredOf(piece.boxOf(it), found) }.filterValues { it > MIN_TOUCHED }
        val inside = covered.keys
        // A line of which only a part is here would be read twice, or lost; one that was not read says nothing
        val isPart = covered.any { (line, share) -> share < MIN_COVERED && !isScrap(line) }
        if (inside.isEmpty() || isPart || inside.any { !it.isRead }) return null
        val (now, before) = found.map { it.reading.text } to inside.map { it.text }
        // The boxes of a text that leans little are nearly right, and so are its words
        if (abs(angle) < MIN_ANGLE && !judge.keepsWords(now, before)) return null
        val isSame = now.map(::plain).sorted() == before.map(::plain).sorted()
        if (!judge.isBetter(now, before) && !(isSame && isOutOfOrder(inside, piece))) return null
        return lines - inside + found.map { lineOf(it, piece, inside) ?: return null }
    }

    /** The rows on the level [piece] as both recognizers read them; none when they have nothing the [lines] lack. */
    private fun rowsOf(piece: LevelPiece, lines: List<ReadLine>): List<Row> {
        val regions = find(piece.pixels).filter { region ->
            abs(LineReader.angleOf(region.corners)) < MAX_ANGLE_LEFT && with(region.textBox) { width > 0.8 * height }
        }
        val crops = regions.mapNotNull { region ->
            region.box.within(piece.pixels.width, piece.pixels.height)?.let { region to RowCrop.of(region, it) }
        }
        if (crops.isEmpty()) return emptyList()

        val boxes = crops.map { (region, _) -> piece.boxOf(region) }
        val under = lines.filter { line -> boxes.any { shared(it, piece.boxOf(line)) > MIN_TOUCHED } }
        // The second recognizer takes ten times as long as the first, so that one says whether there is anything to win
        val readings = read(
            piece.pixels,
            crops.map { it.second },
            { first -> judge.mayBeBetter(first, under.map { it.text }) || isOutOfOrder(under, piece) },
            { first -> judge.lookAt(first, ENOUGH) },
        )
        return crops.indices.mapNotNull { index ->
            readings[index]?.takeIf { it.text.any(Char::isLetterOrDigit) && it.confidence > MIN_CONFIDENCE }
                ?.let { Row(crops[index].first, it, boxes[index]) }
        }
    }

    /** Whether the page has [lines] from top to bottom in another order than they have level. */
    private fun isOutOfOrder(lines: Collection<ReadLine>, piece: LevelPiece) =
        lines.size > 1 && lines.none { it.found?.cutFrom != null } &&
            lines.sortedBy { it.box.top }.map { plain(it.text) } !=
            lines.sortedBy { piece.boxOf(it).top }.map { plain(it.text) }

    private fun wordsOf(text: String): List<String> = text.split(' ').map(::plain).filter { it.isNotEmpty() }

    /** Whether [some] are among [all] one after the other, others between them or not. */
    private fun isInOrder(some: List<String>, all: List<String>): Boolean {
        val rest = all.iterator()
        return some.isNotEmpty() && some.all { word -> rest.asSequence().any { it == word } }
    }

    private fun leans(line: ReadLine) =
        line.corners?.let { abs(LineReader.angleOf(it)) >= LineReader.MIN_ANGLE } == true

    /** Whether it is text though no line was found there; "I" is the word lost most often. */
    private fun isSurelyText(reading: CropReading) = I_ALONE.matches(reading.text) ||
        (
            reading.isAgreed && reading.confidence >= SURE &&
                reading.text.split(' ').all { costs.of(it) == 0.0 }
            )

    /** How much of a line's [box] is under the [rows]. */
    private fun coveredOf(box: TextBox, rows: List<Row>): Double = rows.sumOf { shared(it.box, box) }

    /** How much of [line] is under [row]. */
    private fun shared(row: TextBox, line: TextBox): Double =
        across(row, line).coerceAtLeast(0).toDouble() * along(row, line).coerceAtLeast(0) /
            max(line.width.toDouble() * line.height, 1.0)

    /** [row] as a line of the page, in the place of the one of [lines] it lies over the most. */
    private fun lineOf(row: Row, piece: LevelPiece, lines: Collection<ReadLine>): ReadLine? {
        val corners = piece.cornersOf(row.region)
        val box = TextRegion.boxAround(corners).within(page.width, page.height) ?: return null
        val known = lines.filter { across(it.box, box) > 0 && along(it.box, box) > 0 }
            .maxByOrNull { across(it.box, box) * along(it.box, box) }?.found
            ?.let { FoundLine(it.box, corners, it.mlKit, it.words) }
        val region = if (known == null) TextRegion(corners, row.region.score) else null
        // The end of a word the next row goes on with is easily lost: "100 straw" where the line had "100 straw-"
        val text = row.reading.text
        val isBroken = text.last().isLetter() && lines.any { it.text.endsWith('-') && plain(it.text) == plain(text) }
        return ReadLine(box, if (isBroken) "$text-" else text, known, row.reading.first, row.reading.second, region)
    }

    private companion object {
        const val MIN_SMALL_ANGLE = 2.5f
        const val MIN_ANGLE = 5f
        const val MAX_ANGLE = 60f

        /** What may be left of the lean once a text is level by its longest line. */
        const val MAX_ANGLE_LEFT = 8f
        const val MAX_SPREAD = 16f

        /** A region so many times as tall as a line's letters runs over two rows. */
        const val TWO_ROWS = 1.7f
        const val MIN_CONFIDENCE = 0.6f
        const val SURE = 0.95f

        /** Of a level, enlarged row: the text has to be better than it was in any case. */
        const val ENOUGH = 0.93f

        /** So sure a recognizer is of a row that needs no second look. */
        const val SETTLED = 0.9f
        val I_ALONE = Regex("""I(?:['’](?:m|ll|ve|d))?\W*""", RegexOption.IGNORE_CASE)

        /** Of a line's box, under the rows read level: to be one of them, and to be all in them. */
        const val MIN_TOUCHED = 0.2
        const val MIN_COVERED = 0.45
    }
}

/**
 * A piece of a page turned level, its letters enlarged to be read ([pixels]). Level
 * boxes are in the page's scale, turned round its origin; the finder's regions are in
 * the pixels of the piece.
 */
internal class LevelPiece private constructor(
    val pixels: Pixels,
    /** How tall its letters are, in its pixels. */
    private val letters: Float,
    private val scale: Float,
    private val along: Float,
    private val down: Float,
    /** Where the piece begins, level. */
    private val left: Float,
    private val top: Float,
) {
    /**
     * The box of [line] once it is level. One that leans a little otherwise than the
     * piece has its own length and height about its middle: a box round its corners is
     * larger, and too little of it would lie under the row it is.
     */
    fun boxOf(line: ReadLine): TextBox {
        val corners = TextItem("", line.box, line.corners).outline
        val points = corners.chunked(2).map { (x, y) -> levelOf(x, y, along, down) }
        val (us, vs) = points.map { it.first } to points.map { it.second }
        val isLean = line.corners?.let { abs(LineReader.angleOf(it)) >= LineReader.MIN_ANGLE } == true
        val (halfWidth, halfHeight) = if (isLean) {
            hypot(corners[2] - corners[0], corners[3] - corners[1]) / 2 to
                hypot(corners[6] - corners[0], corners[7] - corners[1]) / 2
        } else {
            (us.max() - us.min()) / 2 to (vs.max() - vs.min()) / 2
        }
        val (u, v) = (us.min() + us.max()) / 2 to (vs.min() + vs.max()) / 2
        return TextBox(
            (u - halfWidth).roundToInt(),
            (v - halfHeight).roundToInt(),
            (u + halfWidth).roundToInt(),
            (v + halfHeight).roundToInt(),
        )
    }

    /** The same of a [region] found on the piece. */
    fun boxOf(region: TextRegion): TextBox = with(region.textBox) {
        TextBox(u(this.left), v(this.top), u(this.right), v(this.bottom))
    }

    /** The corners of a [region] found on the piece, on the page. */
    fun cornersOf(region: TextRegion): List<Float> = region.textCorners.chunked(2).flatMap { (x, y) ->
        pageOf(left + x / scale, top + y / scale, along, down)
    }

    /** Whether a [region] is the upper or lower half of letters the piece ends in: flat, and at its edge. */
    fun isCutOff(region: TextRegion): Boolean = with(region.textBox) {
        val edge = AT_EDGE * letters
        height < CUT_OFF * letters && (this.top < edge || bottom > pixels.height - edge)
    }

    private fun u(x: Int) = (left + x / scale).roundToInt()

    private fun v(y: Int) = (top + y / scale).roundToInt()

    companion object {
        private const val ROOM = 0.7f

        // Of its letters' height: half a row at the edge of the piece
        private const val AT_EDGE = 0.15f
        private const val CUT_OFF = 0.7f

        private const val LETTERS_PX = 40f
        private const val MAX_SCALE = 4f

        /** What of [page] holds all [outlines], turned back by [angle] degrees; its letters are [size] pixels tall. */
        fun of(page: Pixels, outlines: List<List<Float>>, angle: Float, size: Float): LevelPiece? {
            val lean = Math.toRadians(angle.toDouble())
            val (along, down) = cos(lean).toFloat() to sin(lean).toFloat()
            val points = outlines.flatMap { it.chunked(2) }.map { (x, y) -> levelOf(x, y, along, down) }
            val left = points.minOf { it.first } - ROOM * size
            val right = points.maxOf { it.first } + ROOM * size
            val top = points.minOf { it.second } - ROOM * size
            val bottom = points.maxOf { it.second } + ROOM * size
            val corners = listOf(left to top, right to top, right to bottom, left to bottom)
                .flatMap { (u, v) -> pageOf(u, v, along, down) }
            val flat = page.straightened(corners, side = 0f, above = 0f) ?: return null
            val scale = (LETTERS_PX / size).coerceIn(1f, MAX_SCALE)
            val large = flat.resizedBilinear((flat.width * scale).roundToInt(), (flat.height * scale).roundToInt())
            // The piece is a pixel wider or narrower than it was meant to be, about its middle
            return LevelPiece(
                pixels = large,
                letters = scale * size,
                scale = scale,
                along = along,
                down = down,
                left = (left + right - flat.width) / 2,
                top = (top + bottom - flat.height) / 2,
            )
        }

        private fun levelOf(x: Float, y: Float, along: Float, down: Float) =
            (x * along + y * down) to (y * along - x * down)

        private fun pageOf(u: Float, v: Float, along: Float, down: Float) =
            listOf(u * along - v * down, v * along + u * down)
    }
}
