package mihon.feature.translate

import java.text.BreakIterator
import kotlin.math.ceil

/**
 * The pure sizing rules of a translation box (`TranslationOverlayView.drawBlock`):
 * the pieces a wrapped line keeps whole, and whether the widest fits a line.
 * Android-free; covered by `OverlayTextFitTest`.
 *
 * A piece wider than its line makes `StaticLayout` cut it at any letter:
 * "назива / ється", "елегантн / о". The box never grows past the text's
 * bounds (the owner's rule, `decisions.md`), so the text shrinks until its
 * widest piece fits instead.
 */
object OverlayTextFit {

    /**
     * The pieces of [text] between the places a line may break, without the
     * spaces that end them: words, a hyphenated word's halves ("темно-",
     * "синій"), and single ideographs in Japanese or Chinese.
     *
     * The breaks come from the platform's line-break rules, the ones
     * `StaticLayout` wraps by, so a script written without spaces (Thai,
     * Japanese) is not taken for one long word, which would shrink its text to
     * the floor.
     */
    fun unbreakablePieces(text: String): List<String> {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        val pieces = mutableListOf<String>()
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            text.substring(start, end).trimEnd().takeIf { it.isNotEmpty() }?.let(pieces::add)
            start = end
            end = breaks.next()
        }
        return pieces
    }

    /**
     * Whether a piece [widestPiece] wide fits a line [lineWidth] whole pixels
     * wide. One pixel of slack keeps the line's rounding from cutting the
     * piece after all.
     */
    fun fitsLine(widestPiece: Float, lineWidth: Int): Boolean = ceil(widestPiece) + 1 <= lineWidth

    /**
     * The offsets in [text] where a wrapped line may end: after each piece and
     * the spaces that follow it ([unbreakablePieces]), the text's end
     * included. A line of a layout that ends anywhere else cut a word.
     */
    fun lineBreaks(text: String): Set<Int> {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        val offsets = mutableSetOf<Int>()
        var offset = breaks.next()
        while (offset != BreakIterator.DONE) {
            offsets += offset
            offset = breaks.next()
        }
        return offsets
    }

    /**
     * The widest stretch inside [polygon] (x, y pairs, in order round it) that
     * every row from [top] to [bottom] crosses whole, as `left..right`; null
     * when no stretch does. A bubble's text line goes there: in an oval the
     * middle rows are wider than the top ones, which a single rectangle wastes.
     *
     * Between two of the polygon's corners each edge is straight, so the rows
     * at [top], at [bottom] and at every corner between them decide it.
     */
    fun bandSpan(polygon: FloatArray, top: Float, bottom: Float): ClosedFloatingPointRange<Float>? {
        if (polygon.size < 6 || bottom < top) return null
        val rows = buildList {
            add(top)
            add(bottom)
            for (i in 1 until polygon.size step 2) if (polygon[i] > top && polygon[i] < bottom) add(polygon[i])
        }
        var spans: List<ClosedFloatingPointRange<Float>>? = null
        for (y in rows) {
            val inside = insideAt(polygon, y)
            spans = spans?.let { intersect(it, inside) } ?: inside
            if (spans.isEmpty()) return null
        }
        return spans?.maxByOrNull { it.endInclusive - it.start }
    }

    /**
     * The widest stretch of [row] that none of [obstacles] (polygons, as in
     * [bandSpan]) reaches into between [top] and [bottom]; null when they cover
     * it all. A box outside bubbles may overlap the bubble beside it: its text
     * keeps to the rows and columns the bubble leaves.
     */
    fun freeSpan(
        row: ClosedFloatingPointRange<Float>,
        obstacles: List<FloatArray>,
        top: Float,
        bottom: Float,
    ): ClosedFloatingPointRange<Float>? {
        var free = listOf(row)
        for (obstacle in obstacles) {
            val taken = reachWithin(obstacle, top, bottom) ?: continue
            free =
                free.flatMap {
                    listOf(
                        it.start..minOf(it.endInclusive, taken.start),
                        maxOf(it.start, taken.endInclusive)..it.endInclusive,
                    )
                }
                    .filter { it.endInclusive > it.start }
        }
        return free.maxByOrNull { it.endInclusive - it.start }
    }

    /** How far left and right [polygon] reaches between rows [top] and [bottom]; null when it is not there. */
    private fun reachWithin(polygon: FloatArray, top: Float, bottom: Float): ClosedFloatingPointRange<Float>? {
        val xs = (insideAt(polygon, top) + insideAt(polygon, bottom)).flatMap { listOf(it.start, it.endInclusive) } +
            polygon.indices.filter { it % 2 == 1 && polygon[it] in top..bottom }.map { polygon[it - 1] }
        return if (xs.isEmpty()) null else xs.min()..xs.max()
    }

    /**
     * The part of [span] a line [textWidth] wide centres in to stand as near
     * [axis] as it can. The rows of a slanted bubble have their middles one
     * beside the other; centred each on its own, the lines drift like steps.
     * The result still holds the line, so it moves without breaking anew.
     */
    fun alignedSpan(
        span: ClosedFloatingPointRange<Float>,
        textWidth: Float,
        axis: Float,
    ): ClosedFloatingPointRange<Float> {
        val first = span.start + textWidth / 2
        val last = span.endInclusive - textWidth / 2
        if (first >= last) return span
        val centre = axis.coerceIn(first, last)
        val reach = minOf(centre - span.start, span.endInclusive - centre)
        return (centre - reach)..(centre + reach)
    }

    /** The stretches of row [y] inside [polygon], by the even-odd rule. */
    internal fun insideAt(polygon: FloatArray, y: Float): List<ClosedFloatingPointRange<Float>> {
        val crossings = mutableListOf<Float>()
        val corners = polygon.size / 2
        for (i in 0 until corners) {
            val x1 = polygon[2 * i]
            val y1 = polygon[2 * i + 1]
            val x2 = polygon[(2 * i + 2) % polygon.size]
            val y2 = polygon[(2 * i + 3) % polygon.size]
            // Half-open, so a corner exactly on the row counts once
            if ((y1 <= y && y < y2) || (y2 <= y && y < y1)) crossings += x1 + (y - y1) * (x2 - x1) / (y2 - y1)
        }
        crossings.sort()
        return (0 until crossings.size / 2).map { crossings[2 * it]..crossings[2 * it + 1] }
    }

    private fun intersect(
        a: List<ClosedFloatingPointRange<Float>>,
        b: List<ClosedFloatingPointRange<Float>>,
    ): List<ClosedFloatingPointRange<Float>> = a.flatMap { x ->
        b.mapNotNull { y ->
            val start = maxOf(x.start, y.start)
            val end = minOf(x.endInclusive, y.endInclusive)
            (start..end).takeIf { end > start }
        }
    }
}
