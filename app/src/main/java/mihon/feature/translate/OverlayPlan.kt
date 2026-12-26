package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A box along text that leans or runs up the page, in page pixels: the letters
 * reach [width] along the text and [height] across it, [angle] degrees clockwise
 * from level. The box drawn is [ends] longer at each end and [sides] taller
 * above and below.
 */
data class TurnedBox(
    val centreX: Float,
    val centreY: Float,
    val width: Float,
    val height: Float,
    val angle: Float,
    val ends: Float,
    val sides: Float,
)

/**
 * Where a block goes, in page pixels: in a bubble its [outline] (x, y pairs),
 * outside one the box round its original [text], [margin] wider, or [turned].
 * [drawings]: what is drawn in the bubble and stays. [isAnchored]: the text goes
 * where the original's was, not to the bubble's middle. [art]: what else shows in
 * the bubble, for the text to keep off where that costs it little.
 */
class BlockPlace(
    val text: TextBox,
    val margin: Int,
    val outline: List<Int>? = null,
    val turned: TurnedBox? = null,
    val drawings: PixelMask? = null,
    val isAnchored: Boolean = false,
    val art: PixelMask? = null,
)

/**
 * The upright rectangle a block's text is laid out in, before it is turned by
 * [angle] round its centre. Positions in it count from its top left corner.
 * [outline]: what of it the block fills, when that is not all.
 */
class BlockFrame(
    val centreX: Float,
    val centreY: Float,
    val width: Float,
    val height: Float,
    val angle: Float = 0f,
    outline: FloatArray? = null,
) {
    private val along = cos(Math.toRadians(angle.toDouble())).toFloat()
    private val down = sin(Math.toRadians(angle.toDouble())).toFloat()

    /** Its corners on the page as x, y pairs, clockwise from the text's top left. */
    val corners: FloatArray = floatArrayOf(0f, 0f, width, 0f, width, height, 0f, height).mapPoints(::toPage)

    /** The edge of what the block fills, on the page. */
    val border: FloatArray = outline ?: corners

    fun toPage(x: Float, y: Float): Pair<Float, Float> {
        val dx = x - width / 2
        val dy = y - height / 2
        return centreX + dx * along - dy * down to centreY + dx * down + dy * along
    }

    fun toFrame(x: Float, y: Float): Pair<Float, Float> {
        val dx = x - centreX
        val dy = y - centreY
        return dx * along + dy * down + width / 2 to dy * along - dx * down + height / 2
    }

    fun toFrame(points: FloatArray): FloatArray = points.mapPoints(::toFrame)

    /**
     * The corner that is, on the page, nearest the top left (0), top right (1),
     * bottom right (2) or bottom left (3).
     */
    fun cornerAt(position: Int): Pair<Float, Float> {
        val index = (position - (angle / 90).roundToInt()).mod(4)
        return corners[2 * index] to corners[2 * index + 1]
    }

    private inline fun FloatArray.mapPoints(change: (Float, Float) -> Pair<Float, Float>) = FloatArray(size).also {
        for (i in indices step 2) {
            val (x, y) = change(this[i], this[i + 1])
            it[i] = x
            it[i + 1] = y
        }
    }
}

/**
 * One block's place in an [OverlayPlan]. [cutBy]: the blocks drawn over a part
 * of it, whose place its text keeps out of. [drawings] in its bubble and the
 * [letters] of the original, the box round them, are in the page's pixels,
 * [scale] times smaller than the plan's, and so is the [art] beside them.
 * [isAnchored]: the text goes round the middle of the letters.
 */
class PlannedBlock(
    val frame: BlockFrame,
    val inBubble: Boolean,
    val cutBy: List<Cut>,
    val drawings: PixelMask? = null,
    private val letters: TextBox? = null,
    private val scale: Float = 1f,
    isAnchored: Boolean = false,
    private val page: TextBox? = null,
    private val art: PixelMask? = null,
) {

    /** Block [index]'s [border], kept [distance] away from. */
    class Cut(val index: Int, val border: FloatArray, val distance: Float)

    private val width = ceil(frame.width).toInt() + 1
    private val height = ceil(frame.height).toInt() + 1

    private val centre = letters?.takeIf { isAnchored }?.let {
        frame.toFrame((it.left + it.right) / 2f * scale, (it.top + it.bottom) / 2f * scale)
    }

    /** Where the text may go. */
    val area: FitArea by lazy { FitArea(width, height, free, centre) }

    /** The whole of its place, with what other blocks are drawn over. */
    val wholeArea: FitArea by lazy {
        FitArea(width, height, BooleanArray(width * height).also { paintBorder(it) })
    }

    /** [area] further than [distance] from what is drawn in the bubble; null when nothing is. */
    fun areaBesideDrawings(distance: Float): FitArea? = areaClearOf(distance) { _, _ -> false }

    /** The same and further from the art; null when what is written in [bounds] (left, top, right, bottom) meets none. */
    fun areaBesideArt(distance: Float, bounds: FloatArray): FitArea? {
        val art = art ?: return null
        val (left, top, right, bottom) = bounds
        // Every pixel of the page once
        val step = max(1, scale.toInt())
        for (y in top.toInt()..bottom.toInt() step step) {
            for (x in left.toInt()..right.toInt() step step) {
                val (pageX, pageY) = frame.toPage(x + 0.5f, y + 0.5f)
                if (art.at(floor(pageX / scale).toInt(), floor(pageY / scale).toInt())) {
                    return areaClearOf(distance, art) { _, _ -> false }
                }
            }
        }
        return null
    }

    /** The same and the place of the original's letters, where they hid the drawing already. */
    fun areaOnLetters(distance: Float): FitArea? = areaClearOf(distance) { x, y ->
        letters != null && x in letters.left until letters.right && y in letters.top until letters.bottom
    }

    /** Whether what is written in [bounds] is no further than [distance] from the place of the original's letters. */
    fun isByLetters(bounds: FloatArray, distance: Float): Boolean {
        val box = letters ?: return true
        val (left, top, right, bottom) = frame.toFrame(
            floatArrayOf(box.left * scale, box.top * scale, box.right * scale, box.bottom * scale),
        )
        return bounds[0] <= right + distance && bounds[2] >= left - distance &&
            bounds[1] <= bottom + distance && bounds[3] >= top - distance
    }

    private fun areaClearOf(
        distance: Float,
        art: PixelMask? = null,
        isAllowed: (x: Int, y: Int) -> Boolean,
    ): FitArea? {
        if (drawings == null && art == null) return null
        val taken = BooleanArray(width * height)
        val allowed = BooleanArray(taken.size)
        for (index in taken.indices) {
            val (x, y) = frame.toPage(index % width + 0.5f, index / width + 0.5f)
            val inX = floor(x / scale).toInt()
            val inY = floor(y / scale).toInt()
            taken[index] = drawings?.at(inX, inY) == true || art?.at(inX, inY) == true
            allowed[index] = isAllowed(inX, inY)
        }
        if (taken.none { it }) return null
        val away = Masks.distances(taken, width, height, edgeCounts = false)
        return FitArea(
            width,
            height,
            BooleanArray(taken.size) { free[it] && (allowed[it] || away[it] > distance * Masks.PIXEL) },
            centre,
        )
    }

    private fun paintBorder(mask: BooleanArray) =
        Masks.paint(mask, width, height, frame.toFrame(frame.border), true)

    private val free: BooleanArray by lazy {
        val free = BooleanArray(width * height)
        paintBorder(free)
        // The box of a leaning text at the page's edge reaches over it, and there nothing is seen
        if (page != null && frame.angle != 0f) {
            for (index in free.indices) {
                val (x, y) = frame.toPage(index % width + 0.5f, index / width + 0.5f)
                if (x < page.left || x > page.right || y < page.top || y > page.bottom) free[index] = false
            }
        }
        for (cut in cutBy) {
            val room = ceil(cut.distance).toInt()
            val wide = width + 2 * room
            val tall = height + 2 * room
            val points = frame.toFrame(cut.border).also { for (i in it.indices) it[i] += room }
            val taken = BooleanArray(wide * tall)
            Masks.paint(taken, wide, tall, points, true)
            val away = Masks.distances(taken, wide, tall, edgeCounts = false)
            for (index in free.indices) {
                val x = index % width + room
                val y = index / width + room
                if (away[y * wide + x] <= cut.distance * Masks.PIXEL) free[index] = false
            }
        }
        free
    }
}

/**
 * Where a page's translations go and in which [order] they are drawn. Each text
 * keeps out of whatever is drawn over its block, so no block hides another's.
 *
 * A bubble's shape is known to the pixel and a box is only its text's bounds,
 * so a box goes under the shapes it reaches into. Not when a tenth of its text
 * stands in one: lettering across a bubble's tail would vanish under the shape.
 * That box goes over it, and is cut out of the shape. So is a shape inside
 * another, a button in a window. Of two boxes the smaller one is on top.
 */
class OverlayPlan(val blocks: List<PlannedBlock>, val order: List<Int>) {

    companion object {
        /**
         * For [places] on a page drawn [scale] times its own size, which all of the plan is in. [page]: its bounds in
         * its own pixels, when they are known.
         */
        fun of(places: List<BlockPlace>, scale: Float, page: TextBox? = null): OverlayPlan {
            val bounds = page?.map { (it * scale).roundToInt() }
            val frames = places.map { frameOf(it, scale) }
            val shapes = places.indices.filter { places[it].outline != null }
                .sortedByDescending { Masks.areaOf(frames[it].border) }
            val (over, under) = places.indices.filter { places[it].outline == null }
                .sortedByDescending { frames[it].width * frames[it].height }
                .partition { box ->
                    val text = frameOf(places[box].withoutMargin(), scale).border
                    shapes.any { share(text, frames[it].border) >= MIN_SHARE_OVER }
                }
            val order = under + shapes + over
            val blocks = frames.mapIndexed { index, frame ->
                val inBubble = places[index].outline != null
                val cutBy = order.drop(order.indexOf(index) + 1).mapNotNull { above ->
                    val border = frames[above].border
                    val isShape = places[above].outline != null
                    // Two halves of one bubble only touch
                    if (inBubble && isShape && share(border, frame.border) < MIN_SHARE_OVER) return@mapNotNull null
                    PlannedBlock.Cut(above, border, if (isShape) DRAWN_OUTLINE_PX * scale else 0f)
                        .takeIf { reach(frame.border, border, it.distance) }
                }
                val place = places[index]
                PlannedBlock(
                    frame,
                    inBubble,
                    cutBy,
                    place.drawings,
                    place.text,
                    scale,
                    place.isAnchored,
                    bounds,
                    place.art,
                )
            }
            return OverlayPlan(blocks, order)
        }

        private fun frameOf(place: BlockPlace, scale: Float): BlockFrame {
            val outline = place.outline
            val turned = place.turned
            if (outline != null) {
                val border = FloatArray(outline.size) { outline[it] * scale }
                val (left, top, right, bottom) = bounds(border)
                return BlockFrame((left + right) / 2, (top + bottom) / 2, right - left, bottom - top, outline = border)
            }
            if (turned != null) {
                return BlockFrame(
                    centreX = turned.centreX * scale,
                    centreY = turned.centreY * scale,
                    width = (turned.width + 2 * turned.ends) * scale,
                    height = (turned.height + 2 * turned.sides) * scale,
                    angle = turned.angle,
                )
            }
            return frameOf(place.text, place.margin, scale)
        }

        private fun frameOf(box: TextBox, margin: Int, scale: Float) = BlockFrame(
            centreX = (box.left + box.right) * scale / 2,
            centreY = (box.top + box.bottom) * scale / 2,
            width = (box.width + 2 * margin) * scale,
            height = (box.height + 2 * margin) * scale,
        )

        private fun BlockPlace.withoutMargin() = BlockPlace(text, 0, outline, turned?.copy(ends = 0f, sides = 0f))

        /** Whether the insides of [a] and [b] (x, y pairs both) share anything. */
        fun overlap(a: FloatArray, b: FloatArray): Boolean = share(a, b) > 0

        /** How much of the inside of [part] lies in [whole] (x, y pairs both). */
        private fun share(part: FloatArray, whole: FloatArray): Double {
            if (!reach(part, whole, 0f)) return 0.0
            val (left, top, right, bottom) = bounds(part)
            val width = ceil(right - left).toInt() + 1
            val height = ceil(bottom - top).toInt() + 1
            fun inside(points: FloatArray) = BooleanArray(width * height).also { mask ->
                val moved = FloatArray(points.size) { points[it] - if (it % 2 == 0) left else top }
                Masks.paint(mask, width, height, moved, true)
            }
            val ofPart = inside(part)
            val ofWhole = inside(whole)
            return ofPart.indices.count { ofPart[it] && ofWhole[it] }.toDouble() / ofPart.count { it }.coerceAtLeast(1)
        }

        private fun bounds(points: FloatArray): FloatArray {
            val xs = points.filterIndexed { index, _ -> index % 2 == 0 }
            val ys = points.filterIndexed { index, _ -> index % 2 == 1 }
            return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
        }

        /** Whether the bounds of [a] and [b] come within [distance] of each other. */
        private fun reach(a: FloatArray, b: FloatArray, distance: Float): Boolean {
            val first = bounds(a)
            val second = bounds(b)
            return abs(first[0] + first[2] - second[0] - second[2]) / 2 <
                (first[2] - first[0] + second[2] - second[0]) / 2 + distance &&
                abs(first[1] + first[3] - second[1] - second[3]) / 2 <
                (first[3] - first[1] + second[3] - second[1]) / 2 + distance
        }

        /** Of the 212 blocks outside bubbles on 179 pages, seven reach into a shape: six by 13% to 41%, one by 6%. */
        private const val MIN_SHARE_OVER = 0.1

        /**
         * How far out a bubble's drawn outline reaches from its shape, in page
         * pixels: the 2 the shape is pulled in, and a line about 4 thick.
         */
        const val DRAWN_OUTLINE_PX = 6
    }
}
