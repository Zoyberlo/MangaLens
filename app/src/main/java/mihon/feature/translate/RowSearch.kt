package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
    private val read: (List<RowCrop>, look: (Int, LineReading?) -> Look) -> List<CropReading?>,
) {
    private val regions = regions.filter { reach.reaches(it.textBox) }
    private val judge = RowJudge(costs)
    private val tried = HashSet<List<Int>>()

    /** The [regions] that have no line among [lines] and read as text, as lines of their own. */
    fun linesOfRegions(lines: List<ReadLine>): List<ReadLine> {
        val loose = regions.mapNotNull { region ->
            val box = region.box.within(grey.right, grey.bottom) ?: return@mapNotNull null
            val isMissed = shareUnder(lines, region) <= MAX_COVERED && lines.none { isLineOf(it, region) } &&
                box.height <= MAX_UPRIGHT * box.width
            (region to box).takeIf { isMissed }
        }
        val crops = loose.map { (region, box) -> RowCrop.of(region, box) }
        val readings = read(crops) { _, first -> judge.lookAt(first) }
        return loose.zip(readings).mapNotNull { (place, reading) ->
            val (region, box) = place
            val text = when {
                reading == null -> null
                accepts(reading) || (mayBeSingle(region.textBox, lines) && accepts(reading, isSingle = true)) ||
                    isSureWordBeside(
                        reading,
                        region.textBox,
                        lines,
                    ) || isSound(reading) || isCry(reading) -> reading.text
                mayBeBeside(region.textBox, lines) && wordOf(reading) != null -> wordOf(reading)
                else -> endOfBrokenWord(box, reading.text, lines)
            }
            val letters = region.textBox.within(grey.right, grey.bottom) ?: return@mapNotNull null
            val isNone = text == null || isOtherScript(text, letters, lines) || holdsLineOf(letters, text, lines) ||
                lines.any { isEndOf(it, letters, text) }
            if (isNone) return@mapNotNull null
            val isCry = isCry(reading!!) && !isSound(reading) && !accepts(reading)
            ReadLine(letters, text, found = null, reading.first, reading.second, region, isCry)
        }
    }

    /** Whether one of [lines] lies in [box] and says [text] already: a region over two rows reads as one of them. */
    private fun holdsLineOf(box: TextBox, text: String, lines: List<ReadLine>) = lines.any {
        across(it.box, box) > 0.8 * it.box.width && along(it.box, box) > 0.8 * it.box.height &&
            plain(it.text) == plain(text)
    }

    /** Whether [region] is but a taller box round the level [line]. */
    private fun isLineOf(line: ReadLine, region: TextRegion): Boolean {
        val letters = region.textBox
        return abs(LineReader.angleOf(region.corners)) < LineReader.MIN_ANGLE &&
            across(line.box, letters) > 0.6 * letters.width && along(line.box, letters) > 0.8 * line.box.height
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
            val glances = arrayOfNulls<LineReading>(rows.size)
            val readings = read(rows.map { RowCrop(it.box, SIDE_ROOM) }) { index, first ->
                glances[index] = first
                judge.lookAt(first)
            }
            val marks = marksOf(rows.filterIndexed { index, row -> mayBeMarks(row.box, glances[index]?.text, all) })
            for ((row, reading) in rows.zip(readings)) {
                if (all.any { it.found == null && it.box.isOver(row.box) }) continue
                marks[row]?.let {
                    all += it
                    isChanged = true
                }
                if (reading == null || row in marks) continue
                val whole = wholeRow(row.box, reading.text, all)
                val text = when {
                    whole != null -> null
                    all.any {
                        it.found != null && (isTwiceRead(row.box, it.box) || isEndOf(it, row.box, reading.text))
                    } -> continue
                    accepts(reading, row.isSingle) && (!row.isFirst || isAgreedI(reading)) -> reading.text
                    isSureWordBeside(reading, row.box, all) -> reading.text
                    mayBeBeside(row.box, all) && wordOf(reading) != null -> wordOf(reading)
                    // "I," has its comma for a second letter
                    isAgreedI(reading) && mayBeSingle(row.box, all) && accepts(reading, isSingle = true) -> reading.text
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

    /**
     * Whether the row [box] under one of the [lines] may be "!?" rather than letters: it reads as [text], "17". One that
     * reads as nothing, or as one sign, is art.
     */
    private fun mayBeMarks(box: TextBox, text: String?, lines: List<ReadLine>): Boolean =
        text != null && text.length >= 2 && text.count(Char::isLetter) < 2 &&
            box.width < LONGEST_MARKS * box.height && lines.any { line ->
                val gap = box.top - line.box.bottom
                line.text.any(Char::isLetter) && across(line.box, box) > 0 &&
                    gap > -0.5 * box.height && gap < 1.1 * line.box.height
            }

    /**
     * Those of [rows] that are marks alone, "!?" under "WHAT". Their dots are too small for letters, and without them a
     * reader takes the strokes for digits: so they are read once more with room for the dots.
     */
    private fun marksOf(rows: List<MissedInk.Row>): Map<MissedInk.Row, ReadLine> {
        val boxes = rows.map { with(it.box) { copy(bottom = min(bottom + (DOTS_ROOM * height).toInt(), grey.bottom)) } }
        val readings = read(boxes.map { RowCrop(it, SIDE_ROOM) }) { _, _ -> Look.ASK }
        return rows.indices.mapNotNull { index ->
            val (first, second) = readings[index]?.let { it.first to it.second } ?: return@mapNotNull null
            val marks = first?.text?.filter { it != '.' } ?: return@mapNotNull null
            val same = second?.text?.filter { it != '.' }.orEmpty()
            val areMarks = marks.isNotEmpty() && same.isNotEmpty() && (marks + same).all { it in "!?" }
            // How many "!" there are the two may see differently
            val areAlike = marks == same || (marks + same).all { it == '!' }
            if (!areMarks || !areAlike || first.confidence < MIN_MARKS_CONFIDENCE) return@mapNotNull null
            rows[index] to ReadLine(boxes[index], marks, found = null, first, second)
        }.toMap()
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
        val reach = region?.let { reachOf(box, it, grey) }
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
        fun isBetter(now: String) = judge.hasKnownWords(now, isSame = true) && lettersOf(now) > lettersOf(text) &&
            scraps.all { plain(it.text) in plain(now) }
        val crop = region?.takeIf { whole.width <= it.textBox.width + size }?.let { RowCrop.of(it, grey) }
            ?: RowCrop(whole, SIDE_ROOM)
        val reading = read(listOf(crop)) { _, first -> judge.lookAt(first, ::isBetter) }.single() ?: return null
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
            val reach = region?.let { reachOf(line.box, it, grey) }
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
        // Nor are two texts one row, though one region may run over both
        val isOfTwo = beside.any { other ->
            val (left, right) = listOf(line.box, other.box).sortedBy { it.left }
            LineCuts.standApart(left, right, (others - beside.toSet()).map { it.box })
        }
        // The feet of the row above, hanging into the band, may be read once more: "MY UMBREL-FOR A WHILE"
        val hanging = others.filter { other ->
            other !in beside && along(other.box, band) > 0 && across(other.box, band) > 0
        }.map { plain(it.text) }.filter { it.length > 3 && it !in plain(line.text) }
        fun repeats(now: String) = hanging.any { it in plain(now) }
        if (standsAlone || isOfTwo || areCutApart(beside + line) || !hasInkBeside(line.box, band)) return null

        // Names no list knows were read before, on their own piece
        fun isPieces(now: String) = region != null && (beside + line).all { plain(it.text) in plain(now) } &&
            (beside + line).sumOf { lettersOf(it.text) } == lettersOf(now)

        // "MA" and "TH?" of "MACBETH?": the ends of one row, whatever its word
        val ends = (beside + line).sortedBy { it.box.left }.map { plain(it.text) }
        fun hasEnds(now: String) = region != null && ends.size == 2 && ends.all { it.length >= 2 } &&
            plain(now).length > ends.sumOf { it.length } && plain(now).startsWith(ends[0]) &&
            plain(now).endsWith(ends[1])

        // A region says how far the row goes: "RO" of "ZERO" is no less a scrap
        val more = if (region == null) 3 else 1
        fun hasMore(now: String) = (judge.hasKnownWords(now, isSame = true) || isPieces(now)) &&
            lettersOf(now) >= lettersOf(line.text) + more && plain(line.text).take(2) in plain(now) &&
            beside.all { plain(it.text).take(3) in plain(now) }
        fun isBetter(now: String) = !repeats(now) && (hasEnds(now) || hasMore(now))
        val crop = region?.let { RowCrop.of(it, grey) } ?: RowCrop(band, OcrLayout.CROP_SIDE_PADDING)
        val reading = read(listOf(crop)) { _, first -> judge.lookAt(first, ::isBetter) }.single() ?: return null
        val isSure = accepts(reading) ||
            ((isPieces(reading.text) || hasEnds(reading.text)) && reading.confidence >= MIN_CONFIDENCE)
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
        val isSame = reading.first != null && (
            ReadWords.of(reading.first.text) == ReadWords.of(text) ||
                plain(TextSlips.lettered(reading.first.text)) == plain(TextSlips.lettered(text))
            )
        // Two that read the same bear each other out: "IS" at 81% and 55%
        val confidence = if (isSame && reading.second != null) {
            (reading.first.confidence + reading.second.confidence) / 2
        } else {
            reading.confidence
        }
        return confidence >= (if (isSame) MIN_AGREED_CONFIDENCE else MIN_CONFIDENCE) &&
            judge.hasKnownWords(text, isSame)
    }

    /**
     * [lines] without a letter ML Kit has by itself that the line beside it was read with
     * too: "I | I WAS BETTER NOW". Two real ones have a space between them, and ML Kit
     * has the one in the line as well.
     */
    fun withoutDoubledLetters(lines: List<ReadLine>): List<ReadLine> = lines.filterNot { letter ->
        plain(letter.text).length == 1 && lines.any { line ->
            val isTouching = -across(line.box, letter.box) < TOUCHING * letter.box.height
            // Of two lines of one letter neither is the whole of the other: both would go
            plain(line.text).length > 1 && isEndOf(line, letter.box, letter.text) &&
                (isTouching || isNotIn(line.found, plain(letter.text)))
        }
    }

    /** Whether ML Kit [found] the line without [letter] at either end; false when it found none. */
    private fun isNotIn(found: FoundLine?, letter: String): Boolean {
        val words = found?.mlKit?.split(' ')?.map(::plain) ?: return false
        return letter != words.first() && letter != words.last()
    }

    /** Whether [text] in [box] is the first or last letter of the [line] beside it, which its crop had in it. */
    private fun isEndOf(line: ReadLine, box: TextBox, text: String): Boolean {
        val letter = plain(text)
        if (letter.length != 1 || along(line.box, box) <= 0.6 * box.height) return false
        val gap = max(line.box.left - box.right, box.left - line.box.right)
        val words = line.text.split(' ').map(::plain)
        return gap < 0.4 * box.height && gap > -box.width &&
            letter == (if (box.left < line.box.left) words.first() else words.last())
    }

    /** Whether [row] lies over a [line] that was read already, all along it. */
    private fun isTwiceRead(row: TextBox, line: TextBox) =
        along(row, line) > 0.4 * min(row.height, line.height) && across(row, line) > 0.8 * line.width

    /**
     * Whether [reading] is one word that both recognizers read alike and surely, right
     * above or below a line: "pitch" of "It's | pitch | black!" is not common, and no
     * list has "Miinya".
     */
    private fun isSureWordBeside(reading: CropReading, box: TextBox, lines: List<ReadLine>): Boolean {
        val first = reading.first ?: return false
        val second = reading.second ?: return false
        // A piece of a word is none: "prope"
        val isPiece = costs.of(reading.text) == WordCosts.UNKNOWN && costs.isStart(plain(reading.text))
        return WORD_ALONE.matches(reading.text) && !isPiece && reading.isAgreed &&
            min(first.confidence, second.confidence) >= MIN_SURE_CONFIDENCE && mayBeBeside(box, lines)
    }

    /**
     * Whether both recognizers have a sound there, however long they draw it out: "WAAA",
     * "EEEEK!" and "EEEEEK!". No list of words has these, and a bubble may have nothing
     * else in it. Over the drawing `OcrLayout.layOut` leaves it alone.
     */
    private fun isSound(reading: CropReading): Boolean = isReadTwice(reading, MIN_SOUND_CONFIDENCE) &&
        costs.sounds.areAll(reading.first!!.text) && costs.sounds.areAll(reading.text)

    /**
     * Whether both have the same word with a mark after it, whatever it is: "AHM!". Only for
     * a bubble ([ReadLine.isCry]). A Japanese sound is "70000" to both, so none with digits.
     */
    private fun isCry(reading: CropReading): Boolean =
        isReadTwice(reading, MIN_CRY_CONFIDENCE) && reading.isAgreed && reading.text.last() in "!?"

    private fun isReadTwice(reading: CropReading, least: Float): Boolean {
        val (first, second) = listOf(reading.first, reading.second).map { it ?: return false }
        fun drawnIn(text: String) = plain(text).replace(DRAWN_OUT, "$1")
        return drawnIn(first.text) == drawnIn(second.text) && (first.confidence + second.confidence) / 2 >= least &&
            reading.text.count(Char::isLetter) >= MIN_CRY_LETTERS && reading.text.none(Char::isDigit)
    }

    /** Whether [box] is right above or below one of [lines]. */
    private fun mayBeBeside(box: TextBox, lines: List<ReadLine>) = lines.any { line ->
        isNext(box, line.box, box.top - line.box.bottom) || isNext(box, line.box, line.box.top - box.bottom)
    }

    /** The common word both recognizers saw, one or both of them with digits in it: "IS" of "I5" and "1S". */
    private fun wordOf(reading: CropReading): String? {
        val first = reading.first ?: return null
        val second = reading.second ?: return null
        val word = TextSlips.lettered(second.text)
        val hasLetters = (first.text + second.text).any(Char::isLetter)
        val isSame = ' ' !in word && plain(TextSlips.lettered(first.text)) == plain(word)
        val isSure = (first.confidence + second.confidence) / 2 >= MIN_AGREED_CONFIDENCE
        return word.takeIf { hasLetters && isSame && isSure && lettersOf(it) >= 2 && costs.of(it) == 0.0 }
    }

    /** Nothing but the "I" of "I | DO!!" is taken for the first row of a text, and only when both have it so. */
    private fun isAgreedI(reading: CropReading) = reading.isAgreed && plain(reading.text) == "i"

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

    /**
     * Whether [box] may be a row of one letter: between two lines, or right over the
     * middle of the first of a text, "I | KNOW."
     */
    private fun mayBeSingle(box: TextBox, lines: List<ReadLine>): Boolean = isBetweenLines(box, lines) || lines.any {
        val size = it.box.height
        val gap = it.box.top - box.bottom
        gap > -0.4 * size && gap < 0.9 * size && box.height > 0.55 * size && box.height < 1.5 * size &&
            abs(box.left + box.right - it.box.left - it.box.right) / 2.0 < 0.6 * size
    }

    private fun isNext(box: TextBox, line: TextBox, gap: Int) = gap > -0.5 * line.height && gap < 1.2 * line.height &&
        across(line, box) > 0.5 * box.width && box.height < 1.8 * line.height

    /**
     * Whether [text] in [box] is a Korean sound effect: a circle and a stroke or two are
     * "of" or "or" to both recognizers. Nobody says these alone, with no line above or
     * below and no mark after them.
     */
    private fun isOtherScript(text: String, box: TextBox, lines: List<ReadLine>): Boolean =
        plain(text) in LIKE_KOREAN && !OcrText.endsSentence(text) &&
            lines.none { isNext(box, it.box, box.top - it.box.bottom) || isNext(box, it.box, it.box.top - box.bottom) }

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

        private const val MIN_SINGLE_CONFIDENCE = 0.8f

        // Of what no list of words has: how sure the two have to be, a sound being borne out by its own list
        private const val MIN_SOUND_CONFIDENCE = 0.8f
        private const val MIN_CRY_CONFIDENCE = 0.9f
        private const val MIN_CRY_LETTERS = 3
        private val DRAWN_OUT = Regex("""(\p{L})\1+""")

        /** Closer than this, in a letter's height, there is no space between two boxes. */
        private const val TOUCHING = 0.15

        /** Of a word no list has to vouch for, and what it looks like. */
        private const val MIN_SURE_CONFIDENCE = 0.93f
        private val WORD_ALONE = Regex("""\p{L}{4,}[.,!?…~]*""")

        /** What the finder brought of Korean lettering on 103 strips. */
        private val LIKE_KOREAN = setOf("of", "or")

        /** How much of a region may lie under lines, and how tall for its width it may be, to be a row of its own. */
        private const val MAX_COVERED = 0.3
        private const val MAX_UPRIGHT = 1.8

        /** How much further than a scrap a region has to reach, in the scrap's heights. */
        private const val MIN_FURTHER = 0.45

        // A row is sometimes reached only from the one below it, found the round before
        private const val MAX_ROUNDS = 6

        // Marks alone in a row: how long, and the room for their dots, in the row's heights
        private const val LONGEST_MARKS = 5
        private const val DOTS_ROOM = 0.45
        private const val MIN_MARKS_CONFIDENCE = 0.9f

        /** Grey levels between two pixels side by side. */
        private const val EDGE = 40

        private val SINGLE_LETTERS = setOf("I", "A", "a")
        private val BROKEN_WORD = Regex("([A-Za-z']+)-$")
        private val WORD_START = Regex("^([A-Za-z']+)(.*)$")
    }
}
