package mihon.feature.translate

import kotlin.math.max

/**
 * Shares a bubble's shape out between the utterances in it: bubbles drawn joined
 * are one shape, and each translation needs its own part. Every pixel goes to
 * the text nearest to it, and of what a text gets, the piece it stands in is
 * its part. The parts overlap a little: between two that only touched, letters
 * would show through. Pure; covered by `BubblePartsTest`.
 */
internal object BubbleParts {

    /** The part of [shape] for each of [texts], boxes in the same pixels; null for one that gets none. */
    fun split(shape: BubbleShape, texts: List<TextBox>): List<BubbleShape?> {
        if (texts.size < 2) return texts.map { shape }
        val box = shape.box
        val width = box.width + 1
        val height = box.height + 1
        val inside = Masks.ofPolygon(shape.outline, box.left, box.top, width, height)
        val nearest = IntArray(width * height) { index ->
            if (!inside[index]) return@IntArray -1
            val x = index % width + box.left
            val y = index / width + box.top
            var closest = 0
            var least = Long.MAX_VALUE
            for (text in texts.indices) {
                val distance = texts[text].squaredDistance(x, y)
                if (distance < least) {
                    closest = text
                    least = distance
                }
            }
            closest
        }
        return texts.mapIndexed { text, at ->
            val mine = BooleanArray(nearest.size) { nearest[it] == text }
            val held = pieceHolding(mine, width, height, at, box) ?: return@mapIndexed null
            val piece = Masks.grown(held, width, height, OVERLAP_PX).also { grown ->
                for (index in grown.indices) if (!inside[index]) grown[index] = false
            }
            val inner = Masks.largestRectangle(piece, width, height) ?: return@mapIndexed null
            val outline = Masks.simplify(Masks.trace(piece, width, height), width, OUTLINE_TOLERANCE)
                .flatMap { listOf(it % width + box.left, it / width + box.top) }
            if (outline.size < 6) return@mapIndexed null
            BubbleShape(
                outline,
                TextBox(inner.left + box.left, inner.top + box.top, inner.right + box.left, inner.bottom + box.top),
                shape.second,
                shape.drawings,
                shape.isSeeThrough,
            )
        }
    }

    /** The connected piece of [mask] most of [text] lies in; the largest when it lies in none. */
    private fun pieceHolding(mask: BooleanArray, width: Int, height: Int, text: TextBox, box: TextBox): BooleanArray? {
        val left = mask.copyOf()
        var best: BooleanArray? = null
        var most = -1
        while (true) {
            val piece = Masks.largestPiece(left, width, height) ?: return best
            var held = 0
            for (index in piece.indices) {
                if (!piece[index]) continue
                left[index] = false
                val x = index % width + box.left
                val y = index / width + box.top
                if (x >= text.left && x < text.right && y >= text.top && y < text.bottom) held++
            }
            if (held > most) {
                best = piece
                most = held
            }
            // Pieces come largest first: past the first few they are crumbs
            if (held * 2 > text.width * text.height || left.none { it }) return best
        }
    }

    private const val OUTLINE_TOLERANCE = 1.0

    /** Over the other part, the outlines being true to a pixel each. */
    private const val OVERLAP_PX = 2
}

/** The colour of a bubble's inside, so that it can be painted over in it. */
internal object BubbleGround {

    /**
     * The middle colour (ARGB, opaque) of [shape]'s inside away from the
     * [lines] in it, [colourAt] giving the page's pixels; null for white, or
     * when there is nothing to go by.
     */
    inline fun of(shape: BubbleShape, lines: List<TextBox>, colourAt: (x: Int, y: Int) -> Int): Int? {
        val box = shape.box
        val step = max(1, max(box.width, box.height) / SAMPLES)
        val width = box.width / step + 1
        val height = box.height / step + 1
        val outline = List(shape.outline.size) { index ->
            (shape.outline[index] - if (index % 2 == 0) box.left else box.top) / step
        }
        val inside = Masks.ofPolygon(outline, 0, 0, width, height)
        val levels = Array(3) { IntArray(256) }
        var count = 0
        for (index in inside.indices) {
            if (!inside[index]) continue
            val x = box.left + index % width * step
            val y = box.top + index / width * step
            if (x >= box.right || y >= box.bottom) continue
            if (lines.any { x >= it.left - 1 && x <= it.right && y >= it.top - 1 && y <= it.bottom }) continue
            val colour = colourAt(x, y)
            for (channel in 0..2) levels[channel][colour shr (16 - 8 * channel) and 0xFF]++
            count++
        }
        if (count < MIN_COUNT) return null
        val (r, g, b) = levels.map { counts ->
            var seen = 0
            counts.indexOfFirst { level ->
                seen += level
                seen * 2 > count
            }
        }
        if (minOf(r, g, b) >= WHITE) return null
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private const val SAMPLES = 64
    private const val MIN_COUNT = 12
    private const val WHITE = 250
}
