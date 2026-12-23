package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Fits the lines ML Kit found to the second finder's [regions] of them, which
 * know better where a line ends and how tall its letters are. Before
 * [RowSearch], which looks for what neither line nor reading has.
 *
 * [read] as there. Android-free; covered by `RegionFitTest`.
 */
class RegionFit(
    private val grey: Luma,
    private val costs: WordCosts,
    private val regions: List<TextRegion>,
    private val read: (List<RowCrop>, look: (Int, LineReading?) -> Look) -> List<CropReading?>,
) {
    private val judge = RowJudge(costs)

    /** [lines], each as its region has it. */
    fun fitted(lines: List<ReadLine>): List<ReadLine> =
        if (regions.isEmpty()) lines else withTrimmedBoxes(withWholeEnds(withTwoTexts(lines)))

    /**
     * [lines], one that is two regions side by side, at two heights or each on an axis
     * of its own, as two: "CLICK | OF SIGHT...". Their letters must stay the same.
     */
    private fun withTwoTexts(lines: List<ReadLine>): List<ReadLine> =
        lines.flatMap { textsOf(it, lines) ?: listOf(it) }

    private fun textsOf(line: ReadLine, lines: List<ReadLine>): List<ReadLine>? {
        val found = line.found ?: return null
        if (found.cutFrom != null || ' ' !in line.text || !line.isRead) return null
        val parts = regions.filter { region ->
            val letters = region.textBox
            across(letters, line.box) > 0.8 * letters.width && along(letters, line.box) > 0.8 * letters.height
        }.sortedBy { it.textBox.left }
        if (parts.size != 2) return null

        val (left, right) = parts.map { it.textBox }
        val size = min(left.height, right.height)
        // What the line's own lean makes of the way from one to the other is no step
        val lean = tan(Math.toRadians(found.corners?.let(LineReader::angleOf)?.toDouble() ?: 0.0))
        val step = (right.top + right.bottom - left.top - left.bottom) / 2.0 -
            lean * (right.left + right.right - left.left - left.right) / 2.0
        val isTwo = right.left - left.right > 0.3 * size && left.width + right.width > 0.7 * line.box.width &&
            (
                abs(step) > MIN_STEP * size || max(left.height, right.height) > 1.5 * size ||
                    LineCuts.standApart(left, right, (lines - line).map { it.box }) || leanApart(parts[0], parts[1])
                )
        if (!isTwo) return null

        val crops = parts.map { RowCrop.of(it, grey) ?: return null }
        val readings = read(crops) { _, first -> judge.lookAt(first) }.map { it ?: return null }
        if (readings.joinToString("") { plain(it.text) } != plain(line.text)) return null
        return parts.zip(readings).map { (region, reading) ->
            val box = region.textBox.within(grey.right, grey.bottom) ?: return null
            val piece = FoundLine(region.textBox, region.textCorners, reading.text, cutFrom = found)
            ReadLine(box, reading.text, piece, reading.first, reading.second)
        }
    }

    /** "BONK!" drawn aslant beside "earth-". */
    private fun leanApart(a: TextRegion, b: TextRegion) =
        abs(LineReader.angleOf(a.corners) - LineReader.angleOf(b.corners)) >= MAX_LEAN_OF_LEVEL

    /**
     * [lines], one whose box ends in the middle of a letter read again as wide as
     * its region: "ne..." of "me...", ".-..." of "M-...".
     */
    private fun withWholeEnds(lines: List<ReadLine>): List<ReadLine> {
        val cut = lines.mapNotNull { line ->
            val region = regionPast(line, lines) ?: return@mapNotNull null
            RowCrop.of(region, grey)?.let { Triple(line, region, it) }
        }
        if (cut.isEmpty()) return lines
        // All at once: four together take little longer than one
        val readings = read(cut.map { it.third }) { index, first ->
            judge.lookAt(first) { isBetter(it, cut[index].first) }
        }
        val better = cut.zip(readings).mapNotNull { (place, reading) ->
            val (line, region) = place
            val box = reachOf(line.box, region, grey)
            if (reading == null || box == null) return@mapNotNull null
            val isSure = reading.isAgreed && reading.confidence >= RowSearch.MIN_CONFIDENCE
            if (!isSure || !isBetter(reading.text, line)) return@mapNotNull null
            // A leaning line's shape is its corners, not its box
            val found = line.found?.takeIf { leans(line) }
                ?.let { FoundLine(it.box, region.textCorners, it.mlKit, it.words, it.cutFrom) } ?: line.found
            line to ReadLine(box, reading.text, found, reading.first, reading.second)
        }.toMap()
        return lines.map { better[it] ?: it }
    }

    /** Whether [now] is what [line] says without the letter cut off: other letters, no fewer, and no dearer words. */
    private fun isBetter(now: String, line: ReadLine) = plain(now) != plain(line.text) &&
        lettersOf(now) >= lettersOf(line.text) && !STROKE_AFTER_END.containsMatchIn(now) &&
        costs.ofAll(now) <= costs.ofAll(line.text)

    /**
     * The region of the [line], leaning as it does, that goes a good part of a letter
     * further, over no other of the [lines].
     */
    private fun regionPast(line: ReadLine, lines: List<ReadLine>): TextRegion? {
        if (!line.isRead || line.found?.cutFrom != null) return null
        val angle = line.corners?.let(LineReader::angleOf) ?: 0f
        val box = line.box
        val region = regions.filter { region ->
            val letters = region.textBox
            abs(LineReader.angleOf(region.corners) - angle) < MAX_LEAN_OF_LEVEL &&
                along(letters, box) > 0.6 * min(letters.height, box.height) && across(letters, box) > 0.4 * box.width &&
                letters.height > 0.6 * box.height && letters.height < 1.6 * box.height &&
                max(box.left - letters.left, letters.right - box.right) > MIN_CUT_OFF * min(letters.height, box.height)
        }.maxByOrNull { across(it.textBox, box) } ?: return null
        val reach = reachOf(box, region, grey) ?: return null
        val isFree = lines.none {
            it !== line && along(it.box, reach) > 0.4 * min(it.box.height, reach.height) && across(it.box, reach) > 0
        }
        return region.takeIf { isFree }
    }

    /**
     * [lines], a box far taller than its letters made little taller than they are:
     * it reaches into the row next to it, and the two then count as one row. ML Kit
     * may lean it a little where its region is level.
     */
    private fun withTrimmedBoxes(lines: List<ReadLine>): List<ReadLine> {
        val level = regions.filter { abs(LineReader.angleOf(it.corners)) < LineReader.MIN_ANGLE }
        return lines.map { trimmed(it, lines, level) }
    }

    private fun trimmed(line: ReadLine, lines: List<ReadLine>, level: List<TextRegion>): ReadLine {
        val box = line.box
        if (line.corners?.let { abs(LineReader.angleOf(it)) >= MAX_LEAN_OF_LEVEL } == true) return line
        val crowding = lines.filter { other ->
            other !== line && across(other.box, box) > 0 &&
                along(other.box, box) > -CROWDED * min(other.box.height, box.height)
        }
        // Never flatter than the rows it stands so close to: a region is not that exact
        val least = crowding.minOfOrNull { it.box.height } ?: return line
        val letters = level.map { it.textBox }.firstOrNull { letters ->
            letters.height >= MIN_TRIMMED_PX && box.height >= MIN_TOO_TALL * letters.height &&
                across(letters, box) >= 0.9 * max(letters.width, box.width) &&
                letters.top >= box.top - 1 && letters.bottom <= box.bottom + 1
        } ?: return line
        val room = maxOf((letters.height * ROOM_ROUND_LETTERS).toInt(), (least - letters.height + 1) / 2, 1)
        val top = max(box.top, letters.top - room)
        val bottom = min(box.bottom, letters.bottom + room)
        return line.withBox(TextBox(box.left, top, box.right, bottom))
    }

    private fun leans(line: ReadLine) =
        line.corners?.let { abs(LineReader.angleOf(it)) >= LineReader.MIN_ANGLE } == true

    /** Not left out for being off the selection. */
    private val ReadLine.isRead get() = first != null || second != null

    private companion object {
        /** Between the middles of two texts in one line, in the height of the smaller one's letters. */
        const val MIN_STEP = 0.25

        /** A line ML Kit leans more than this is no level one, whatever its region says. */
        const val MAX_LEAN_OF_LEVEL = 8f

        /** How far past a line's box, in its heights, its region has to go for the box to cut through a letter. */
        const val MIN_CUT_OFF = 0.3

        /** A letter right after a sentence's end: a stroke of the drawing. */
        val STROKE_AFTER_END = Regex("""[.!?…]\p{L}$""")

        /** Of its letters' height: a box so tall takes in the rows next to it; and the room a usual one leaves. */
        const val MIN_TOO_TALL = 1.4
        const val ROOM_ROUND_LETTERS = 0.12

        /** The region of flatter letters may be three pixels off, a third of them. */
        const val MIN_TRIMMED_PX = 16

        /** Closer to the next row than this part of its height, a box is worth a look. */
        const val CROWDED = 0.15
    }
}
