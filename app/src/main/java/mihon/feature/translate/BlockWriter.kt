package mihon.feature.translate

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * A text laid out for its block: [fitted] in [frame], null when it does not fit
 * at all. [onGround]: straight on the page, without the block's box.
 * [overDrawings]: in a bubble, over what is drawn behind the original's letters.
 * [isHidden]: other blocks take all of its place, and it is written under them.
 */
class WrittenText(
    val frame: BlockFrame,
    val fitted: FittedText?,
    val onGround: Boolean = false,
    val overDrawings: Boolean = false,
    val isHidden: Boolean = false,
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
 * beside what is drawn in it, in a box, or without one on plain ground. The
 * picture comes before the size: over a drawing it goes only where the
 * original's letters were. [unit]
 * is a dp, the plan being [scale] times the page's pixels. Pure; covered by
 * `BlockWriterTest`.
 */
class BlockWriter(private val unit: Float, private val scale: Float, private val fitter: TextFitter) {

    /**
     * [text] over lettering [lettering] page pixels tall. [plain]: the block's ground, when it may do without a box.
     * [room]: the ground round one that has none either way.
     */
    fun write(
        text: String,
        place: PlannedBlock,
        lettering: Int,
        plain: PlainGround? = null,
        room: PixelMask? = null,
    ): WrittenText {
        val size = lettering * scale
        val written = if (place.inBubble) {
            besideArt(text, place, size, inBubble(text, place, size))
        } else {
            outside(text, place, size, plain?.free ?: room, if (plain == null) WORTH_LEAVING else WORTH_NO_BOX)
        }
        if (written.fitted != null) return written
        val whole = if (place.inBubble) {
            fitter.inBubble(text, place.wholeArea, size)
        } else {
            fitter.inBox(text, place.wholeArea, size)
        }
        return WrittenText(place.frame, whole, isHidden = true)
    }

    private fun inBubble(text: String, place: PlannedBlock, size: Float): WrittenText {
        val distance = DRAWING_DP * unit
        val beside = place.areaBesideDrawings(distance)
            ?: return WrittenText(place.frame, fitter.inBubble(text, place.area, size))
        val clear = fitter.inBubble(text, beside, size)
        // See-through bubbles: beside all that shows in one there is no room
        val onLetters = place.areaOnLetters(distance)?.let { fitter.inBubble(text, it, size) }
        val isOver = (clear?.size ?: 0f) < WORTH_CLEARING * (onLetters?.size ?: 0f)
        return WrittenText(place.frame, if (isOver) onLetters else clear, overDrawings = isOver)
    }

    /** What is [written] over art that shows in its bubble, a fist or a drop of sweat, goes beside it if it can. */
    private fun besideArt(text: String, place: PlannedBlock, size: Float, written: WrittenText): WrittenText {
        val bounds = written.textBounds ?: return written
        val area = place.areaBesideArt(DRAWING_DP * unit, bounds) ?: return written
        val beside = WrittenText(place.frame, fitter.inBubble(text, area, size))
        val isAsLarge = (beside.fitted?.size ?: 0f) >= WORTH_BESIDE_ART * (written.fitted?.size ?: 0f)
        // Further off it may be in another bubble
        val isThere = beside.textBounds?.let { place.isByLetters(it, BY_LETTERS * size) } == true
        return if (isAsLarge && isThere) beside else written
    }

    private fun outside(text: String, place: PlannedBlock, size: Float, room: PixelMask?, worth: Float): WrittenText {
        val boxed = WrittenText(place.frame, fitter.inBox(text, place.area, size))
        val free = room?.let { onGround(text, place.frame, it, size) } ?: return boxed
        return if ((free.fitted?.size ?: 0f) >= worth * (boxed.fitted?.size ?: 0f)) free else boxed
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
     * [text] on the [free] ground round the block's [box], its lines centred under each
     * other: round the box's middle, or a little to a side where that gives much
     * more room.
     */
    private fun onGround(text: String, box: BlockFrame, free: PixelMask, size: Float): WrittenText? {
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
            !free.at(floor(x / scale).toInt(), floor(y / scale).toInt())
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
            best = WrittenText(frame, fitted, onGround = true)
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

    private companion object {
        /** Between the text and what is drawn in its bubble, or the end of the free ground. */
        const val DRAWING_DP = 2f
        const val EDGE_DP = 2f

        // Of the size a text would have otherwise
        const val WORTH_CLEARING = 0.85f
        const val WORTH_BESIDE_ART = 0.9f
        const val WORTH_NO_BOX = 0.85f
        const val WORTH_LEAVING = 1.05f

        /** How far from the original's letters a text may go for the sake of art, in letter heights. */
        const val BY_LETTERS = 0.25f

        /** The text's middle against the block's, in letter heights, and how much larger a shift must make it. */
        val SHIFTS = floatArrayOf(0f, -0.7f, 0.7f, -1.4f, 1.4f)
        const val WORTH_SHIFTING = 1.12f
    }
}
