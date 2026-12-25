package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.hypot

/** A word of a line, as ML Kit boxed it. */
class FoundWord(val text: String, val box: TextBox)

/**
 * Cuts a line ML Kit ran across two columns of text, "THING | HAIR?", before it
 * is read. The gap must be free of ink for most of a line's height across, and
 * the lines above and below must agree: none crosses it, and one stands on one
 * side of it only or has a gap there too. A gap of nearly two lines needs no
 * witness. On 202 pages this cuts three lines, all rightly.
 *
 * Where something is drawn in the gap, the words on one side must stand on the
 * axis of the lines above and below ([gapBesideText]). Texts closer than that,
 * down to a pixel, show by their axes alone ([AxisCut]). Pure; covered by
 * `LineCutsTest`.
 */
internal object LineCuts {

    fun cut(lines: List<FoundLine>, grey: () -> Luma): List<FoundLine> {
        var now = lines
        // The parts of a line that was cut stand witness for the lines next to them
        repeat(MAX_PASSES) {
            val next = now.flatMap { line -> partsOf(line, now, grey) ?: listOf(line) }
            if (next.size == now.size) return next
            now = next
        }
        return now
    }

    private fun partsOf(line: FoundLine, lines: List<FoundLine>, grey: () -> Luma): List<FoundLine>? {
        if (line.words.size < 2 || line.box.height > MAX_UPRIGHT * line.box.width) return null
        val gap = gapIn(line, lines, grey)
            ?: gapBesideText(line, lines)
            ?: return AxisCut(line, lines, sizeOf(line), grey).parts()
        val middle = (gap.from + gap.to) / 2
        return listOf(
            line.part(gap.word, line.box.left, gap.from, line.columns.first..middle),
            line.part(gap.word, gap.to, line.box.right, middle..line.columns.last),
        )
    }

    /**
     * [lines] without any that ML Kit began in one row of level text and ended in the
     * next, leaning across both: "I GOT INVO|LVED WITH". Its words go to the rows they
     * stand in. A line of either row must be there to show them.
     */
    fun uncrossed(lines: List<FoundLine>): List<FoundLine> = lines.flatMap { line ->
        rowsUnder(line, lines)
            ?: listOf(line)
    }

    private fun rowsUnder(line: FoundLine, lines: List<FoundLine>): List<FoundLine>? {
        val corners = line.corners ?: return null
        if (line.words.size < 2) return null
        val size = hypot(corners[6] - corners[0], corners[7] - corners[1])
        fun middle(box: TextBox) = (box.top + box.bottom) / 2f
        val rows = lines.filter { other ->
            other !== line && other.isLevel() && other.box.height > 0.5 * size && other.box.height < 1.5 * size &&
                other.box.left < line.box.right + size && other.box.right > line.box.left - size
        }.map { it.box }

        // The rows that something from height begin to height end begins and ends in
        fun rowsAt(begin: Float, end: Float): Pair<TextBox, TextBox>? {
            if (abs(begin - end) < BETWEEN_ROWS * size || line.box.width < MIN_CROSSING * size) return null
            fun rowAt(height: Float, notAt: Float) = rows.firstOrNull {
                abs(middle(it) - height) < IN_ROW * size && abs(middle(it) - notAt) > BETWEEN_ROWS * size
            }
            return (rowAt(begin, notAt = end) ?: return null) to (rowAt(end, notAt = begin) ?: return null)
        }
        // A line that leans much begins above the row its first word stands in
        val (first, last) = rowsAt((corners[1] + corners[7]) / 2, (corners[3] + corners[5]) / 2)
            ?: rowsAt(middle(line.words.first().box), middle(line.words.last().box))
            ?: return null

        val (ofFirst, ofLast) = line.words.partition {
            abs(middle(it.box) - middle(first)) < abs(middle(it.box) - middle(last))
        }
        return listOf(first to ofFirst, last to ofLast).filter { (_, words) ->
            words.isNotEmpty()
        }.map { (row, words) ->
            // The boxes of its words are as high as the line leans
            val level = words.map { FoundWord(it.text, TextBox(it.box.left, row.top, it.box.right, row.bottom)) }
            FoundLine(
                box = level.map { it.box }.reduce(TextBox::union),
                corners = null,
                mlKit = level.joinToString(" ") { it.text },
                words = level,
            )
        }
    }

    private fun FoundLine.isLevel() = corners?.let { abs(it[3] - it[1]) < LEVEL * (it[2] - it[0]) } == true

    /** Between [word] and the next one, from [from] to [to] across the page. */
    private class Gap(val word: Int, val from: Int, val to: Int)

    private fun gapIn(line: FoundLine, lines: List<FoundLine>, grey: () -> Luma): Gap? {
        val words = line.words
        val size = sizeOf(line)
        for (index in 0 until words.size - 1) {
            val left = words[index].box
            val right = words[index + 1].box
            val wide = (right.left - left.right) / size
            if (wide < MIN_GAP) continue
            var seconded = false
            if (wide <= CLEAR_GAP) {
                val neighbours = lines.filter { it !== line && isNextTo(it, line, size) }
                if (neighbours.any { it.crosses(left.right, right.left, size) }) continue
                seconded = neighbours.any { it.agreesOn(left.right, right.left, size) }
            }
            if (wide <= CLEAR_GAP && isUsual(right.left - left.right, line)) continue
            val strip = emptyStrip(grey(), left, right) ?: continue
            val measured = (strip.last + 1 - strip.first) / size
            if (measured >= CLEAR_GAP || (measured >= MIN_STRIP && seconded)) {
                return Gap(index, strip.first, strip.last + 1)
            }
        }
        return null
    }

    /** Whether a gap [wide] pixels wide is as the others of [line], whose words all stand far apart. */
    private fun isUsual(wide: Int, line: FoundLine): Boolean {
        val gaps = line.words.zipWithNext { a, b -> b.box.left - a.box.right }
        return gaps.size >= ENOUGH_GAPS && wide < WIDER * median(gaps)
    }

    /**
     * A gap with something drawn in it, where the words on one side stand on the
     * axis of the lines above and below, and the whole line on nobody's; past a gap
     * of nearly two lines, one that runs over it as well doesn't count.
     */
    private fun gapBesideText(line: FoundLine, lines: List<FoundLine>): Gap? {
        val box = line.box
        val size = sizeOf(line)
        val next = lines.filter { it !== line && standsNextTo(it, line, size) }
        val near = next.filter { otherHalf(it, lines, size) == null }.map { it.box }
        fun offAxis(other: TextBox, from: Int, to: Int) = abs(other.left + other.right - from - to) / 2 / size
        val onWhole = next.filter { offAxis(it.box, box.left, box.right) < OFF_AXIS }
        if (!onWhole.all { mayRunAcross(it, line) }) return null
        line.words.zipWithNext().forEachIndexed { index, (a, b) ->
            val from = a.box.right
            val to = b.box.left
            val wide = (to - from) / size
            val onLeft = near.count { it.right <= to && offAxis(it, box.left, from) <= SURE_AXIS }
            val onRight = near.count { it.left >= from && offAxis(it, to, box.right) <= SURE_AXIS }
            val witnesses = if (wide >= CLEAR_GAP) 1 else 2
            if (wide < MIN_GAP || (wide < CLEAR_GAP && onWhole.isNotEmpty())) return@forEachIndexed
            if (maxOf(onLeft, onRight) >= witnesses) return Gap(index, from, to)
        }
        return null
    }

    /** Above or below [line], whatever part of it. The boxes of letters at two heights are far too tall. */
    fun standsNextTo(other: FoundLine, line: FoundLine, size: Double): Boolean {
        if (sizeOf(other) / size !in 0.5..2.0) return false
        val apart = maxOf(other.box.top, line.box.top) - minOf(other.box.bottom, line.box.bottom)
        return apart <= 1.1 * size && -apart <= 0.6 * size &&
            minOf(other.box.right, line.box.right) > maxOf(other.box.left, line.box.left)
    }

    /**
     * Whether [left] and [right], two lines on one row, are of two texts side by side:
     * each stands on the axis of one of the [others] above or below it, and the two
     * together on nobody's.
     */
    fun standApart(left: TextBox, right: TextBox, others: List<TextBox>): Boolean {
        val size = minOf(left.height, right.height).coerceAtLeast(1)
        if (right.left - left.right < MIN_APART * size) return false
        fun isOnAxisOf(box: TextBox) = others.any { other ->
            val apart = maxOf(other.top, box.top) - minOf(other.bottom, box.bottom)
            other.height > 0.5 * size && other.height < 2 * size && apart <= 1.1 * size && -apart <= 0.6 * size &&
                minOf(other.right, box.right) > maxOf(other.left, box.left) &&
                abs(other.left + other.right - box.left - box.right) / 2.0 / size <= MIN_APART
        }
        return isOnAxisOf(left) && isOnAxisOf(right) && !isOnAxisOf(left.union(right))
    }

    /** Whether [other] may run across the same two texts as [line]: of several words, about as wide, and not cut itself. */
    fun mayRunAcross(other: FoundLine, line: FoundLine): Boolean =
        other.words.size > 1 && other.box.width > AS_WIDE * line.box.width && other.cutFrom == null

    /**
     * The other half of [line], where ML Kit made two lines of one row: "INCIDENT
     * AND | SO, HE", a letter and a half apart at most. Two parts cut here are no
     * halves, nor are two level ones at two heights.
     */
    fun otherHalf(line: FoundLine, lines: List<FoundLine>, size: Double): FoundLine? = lines.firstOrNull { other ->
        val step = abs(line.box.top + line.box.bottom - other.box.top - other.box.bottom) / 2.0
        val atTwoHeights =
            step >= HALVES_STEP * minOf(line.box.height, other.box.height) && line.isLevel() && other.isLevel()
        val inRow = minOf(line.box.bottom, other.box.bottom) - maxOf(line.box.top, other.box.top)
        val gap = maxOf(line.box.left, other.box.left) - minOf(line.box.right, other.box.right)
        other !== line && !atTwoHeights && (other.cutFrom == null || other.cutFrom !== line.cutFrom) &&
            inRow >= 0.5 * minOf(line.box.height, other.box.height) && gap < HALVES_GAP * size && gap > -size
    }

    /** How tall the line's words are. */
    private fun sizeOf(line: FoundLine): Double =
        if (line.words.isEmpty()) {
            line.box.height.toDouble()
        } else {
            median(
                line.words.map {
                    it.box.height
                },
            ).coerceAtLeast(1.0)
        }

    private fun median(values: List<Int>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
    }

    /** Right above or below [line], its letters about as large. */
    private fun isNextTo(other: FoundLine, line: FoundLine, size: Double): Boolean {
        val ratio = sizeOf(other) / size
        if (ratio <= 0.6 || ratio >= 1.67) return false
        val apart = maxOf(other.box.top, line.box.top) - minOf(other.box.bottom, line.box.bottom)
        return apart <= 1.1 * size && -apart <= 0.6 * size &&
            minOf(other.box.right, line.box.right) > maxOf(other.box.left, line.box.left)
    }

    private fun FoundLine.hasGapAt(from: Int, to: Int, size: Double) = words.zipWithNext().any { (a, b) ->
        b.box.left - a.box.right >= MIN_GAP * size &&
            minOf(b.box.left, to) - maxOf(a.box.right, from) >= 0.35 * size
    }

    private fun FoundLine.crosses(from: Int, to: Int, size: Double) =
        !hasGapAt(from, to, size) && box.left < from - 0.3 * size && box.right > to + 0.3 * size

    private fun FoundLine.agreesOn(from: Int, to: Int, size: Double) =
        hasGapAt(from, to, size) || box.right <= to || box.left >= from

    /**
     * The widest run of columns without ink between the middles of two words:
     * ML Kit's word boxes are often shifted, so the gap is measured again.
     */
    private fun emptyStrip(luma: Luma, left: TextBox, right: TextBox): IntRange? {
        val top = maxOf(luma.top, minOf(left.top, right.top))
        val bottom = minOf(luma.bottom, maxOf(left.bottom, right.bottom))
        val from = maxOf(luma.left, (left.left + left.right) / 2)
        val to = minOf(luma.right, (right.left + right.right) / 2)
        if (top >= bottom || from >= to) return null
        val between = (left.right until right.left).filter { it in luma.left until luma.right }
            .flatMap { x -> (top until bottom).map { y -> luma.at(x, y) } }
        val ground = if (between.isEmpty()) 255.0 else median(between)
        val inked = (from until to).map { x ->
            (top until bottom).any { y -> abs(luma.at(x, y) - ground) > INK_LEVELS }
        }
        var best: IntRange? = null
        var start = 0
        for (x in 0..inked.size) {
            if (x < inked.size && !inked[x]) continue
            // Not what runs out at either word's middle
            if (start > 0 && x < inked.size && x > start && x - start > (best?.let { it.last + 1 - it.first } ?: 0)) {
                best = from + start until from + x
            }
            start = x + 1
        }
        return best
    }

    /** The words up to [word] when the part starts where the line does, else those after it. */
    private fun FoundLine.part(word: Int, left: Int, right: Int, columns: IntRange): FoundLine {
        val part = if (left == box.left) words.take(word + 1) else words.drop(word + 1)
        val from = (left - box.left).toFloat() / box.width.coerceAtLeast(1)
        val to = (right - box.left).toFloat() / box.width.coerceAtLeast(1)
        return FoundLine(
            box = TextBox(left, box.top, right, box.bottom),
            corners = corners?.let { at ->
                fun along(a: Int, b: Int, share: Float) =
                    listOf(at[a] + (at[b] - at[a]) * share, at[a + 1] + (at[b + 1] - at[a + 1]) * share)
                along(0, 2, from) + along(0, 2, to) + along(6, 4, to) + along(6, 4, from)
            },
            mlKit = part.joinToString(" ") { it.text },
            words = part,
            cutFrom = cutFrom ?: this,
            columns = columns,
        )
    }

    /** A line is searched again after a pass that cut another. */
    private const val MAX_PASSES = 4

    /** Taller than this against its width, it is set on its side. */
    private const val MAX_UPRIGHT = 1.8

    /** Of a line's width. */
    private const val AS_WIDE = 0.7

    // A line across two rows, in its heights: how far apart the rows are, how near its end is to its row, how long
    // it is; and how much a level one may rise
    private const val BETWEEN_ROWS = 0.6
    private const val IN_ROW = 0.35
    private const val MIN_CROSSING = 2.5
    private const val LEVEL = 0.1

    // In line heights
    private const val MIN_GAP = 0.7
    private const val MIN_STRIP = 0.8
    private const val HALVES_GAP = 1.5
    private const val HALVES_STEP = 0.33
    private const val CLEAR_GAP = 1.8

    /** So many gaps tell what is usual in a line, and one between two texts is that much wider. */
    private const val ENOUGH_GAPS = 4
    private const val WIDER = 1.5

    /** Two lines on one row: between them, and at most off the axis of their own texts. */
    private const val MIN_APART = 0.35

    /** Where the axes alone have to tell: how near a text is to its own, and how far from any other's. */
    const val SURE_AXIS = 0.25
    const val OFF_AXIS = 0.8

    /** Grey levels from the ground. */
    const val INK_LEVELS = 60
}
