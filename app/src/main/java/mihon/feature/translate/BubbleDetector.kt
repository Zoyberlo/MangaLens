package mihon.feature.translate

/**
 * Grey levels of a page region, one byte a pixel, addressed in full-image
 * coordinates: what [BubbleDetector] reads. Android-free: the app fills it from
 * a decoded bitmap, the JVM tests from the page images.
 */
class Luma(val left: Int, val top: Int, val width: Int, val height: Int, private val values: ByteArray) {

    val right: Int get() = left + width
    val bottom: Int get() = top + height

    init {
        require(values.size == width * height) { "luma of ${values.size} for $width x $height" }
    }

    /** The grey level at [x], [y] in full-image pixels, 0 (black) to 255 (white). */
    fun at(x: Int, y: Int): Int = values[(y - top) * width + (x - left)].toInt() and 0xFF

    internal fun atIndex(index: Int): Int = values[index].toInt() and 0xFF

    /** [box] cut to this region, null when nothing is left. */
    internal fun clip(box: TextBox): TextBox? {
        val clipped =
            TextBox(maxOf(box.left, left), maxOf(box.top, top), minOf(box.right, right), minOf(box.bottom, bottom))
        return clipped.takeIf { it.width > 0 && it.height > 0 }
    }

    companion object {
        /** The grey levels of a whole [page]. */
        fun of(page: Pixels): Luma =
            Luma(0, 0, page.width, page.height, ByteArray(page.pixels.size) { of(page.pixels[it]).toByte() })

        /** The grey level of one ARGB pixel (ITU-R BT.601 weights). */
        fun of(argb: Int): Int {
            val r = argb shr 16 and 0xFF
            val g = argb shr 8 and 0xFF
            val b = argb and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        /**
         * A [width] × [height] region whose top-left pixel is ([left], [top]) in
         * the full image; [rowOf] writes row `y` (0-based in the region) of ARGB
         * pixels into the array it is given, one row at a time.
         */
        fun fromRows(left: Int, top: Int, width: Int, height: Int, rowOf: (y: Int, row: IntArray) -> Unit): Luma {
            val values = ByteArray(width * height)
            val row = IntArray(width)
            for (y in 0 until height) {
                rowOf(y, row)
                val offset = y * width
                for (x in 0 until width) values[offset + x] = of(row[x]).toByte()
            }
            return Luma(left, top, width, height, values)
        }
    }
}

/**
 * A speech bubble's white inside, in full-image pixels: [outline] as x, y
 * pairs going round it, and [inner], the largest upright rectangle inside it,
 * where the translation is laid out. An oval's corners are art, so the text
 * never goes into the bounding box's corners. [second]: found by
 * [BubbleSearch] or [OutlineRays], where the flood fill gave up. [drawings]: what is drawn in it
 * beside the text, not to be painted over ([Drawings]); known only once the
 * lines are blocks. [isSeeThrough]: found by [OutlineRays], the art shows in it.
 */
data class BubbleShape(
    val outline: List<Int>,
    val inner: TextBox,
    val second: Boolean = false,
    val drawings: PixelMask? = null,
    val isSeeThrough: Boolean = false,
) {

    /** The outline's bounding box. */
    val box: TextBox
        get() {
            var left = Int.MAX_VALUE
            var top = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            var bottom = Int.MIN_VALUE
            for (i in outline.indices step 2) {
                left = minOf(left, outline[i])
                right = maxOf(right, outline[i])
                top = minOf(top, outline[i + 1])
                bottom = maxOf(bottom, outline[i + 1])
            }
            return TextBox(left, top, right, bottom)
        }
}

/**
 * What the pixels around a selection's lines say, for [OcrLayout.layOut]:
 * which bubble each line sits in ([bubbleOf], by line index, null for none),
 * and which pairs of lines outside bubbles have ink between them ([inkBetween],
 * each pair smaller index first). Recorded in the regression fixtures, so the
 * grouping replays without the images.
 */
data class PageInk(
    val bubbles: List<BubbleShape>,
    val bubbleOf: List<Int?>,
    val inkBetween: Set<Pair<Int, Int>>,
) {
    fun bubble(line: Int): Int? = bubbleOf.getOrNull(line)

    fun hasInkBetween(a: Int, b: Int): Boolean = (minOf(a, b) to maxOf(a, b)) in inkBetween

    companion object {
        /** Nothing known about the pixels: no bubbles, no ink. */
        val NONE = PageInk(emptyList(), emptyList(), emptySet())
    }
}

/**
 * Finds the speech bubble around each recognized line by flood fill: the
 * light pixels of the line's box are filled outwards, around the letters, up
 * to the bubble's dark outline. Lines whose fills meet share a bubble, unless
 * the fill is two bubbles joined by a narrow neck, which is cut there. A fill
 * that reaches the edge of the region read, or grows far larger than its
 * text, has leaked out of an open shape or into the page: that text is not in
 * a bubble, unless [BubbleSearch], which closes gaps in an outline, finds one,
 * or [OutlineRays], which goes by the outline alone.
 * No model and no OpenCV; thresholds from the regression set (`decisions.md`). Android-free, covered by `BubbleDetectorTest`, and by
 * `BubblePagesTest` on the local page images.
 */
object BubbleDetector {

    /**
     * Bump on any change to what [detect] returns: a threshold, a step, the
     * shape. The regression fixtures store its output under this number, and
     * the replay refuses another; rewrite them from the page images in the
     * same commit (`processes/verify.md`).
     */
    const val VERSION = 10

    /**
     * [isWanted]: the lines, by index, whose bubbles somebody asks for. The second,
     * slower search leaves the others out; they still count as text.
     */
    fun detect(luma: Luma, lines: List<TextBox>, isWanted: (Int) -> Boolean = { true }): PageInk =
        analyze(luma, lines, isWanted).ink

    /** Tuning notes, `BubblePagesTest` only. */
    internal var debug: ((String) -> Unit)? = null

    /** How one line's fill went, for tuning: `BubblePagesTest` prints it. */
    internal data class LineFill(val area: Int, val textArea: Int, val edge: Boolean, val leaked: Boolean)

    internal class Analysis(val ink: PageInk, val fills: List<LineFill?>, val lightShare: List<Double?>)

    internal fun analyze(luma: Luma, lines: List<TextBox>, isWanted: (Int) -> Boolean = { true }): Analysis {
        val size = luma.width * luma.height
        // 1 inside a line box: the ring around a line skips its neighbours' letters
        val covered = ByteArray(size)
        lines.forEach { line ->
            val box = luma.clip(line) ?: return@forEach
            for (y in box.top until box.bottom) {
                val offset = (y - luma.top) * luma.width - luma.left
                for (x in box.left until box.right) covered[offset + x] = 1
            }
        }
        val lightShare = lines.map { ringLightShare(luma, it, covered) }
        // 1 within a ring's margin of a line box: where a bubble's letters may reach
        val nearText = ByteArray(size)
        lines.forEach { line ->
            val margin = ringMargin(line)
            val box =
                luma.clip(TextBox(line.left - margin, line.top - margin, line.right + margin, line.bottom + margin))
                    ?: return@forEach
            for (y in box.top until box.bottom) {
                val offset = (y - luma.top) * luma.width - luma.left
                for (x in box.left until box.right) nearText[offset + x] = 1
            }
        }

        // Two bytes a pixel: a page has six million of them
        val labels = CharArray(size)
        val fills = mutableListOf<Fill>()
        val queue = Queue()
        val fillOfLine = lines.mapIndexed { index, line ->
            if ((lightShare[index] ?: 0.0) < MIN_LIGHT_SHARE) null else fillFor(luma, line, labels, fills, queue)
        }
        // A fill far larger than the text it holds is a panel's or the page's background
        fillOfLine.withIndex().filter {
            it.value != null
        }.groupBy({ it.value!! }, { lines[it.index] }).forEach { (id, held) ->
            val fill = fills[id - 1]
            fill.textArea = held.reduce(TextBox::union).let { it.width.toLong() * it.height }
            if (fill.area > fill.textArea * MAX_AREA_RATIO) fill.leaked = true
        }

        val whole = fillOfLine.filterNotNull().distinct().filter { !fills[it - 1].leaked }
        val solids = whole.zip(
            SideBySide.map(whole) { id ->
                // A bubble encloses letters; a panel's background encloses art
                solidOf(luma, labels, id, fills[id - 1]).also {
                    fills[id - 1].artShare = artShare(luma, labels, id, it, nearText)
                }
            },
        ).toMap()
            .filter { (id, _) ->
                val fill = fills[id - 1]
                debug?.invoke(
                    "    fill ${fillOfLine.indices.filter {
                        fillOfLine[it] == id
                    }}: ${fill.area / fill.textArea.coerceAtLeast(1)}x text, art %.3f".format(fill.artShare),
                )
                if (fill.artShare > MAX_ART_SHARE) fill.leaked = true
                !fill.leaked
            }
        // A line with no fill of its own (too dark around it: bold letters, a
        // neighbour closer than the ring) belongs to the bubble enclosing it
        val bubbleFill = fillOfLine.mapIndexed { index, id ->
            if (id != null) return@mapIndexed id.takeIf { it in solids }
            val box = lines[index]
            val x = (box.left + box.right) / 2 - luma.left
            val y = (box.top + box.bottom) / 2 - luma.top
            solids.entries.firstOrNull { it.value.contains(x, y) }?.key
        }
        val bubbles = mutableListOf<BubbleShape>()
        val bubbleOf = arrayOfNulls<Int>(lines.size)
        val linesOfFills = bubbleFill.indices.filter { bubbleFill[it] != null }.groupBy { bubbleFill[it]!! }.toList()
        val shapesOfFills = SideBySide.map(linesOfFills) { (id, some) ->
            val solid = solids.getValue(id)
            val distance = distanceToOutline(solid.mask, solid.width, solid.height)
            fun shaped(lobe: Lobe) = lobe to shapeOf(lobe.mask, distance, solid, luma, lobe.lines.map(lines::get))
            lobes(solid, distance, some, lines, luma).map(::shaped).map { (lobe, found) ->
                val shape = found?.takeIf { holds(it, lobe.lines, lines) }
                Triple(lobe, shape, if (shape == null) lobe.parts().map(::shaped) else emptyList())
            }
        }
        // What a shape that is no bubble is joined of
        val parts = mutableListOf<Pair<Lobe, BubbleShape>>()
        for (some in shapesOfFills) {
            for ((lobe, shape, joined) in some) {
                for ((part, found) in joined) if (found != null) parts += part to found
                if (shape == null) continue
                lobe.lines.forEach { bubbleOf[it] = bubbles.size }
                bubbles += shape
            }
        }
        withLinesBetween(lines, bubbleOf)
        val backgrounds = arrayOfNulls<Int>(lines.size)
        fun backgroundOf(line: Int) =
            backgrounds[line] ?: background(luma, lines[line], covered)?.also { backgrounds[line] = it }
        val ink = mutableSetOf<Pair<Int, Int>>()
        val free = lines.indices.filter { bubbleOf[it] == null }
        for ((at, a) in free.withIndex()) {
            for (b in free.subList(at + 1, free.size)) {
                if (inkBetween(luma, lines[a], lines[b], covered, { backgroundOf(a) }, { backgroundOf(b) }) == true) {
                    ink += a to b
                }
            }
        }
        val blocks = groupsOf(free, lines) { a, b -> (a to b) !in ink }
        for (found in BubbleSearch.find(luma, lines, free.filter(isWanted), blocks, debug)) {
            val inside = found.lines.filter { bubbleOf[it] == null }
            if (inside.isEmpty()) continue
            // Nor is it another bubble when it lies in one: "fine!" of "He's totally | fine!" found the same again
            val known = bubbles.indexOfFirst { liesIn(found.shape, it) }
            inside.forEach { bubbleOf[it] = if (known < 0) bubbles.size else known }
            if (known < 0) bubbles += found.shape
        }
        // Bubbles that a sound lettered across an outline ties together: by themselves, where nothing else is found
        for ((part, shape) in parts) {
            if (part.lines.any { bubbleOf[it] != null } || !holds(shape, part.lines, lines)) continue
            val isRound = SoundFrame.isBubble(shape, isSaid = false)
            debug?.invoke("    part ${part.lines}: ${if (isRound) "a bubble" else "has bays"}")
            if (!isRound) continue
            part.lines.forEach { bubbleOf[it] = bubbles.size }
            // As good as one the second search had to look for: a sound alone in it is drawn, not said
            bubbles += shape.copy(second = true)
        }
        // See-through and hatched ones, by their outline alone
        val open = blocks.filter { block -> block.all { bubbleOf[it] == null && isWanted(it) } }
        for (found in SideBySide.map(open) { block -> OutlineRays.find(luma, lines, block, open, debug) }) {
            if (found == null || found.lines.any { bubbleOf[it] != null } ||
                !holds(found.shape, found.lines, lines)
            ) {
                continue
            }
            debug?.invoke("    rays took ${found.lines}")
            found.lines.forEach { bubbleOf[it] = bubbles.size }
            bubbles += found.shape
        }
        withLinesBetween(lines, bubbleOf)
        ink.removeAll { (a, b) -> bubbleOf[a] != null || bubbleOf[b] != null }
        val stats = fillOfLine.map { id ->
            id?.let { fills[it - 1] }?.let { LineFill(it.area, it.textArea.toInt(), it.edge, it.leaked) }
        }
        // Numbered in the order of their first line, so a fixture reads top to bottom
        val order = bubbleOf.filterNotNull().distinct()
        val renumbered = bubbleOf.map { it?.let(order::indexOf) }
        val shapes = order.map { index ->
            val held = lines.indices.filter { bubbleOf[it] == index }.map(lines::get)
            bubbles[index].let { it.copy(outline = OutlineDents.closed(it.outline, held, luma)) }
        }
        return Analysis(PageInk(shapes, renumbered, ink), stats, lightShare)
    }

    /** Whether [shape] looks like a bubble round those of the [lines] that are [held] in it. */
    private fun holds(shape: BubbleShape, held: List<Int>, lines: List<TextBox>): Boolean {
        // Lettering is centred in its bubble; text off to one side lies on a panel's background
        val text = held.map(lines::get).reduce(TextBox::union)
        val box = shape.box
        val offX =
            kotlin.math.abs((text.left + text.right) - (box.left + box.right)) / 2.0 / box.width.coerceAtLeast(1)
        val offY =
            kotlin.math.abs((text.top + text.bottom) - (box.top + box.bottom)) / 2.0 / box.height.coerceAtLeast(1)
        if (offX > MAX_CENTRE_OFFSET || offY > MAX_CENTRE_OFFSET) {
            debug?.invoke("    off centre $held: %.2f, %.2f".format(offX, offY))
            return false
        }
        // A bubble is drawn round its lettering, so its rows fit inside it;
        // text far taller than the room inside runs across the shape,
        // as over the white of a sound effect's letter
        val overflow = textOverflow(held.map(lines::get), text, shape.inner)
        if (overflow > MAX_TEXT_OVERFLOW) debug?.invoke("    text overflows $held: %.2f".format(overflow))
        return overflow <= MAX_TEXT_OVERFLOW
    }

    /**
     * Puts into [bubbleOf] the lines without a bubble between two of the same one: a line
     * that touches the outline on both sides is found in none.
     */
    internal fun withLinesBetween(lines: List<TextBox>, bubbleOf: Array<Int?>) {
        fun bubblesNext(line: TextBox, gapTo: (TextBox) -> Int) = lines.indices.filter { other ->
            val size = minOf(line.height, lines[other].height)
            bubbleOf[other] != null && gapTo(lines[other]) in -size / 3..size &&
                maxOf(line.height, lines[other].height) < 1.6 * size &&
                across(line, lines[other]) > 0.7 * minOf(line.width, lines[other].width)
        }.map { bubbleOf[it] }.toSet()
        val between = lines.indices.filter { bubbleOf[it] == null }.associateWith { index ->
            val line = lines[index]
            bubblesNext(line) {
                line.top - it.bottom
            }.intersect(bubblesNext(line) { it.top - line.bottom }).singleOrNull()
        }
        between.forEach { (index, bubble) -> bubbleOf[index] = bubble }
    }

    /** Whether nearly all of [shape] is in [other]. */
    internal fun liesIn(shape: BubbleShape, other: BubbleShape): Boolean {
        val box = shape.box
        val common = minOf(box.right, other.box.right) - maxOf(box.left, other.box.left)
        if (common < SAME_SHAPE * box.width) return false
        fun maskOf(outline: List<Int>) = Masks.ofPolygon(outline, box.left, box.top, box.width + 1, box.height + 1)
        val own = maskOf(shape.outline)
        val others = maskOf(other.outline)
        return own.indices.count { own[it] && others[it] } >= SAME_SHAPE * own.count { it }
    }

    /**
     * How far [text], the union of [lines], overflows [inner] across its rows:
     * its height over the inner rectangle's, or its width for vertical text
     * (every line much taller than wide), whose rows run side by side.
     */
    internal fun textOverflow(lines: List<TextBox>, text: TextBox, inner: TextBox): Double {
        val vertical = lines.all { it.height > it.width * VERTICAL_ASPECT }
        return if (vertical) {
            text.width.toDouble() / inner.width.coerceAtLeast(1)
        } else {
            text.height.toDouble() / inner.height.coerceAtLeast(1)
        }
    }

    /**
     * The region read around a selection, as `PageTranslator` pads it: 35% of
     * its size on each side, at least [MIN_REGION_PADDING_PX], within the image.
     */
    fun paddedRegion(selection: TextBox, imageWidth: Int, imageHeight: Int): TextBox {
        val dx = (selection.width * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX)
        val dy = (selection.height * REGION_PADDING).toInt().coerceAtLeast(MIN_REGION_PADDING_PX)
        return TextBox(
            (selection.left - dx).coerceAtLeast(0),
            (selection.top - dy).coerceAtLeast(0),
            (selection.right + dx).coerceAtMost(imageWidth),
            (selection.bottom + dy).coerceAtMost(imageHeight),
        )
    }

    /** What one flood fill covered, in region pixels. */
    private class Fill(var area: Int, var edge: Boolean, var minX: Int, var minY: Int, var maxX: Int, var maxY: Int) {
        var leaked = false
        var textArea = 0L
        var artShare = 0.0
    }

    /**
     * Fills from every light pixel of [line]'s box not filled yet, and returns
     * the fill (1-based id) holding most of the box's light pixels: the
     * bubble's background, not the inside of an "O".
     */
    private fun fillFor(luma: Luma, line: TextBox, labels: CharArray, fills: MutableList<Fill>, queue: Queue): Int? {
        val box = luma.clip(line) ?: return null
        val cap = maxFillArea(line)
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                val index = (y - luma.top) * luma.width + (x - luma.left)
                if (labels[index] == NO_FILL && luma.atIndex(index) >= LIGHT && fills.size < MOST_FILLS) {
                    fills += fill(luma, labels, index, fills.size + 1, cap, queue)
                }
            }
        }
        val counts = IntArray(fills.size + 1)
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) counts[labels[(y - luma.top) * luma.width + (x - luma.left)].code]++
        }
        // Not 0, which is no fill
        counts[0] = 0
        val id = counts.indices.maxBy { counts[it] }
        if (counts[id] == 0) return null
        // A background goes round its text (a tight bubble's inside may be a
        // little smaller than the recognizer's box); a fill beside it is a gap in the art
        val fill = fills[id - 1]
        val centreX = (line.left + line.right) / 2 - luma.left
        val centreY = (line.top + line.bottom) / 2 - luma.top
        val surrounds = centreX in fill.minX..fill.maxX && centreY in fill.minY..fill.maxY &&
            fill.maxX - fill.minX + 1 >= line.width * MIN_SURROUND &&
            fill.maxY - fill.minY + 1 >= line.height * MIN_SURROUND
        return id.takeIf { surrounds }
    }

    /** The largest area a fill may cover before it counts as leaked, for a line [line] tall. */
    private fun maxFillArea(line: TextBox): Int {
        val size = minOf(line.width, line.height).coerceAtLeast(1).toLong() * MAX_FILL_LINES
        return (size * size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** Pixel indices, first in, first out, in a ring that grows; shared by the fills so each does not allocate its own. */
    private class Queue {
        private var items = IntArray(QUEUE_START)
        private var head = 0
        private var tail = 0

        val isEmpty: Boolean get() = head == tail

        fun add(index: Int) {
            items[tail] = index
            tail = (tail + 1) and (items.size - 1)
            if (tail == head) {
                val wider = IntArray(items.size * 2)
                items.copyInto(wider, 0, head)
                items.copyInto(wider, items.size - head, 0, head)
                head = 0
                tail = items.size
                items = wider
            }
        }

        fun next(): Int = items[head].also { head = (head + 1) and (items.size - 1) }
    }

    /**
     * A 4-connected flood fill of light pixels from [start], labelling them
     * [id]: the whole light area, so each pixel is filled once however many
     * lines sit on one background. It has leaked when it passes [cap] pixels
     * or reaches the region's edge.
     */
    private fun fill(luma: Luma, labels: CharArray, start: Int, id: Int, cap: Int, queue: Queue): Fill {
        val width = luma.width
        val size = luma.width * luma.height
        val label = id.toChar()
        labels[start] = label
        queue.add(start)
        var area = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        while (!queue.isEmpty) {
            val index = queue.next()
            area++
            val x = index % width
            val y = index / width
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (x > 0) {
                val next = index - 1
                if (labels[next] == NO_FILL && luma.atIndex(next) >= LIGHT) {
                    labels[next] = label
                    queue.add(next)
                }
            }
            if (x < width - 1) {
                val next = index + 1
                if (labels[next] == NO_FILL && luma.atIndex(next) >= LIGHT) {
                    labels[next] = label
                    queue.add(next)
                }
            }
            if (index >= width) {
                val next = index - width
                if (labels[next] == NO_FILL && luma.atIndex(next) >= LIGHT) {
                    labels[next] = label
                    queue.add(next)
                }
            }
            if (index + width < size) {
                val next = index + width
                if (labels[next] == NO_FILL && luma.atIndex(next) >= LIGHT) {
                    labels[next] = label
                    queue.add(next)
                }
            }
        }
        val edge = minX == 0 || minY == 0 || maxX == width - 1 || maxY == luma.height - 1
        return Fill(area, edge, minX, minY, maxX, maxY).apply { leaked = edge || area > cap }
    }

    /**
     * One bubble a fill holds: its [lines], and its pixels, over the solid's box. [parts]: what it is joined of, those
     * that may be bubbles by themselves.
     */
    private class Lobe(val lines: List<Int>, val mask: BooleanArray, val parts: () -> List<Lobe> = { emptyList() })

    /**
     * A kept fill and everything it encloses (the letters, an "O"'s inside),
     * over the fill's bounding box: [left], [top] in region pixels.
     */
    private class Solid(val left: Int, val top: Int, val width: Int, val height: Int, val mask: BooleanArray) {
        fun contains(regionX: Int, regionY: Int): Boolean {
            val x = regionX - left
            val y = regionY - top
            return x in 0 until width && y in 0 until height && mask[y * width + x]
        }
    }

    /** The share of [solid] that is neither the fill [id] nor near a line: art the fill went round. */
    private fun artShare(luma: Luma, labels: CharArray, id: Int, solid: Solid, nearText: ByteArray): Double {
        var art = 0
        var total = 0
        for (y in 0 until solid.height) {
            for (x in 0 until solid.width) {
                if (!solid.mask[y * solid.width + x]) continue
                total++
                val index = (y + solid.top) * luma.width + x + solid.left
                if (labels[index].code != id && nearText[index].toInt() == 0) art++
            }
        }
        return if (total == 0) 0.0 else art.toDouble() / total
    }

    private fun solidOf(luma: Luma, labels: CharArray, id: Int, fill: Fill): Solid {
        val left = fill.minX
        val top = fill.minY
        val width = fill.maxX - fill.minX + 1
        val height = fill.maxY - fill.minY + 1
        val inFill = BooleanArray(width * height)
        for (y in 0 until height) {
            val offset = (y + top) * luma.width + left
            for (x in 0 until width) inFill[y * width + x] = labels[offset + x].code == id
        }
        // Outside: what the box's border reaches without crossing the fill
        val outside = BooleanArray(width * height)
        var queue = IntArray(QUEUE_START)
        var tail = 0
        fun push(index: Int) {
            if (inFill[index] || outside[index]) return
            outside[index] = true
            if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
            queue[tail++] = index
        }
        for (x in 0 until width) {
            push(x)
            push((height - 1) * width + x)
        }
        for (y in 0 until height) {
            push(y * width)
            push(y * width + width - 1)
        }
        var head = 0
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            if (x > 0) push(index - 1)
            if (x < width - 1) push(index + 1)
            if (index >= width) push(index - width)
            if (index + width < width * height) push(index + width)
        }
        return Solid(left, top, width, height, BooleanArray(width * height) { !outside[it] })
    }

    /**
     * Splits a fill holding lines that [OcrLayout.canJoin] would not put
     * together into the bubbles it is made of, by its narrowest passages.
     * Each group of lines claims the part of the shape nearest to it. Two
     * parts are one bubble when the widest path between them is at least
     * [NECK_RATIO] of the narrower part's own width (distances to the
     * outline): two paragraphs of one oval pass through its middle, two
     * bubbles drawn joined only through the neck between them.
     */
    private fun lobes(solid: Solid, distance: IntArray, held: List<Int>, lines: List<TextBox>, luma: Luma): List<Lobe> {
        val width = solid.width
        val height = solid.height
        val size = width * height
        val originX = solid.left + luma.left
        val originY = solid.top + luma.top
        val groups = groupsOf(held, lines)
        if (held.size > 1) debug?.invoke("    fill of $held: groups $groups")
        if (groups.size == 1) return listOf(Lobe(held, solid.mask))

        // Each group grows from its lines' boxes through the shape, all at once
        val owner = IntArray(size) { -1 }
        var queue = IntArray(QUEUE_START)
        var tail = 0
        groups.forEachIndexed { group, members ->
            members.forEach { line ->
                val box = lines[line]
                for (y in maxOf(box.top - originY, 0) until minOf(box.bottom - originY, height)) {
                    for (x in maxOf(box.left - originX, 0) until minOf(box.right - originX, width)) {
                        val index = y * width + x
                        if (!solid.mask[index] || owner[index] != -1) continue
                        owner[index] = group
                        if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
                        queue[tail++] = index
                    }
                }
            }
        }
        var head = 0
        fun claim(next: Int, group: Int) {
            if (!solid.mask[next] || owner[next] != -1) return
            owner[next] = group
            if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
            queue[tail++] = next
        }
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val group = owner[index]
            if (x > 0) claim(index - 1, group)
            if (x < width - 1) claim(index + 1, group)
            if (index >= width) claim(index - width, group)
            if (index + width < size) claim(index + width, group)
        }

        // Each part's own width: its deepest point
        val deepest = IntArray(groups.size) { -1 }
        val depth = IntArray(groups.size)
        for (index in 0 until size) {
            val group = owner[index]
            if (group >= 0 && distance[index] > depth[group]) {
                depth[group] = distance[index]
                deepest[group] = index
            }
        }
        val widest = widestPaths(distance, width, height, deepest)
        val parent = IntArray(groups.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (a in groups.indices) {
            for (b in a + 1 until groups.size) {
                val narrower = minOf(depth[a], depth[b]).coerceAtLeast(1)
                debug?.invoke(
                    "    neck ${groups[a]} | ${groups[b]}: path ${widest[a][b]} / part $narrower = " +
                        "%.2f".format(widest[a][b].toDouble() / narrower),
                )
                if (widest[a][b] >= narrower * NECK_RATIO) parent[root(a)] = root(b)
            }
        }
        return groups.indices.groupBy(::root).values.map { parts ->
            val mask = BooleanArray(size) { owner[it] in parts }
            Lobe(parts.flatMap { groups[it] }.sorted(), mask) {
                parts.filter { parts.size > 1 && isClosed(it, owner, width, height) }
                    .map { part -> Lobe(groups[part], BooleanArray(size) { owner[it] == part }) }
            }
        }
    }

    /** Whether most of the edge of [part] is the outline of the shape, not where the [owner] next to it begins. */
    private fun isClosed(part: Int, owner: IntArray, width: Int, height: Int): Boolean {
        var edge = 0
        var open = 0
        for (index in owner.indices) {
            if (owner[index] != part) continue
            val x = index % width
            val left = if (x > 0) owner[index - 1] else -1
            val right = if (x < width - 1) owner[index + 1] else -1
            val above = if (index >= width) owner[index - width] else -1
            val below = if (index < (height - 1) * width) owner[index + width] else -1
            if (left == part && right == part && above == part && below == part) continue
            edge++
            // -1 is outside the shape
            val isOpen = (left >= 0 && left != part) || (right >= 0 && right != part) ||
                (above >= 0 && above != part) || (below >= 0 && below != part)
            if (isOpen) open++
        }
        return open <= MAX_OPEN * edge
    }

    /**
     * Each pixel's distance to the nearest pixel outside [mask], in thirds of
     * a pixel (the 3-4 chamfer: two passes, no square roots).
     */
    private fun distanceToOutline(mask: BooleanArray, width: Int, height: Int): IntArray {
        val far = Int.MAX_VALUE / 2
        val distance = IntArray(width * height) { if (mask[it]) far else 0 }
        fun at(x: Int, y: Int) = if (x < 0 || y < 0 || x >= width || y >= height) 0 else distance[y * width + x]
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                if (distance[index] == 0) continue
                distance[index] = minOf(
                    distance[index],
                    at(x - 1, y) + 3,
                    at(x, y - 1) + 3,
                    at(x - 1, y - 1) + 4,
                    at(x + 1, y - 1) + 4,
                )
            }
        }
        for (y in height - 1 downTo 0) {
            for (x in width - 1 downTo 0) {
                val index = y * width + x
                if (distance[index] == 0) continue
                distance[index] = minOf(
                    distance[index],
                    at(x + 1, y) + 3,
                    at(x, y + 1) + 3,
                    at(x + 1, y + 1) + 4,
                    at(x - 1, y + 1) + 4,
                )
            }
        }
        return distance
    }

    /**
     * For each two of [points] (pixel indices), the widest path between them:
     * the largest d such that pixels at least d from the outline connect
     * them. Pixels join deepest first, and two points' path is as wide as the
     * pixel that first connects them.
     */
    private fun widestPaths(distance: IntArray, width: Int, height: Int, points: IntArray): Array<IntArray> {
        val size = width * height
        val widest = Array(points.size) { IntArray(points.size) }
        val deepest = distance.max()
        if (deepest <= 0) return widest
        // Pixels sorted by distance, deepest first (a counting sort)
        val count = IntArray(deepest + 2)
        for (d in distance) if (d > 0) count[d]++
        val start = IntArray(deepest + 2)
        for (d in deepest - 1 downTo 1) start[d] = start[d + 1] + count[d + 1]
        val order = IntArray(start[1] + count[1])
        val next = start.copyOf()
        for (index in 0 until size) if (distance[index] > 0) order[next[distance[index]]++] = index

        val parent = IntArray(size) { -1 }
        val held = LongArray(size)
        points.forEachIndexed { point, index -> if (index >= 0) held[index] = held[index] or (1L shl point) }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var c = i
            while (parent[c] != r) {
                val n = parent[c]
                parent[c] = r
                c = n
            }
            return r
        }
        fun join(a: Int, b: Int, d: Int) {
            val ra = root(a)
            val rb = root(b)
            if (ra == rb) return
            val ha = held[ra]
            val hb = held[rb]
            if (ha != 0L && hb != 0L) {
                for (p in points.indices) {
                    if (ha and (1L shl p) == 0L) continue
                    for (q in points.indices) {
                        if (hb and (1L shl q) == 0L || widest[p][q] != 0) continue
                        widest[p][q] = d
                        widest[q][p] = d
                    }
                }
            }
            parent[rb] = ra
            held[ra] = ha or hb
        }
        for (index in order) {
            parent[index] = index
            val d = distance[index]
            val x = index % width
            if (x > 0 && parent[index - 1] >= 0) join(index, index - 1, d)
            if (x < width - 1 && parent[index + 1] >= 0) join(index, index + 1, d)
            if (index >= width && parent[index - width] >= 0) join(index, index - width, d)
            if (index + width < size && parent[index + width] >= 0) join(index, index + width, d)
        }
        return widest
    }

    /** [held] grouped as [OcrLayout.canJoin] would join them, pairs [free] of ink between them. */
    private fun groupsOf(
        held: List<Int>,
        lines: List<TextBox>,
        free: (Int, Int) -> Boolean = { _, _ -> true },
    ): List<List<Int>> {
        val parent = IntArray(held.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (a in held.indices) {
            for (b in a + 1 until held.size) {
                if (OcrLayout.canJoin(lines[held[a]], lines[held[b]]) && free(held[a], held[b])) {
                    parent[root(a)] = root(b)
                }
            }
        }
        return held.indices.groupBy(::root).values.map { group -> group.map(held::get) }
    }

    /**
     * A bubble's shape from its pixels: pulled in by [ERODE_PX] so the
     * bubble's outline stays visible, kept to its largest piece, traced round
     * and simplified to within a pixel; and the largest upright rectangle
     * inside it. Null when nothing is left. [lines] are those it holds.
     */
    private fun shapeOf(
        mask: BooleanArray,
        distance: IntArray,
        solid: Solid,
        luma: Luma,
        lines: List<TextBox>,
    ): BubbleShape? {
        val width = solid.width
        val height = solid.height
        val inside = BooleanArray(width * height) { mask[it] && distance[it] > ERODE_PX * 3 }
        val piece = Masks.largestPiece(inside, width, height) ?: return null
        val originX = solid.left + luma.left
        val originY = solid.top + luma.top
        lines.forEach { line ->
            val box = TextBox(line.left - originX, line.top - originY, line.right - originX, line.bottom - originY)
            takeIn(piece, width, height, box, luma, originX, originY)
        }
        val inner = Masks.largestRectangle(piece, width, height) ?: return null
        val outline = Masks.simplify(Masks.trace(piece, width, height), width, OUTLINE_TOLERANCE)
            .flatMap { listOf(it % width + originX, it / width + originY) }
        if (outline.size < 6) return null
        return BubbleShape(
            outline,
            TextBox(inner.left + originX, inner.top + originY, inner.right + originX, inner.bottom + originY),
        )
    }

    /**
     * Takes into [piece] the letters of its own line [box] that touch the
     * bubble's outline: they are one with it, so the fill goes round them as it
     * goes round art, and they would stay on the page beside the translation.
     * Only where the shape goes on above and below them, for a good part of the
     * line, and on a light ground: a drawing in the way is mostly dark.
     */
    private fun takeIn(
        piece: BooleanArray,
        width: Int,
        height: Int,
        box: TextBox,
        luma: Luma,
        originX: Int,
        originY: Int,
    ) {
        val rows = maxOf(box.top, 0) until minOf(box.bottom, height)
        val missed = mutableListOf<Int>()
        for (x in maxOf(box.left, 0) until minOf(box.right, width)) {
            if (rows.all { piece[it * width + x] }) continue
            val first = (0 until height).firstOrNull { piece[it * width + x] } ?: continue
            val last = (height - 1 downTo 0).first { piece[it * width + x] }
            rows.filter { it in first..last && !piece[it * width + x] }.mapTo(missed) { it * width + x }
        }
        if (missed.size < MIN_TAKEN_IN * box.width * box.height) return
        val light = missed.count { luma.at(it % width + originX, it / width + originY) >= LIGHT }
        if (light * 2 > missed.size) missed.forEach { piece[it] = true }
    }

    /**
     * Whether a line of something unlike the two lines' background crosses
     * the gap between them, from one side to the other: a panel border,
     * another bubble's outline, a box's edge. Scattered art in the gap is not
     * one: text drawn over art is still one block. Null when the two are too
     * far apart for [OcrLayout.canJoin] to join, so nothing was measured. The
     * gap is the space between the boxes where they face each other, less the
     * other lines' boxes.
     */
    fun inkBetween(luma: Luma, a: TextBox, b: TextBox): Boolean? {
        val covered = ByteArray(luma.width * luma.height)
        return inkBetween(luma, a, b, covered, { background(luma, a, covered) }, { background(luma, b, covered) })
    }

    private fun inkBetween(
        luma: Luma,
        a: TextBox,
        b: TextBox,
        covered: ByteArray,
        backgroundOfA: () -> Int?,
        backgroundOfB: () -> Int?,
    ): Boolean? {
        val size = minOf(minOf(a.width, a.height), minOf(b.width, b.height)).coerceAtLeast(1)
        val gapX = maxOf(a.left, b.left) - minOf(a.right, b.right)
        val gapY = maxOf(a.top, b.top) - minOf(a.bottom, b.bottom)
        if (maxOf(gapX, gapY) > size * MAX_CHECKED_GAP) return null
        // Unlike both backgrounds' middle: a dark border between two white
        // captions, or either colour between a white and a black one
        val backgroundA = backgroundOfA() ?: return false
        val backgroundB = backgroundOfB() ?: return false
        val level = (backgroundA + backgroundB) / 2
        val margin = (size * GAP_MARGIN).toInt()
        // The facing span on the axis they share, the gap on the other, less a margin from each line
        val stacked = gapY >= gapX
        val gap = if (stacked) {
            TextBox(
                maxOf(a.left, b.left),
                minOf(a.bottom, b.bottom) + margin,
                minOf(a.right, b.right),
                maxOf(a.top, b.top) - margin,
            )
        } else {
            TextBox(
                minOf(a.right, b.right) + margin,
                maxOf(a.top, b.top),
                maxOf(a.left, b.left) - margin,
                minOf(a.bottom, b.bottom),
            )
        }
        val area = luma.clip(gap) ?: return false
        val width = area.width
        val height = area.height
        val unlike = BooleanArray(width * height) { index ->
            val x = area.left + index % width
            val y = area.top + index / width
            covered[(y - luma.top) * luma.width + (x - luma.left)].toInt() == 0 &&
                kotlin.math.abs(luma.at(x, y) - level) > UNLIKE_LEVELS
        }
        // A crossing: unlike pixels connected (8 ways) from one side of the facing span to the other
        val seen = BooleanArray(width * height)
        val queue = IntArray(width * height)
        var tail = 0
        val starts = if (stacked) (0 until height).map { it * width } else (0 until width).toList()
        for (start in starts) {
            if (unlike[start] && !seen[start]) {
                seen[start] = true
                queue[tail++] = start
            }
        }
        var head = 0
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (if (stacked) x == width - 1 else y == height - 1) return true
            for (ny in y - 1..y + 1) {
                for (nx in x - 1..x + 1) {
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val next = ny * width + nx
                    if (!unlike[next] || seen[next]) continue
                    seen[next] = true
                    queue[tail++] = next
                }
            }
        }
        return false
    }

    /** The median grey level of the ring around [box], null when the ring is outside the region. */
    private fun background(luma: Luma, box: TextBox, covered: ByteArray): Int? {
        val histogram = IntArray(256)
        var total = 0
        ring(luma, box, covered) { level ->
            histogram[level]++
            total++
        }
        if (total == 0) return null
        var seen = 0
        for (level in 0..255) {
            seen += histogram[level]
            if (seen * 2 > total) return level
        }
        return 255
    }

    /** The share of light pixels on the ring around [box], null when the ring is outside the region. */
    private fun ringLightShare(luma: Luma, box: TextBox, covered: ByteArray): Double? {
        var light = 0
        var total = 0
        ring(luma, box, covered) { level ->
            total++
            if (level >= LIGHT) light++
        }
        return if (total == 0) null else light.toDouble() / total
    }

    /**
     * Calls [pixel] with each grey level on a one-pixel ring a little outside
     * [box], skipping pixels in any line's box: a recognizer's box is tight on
     * the letters, bold lettering darkens most of it, and the next line can sit
     * closer than the ring.
     */
    private fun ringMargin(box: TextBox) =
        (minOf(box.width, box.height) * RING_MARGIN).toInt().coerceAtLeast(MIN_RING_MARGIN_PX)

    private fun ring(luma: Luma, box: TextBox, covered: ByteArray, pixel: (Int) -> Unit) {
        val margin = ringMargin(box)
        val left = box.left - margin
        val top = box.top - margin
        val right = box.right + margin - 1
        val bottom = box.bottom + margin - 1
        fun visit(x: Int, y: Int) {
            if (x < luma.left || y < luma.top || x >= luma.right || y >= luma.bottom) return
            if (covered[(y - luma.top) * luma.width + (x - luma.left)].toInt() != 0) return
            pixel(luma.at(x, y))
        }
        for (x in left..right) {
            visit(x, top)
            if (bottom > top) visit(x, bottom)
        }
        for (y in top + 1 until bottom) {
            visit(left, y)
            if (right > left) visit(right, y)
        }
    }

    private const val REGION_PADDING = 0.35f
    private const val MIN_REGION_PADDING_PX = 48

    /** Grey level from which a pixel counts as a bubble's white. */
    const val LIGHT = 200

    /** The ring around a line box needs this share of light pixels to be filled from: text on a light background. */
    const val MIN_LIGHT_SHARE = 0.45

    /** The ring is this share of the line's size out from its box, at least [MIN_RING_MARGIN_PX]. */
    private const val RING_MARGIN = 0.25f

    private const val MIN_RING_MARGIN_PX = 2

    /** A fill passing this many line sizes squared has leaked: the fill stops there. */
    const val MAX_FILL_LINES = 30

    /** A fill more than this many times its text's box has leaked into a panel's background. */
    const val MAX_AREA_RATIO = 40

    /** Two parts of a fill are two bubbles when the widest path between them is under this share of the narrower one's width. */
    const val NECK_RATIO = 0.88

    /** Up to this share of its edge a part may border on the next one and still be a bubble by itself. */
    private const val MAX_OPEN = 0.45

    /** A line's fill must reach this share of the line's width and height around its centre: a background, not a gap beside it. */
    private const val MIN_SURROUND = 0.8

    // One line of the 1,036 shapes on 202 pages is over it with a light ground, at 0.57; the next is at 0.14
    private const val MIN_TAKEN_IN = 0.25

    /** Text further from its bubble's centre than this share of the bubble's size is not in a bubble. */
    const val MAX_CENTRE_OFFSET = 0.25

    /**
     * Text taller than this many times its shape's inner rectangle runs across
     * the shape: real bubbles in the regression set reach 1.05, the white of
     * the "Z" on *World God* page 25 1.32.
     */
    const val MAX_TEXT_OVERFLOW = 1.2

    /** A line this many times taller than wide is set vertically. */
    private const val VERTICAL_ASPECT = 1.5f

    /** A fill enclosing more than this share of art (not near a line) is a panel's background, not a bubble. */
    const val MAX_ART_SHARE = 0.05

    /** Pixels a bubble's shape is pulled in by, so its outline stays visible. */
    const val ERODE_PX = 2

    /** The traced outline is simplified to within this many pixels. */
    private const val OUTLINE_TOLERANCE = 1.0

    /** A shape with so much of it in another is that one found again. */
    private const val SAME_SHAPE = 0.9

    /** A power of two, for [Queue]. */
    private const val QUEUE_START = 4096

    // A pixel's label is its fill's number in two bytes
    private const val NO_FILL = '\u0000'
    private const val MOST_FILLS = 65_535

    /** Pairs further apart than this many line sizes are not measured: the layout never joins them. */
    private const val MAX_CHECKED_GAP = 2f

    /** The gap is measured this far in from each line, past descenders and accents. */
    private const val GAP_MARGIN = 0.15f

    /** A grey level this far from the lines' background is something else: ink, art, an outline. */
    const val UNLIKE_LEVELS = 90
}
