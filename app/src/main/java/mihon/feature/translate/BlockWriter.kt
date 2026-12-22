package mihon.feature.translate

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A text laid out for its block: [fitted] in [frame], null when it does not fit
 * at all. [onGround]: straight on the page, without the block's box.
 * [overDrawings]: in a bubble, across what is drawn there. [room] is the shorter
 * side of the place the text may take.
 */
class WrittenText(
    val frame: BlockFrame,
    val fitted: FittedText?,
    val room: Float,
    val onGround: Boolean = false,
    val overDrawings: Boolean = false,
) {
    /** Round the written lines in [frame]: left, top, right, bottom. Null when there are none. */
    val textBounds: FloatArray? by lazy {
        val lines = fitted?.lines?.takeIf { it.isNotEmpty() } ?: return@lazy null
        floatArrayOf(
            lines.minOf { it.centre - it.width / 2 },
            lines.first().top,
            lines.maxOf { it.centre + it.width / 2 },
            lines.last().top + fitted.lineHeight,
        )
    }

    /** What it covers of the page, x and y pairs: on plain ground no more than the text. */
    val border: FloatArray by lazy {
        val (left, top, right, bottom) = textBounds?.takeIf { onGround } ?: return@lazy frame.border
        listOf(left to top, right to top, right to bottom, left to bottom)
            .flatMap { (x, y) -> frame.toPage(x, y).toList() }.toFloatArray()
    }
}

/**
 * Lays a block's text out where its [PlannedBlock] lets it go: in a bubble
 * beside what is drawn in it, in a box, or without one on plain ground. [unit]
 * is a dp, the plan being [scale] times the page's pixels. Pure; covered by
 * `BlockWriterTest`.
 */
class BlockWriter(private val unit: Float, private val scale: Float, private val fitter: TextFitter) {

    /** [text] over lettering [lettering] page pixels tall. [plain]: the block's ground, when it may do without a box. */
    fun write(text: String, place: PlannedBlock, lettering: Int, plain: PlainGround? = null): WrittenText {
        val size = lettering * scale
        val room = min(place.frame.width, place.frame.height)
        if (place.inBubble) {
            val beside = place.areaBesideDrawings(DRAWING_DP * unit)
                ?: return WrittenText(place.frame, fitter.inBubble(text, place.area, size), room)
            val clear = fitter.inBubble(text, beside, size)
            val across = fitter.inBubble(text, place.area, size)
            // See-through bubbles: beside all that shows in one there is no room
            val isAcross = (clear?.size ?: 0f) < WORTH_CLEARING * (across?.size ?: 0f)
            return WrittenText(place.frame, if (isAcross) across else clear, room, overDrawings = isAcross)
        }
        val boxed = WrittenText(place.frame, fitter.inBox(text, place.area, size), room)
        val free = plain?.let { onGround(text, place.frame, it, size) } ?: return boxed
        return if ((free.fitted?.size ?: 0f) >= WORTH_NO_BOX * (boxed.fitted?.size ?: 0f)) free else boxed
    }

    /**
     * Which of [written], for the blocks of [places], stand on plain ground where
     * they would meet another block: these need their boxes after all. Blocks of
     * one selection keep apart by themselves, those of two know nothing of each
     * other.
     */
    fun needingBoxes(written: List<WrittenText>, places: List<PlannedBlock>): Set<Int> {
        val needing = mutableSetOf<Int>()
        for (index in written.indices.filter { written[it].onGround }) {
            val meets = written.indices.any { other ->
                val isBefore = other < index && other !in needing && written[other].onGround
                other != index && (
                    OverlayPlan.overlap(written[index].border, places[other].frame.border) ||
                        (isBefore && OverlayPlan.overlap(written[index].border, written[other].border))
                    )
            }
            if (meets) needing += index
        }
        return needing
    }

    /**
     * [text] on the ground round the block's [box], its lines centred under each
     * other: round the box's middle, or a little to a side where that gives much
     * more room.
     */
    private fun onGround(text: String, box: BlockFrame, plain: PlainGround, size: Float): WrittenText? {
        val frame = BlockFrame(
            box.centreX,
            box.centreY,
            box.width + 2 * PlainGrounds.ALONG.toFloat() * size,
            box.height + 2 * PlainGrounds.ACROSS.toFloat() * size,
            box.angle,
        )
        val width = ceil(frame.width).toInt() + 1
        val height = ceil(frame.height).toInt() + 1
        val taken = BooleanArray(width * height) { index ->
            val (x, y) = frame.toPage(index % width + 0.5f, index / width + 0.5f)
            !plain.free.at(floor(x / scale).toInt(), floor(y / scale).toInt())
        }
        val away = Masks.distances(taken, width, height, edgeCounts = true)
        val isFree = BooleanArray(taken.size) { away[it] > EDGE_DP * unit * Masks.PIXEL }

        var best: WrittenText? = null
        for (shift in SHIFTS) {
            val centre = frame.width / 2 + shift * size
            val middle = centre.toInt()
            if (middle !in 0 until width) continue
            val area = mirrored(isFree, width, height, middle)
            val fitted =
                fitter.onGround(text, FitArea(width, height, area, centre to frame.height / 2), size) ?: continue
            if (fitted.size <= (best?.fitted?.size ?: 0f) * WORTH_SHIFTING) continue
            best = WrittenText(frame, fitted, roomOf(area, width, height, middle), onGround = true)
        }
        return best
    }

    /** Of each row the stretch round the column [middle] that is free as far to its left as to its right. */
    private fun mirrored(free: BooleanArray, width: Int, height: Int, middle: Int): BooleanArray {
        val area = BooleanArray(free.size)
        val most = min(middle, width - 1 - middle)
        for (y in 0 until height) {
            val at = y * width + middle
            var reach = 0
            while (reach <= most && free[at - reach] && free[at + reach]) {
                area[at - reach] = true
                area[at + reach] = true
                reach++
            }
        }
        return area
    }

    /** The shorter side of what [area] holds round its [middle] column and row. */
    private fun roomOf(area: BooleanArray, width: Int, height: Int, middle: Int): Float {
        var top = height / 2
        var bottom = top
        while (top > 0 && area[(top - 1) * width + middle]) top--
        while (bottom < height && area[bottom * width + middle]) bottom++
        val widest = (top until bottom).maxOfOrNull { y ->
            var reach = 0
            while (middle + reach < width && area[y * width + middle + reach]) reach++
            2 * reach - 1
        } ?: 0
        return min(bottom - top, max(widest, 0)).toFloat()
    }

    private companion object {
        /** Between the text and what is drawn in its bubble, or the end of the free ground. */
        const val DRAWING_DP = 2f
        const val EDGE_DP = 2f

        // Of the size a text would have otherwise
        const val WORTH_CLEARING = 0.85f
        const val WORTH_NO_BOX = 0.85f

        /** The text's middle against the block's, in letter heights, and how much larger a shift must make it. */
        val SHIFTS = floatArrayOf(0f, -0.7f, 0.7f, -1.4f, 1.4f)
        const val WORTH_SHIFTING = 1.12f
    }
}
