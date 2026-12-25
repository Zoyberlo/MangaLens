package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A block outside bubbles whose letters stand on one plain [colour] (ARGB,
 * opaque), so that its translation needs no box: the [letters] are painted over
 * in it, and the text may be written on the [free] ground around them.
 */
class PlainGround(val colour: Int, val letters: PixelMask, val free: PixelMask) {

    /** Whether white text stands out from it more than black. */
    val isDark: Boolean get() {
        fun light(shift: Int): Double {
            val level = (colour shr shift and 0xFF) / 255.0
            return if (level <= 0.04045) level / 12.92 else ((level + 0.055) / 1.055).pow(2.4)
        }
        // Contrast as WCAG has it: with white 1.05 / (l + 0.05), with black (l + 0.05) / 0.05
        val lit = 0.2126 * light(16) + 0.7152 * light(8) + 0.0722 * light(0) + 0.05
        return 1.05 / lit > lit / 0.05
    }
}

/**
 * Finds the blocks outside bubbles that stand on a [PlainGround], and tells
 * their letters from what is drawn beside them. Pure; covered by
 * `PlainGroundTest`, and by `BlockGroundsPagesTest` on the pages the thresholds
 * were measured on.
 */
internal object PlainGrounds {

    /**
     * A block outside bubbles: the box drawn for it, [lines] into the page's,
     * its capitals [lettering] pixels tall. [isVertical]: written up or down
     * the page. [leaning]: its lines' corners (x, y pairs, clockwise from where
     * the text starts) when they lean, for then their boxes hold far more than
     * letters.
     */
    class Block(
        val box: TextBox,
        val lines: List<Int>,
        val lettering: Int,
        val isVertical: Boolean = false,
        val leaning: List<List<Float>> = emptyList(),
    )

    /**
     * For each of [blocks] its plain ground, or null: it keeps its box then.
     * [lines]: the page's, null for one that is no text; [shapes]: its bubbles'
     * outlines; [region]: what of the page [read] can give the pixels of.
     */
    fun of(
        blocks: List<Block>,
        lines: List<TextBox?>,
        shapes: List<List<Int>>,
        region: TextBox,
        debug: ((String) -> Unit)? = null,
        read: (TextBox) -> Pixels,
    ): List<PlainGround?> {
        val found = SideBySide.map(blocks) { block ->
            val near = lines.filterIndexed { index, _ -> index !in block.lines }.filterNotNull()
            val boxes = blocks.filter { it !== block }.map { it.box }
            Window(block, block.lines.mapNotNull(lines::get), region, read).look(near, boxes, shapes, debug)
        }
        // Between two such blocks each takes the half of the ground nearer to it
        return found.mapIndexed { index, ground ->
            val others = blocks.filterIndexed { other, _ -> other != index && found[other] != null }.map { it.box }
            if (ground == null) return@mapIndexed ground
            val area = ground.free.box
            val own = blocks[index].box
            // In the window nothing is further from the block than one of its corners: most others are never nearer
            val furthest = maxOf(
                own.squaredDistance(area.left, area.top),
                own.squaredDistance(area.right - 1, area.top),
                own.squaredDistance(area.left, area.bottom - 1),
                own.squaredDistance(area.right - 1, area.bottom - 1),
            )
            val near = others.filter { it.squaredDistance(area) <= furthest }.toTypedArray()
            if (near.isEmpty()) return@mapIndexed ground
            val nearer = BooleanArray(area.width * area.height)
            for (y in area.top until area.bottom) {
                for (x in area.left until area.right) {
                    if (!ground.free.at(x, y)) continue
                    val distance = own.squaredDistance(x, y)
                    nearer[(y - area.top) * area.width + x - area.left] =
                        near.none { it.squaredDistance(x, y) <= distance }
                }
            }
            PlainGround(ground.colour, ground.letters, PixelMask(area, nearer))
        }
    }

    /** How far round a block its ground is looked at, in letter heights: along the text and across it. */
    const val ALONG = 2.0
    const val ACROSS = 1.5

    /** What is round [block], whose own lines are [own]. */
    private class Window(
        private val block: Block,
        private val own: List<TextBox>,
        region: TextBox,
        read: (TextBox) -> Pixels,
    ) {
        private val size = max(1, block.lettering)
        private val area = with(block.box) {
            val x = ((if (block.isVertical) ACROSS else ALONG) * size).toInt()
            val y = ((if (block.isVertical) ALONG else ACROSS) * size).toInt()
            TextBox(
                max(region.left, left - x),
                max(region.top, top - y),
                min(region.right, right + x),
                min(region.bottom, bottom + y),
            )
        }
        private val width = area.width
        private val height = area.height
        private val pixels = if (width > 0 && height > 0) read(area).pixels else IntArray(0)

        fun look(
            lines: List<TextBox>,
            boxes: List<TextBox>,
            shapes: List<List<Int>>,
            debug: ((String) -> Unit)?,
        ): PlainGround? {
            if (own.isEmpty() || pixels.isEmpty()) return null
            // The lines' own room: what is mostly in it is a letter, the rest is drawn
            val zone = BooleanArray(pixels.size)
            if (block.leaning.isEmpty()) {
                for (line in own) {
                    val along = ZONE_ALONG * min(line.width, line.height)
                    val across = ZONE_ACROSS * min(line.width, line.height)
                    zone.mark(line, if (block.isVertical) across else along, if (block.isVertical) along else across)
                }
            }
            for (corners in block.leaning) Masks.paint(zone, width, height, roomOf(corners), true)
            val colour = groundColour(zone) ?: return null
            val ground = BooleanArray(pixels.size) { near(pixels[it], colour) }
            val pieces = Masks.pieces(BooleanArray(ground.size) { !ground[it] }, width, height)
            val whole = IntArray(pieces.boxes.size)
            val inZone = IntArray(whole.size)
            for (index in ground.indices) {
                val piece = pieces.of[index]
                if (piece < 0) continue
                whole[piece]++
                if (zone[index]) inZone[piece]++
            }
            val atEnds = dotsAtEnds(pieces.boxes) + lettersAtEnds(pieces.boxes, whole, lines)
            fun isLetter(piece: Int) = inZone[piece] >= MIN_IN_ZONE * whole[piece] || piece in atEnds
            fun isLetterAt(index: Int) = pieces.of[index].let { it >= 0 && isLetter(it) }
            val letters = Masks.grown(BooleanArray(ground.size, ::isLetterAt), width, height, by = 1)

            // Plain right round the letters, and nearly so a little further: a white rim on a
            // screentone would leave a white patch
            val closeBy = max(2, (CLOSE_BY * size).toInt())
            val furtherOff = max(closeBy + 2, (FURTHER_OFF * size).toInt())
            val close = Masks.grown(letters, width, height, closeBy)
            val far = Masks.grown(letters, width, height, furtherOff)
            fun plainShare(ring: BooleanArray, within: BooleanArray): Double {
                var all = 0
                var plain = 0
                for (index in ring.indices) {
                    if (!ring[index] || within[index]) continue
                    all++
                    if (ground[index]) plain++
                }
                return if (all == 0) 0.0 else plain.toDouble() / all
            }
            val closeShare = plainShare(close, letters)
            val farShare = plainShare(far, close)
            val art = zone.indices.count { zone[it] && !ground[it] && !letters[it] }.toDouble() / zone.count { it }
            val isPlain = closeShare >= MIN_PLAIN_CLOSE && farShare >= MIN_PLAIN_FAR && art <= MAX_ART
            debug?.invoke(
                "plain ground ${block.box}: %.2f close, %.2f further, art %.2f, letters %.2f%s".format(
                    closeShare,
                    farShare,
                    art,
                    letters.count { it }.toDouble() / zone.count { it },
                    if (isPlain) "" else ", keeps its box",
                ),
            )
            if (!isPlain) return null

            // A thin line is a gap like a speck of the scan is, but longer
            val drawn = max(LEAST_DRAWN_PX, (LEAST_DRAWN * size).toInt())
            val isDrawn = BooleanArray(whole.size) {
                pieces.boxes[it].run { max(width, height) } >= drawn && !isLetter(it)
            }
            val free = closed(BooleanArray(ground.size) { ground[it] || letters[it] })
            for (index in free.indices) {
                if (pieces.of[index].let { it >= 0 && isDrawn[it] }) free[index] = false
            }
            for (line in lines) {
                val room = OTHER_LINE * min(line.width, line.height)
                free.mark(line, room, room, false)
            }
            for (box in boxes) free.mark(box, 0.0, 0.0, false)
            for (shape in shapes) {
                if (!isNear(shape)) continue
                val inside = Masks.ofPolygon(shape, area.left, area.top, width, height)
                val near = Masks.grown(inside, width, height, SHAPE_PX)
                for (index in free.indices) if (near[index]) free[index] = false
            }
            // Over the letters' soft edges, and over nothing drawn
            val painted = Masks.grown(letters, width, height, PAINT_PX)
            return PlainGround(
                colour = (0xFF shl 24) or colour,
                letters = PixelMask(area, BooleanArray(ground.size) { painted[it] && (ground[it] || isLetterAt(it)) }),
                free = PixelMask(area, free),
            )
        }

        /** Whether anything of [shape] or of its edge is in the window. */
        private fun isNear(shape: List<Int>): Boolean {
            var left = Int.MAX_VALUE
            var top = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            var bottom = Int.MIN_VALUE
            for (index in shape.indices step 2) {
                left = min(left, shape[index])
                right = max(right, shape[index])
                top = min(top, shape[index + 1])
                bottom = max(bottom, shape[index + 1])
            }
            return left - SHAPE_PX <= area.right && right + SHAPE_PX >= area.left &&
                top - SHAPE_PX <= area.bottom && bottom + SHAPE_PX >= area.top
        }

        /**
         * Of [pieces], boxes in the window, the dots before and after a level line that
         * its box leaves out: two or more alike on its foot, each close to the line or to
         * the one before. Small ones run together into one piece.
         */
        private fun dotsAtEnds(pieces: List<TextBox>): Set<Int> {
            if (block.isVertical || block.leaning.isNotEmpty()) return emptySet()
            val least = max(2.0, LEAST_DOT * size)
            val most = LARGEST_DOT * size + SOFT_EDGES_PX
            val small = pieces.indices.filter { index ->
                pieces[index].run { min(width, height) >= least && height <= most && width <= MOST_DOTS * height }
            }
            val dots = mutableSetOf<Int>()
            for (line in own) {
                val foot = line.bottom - area.top
                val onFoot = small.filter { pieces[it].bottom in foot - (DOT_FOOT * size).toInt()..foot + size / 4 }
                for (isBefore in listOf(true, false)) {
                    val run = mutableListOf<Int>()
                    var end = if (isBefore) line.left - area.left else line.right - area.left
                    for (dot in onFoot.sortedBy { if (isBefore) -pieces[it].right else pieces[it].left }) {
                        val box = pieces[dot]
                        val apart = if (isBefore) end - box.right else box.left - end
                        val isAlike = run.isEmpty() ||
                            max(box.height, pieces[run.last()].height) <=
                            DOTS_ALIKE * min(box.height, pieces[run.last()].height)
                        if (apart < 0 || apart > DOT_REACH * size || !isAlike) continue
                        run += dot
                        end = if (isBefore) box.left else box.right
                    }
                    if (run.sumOf { (pieces[it].width.toDouble() / pieces[it].height).roundToInt() } >= 2) dots += run
                }
            }
            return dots
        }

        /** Of [pieces] the letters a level line's box leaves out, but for those in the box of another of the page's [lines]. */
        private fun lettersAtEnds(pieces: List<TextBox>, whole: IntArray, lines: List<TextBox>): Set<Int> {
            if (block.isVertical || block.leaning.isNotEmpty()) return emptySet()
            fun inWindow(box: TextBox) =
                TextBox(box.left - area.left, box.top - area.top, box.right - area.left, box.bottom - area.top)
            val others = lines.map(::inWindow)
            return EndLetters.of(pieces, whole, own.map(::inWindow)).filterTo(mutableSetOf()) { index ->
                val x = pieces[index].run { (left + right) / 2 }
                val y = pieces[index].run { (top + bottom) / 2 }
                others.none { x in it.left until it.right && y in it.top until it.bottom }
            }
        }

        /** The room of a leaning line, in the window: its [corners] moved out along the text and across it. */
        private fun roomOf(corners: List<Float>): FloatArray {
            val along = hypot(corners[2] - corners[0], corners[3] - corners[1]).coerceAtLeast(1f)
            val tall = hypot(corners[6] - corners[0], corners[7] - corners[1])
            val dx = (corners[2] - corners[0]) / along
            val dy = (corners[3] - corners[1]) / along
            return FloatArray(8) { index ->
                val corner = index / 2
                val ends = (if (corner == 1 || corner == 2) tall else -tall) * ZONE_ALONG.toFloat()
                val sides = (if (corner >= 2) tall else -tall) * ZONE_ACROSS.toFloat()
                if (index % 2 == 0) {
                    corners[index] + ends * dx - sides * dy - area.left
                } else {
                    corners[index] + ends * dy + sides * dx - area.top
                }
            }
        }

        /**
         * The most common colour of the box in coarse steps, then the middle one of
         * those near it. Of a leaning text's room, [zone]: its box holds the picture round it.
         */
        private fun groundColour(zone: BooleanArray): Int? {
            val steps = IntArray(1 shl 12)
            inBox(zone) { steps[(it shr 12 and 0xF00) or (it shr 8 and 0xF0) or (it shr 4 and 0xF)]++ }
            val step = steps.indices.maxBy { steps[it] }
            if (steps[step] == 0) return null
            val coarse = ((step and 0xF00) shl 12) or ((step and 0xF0) shl 8) or ((step and 0xF) shl 4) or HALF_STEP

            val levels = Array(SHIFTS.size) { IntArray(256) }
            var alike = 0
            inBox(zone) { pixel ->
                if (near(pixel, coarse)) {
                    for (channel in SHIFTS.indices) levels[channel][pixel shr SHIFTS[channel] and 0xFF]++
                    alike++
                }
            }
            return SHIFTS.indices.sumOf { channel ->
                var seen = 0
                levels[channel].indexOfFirst { count ->
                    seen += count
                    seen * 2 > alike
                } shl SHIFTS[channel]
            }
        }

        private inline fun inBox(zone: BooleanArray, visit: (Int) -> Unit) {
            // One loop for both: the body is written out where it is used
            val isLeaning = block.leaning.isNotEmpty()
            val top = if (isLeaning) 0 else max(block.box.top, area.top) - area.top
            val bottom = if (isLeaning) height else min(block.box.bottom, area.bottom) - area.top
            val left = if (isLeaning) 0 else max(block.box.left, area.left) - area.left
            val right = if (isLeaning) width else min(block.box.right, area.right) - area.left
            for (y in top until bottom) {
                for (index in y * width + left until y * width + right) {
                    if (!isLeaning || zone[index]) visit(pixels[index])
                }
            }
        }

        private fun near(colour: Int, other: Int): Boolean = SHIFTS.all {
            abs((colour shr it and 0xFF) - (other shr it and 0xFF)) <= SAME_COLOUR
        }

        /** [mask] with its gaps of a pixel or two filled. */
        private fun closed(mask: BooleanArray): BooleanArray {
            val grown = Masks.grown(mask, width, height, 1)
            val back = Masks.grown(BooleanArray(mask.size) { !grown[it] }, width, height, 1)
            return BooleanArray(mask.size) { !back[it] }
        }

        private fun BooleanArray.mark(box: TextBox, sideways: Double, upAndDown: Double, value: Boolean = true) {
            for (y in max((box.top - upAndDown).roundToInt() - area.top, 0) until
                min((box.bottom + upAndDown).roundToInt() - area.top, height)) {
                for (x in max((box.left - sideways).roundToInt() - area.left, 0) until
                    min((box.right + sideways).roundToInt() - area.left, width)) {
                    this[y * width + x] = value
                }
            }
        }
    }

    // Channels, and the middle of a colour's coarse step
    private val SHIFTS = intArrayOf(16, 8, 0)
    private const val HALF_STEP = 0x080808

    /** In every channel. */
    private const val SAME_COLOUR = 28

    // A line's room, in its sizes
    private const val ZONE_ALONG = 0.4
    private const val ZONE_ACROSS = 0.2
    private const val MIN_IN_ZONE = 0.8

    // A dot of an ellipsis, in letter heights: its size, and how far over the line's foot and from its end
    private const val LEAST_DOT = 0.08
    private const val LARGEST_DOT = 0.35
    private const val DOT_FOOT = 0.45
    private const val DOT_REACH = 0.6
    private const val DOTS_ALIKE = 1.6
    private const val SOFT_EDGES_PX = 2
    private const val MOST_DOTS = 3

    // The two rings round the letters, in letter heights, and how plain they are
    private const val CLOSE_BY = 0.12
    private const val FURTHER_OFF = 0.45
    private const val MIN_PLAIN_CLOSE = 0.85
    private const val MIN_PLAIN_FAR = 0.75

    /** Of the lines' room: what is neither ground nor letters. */
    private const val MAX_ART = 0.07

    /** The longer side of a piece of ink that is drawn and no speck, in letter heights. */
    private const val LEAST_DRAWN = 0.4
    private const val LEAST_DRAWN_PX = 4

    // What the text keeps off: another line, in its sizes, and a bubble's drawn outline
    private const val OTHER_LINE = 0.4
    private const val SHAPE_PX = 4

    private const val PAINT_PX = 2
}

/** From the nearest pixel of [other] to the nearest of this box's, squared. */
private fun TextBox.squaredDistance(other: TextBox): Long {
    val dx = max(max(left - (other.right - 1), other.left - (right - 1)), 0).toLong()
    val dy = max(max(top - (other.bottom - 1), other.top - (bottom - 1)), 0).toLong()
    return dx * dx + dy * dy
}

/** From the pixel ([x], [y]) to the nearest of this box's, squared. */
internal fun TextBox.squaredDistance(x: Int, y: Int): Long {
    val dx = max(max(left - x, x - (right - 1)), 0).toLong()
    val dy = max(max(top - y, y - (bottom - 1)), 0).toLong()
    return dx * dx + dy * dy
}
