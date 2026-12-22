package mihon.feature.translate

import kotlin.math.abs

/** A word of a line, as ML Kit boxed it. */
class FoundWord(val text: String, val box: TextBox)

/**
 * Cuts a line ML Kit ran across two columns of text, "THING | HAIR?", before it
 * is read. The gap must be free of ink for most of a line's height across, and
 * the lines above and below must agree: none crosses it, and one stands on one
 * side of it only or has a gap there too. A gap of nearly two lines needs no
 * witness. On 202 pages this cuts three lines, all rightly. Pure; covered by
 * `LineCutsTest`.
 */
internal object LineCuts {

    fun cut(lines: List<FoundLine>, grey: () -> Luma): List<FoundLine> = lines.flatMap { line ->
        val gap = gapIn(line, lines, grey) ?: return@flatMap listOf(line)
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

    /** Grey levels from the ground. */
    private const val INK_LEVELS = 60
}
