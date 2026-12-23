package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cuts [line] where it runs across texts a word's gap apart or less: each of its
 * parts stands on the axis of a line of [lines] next to it, and none of these on
 * the axis of the whole. In as few parts as there can be, and of those the best
 * centred. [size]: how tall its words are.
 *
 * A step of [LineCuts]; covered by `LineCutsTest`.
 */
internal class AxisCut(
    private val line: FoundLine,
    lines: List<FoundLine>,
    private val size: Double,
    private val grey: () -> Luma,
) {
    private val box = line.box

    /** The rows above and below. */
    private val near: List<TextBox>

    /** What can tell that the line is one text. */
    private val single: List<TextBox>

    init {
        fun nextTo(other: FoundLine) = lines.filter { it !== line && LineCuts.standsNextTo(it, other, size) }

        // The two halves of a row ML Kit cut stand for the row: one alone may look like another text's
        fun rowOf(line: FoundLine) = LineCuts.otherHalf(line, lines, size)?.box?.union(line.box) ?: line.box
        val next = nextTo(line)
        // One may run across the same two texts, "I TOLD YOU | ORDERED A" over "NOT TO ORDER | BENTO!?": it has the
        // line's own middle either way, but its neighbours may be the ones that stand on one side
        val across = next.filter { LineCuts.mayRunAcross(it, line) && LineCuts.otherHalf(it, lines, size) == null }
        near = (next + across.flatMap(::nextTo)).distinct().map(::rowOf).distinct()
        single = (next - across.toSet()).map(::rowOf)
    }

    /** Columns [from] until [to] between two parts; of no width at the line's ends, and where ink hides them. */
    private class Seam(val from: Int, val to: Int) {
        val middle = (from + to) / 2
    }

    /** The parts, or null when it is one text. */
    fun parts(): List<FoundLine>? {
        if (near.size < 2) return null
        val ink = Ink(grey(), box) ?: return null
        val seams = listOf(Seam(box.left, box.left)) + seamsIn(ink) + Seam(box.right, box.right)
        val cuts = bestCuts(seams) ?: return null
        val texts = cuts.zipWithNext().filterNot { (a, b) -> isDrawn(seams, a, b) }
        val parts = texts.map { (a, b) -> partOf(seams, a, b, ink) ?: return null }
        return parts.takeIf { it.size > 1 && areTextsApart(it) }
    }

    /** What of [box] is ink, whatever its colour: far from the middle level. */
    private class Ink private constructor(private val luma: Luma, val area: TextBox) {
        private val ground = run {
            val counts = IntArray(256)
            for (y in area.top until area.bottom) for (x in area.left until area.right) counts[luma.at(x, y)]++
            var seen = 0
            counts.indexOfFirst { count ->
                seen += count
                seen * 2 > area.width * area.height
            }
        }

        fun at(x: Int, y: Int) = abs(luma.at(x, y) - ground) > LineCuts.INK_LEVELS

        /** How many pixels of the column [x]. */
        fun inColumn(x: Int): Int {
            if (x !in area.left until area.right) return 0
            return (area.top until area.bottom).count { at(x, it) }
        }

        companion object {
            operator fun invoke(luma: Luma, box: TextBox): Ink? = luma.clip(box)?.let { Ink(luma, it) }
        }
    }

    /** Where it may be cut, left to right; not within half a letter of its ends. */
    private fun seamsIn(ink: Ink): List<Seam> {
        val first = max(box.left + (size / 2).toInt(), ink.area.left)
        val last = min(box.right - (size / 2).toInt(), ink.area.right - 1)
        val seams = mutableListOf<Seam>()
        var start = -1
        for (x in first..last) {
            val isEmpty = ink.inColumn(x) == 0
            if (isEmpty && start < 0) start = x
            if (!isEmpty && start >= 0) {
                seams += Seam(start, x)
                start = -1
            }
        }
        // On a drawing no column is free of ink, but the words are apart
        line.words.zipWithNext { a, b ->
            val from = a.box.right
            val to = b.box.left
            if (to - from >= MIN_WORD_GAP * size && seams.none { it.from < to && it.to > from }) seams += Seam(from, to)
        }
        // Where a part on one axis would end and one on another begin, wherever the ink is
        for (left in near) {
            for (right in near) {
                if (left.right > right.left + 0.5 * size) continue
                val end = left.left + left.right - box.left
                val begin = right.left + right.right - box.right
                val from = (min(end, begin) - 0.2 * size).toInt()
                val to = (max(end, begin) + 0.2 * size).toInt()
                if (abs(end - begin) > MAX_MISMATCH * size || from < first || to > last) continue
                if (seams.any { it.from <= to && it.to >= from && it.to > it.from }) continue
                seams += closestSeam((end + begin) / 2, from..to, ink).let { Seam(it, it) }
            }
        }
        return seams.sortedBy { it.from }
    }

    /**
     * Of [columns] the one to cut at when none is free of ink: close to [expected],
     * and with little ink on both sides of it too, for between two words there is
     * more room than between two letters.
     */
    private fun closestSeam(expected: Int, columns: IntRange, ink: Ink): Int {
        val around = max(1, (0.15 * size).toInt())
        val about = columns.minBy { x ->
            val inked = (x - around..x + around).sumOf(ink::inColumn) / ((2 * around + 1) * size)
            inked + SEAM_DISTANCE_COST * abs(x - expected) / size
        }
        val near = max(1, (0.05 * size).toInt())
        return (about - near..about + near).minBy(ink::inColumn)
    }

    /** How far, in letters, the middle of [from] until [to] is from that of a line next to it. */
    private fun offAxis(other: TextBox, from: Int, to: Int) = abs(other.left + other.right - from - to) / 2 / size

    /** Whether between two of the [seams] there is no text but one narrow drawn thing, as a panel's edge. */
    private fun isDrawn(seams: List<Seam>, a: Int, b: Int) =
        a > 0 && b < seams.lastIndex && seams[b].from - seams[a].to < DRAWN_PART * size

    /** What a part between two of the [seams] costs: how far it is off its own line's axis; null when it has none. */
    private fun costOf(seams: List<Seam>, a: Int, b: Int): Double? {
        if (isDrawn(seams, a, b)) return DRAWN_COST
        val from = seams[a].to
        val to = seams[b].from
        if (to - from < size) return null
        return near.filter {
            (a == 0 || it.left >= from - size) && (b == seams.lastIndex || it.right <= to + size)
        }.minOfOrNull { offAxis(it, from, to) }?.takeIf { it <= OWN_AXIS }
    }

    /** The [seams] to cut at, by index, both ends included; null when there are none. */
    private fun bestCuts(seams: List<Seam>): List<Int>? {
        // The fewest texts up to each seam, then the lowest cost; a wide seam is worth something
        class Way(val seam: Int, val texts: Int, val cost: Double, val before: Way?)

        fun best(a: Way?, b: Way?) = listOfNotNull(a, b).minWithOrNull(compareBy({ it.texts }, { it.cost }))

        // Without a drawn thing on the way, and with one: there is no second
        val clean = arrayOfNulls<Way>(seams.size)
        val withDrawn = arrayOfNulls<Way>(seams.size)
        clean[0] = Way(0, 0, 0.0, null)
        for (b in 1..seams.lastIndex) {
            for (a in 0 until b) {
                if (a == 0 && b == seams.lastIndex) continue
                val cost = (costOf(seams, a, b) ?: continue) - (seams[b].to - seams[b].from) / size
                val isDrawn = isDrawn(seams, a, b)
                fun Way.further() = Way(b, texts + if (isDrawn) 0 else 1, this.cost + cost, this)
                if (isDrawn) {
                    withDrawn[b] = best(withDrawn[b], clean[a]?.further())
                } else {
                    clean[b] = best(clean[b], clean[a]?.further())
                    withDrawn[b] = best(withDrawn[b], withDrawn[a]?.further())
                }
            }
        }
        val found = best(clean.last(), withDrawn.last()) ?: return null
        // A middle one of three may well stand on the whole line's axis too
        if (found.texts <= 2 && single.any { offAxis(it, box.left, box.right) <= OWN_AXIS }) return null
        return generateSequence(found) { it.before }.map { it.seam }.toList().reversed()
    }

    /** The text between two of the [seams], as high as its ink; null where there is none. */
    private fun partOf(seams: List<Seam>, a: Int, b: Int, ink: Ink): FoundLine? {
        val from = seams[a].to
        val to = seams[b].from
        val rows = (ink.area.top until ink.area.bottom).flatMap { y ->
            (max(from, ink.area.left) until min(to, ink.area.right)).filter { ink.at(it, y) }.map { y }
        }
        val words = line.words.mapNotNull { it.within(from, to) }
        if (rows.isEmpty() || words.isEmpty()) return null
        val first = if (a == 0) line.columns.first else seams[a].middle
        val last = if (b == seams.lastIndex) line.columns.last else seams[b].middle
        // Not the feet of the letters above, nor the heads of those below
        val top = rows[rows.size / 50]
        val bottom = rows[rows.lastIndex - rows.size / 50] + 1
        return FoundLine(
            box = TextBox(from, max(top - 1, box.top), to, min(bottom + 1, box.bottom)),
            corners = null,
            mlKit = words.joinToString(" ") { it.text },
            words = words,
            cutFrom = line.cutFrom ?: line,
            columns = first..last,
        )
    }

    /** Its piece from column [from] until [to]: ML Kit may have run two texts' words into one. */
    private fun FoundWord.within(from: Int, to: Int): FoundWord? {
        val left = max(box.left, from)
        val right = min(box.right, to)
        if (right - left < MIN_WORD_PIECE * box.width) return null
        fun letterAt(x: Int) = ((x - box.left).toDouble() / box.width * text.length).roundToInt()
        val piece = text.substring(letterAt(left), letterAt(right))
        return if (piece.isEmpty()) null else FoundWord(piece, TextBox(left, box.top, right, box.bottom))
    }

    /**
     * Whether these [parts] are no words of one line: further apart than words are,
     * or at two heights. As close as words they may be where the axes leave no
     * doubt, neither of the whole nor of the parts.
     */
    private fun areTextsApart(parts: List<FoundLine>): Boolean {
        val isApart = parts.zipWithNext().all { (left, right) ->
            val (a, b) = left.box to right.box
            val step = abs(a.top + a.bottom - b.top - b.bottom) / 2.0
            b.left - a.right >= MIN_SEAM * size || step >= MIN_STEP * min(a.height, b.height)
        }
        return isApart || (
            single.none { offAxis(it, box.left, box.right) < LineCuts.OFF_AXIS } &&
                parts.all { part -> near.any { offAxis(it, part.box.left, part.box.right) <= LineCuts.SURE_AXIS } }
            )
    }

    // In the line's letters, unless said otherwise
    private companion object {
        /** How far a part's middle may be from that of the line it belongs to. */
        const val OWN_AXIS = 0.35
        const val MIN_SEAM = 0.35
        const val MIN_WORD_GAP = 0.5

        /** Between where the left part would end and the right one begin. */
        const val MAX_MISMATCH = 0.8

        /** For a seam a letter away from where it should be, against ink in every pixel round it. */
        const val SEAM_DISTANCE_COST = 1.5

        const val DRAWN_PART = 0.8
        const val DRAWN_COST = 0.2

        /** Between the middles of two parts, in the lower one's height. */
        const val MIN_STEP = 0.4

        /** Of a word's width. */
        const val MIN_WORD_PIECE = 0.15
    }
}
