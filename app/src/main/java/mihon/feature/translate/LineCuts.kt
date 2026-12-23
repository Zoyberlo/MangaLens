package mihon.feature.translate

import kotlin.math.abs

/** A word of a line, as ML Kit boxed it. */
class FoundWord(val text: String, val box: TextBox)

/**
 * Cuts a line ML Kit ran across two columns of text, "THING | HAIR?", before it
 * is read. The gap must be free of ink for most of a line's height across, and
 * the lines above and below must agree: none crosses it, and one stands on one
 * side of it only or has a gap there too. A gap of nearly two lines needs no
 * witness. On 202 pages this cuts three lines, all rightly.
 *
 * Texts closer than that, down to a pixel, show by their axes: each part is
 * centred over or under a line of its own, and none on the whole ([ownAxes]).
 * Pure; covered by `LineCutsTest`.
 */
internal object LineCuts {

    fun cut(lines: List<FoundLine>, grey: () -> Luma): List<FoundLine> = lines.flatMap { line ->
        val gap = gapIn(line, lines, grey) ?: return@flatMap ownAxes(line, lines, grey) ?: listOf(line)
        listOf(line.part(gap.word, line.box.left, gap.from), line.part(gap.word, gap.to, line.box.right))
    }

    /** Between [word] and the next one, from [from] to [to] across the page. */
    private class Gap(val word: Int, val from: Int, val to: Int)

    private fun gapIn(line: FoundLine, lines: List<FoundLine>, grey: () -> Luma): Gap? {
        val words = line.words
        if (words.size < 2 || line.box.height > 1.8 * line.box.width) return null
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
            val strip = emptyStrip(grey(), left, right) ?: continue
            val measured = (strip.last + 1 - strip.first) / size
            if (measured >= CLEAR_GAP || (measured >= MIN_STRIP && seconded)) {
                return Gap(index, strip.first, strip.last + 1)
            }
        }
        return null
    }

    /** Columns [from] until [to] without ink; at a line's ends of no width. */
    private class Seam(val from: Int, val to: Int)

    /**
     * [line] in parts, each on the axis of a line next to it; null when it is one
     * text. In as few parts as there can be, and of those the best centred.
     */
    private fun ownAxes(line: FoundLine, lines: List<FoundLine>, grey: () -> Luma): List<FoundLine>? {
        val words = line.words
        val box = line.box
        if (words.size < 2 || box.height > 1.8 * box.width) return null
        val size = sizeOf(line)
        val near = lines.filter { it !== line && standsNextTo(it, line, size) }.map { it.box }
        fun offAxis(other: TextBox, from: Int, to: Int) = abs(other.left + other.right - from - to) / 2 / size
        val isWhole = near.any { offAxis(it, box.left, box.right) <= OWN_AXIS }
        if (near.size < 2) return null

        val luma = grey()
        val area = luma.clip(box) ?: return null
        val levels = (area.left until area.right).flatMap { x -> (area.top until area.bottom).map { luma.at(x, it) } }
        val ground = median(levels)
        fun isInk(x: Int, y: Int) = abs(luma.at(x, y) - ground) > INK_LEVELS
        val first = (words.first().box.left + words.first().box.right) / 2
        val last = (words.last().box.left + words.last().box.right) / 2
        val seams = mutableListOf(Seam(box.left, box.left))
        var start = -1
        for (x in maxOf(first, area.left)..minOf(last, area.right - 1)) {
            val isEmpty = (area.top until area.bottom).none { isInk(x, it) }
            if (isEmpty && start < 0) start = x
            if (!isEmpty && start >= 0) seams += Seam(start, x).also { start = -1 }
        }
        seams += Seam(box.right, box.right)

        /** How far the part between two seams is from the axis of a line next to it, or null. */
        fun costOf(a: Int, b: Int): Double? {
            val from = seams[a].to
            val to = seams[b].from
            if (to - from < size) return null
            return near.filter {
                (a == 0 || it.left >= from - size) && (b == seams.lastIndex || it.right <= to + size)
            }.minOfOrNull { offAxis(it, from, to) }?.takeIf { it <= OWN_AXIS }
        }

        // The fewest parts up to each seam, then the lowest cost; a wide seam is worth something
        class Way(val parts: Int, val cost: Double, val before: Int)
        val ways = arrayOfNulls<Way>(seams.size)
        ways[0] = Way(0, 0.0, -1)
        for (b in 1..seams.lastIndex) {
            for (a in 0 until b) {
                val way = ways[a] ?: continue
                if (a == 0 && b == seams.lastIndex) continue
                val cost = way.cost + (costOf(a, b) ?: continue) - (seams[b].to - seams[b].from) / size
                val best = ways[b]
                if (best == null || way.parts + 1 < best.parts || (way.parts + 1 == best.parts && cost < best.cost)) {
                    ways[b] = Way(way.parts + 1, cost, a)
                }
            }
        }
        // A middle one of three may well stand on the whole line's axis too
        val found = ways.last()?.takeIf { it.parts > 2 || !isWhole } ?: return null
        val cuts = generateSequence(seams.lastIndex) { ways[it]?.before?.takeIf { before -> before >= 0 } }
            .toList().reversed()
        check(cuts.size == found.parts + 1)
        val parts = cuts.zipWithNext { a, b ->
            val from = seams[a].to
            val to = seams[b].from
            val rows = (area.top until area.bottom).flatMap { y ->
                (maxOf(from, area.left) until minOf(to, area.right)).filter { isInk(it, y) }.map { y }
            }
            if (rows.isEmpty()) return null
            // Not the feet of the letters above, nor the heads of those below
            val top = rows[rows.size / 50]
            val bottom = rows[rows.lastIndex - rows.size / 50] + 1
            val own = words.filter { (it.box.left + it.box.right) / 2 in from until to }
            if (own.isEmpty()) return null
            FoundLine(
                box = TextBox(from, maxOf(top - 1, box.top), to, minOf(bottom + 1, box.bottom)),
                corners = null,
                mlKit = own.joinToString(" ") { it.text },
                words = own,
                cutFrom = line,
            )
        }
        // Words of one line are as far apart as this only by chance, or stand at one height
        val isApart = parts.zipWithNext().withIndex().all { (index, pair) ->
            val seam = seams[cuts[index + 1]]
            val (a, b) = pair.first.box to pair.second.box
            val step = abs(a.top + a.bottom - b.top - b.bottom) / 2.0
            seam.to - seam.from >= MIN_SEAM * size || step >= MIN_STEP * minOf(a.height, b.height)
        }
        return parts.takeIf { isApart }
    }

    /** Above or below [line], whatever part of it. The boxes of letters at two heights are far too tall. */
    private fun standsNextTo(other: FoundLine, line: FoundLine, size: Double): Boolean {
        if (sizeOf(other) / size !in 0.5..2.0) return false
        val apart = maxOf(other.box.top, line.box.top) - minOf(other.box.bottom, line.box.bottom)
        return apart <= 1.1 * size && -apart <= 0.6 * size &&
            minOf(other.box.right, line.box.right) > maxOf(other.box.left, line.box.left)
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
    private fun FoundLine.part(word: Int, left: Int, right: Int): FoundLine {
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
            cutFrom = this,
        )
    }

    // In line heights
    private const val MIN_GAP = 0.7
    private const val MIN_STRIP = 0.8
    private const val CLEAR_GAP = 1.8

    /** How far a part's middle may be from that of the line it belongs to. */
    private const val OWN_AXIS = 0.35
    private const val MIN_SEAM = 0.35

    /** Between the middles of two parts, in the lower one's height. */
    private const val MIN_STEP = 0.4

    /** Grey levels from the ground. */
    private const val INK_LEVELS = 60
}
