package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Whether a sound stands in a small bubble of its own, "TWANG" or "DING DONG", that
 * the bubble searches pass over: it is hardly larger than its letters, and they are
 * larger than any speech. Such a one is translated, unlike those on the drawing. Pure;
 * covered by `SoundFrameTest`, what it was tried on is in `decisions.md`.
 */
internal object SoundFrame {

    /**
     * Whether [shape], found round a sound, is a bubble. One with bays is what the art leaves free of lines, and so
     * is one the second search had to look for, unless the sound [isSaid].
     */
    fun isBubble(shape: BubbleShape, isSaid: Boolean): Boolean {
        if (shape.second && !isSaid) return false
        val box = shape.box
        val (width, height) = box.width + 1 to box.height + 1
        val inside = Masks.ofPolygon(shape.outline, box.left, box.top, width, height)
        return inside.count { it } >= MIN_BUBBLE * Masks.hullArea(inside, width, height)
    }

    /** Whether the light ground under [text] ends all round it in one bulging shape, on the page [page]. */
    fun isRound(text: TextBox, page: Luma): Boolean {
        val box = page.clip(text) ?: return false
        val ground = groundOf(box, page)
        if (ground < LIGHT) return false

        val room = max(box.width, box.height) / 2 + 2 * min(box.width, box.height)
        val around = page.clip(TextBox(box.left - room, box.top - room, box.right + room, box.bottom + room))
            ?: return false
        val (width, height) = around.width to around.height
        val isGround = BooleanArray(width * height) {
            abs(page.at(around.left + it % width, around.top + it / width) - ground) <= TOLERANCE
        }
        val pieces = Masks.pieces(isGround, width, height)
        val under = IntArray(pieces.boxes.size)
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                val piece = pieces.of[(y - around.top) * width + x - around.left]
                if (piece >= 0) under[piece]++
            }
        }
        val own = under.indices.maxByOrNull { under[it] } ?: return false
        val isOpen = with(pieces.boxes[own]) { left == 0 || top == 0 || right == width || bottom == height }
        if (isOpen) return false

        val shape = Masks.filled(BooleanArray(isGround.size) { pieces.of[it] == own }, width, height)
        val area = shape.count { it }.toDouble()
        return area / (box.width * box.height) in MIN_AREA..MAX_AREA &&
            area >= MIN_BULGE * Masks.hullArea(shape, width, height)
    }

    /** The grey level most of the edge of [box] has: letters seldom reach it. */
    private fun groundOf(box: TextBox, page: Luma): Int {
        val edge = mutableListOf<Int>()
        for (x in box.left until box.right) {
            edge += page.at(x, box.top)
            edge += page.at(x, box.bottom - 1)
        }
        for (y in box.top until box.bottom) {
            edge += page.at(box.left, y)
            edge += page.at(box.right - 1, y)
        }
        return edge.sorted()[edge.size / 2]
    }

    /** A drawn sound on a grey ground may have an even patch round it as well. */
    private const val LIGHT = 235
    private const val TOLERANCE = 40

    // Its area against the text's box: a white rim round the letters has less, a panel's ground more
    private const val MIN_AREA = 0.5
    private const val MAX_AREA = 2.6

    /** The share of its hull it fills: what art leaves white has bays. */
    private const val MIN_BULGE = 0.8

    /** The same of a bubble the flood fill found: the most ragged ones, round screams, fill 0.82. */
    private const val MIN_BUBBLE = 0.815
}
