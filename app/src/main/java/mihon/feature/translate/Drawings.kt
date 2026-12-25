package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What is drawn inside a bubble's shape beside its text: a small head, a heart,
 * a button's frame, the strokes of a sound effect. Painting the shape over must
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
        if (candidates.none { it }) return null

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
        if (kept.none { it }) return null
        // A line written across a drawing is painted out with what is under it
        val mask = BooleanArray(grey.size) { index ->
            pieces.of[index].let { it >= 0 && kept[it] } && inside[index] && !written[index]
        }
        return PixelMask(box, mask).takeUnless { it.isEmpty }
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
