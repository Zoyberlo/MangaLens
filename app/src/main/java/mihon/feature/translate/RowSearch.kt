package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A piece of the page to read, with so much room at its ends and above and
 * below; [corners] as [FoundLine.corners], when known.
 */
class RowCrop(
    val box: TextBox,
    val sideRoom: Float,
    val roomAbove: Float = OcrLayout.CROP_VERTICAL_PADDING,
    val corners: List<Float>? = null,
)

/** What to do about a piece of the page once the first recognizer has read it. */
enum class Look {
    /** It is no text, or none that helps. */
    DROP,

    /** Have the second recognizer read it too, which takes ten times as long. */
    ASK,

    /** It needs no second opinion. */
    TAKE,
}

/** A piece of the page as the recognizers read it, [second] only if it was asked, and the [text] decided on. */
class CropReading(val text: String, val first: LineReading?, val second: LineReading?) {

    val confidence: Float get() = (second ?: first)?.confidence ?: 0f

    /** Whether both read the same words, or the first was sure of them. */
    val isAgreed: Boolean
        get() = second == null || (first != null && ReadWords.of(first.text) == ReadWords.of(second.text))
}

/**
 * Rows of text ML Kit did not find, or found a scrap of. It skips whole rows of
 * small captions, and [MissedInk] then brings back only scraps too, while both
 * recognizers read such a row without a mistake once they get all of it. So a
 * scrap is read again as wide as the lines above and below it.
 *
 * The second finder's [regions] come first: one without a line may be a row that
 * was missed, and one round a scrap says how far its row really goes.
 *
 * A row has to read well to be taken for text at all ([accepts]): the drawing
 * has letter-like ink as well.
 *
 * [read] has the first recognizer read each piece, and does what the [Look] at
 * that says. Only what [reach] has is looked at.
 *
 * Android-free; `RereadPagesTest` holds it to 85 pages.
 */
class RowSearch(
    private val grey: Luma,
    private val ink: MissedInk,
    private val costs: WordCosts,
    regions: List<TextRegion> = emptyList(),
    private val reach: SelectionReach = SelectionReach(selection = null, emptyList()),
    private val read: (List<RowCrop>, look: (LineReading?) -> Look) -> List<CropReading?>,
) {
    private val regions = regions.filter { reach.reaches(it.textBox) }
    private val tried = HashSet<List<Int>>()

    /** The [regions] that have no line among [lines] and read as text, as lines of their own. */
    fun linesOfRegions(lines: List<ReadLine>): List<ReadLine> {
        val loose = regions.mapNotNull { region ->
            val box = region.box.within(grey.right, grey.bottom) ?: return@mapNotNull null
            val isMissed = shareUnder(lines, region) <= MAX_COVERED && box.height <= MAX_UPRIGHT * box.width
            (region to box).takeIf { isMissed }
        }
        val crops = loose.map { (region, box) -> RowCrop(box, REGION_SIDE_ROOM, REGION_ROOM_ABOVE, region.corners) }
        val readings = read(crops, ::lookAt)
        return loose.zip(readings).mapNotNull { (place, reading) ->
            val (region, box) = place
            val text = when {
                reading == null -> null
                accepts(reading) || (isBetweenLines(region.textBox, lines) && accepts(reading, isSingle = true)) ->
                    reading.text
                else -> endOfBrokenWord(box, reading.text, lines)
            }
            val letters = region.textBox.within(grey.right, grey.bottom) ?: return@mapNotNull null
            text?.takeUnless { isOtherScript(it, letters, lines) }
                ?.let { ReadLine(letters, it, found = null, reading!!.first, reading.second, region) }
        }
    }

    /**
     * How much of the letters of [region] lies under [lines]. Where they lean, by
     * the shapes and not the boxes: the boxes of the lines above and below a
     * leaning row cover all of it.
     */
    private fun shareUnder(lines: List<ReadLine>, region: TextRegion): Double {
        val letters = region.textBox
        val area = (letters.width * letters.height).coerceAtLeast(1)
        fun leaning(corners: List<Float>?) = corners?.takeIf { abs(LineReader.angleOf(it)) >= LineReader.MIN_ANGLE }
        val shape = leaning(region.textCorners)
            ?: return lines.sumOf { max(across(it.box, letters), 0) * max(along(it.box, letters), 0) }.toDouble() / area
        fun inside(shapes: List<List<Float>>) = BooleanArray(area).also { mask ->
            for (corners in shapes) {
                val moved = FloatArray(corners.size) { corners[it] - if (it % 2 == 0) letters.left else letters.top }
                Masks.paint(mask, letters.width, letters.height, moved, true)
            }
        }
        val ofRegion = inside(listOf(shape))
        val ofLines = inside(lines.map { leaning(it.corners) ?: TextItem("", it.box).outline })
        val under = ofRegion.indices.count { ofRegion[it] && ofLines[it] }
        return under.toDouble() / ofRegion.count { it }.coerceAtLeast(1)
    }

    /** [lines] and the rows found between them, which may take the place of lines that were scraps of them. */
    fun withMissedRows(lines: List<ReadLine>): List<ReadLine> {
        val all = lines.toMutableList()
        repeat(MAX_ROUNDS) {
            val rows = ink.find(all.map { it.box }).rows
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
                .filter { row -> tried.add(listOf(row.box.left / 4, row.box.top / 4)) && reach.reaches(row.box) }
            var isChanged = false
            for ((row, reading) in rows.zip(read(rows.map { RowCrop(it.box, SIDE_ROOM) }, ::lookAt))) {
                if (reading == null || all.any { it.found == null && it.box.isOver(row.box) }) continue
                val whole = wholeRow(row.box, reading.text, all)
                val text = when {
                    whole != null -> null
                    accepts(reading, row.isSingle) -> reading.text
                    else -> endOfBrokenWord(row.box, reading.text, all) ?: continue
                }
                if (whole != null) all -= whole.scraps.toSet()
                all += whole?.line ?: ReadLine(row.box, text!!, found = null, reading.first, reading.second)
                isChanged = true
            }
            // A row that stands may be a scrap as well, now that there are more lines round it
            for (row in all.filter { it.found == null }) {
                val whole = wholeRow(row.box, row.text, all - row) ?: continue
                all -= (whole.scraps + row).toSet()
                all += whole.line
                isChanged = true
                break
            }
            if (!isChanged) return all
        }
        return all
    }

    private class Whole(val line: ReadLine, val scraps: List<ReadLine>)

    /** The row [box], which reads as [text], as wide as the lines right above and below it, if that reads better. */
    private fun wholeRow(box: TextBox, text: String, others: List<ReadLine>): Whole? {
        val size = box.height
        val neighbours = others.map { it.box }.filter { other ->
            val gap = max(other.top - box.bottom, box.top - other.bottom)
            across(box, other) > 0 && gap < 1.1 * size && gap > -0.5 * size &&
                size > 0.55 * other.height && size < 1.5 * other.height
        }
        val band = box.asWideAs(neighbours)
        if (band.width <= box.width + 0.6 * size) return null
        val region = regionOf(box)
        val reach = region?.let { reachOf(box, it) }
        return reach?.let { wholeRow(box, text, it, others, region) } ?: wholeRow(box, text, band, others)
    }

    /** The same, over [band]; [region]: what the second finder has there, which knows how the row leans. */
    private fun wholeRow(
        box: TextBox,
        text: String,
        band: TextBox,
        others: List<ReadLine>,
        region: TextRegion? = null,
    ): Whole? {
        val size = box.height
        if (!tried.add(with(band) { listOf(left / 4, top / 4, right / 4, bottom / 4) })) return null
        val scraps = others.filter { other ->
            along(other.box, band) > 0.5 * min(size, other.box.height) && across(other.box, band) > 0
        }
        if (scraps.any { it.box.width > 0.5 * band.width } || areCutApart(scraps)) return null

        val whole = band.asWideAs(scraps.map { it.box })

        // Both have to read the same, so what is not good enough of one is not of both
        fun isBetter(now: String) = hasKnownWords(now, isSame = true) && lettersOf(now) > lettersOf(text) &&
            scraps.all { plain(it.text) in plain(now) }
        val crop = region?.takeIf { whole.width <= it.textBox.width + size }?.let(::cropOf) ?: RowCrop(whole, SIDE_ROOM)
        val reading = read(listOf(crop)) { lookAt(it, ::isBetter) }.single() ?: return null
        if (!reading.isAgreed || !accepts(reading) || !isBetter(reading.text)) return null
        // The widest scrap stays known as what ML Kit found of the row
        val scrap = scraps.filter { it.found != null }.maxByOrNull { it.box.width }
        return Whole(reading.asRow(whole, scraps, scrap?.found), scraps)
    }

    /** The second finder's region of the row [box]; null when it reaches no further than the box. */
    private fun regionOf(box: TextBox): TextRegion? = regions
        .filter { region ->
            val letters = region.textBox
            val further = max(box.left - letters.left, letters.right - box.right)
            along(letters, box) > 0.6 * min(letters.height, box.height) && across(letters, box) > 0 &&
                further > MIN_FURTHER * box.height &&
                letters.height > 0.6 * box.height && letters.height < 2.2 * box.height
        }
        .maxByOrNull { across(it.textBox, box) }

    /** The row [box] with all that [region] has of it. */
    private fun reachOf(box: TextBox, region: TextRegion) = box.union(region.textBox).within(grey.right, grey.bottom)

    /** A region cut out as it leans. */
    private fun cropOf(region: TextRegion) = region.box.within(grey.right, grey.bottom)
        ?.let { RowCrop(it, REGION_SIDE_ROOM, REGION_ROOM_ABOVE, region.corners) }

    /** What ML Kit found of a row in [pieces], as one line: nothing of it is lost when a fixture is read again. */
    private fun foundOf(pieces: List<ReadLine>): FoundLine? = pieces.mapNotNull { it.found }
        .sortedBy { it.box.left }
        .reduceOrNull { row, next ->
            val box = row.box.union(next.box)
            FoundLine(box, corners = null, "${row.mlKit} ${next.mlKit}", cutFrom = row.cutFrom ?: next.cutFrom)
        }

    /**
     * The row over [band] and what its [pieces] reach above and below it: a comma
     * left out of the box stays on the page. ML Kit's corners are its scrap's, so
     * the row goes without.
     */
    private fun CropReading.asRow(band: TextBox, pieces: List<ReadLine>, scrap: FoundLine?) = ReadLine(
        box = pieces.fold(band) { box, piece -> box.union(piece.box) },
        text = text,
        found = scrap?.let { FoundLine(it.box, corners = null, it.mlKit, cutFrom = it.cutFrom) },
        first = first,
        second = second,
    )

    /**
     * [lines] with those that are a scrap of a row, "TRA" of "TRACK TEAM. WHAT",
     * made whole: there is ink beside them, as wide as the lines above and below
     * reach.
     */
    fun withWholeRows(lines: List<ReadLine>): List<ReadLine> {
        val all = lines.toMutableList()
        for (line in lines) {
            if (line !in all || !reach.reaches(line.box)) continue
            val others = all - line
            val band = bandOf(line.box, others.map { it.box }) ?: continue
            val region = regionOf(line.box)
            val reach = region?.let { reachOf(line.box, it) }
            val whole = reach?.let { wholeOf(line, it, others, region) }
                ?: wholeOf(line, band, others)
                ?: continue
            all[all.indexOf(line)] = whole.line
            all -= whole.scraps.toSet()
        }
        return all
    }

    /**
     * The row of which [line] is a scrap, read over the width of [band]; null
     * when it is none. [region]: the second finder has the band as this one line.
     */
    private fun wholeOf(line: ReadLine, band: TextBox, others: List<ReadLine>, region: TextRegion? = null): Whole? {
        val beside = others.filter { other ->
            along(other.box, band) > 0.3 * other.box.height && across(other.box, band) > 0
        }
        // A line of real words beside it is a text of its own, unless both are one line to the second finder
        val standsAlone = region == null && beside.any { other ->
            other.box.width > 0.5 * band.width || other.text.split(' ').all { costs.of(it) <= WordCosts.RARE }
        }
        if (standsAlone || areCutApart(beside + line) || !hasInkBeside(line.box, band)) return null

        // Names no list knows were read before, on their own piece
        fun isPieces(now: String) = region != null && (beside + line).all { plain(it.text) in plain(now) } &&
            (beside + line).sumOf { lettersOf(it.text) } == lettersOf(now)

        fun isBetter(now: String) = (hasKnownWords(now, isSame = true) || isPieces(now)) &&
            lettersOf(now) >= lettersOf(line.text) + 3 && plain(line.text).take(2) in plain(now) &&
            beside.all { plain(it.text).take(3) in plain(now) }
        val crop = region?.let(::cropOf) ?: RowCrop(band, OcrLayout.CROP_SIDE_PADDING)
        val reading = read(listOf(crop)) { lookAt(it, ::isBetter) }.single() ?: return null
        val isSure = accepts(reading) || (isPieces(reading.text) && reading.confidence >= MIN_CONFIDENCE)
        return Whole(reading.asRow(band, beside, foundOf(beside + line)), beside)
            .takeIf { reading.isAgreed && isSure && isBetter(reading.text) }
    }

    /** How wide the row of the scrap [box] may be by the lines [others] round it; null when it is no scrap. */
    private fun bandOf(box: TextBox, others: List<TextBox>): TextBox? {
        val size = box.height
        if (size > 1.5 * box.width) return null
        val neighbours = others.filter { other ->
            val gap = max(other.top - box.bottom, box.top - other.bottom)
            across(box, other) > -size && gap > -0.9 * size && gap < 1.1 * size &&
                size > 0.3 * other.height && size < 1.8 * other.height
        }
        return box.asWideAs(neighbours).takeIf { it.width >= box.width + 1.5 * size && box.width <= 0.6 * it.width }
    }

    /** Whether over a quarter of [band]'s rows have an edge left or right of [box]. */
    private fun hasInkBeside(box: TextBox, band: TextBox): Boolean {
        val away = box.height / 3
        val sides = listOf(
            TextBox(band.left, band.top, max(band.left, box.left - away), band.bottom),
            TextBox(min(band.right, box.right + away), band.top, band.right, band.bottom),
        )
        return sides.filter { it.width > 0.5 * box.height }.mapNotNull(grey::clip).any { side ->
            val inked = (side.top until side.bottom).count { y ->
                (side.left + 1 until side.right).any { x -> abs(grey.at(x, y) - grey.at(x - 1, y)) > EDGE }
            }
            inked > 0.25 * side.height
        }
    }

    /**
     * [text] of the row [box] when it goes on with a word broken in the line
     * right above, "TION!!" after "PROVOCA-": that is proof enough. A space comes
     * back where the word ends and more follows.
     */
    private fun endOfBrokenWord(box: TextBox, text: String, others: List<ReadLine>): String? {
        val (ending, rest) = WORD_START.find(text.trim())?.destructured ?: return null
        if (ending.length < 2) return null
        val isEnd = others.any { line ->
            val gap = box.top - line.box.bottom
            val broken = BROKEN_WORD.find(line.text.trim())?.groupValues?.get(1) ?: return@any false
            gap > -0.5 * box.height && gap < 1.1 * box.height &&
                across(box, line.box) > 0.3 * min(box.width, line.box.width) && costs.of(broken + ending) == 0.0
        }
        if (!isEnd) return null
        return ending + (if (rest.firstOrNull()?.isLetterOrDigit() == true) " " else "") + rest
    }

    /**
     * Whether a row reads like text: surely, or by both recognizers alike, all
     * words known and one of them common. A word broken at the row's end counts
     * when a common one starts so. [isSingle]: one letter between two lines.
     */
    private fun accepts(reading: CropReading, isSingle: Boolean = false): Boolean {
        val text = reading.text
        if (isSingle) {
            return reading.confidence >= MIN_SINGLE_CONFIDENCE && text.filter(Char::isLetterOrDigit) in SINGLE_LETTERS
        }
        val isSame = reading.first != null && ReadWords.of(reading.first.text) == ReadWords.of(text)
        return reading.confidence >= (if (isSame) MIN_AGREED_CONFIDENCE else MIN_CONFIDENCE) &&
            hasKnownWords(text, isSame)
    }

    /** Whether the words of [text] are known and one is common; [isSame]: both recognizers read it so. */
    private fun hasKnownWords(text: String, isSame: Boolean): Boolean {
        fun isBroken(word: String) = isSame && word.length > 3 && word.endsWith('-') &&
            costs.isStart(word.dropLast(1).lowercase())

        val words = text.split(' ').filter { word -> word.any(Char::isLetter) }
        return text.count(Char::isLetter) >= 2 && words.isNotEmpty() &&
            words.all { costs.of(it) <= WordCosts.RARE || isBroken(it) } &&
            words.any { costs.of(it) == 0.0 || isBroken(it) }
    }

    /** What the first recognizer made of a piece; null: it could not tell. */
    private fun lookAt(first: LineReading?): Look = when {
        first == null -> Look.ASK
        first.confidence < MIN_FIRST_CONFIDENCE -> Look.DROP
        first.confidence >= WordVote.SURE && hasKnownWords(first.text, isSame = true) &&
            !WordVote.hasStuckMark(first.text) && first.text.split(' ').none(costs::isGlued) -> Look.TAKE
        else -> Look.ASK
    }

    /** The same for a wider reading, which has to be a better one. */
    private fun lookAt(first: LineReading?, isBetter: (String) -> Boolean): Look =
        if (first == null || !isBetter(first.text)) Look.DROP else lookAt(first)

    private fun lettersOf(text: String) = text.count(Char::isLetterOrDigit)

    /**
     * Whether two of [pieces] are of one line that was cut between two columns.
     * The second finder may run across the gap as ML Kit did, but the cut was
     * made on the lines above and below and on the ink.
     */
    private fun areCutApart(pieces: List<ReadLine>): Boolean {
        val cuts = pieces.mapNotNull { it.found?.cutFrom }
        return cuts.size > cuts.distinct().size
    }

    /** Whether there is a line right above [box] and one right below: then it may be a row of one letter. */
    private fun isBetweenLines(box: TextBox, lines: List<ReadLine>): Boolean =
        lines.any { isNext(box, it.box, gap = box.top - it.box.bottom) } &&
            lines.any { isNext(box, it.box, gap = it.box.top - box.bottom) }

    private fun isNext(box: TextBox, line: TextBox, gap: Int) = gap > -0.5 * line.height && gap < 1.2 * line.height &&
        across(line, box) > 0.5 * box.width && box.height < 1.8 * line.height

    /**
     * Whether [text] in [box] is a Korean sound effect: a circle and a stroke or two,
     * "of" or "you" to both recognizers. So are such words in English, but not with no
     * line above or below and no mark after them.
     */
    private fun isOtherScript(text: String, box: TextBox, lines: List<ReadLine>): Boolean =
        plain(text) in LIKE_KOREAN && !OcrText.endsSentence(text) &&
            lines.none { isNext(box, it.box, box.top - it.box.bottom) || isNext(box, it.box, it.box.top - box.bottom) }

    private fun plain(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

    private fun along(a: TextBox, b: TextBox) = min(a.bottom, b.bottom) - max(a.top, b.top)

    private fun across(a: TextBox, b: TextBox) = min(a.right, b.right) - max(a.left, b.left)

    /** Whether this box covers over half of [other]'s width and height. */
    private fun TextBox.isOver(other: TextBox) =
        across(this, other) > 0.5 * other.width && along(this, other) > 0.5 * other.height

    /** This box, its height kept, reaching as far left and right as any of [others]. */
    private fun TextBox.asWideAs(others: List<TextBox>) =
        TextBox(
            min(left, others.minOfOrNull { it.left } ?: left),
            top,
            max(
                right,
                others.maxOfOrNull { it.right } ?: right,
            ),
            bottom,
        )

    companion object {
        /** Less room at the ends than a line gets: these boxes reach to their last letter. */
        const val SIDE_ROOM = 0.35f

        /** How sure the second recognizer has to be of ink beside a line. */
        const val MIN_CONFIDENCE = 0.85f
        private const val MIN_AGREED_CONFIDENCE = 0.6f

        /** Below it, the first recognizer saw the drawing: of the rows of text on 85 pages the lowest had 0.58. */
        private const val MIN_FIRST_CONFIDENCE = 0.5f
        private const val MIN_SINGLE_CONFIDENCE = 0.8f

        // The second finder's regions reach past their text on every side already
        private const val REGION_SIDE_ROOM = 0.15f
        private const val REGION_ROOM_ABOVE = 0.02f

        /** What the finder brought of Korean lettering on 103 strips. */
        private val LIKE_KOREAN = setOf("of", "or", "oh", "you")

        /** How much of a region may lie under lines, and how tall for its width it may be, to be a row of its own. */
        private const val MAX_COVERED = 0.3
        private const val MAX_UPRIGHT = 1.8

        /** How much further than a scrap a region has to reach, in the scrap's heights. */
        private const val MIN_FURTHER = 0.45

        // A row is sometimes reached only from the one below it, found the round before
        private const val MAX_ROUNDS = 6

        /** Grey levels between two pixels side by side. */
        private const val EDGE = 40

        private val SINGLE_LETTERS = setOf("I", "A", "a")
        private val BROKEN_WORD = Regex("([A-Za-z']+)-$")
        private val WORD_START = Regex("^([A-Za-z']+)(.*)$")
    }
}
