package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What is drawn inside a bubble's shape beside its text: a small head, a heart,
 * a button's frame, the strokes of a sound effect, the row of dots somebody is silent in. Painting the shape over must
 * leave it, and tell it from the letters. Pure; covered by `DrawingsTest` and
 * `BlockGroundsPagesTest`, which has the numbers the rules were measured with.
 */
internal object Drawings {

    /**
     * The drawings in the shape [outline] of [luma]'s page, null when there are
     * none. [lines]: all of the page's; [blocks]: the bounds of the texts in the
     * shape, their capitals [lettering] pixels tall.
     */
    fun of(
        luma: Luma,
        outline: List<Int>,
        lines: List<TextBox>,
        blocks: List<TextBox>,
        lettering: Int,
    ): PixelMask? {
        val whole = BubbleShape(outline, NOWHERE).box
        // The outline's own pixels are inside
        val box = luma.clip(TextBox(whole.left, whole.top, whole.right + 1, whole.bottom + 1)) ?: return null
        val width = box.width
        val height = box.height
        val inside = Masks.ofPolygon(outline, box.left, box.top, width, height)
        val grey = IntArray(width * height) { luma.at(box.left + it % width, box.top + it / width) }
        val levels = IntArray(256)
        for (index in grey.indices) if (inside[index]) levels[grey[index]]++
        val ground = medianOf(levels) ?: return null

        val ink = BooleanArray(grey.size) { inside[it] && abs(grey[it] - ground) > INK_LEVELS }
        val pieces = Masks.pieces(Masks.grown(ink, width, height, by = 1), width, height)
        val candidates = pieces.boxes.map { max(it.width, it.height) >= MIN_LENGTH * lettering }
        val silences = rowsOfDots(pieces.boxes, lettering)
        if (candidates.none { it } && silences.isEmpty()) return null

        // Where a line's letters are, missed ones at its ends too, and where a block's could be
        val ofLines = BooleanArray(grey.size)
        val written = BooleanArray(grey.size)
        val ofBlocks = BooleanArray(grey.size)
        fun BooleanArray.mark(area: TextBox, sideways: Double, upAndDown: Double) {
            for (y in max((area.top - upAndDown).toInt() - box.top, 0) until
                min((area.bottom + upAndDown).toInt() - box.top, height)) {
                for (x in max((area.left - sideways).toInt() - box.left, 0) until
                    min((area.right + sideways).toInt() - box.left, width)) {
                    this[y * width + x] = true
                }
            }
        }
        for (line in lines) {
            val size = min(line.width, line.height)
            ofLines.mark(line, BESIDE_LINE * size, ABOVE_LINE * size)
            written.mark(line, WRITTEN_BESIDE * size, WRITTEN_ABOVE * size)
        }
        for (block in blocks) ofBlocks.mark(block, ROUND_BLOCK * lettering, ROUND_BLOCK * lettering)

        val count = IntArray(pieces.boxes.size)
        val strong = IntArray(count.size)
        val byLines = IntArray(count.size)
        val byBlocks = IntArray(count.size)
        for (index in grey.indices) {
            if (!ink[index]) continue
            val piece = pieces.of[index]
            count[piece]++
            if (abs(grey[index] - ground) > STRONG_LEVELS) strong[piece]++
            if (ofLines[index]) byLines[piece]++
            if (ofBlocks[index]) byBlocks[piece]++
        }
        val area = lettering.toDouble() * lettering
        val kept = BooleanArray(count.size) { piece ->
            val length = pieces.boxes[piece].let { max(it.width, it.height) }
            val isLetters = byLines[piece] >= LETTERS_BY_LINES * count[piece] ||
                (byBlocks[piece] >= LETTERS_BY_BLOCKS * count[piece] && length <= MAX_LETTER * lettering)
            candidates[piece] && count[piece] >= MIN_INK * area && strong[piece] >= MIN_STRONG_INK * area && !isLetters
        }

        // Right over a line they are still a row of their own; at its height they are the line's
        fun isOfLine(dot: Int) = with(pieces.boxes[dot]) {
            val x = (left + right) / 2 + box.left
            val y = (top + bottom) / 2 + box.top
            lines.any { y in it.top until it.bottom && x in it.left - it.height until it.right + it.height }
        }
        val silent = silences.filter { row -> row.all { strong[it] > 0 && !isOfLine(it) } }.flatten().toSet()
        silent.forEach { kept[it] = true }
        if (kept.none { it }) return null
        // A line written across a drawing is painted out with what is under it
        val mask = BooleanArray(grey.size) { index ->
            pieces.of[index].let { it >= 0 && kept[it] } && inside[index] && !written[index]
        }
        if (silent.isNotEmpty()) {
            // Dots are small for their soft edges
            val dots = BooleanArray(grey.size) { pieces.of[it] in silent }
            Masks.grown(dots, width, height, by = DOT_EDGE).forEachIndexed { index, isDot ->
                if (isDot && inside[index]) mask[index] = true
            }
        }
        return PixelMask(box, mask).takeUnless { it.isEmpty }
    }

    /**
     * Of [pieces] those that are dots in a row, four and more alike, one as far from the next as the others; some may
     * have run together. Three are the end of a sentence.
     */
    private fun rowsOfDots(pieces: List<TextBox>, lettering: Int): List<List<Int>> {
        val most = LARGEST_DOT * lettering + 2
        val small = pieces.indices.filter { index -> pieces[index].run { min(width, height) } <= most }
        // More are a screen's by themselves
        if (small.size > MOST_DOTS) return emptyList()
        val reach = (DOTS_APART * lettering).toInt()
        val rows = mutableListOf<List<Int>>()
        for (isAcross in listOf(true, false)) {
            fun from(dot: Int) = pieces[dot].run { if (isAcross) left else top }
            fun to(dot: Int) = pieces[dot].run { if (isAcross) right else bottom }
            fun size(dot: Int) = pieces[dot].run { if (isAcross) height else width }
            fun middle(dot: Int) = pieces[dot].run { if (isAcross) top + bottom else left + right } / 2f
            val dots = small.filter { size(it) <= most && to(it) - from(it) in size(it) / 2..RUN_TOGETHER * size(it) }
            val left = dots.sortedBy(::from).toMutableList()
            while (left.isNotEmpty()) {
                val row = mutableListOf(left.removeAt(0))
                while (true) {
                    val last = row.last()
                    val before = row.getOrNull(row.size - 2)?.let { from(last) - to(it) }
                    val next = left.firstOrNull { dot ->
                        val apart = from(dot) - to(last)
                        apart in 0..reach && abs(middle(dot) - middle(last)) <= most / 3 &&
                            (before == null || abs(apart - before) <= max(2, before / 3))
                    } ?: break
                    row += next
                    left -= next
                }
                val count = row.sumOf { ((to(it) - from(it)).toDouble() / size(it)).roundToInt() }
                if (count < LEAST_DOTS || row.size < 2) continue
                // Another row as close as the dots are to one another: a screen's
                val step = (to(row.last()) - from(row.first())) / count
                val centre = row[row.size / 2]
                val isAlone = dots.none {
                    it !in row && abs(middle(it) - middle(centre)) <= 2 * step &&
                        from(it) <= to(centre) + 2 * step && to(it) >= from(centre) - 2 * step
                }
                if (isAlone) rows += row
            }
        }
        return rows
    }

    /** The level half of what [counts] counts is under; null when that is nothing. */
    private fun medianOf(counts: IntArray): Int? {
        val total = counts.sum()
        var seen = 0
        return counts.indexOfFirst { count ->
            seen += count
            seen * 2 > total
        }.takeIf { it >= 0 }
    }

    private val NOWHERE = TextBox(0, 0, 0, 0)

    /** This far from the ground's grey level a pixel is ink, and this far no noise of a JPEG. */
    private const val INK_LEVELS = 30
    private const val STRONG_LEVELS = 60

    // A drawing's length, and its ink, in letter heights and their squares
    private const val MIN_LENGTH = 0.6
    private const val MIN_INK = 0.06
    private const val MIN_STRONG_INK = 0.03

    // A dot of a silence, in letter heights, how far the next is, and how many make a row
    private const val LARGEST_DOT = 0.35
    private const val DOTS_APART = 1.0
    private const val RUN_TOGETHER = 4
    private const val LEAST_DOTS = 4
    private const val DOT_EDGE = 2
    private const val MOST_DOTS = 400

    // Lettering: half of it by a line, or nearly all by a block when it is no longer than a letter
    private const val LETTERS_BY_LINES = 0.5
    private const val LETTERS_BY_BLOCKS = 0.8
    private const val MAX_LETTER = 1.4

    // By a line, in its sizes; by a block, in its letters'
    private const val BESIDE_LINE = 1.0
    private const val ABOVE_LINE = 0.35

    // Closer: what of a drawing goes with the letters written across it
    private const val WRITTEN_BESIDE = 0.25
    private const val WRITTEN_ABOVE = 0.2
    private const val ROUND_BLOCK = 0.3
}
