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
 * never goes into the bounding box's corners.
 */
data class BubbleShape(val outline: List<Int>, val inner: TextBox) {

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
 * a bubble. No model and no OpenCV; thresholds from the regression set
 * (`decisions.md`). Android-free, covered by `BubbleDetectorTest`, and by
 * `BubblePagesTest` on the local page images.
 */
object BubbleDetector {

    /**
     * Bump on any change to what [detect] returns: a threshold, a step, the
     * shape. The regression fixtures store its output under this number, and
     * the replay refuses another; rewrite them from the page images in the
     * same commit (`processes/verify.md`).
     */
    const val VERSION = 2

    fun detect(luma: Luma, lines: List<TextBox>): PageInk = analyze(luma, lines).ink

    /** Tuning notes, `BubblePagesTest` only. */
    internal var debug: ((String) -> Unit)? = null

    /** How one line's fill went, for tuning: `BubblePagesTest` prints it. */
    internal data class LineFill(val area: Int, val textArea: Int, val edge: Boolean, val leaked: Boolean)

    internal class Analysis(val ink: PageInk, val fills: List<LineFill?>, val lightShare: List<Double?>)

    internal fun analyze(luma: Luma, lines: List<TextBox>): Analysis {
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

        val labels = IntArray(size)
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

        val solids = fillOfLine.filterNotNull().distinct().filter { !fills[it - 1].leaked }
            .associateWith { solidOf(luma, labels, it, fills[it - 1]) }
            .filter { (id, solid) ->
                // A bubble encloses letters; a panel's background encloses art
                val fill = fills[id - 1]
                fill.artShare = artShare(luma, labels, id, solid, nearText)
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
        bubbleFill.indices.groupBy { bubbleFill[it] }.forEach { (id, held) ->
            if (id == null) return@forEach
            val solid = solids.getValue(id)
            val distance = distanceToOutline(solid.mask, solid.width, solid.height)
            for (lobe in lobes(solid, distance, held, lines, luma)) {
                val shape = shapeOf(lobe.mask, distance, solid, luma) ?: continue
                // Lettering is centred in its bubble; text off to one side lies on a panel's background
                val text = lobe.lines.map(lines::get).reduce(TextBox::union)
                val box = shape.box
                val offX =
                    kotlin.math.abs((text.left + text.right) - (box.left + box.right)) / 2.0 /
                        box.width.coerceAtLeast(1)
                val offY =
                    kotlin.math.abs((text.top + text.bottom) - (box.top + box.bottom)) / 2.0 /
                        box.height.coerceAtLeast(1)
                if (offX > MAX_CENTRE_OFFSET || offY > MAX_CENTRE_OFFSET) {
                    debug?.invoke("    off centre ${lobe.lines}: %.2f, %.2f".format(offX, offY))
                    continue
                }
                // A bubble is drawn round its lettering, so its rows fit inside it;
                // text far taller than the room inside runs across the shape,
                // as over the white of a sound effect's letter
                val overflow = textOverflow(lobe.lines.map(lines::get), text, shape.inner)
                if (overflow > MAX_TEXT_OVERFLOW) {
                    debug?.invoke("    text overflows ${lobe.lines}: %.2f".format(overflow))
                    continue
                }
                lobe.lines.forEach { bubbleOf[it] = bubbles.size }
                bubbles += shape
            }
        }
        val backgrounds = arrayOfNulls<Int>(lines.size)
        fun backgroundOf(line: Int) =
            backgrounds[line] ?: background(luma, lines[line], covered)?.also { backgrounds[line] = it }
        val ink = mutableSetOf<Pair<Int, Int>>()
        for (a in lines.indices) {
            if (bubbleOf[a] != null) continue
            for (b in a + 1 until lines.size) {
                if (bubbleOf[b] != null) continue
                if (inkBetween(luma, lines[a], lines[b], covered, { backgroundOf(a) }, { backgroundOf(b) }) ==
                    true
                ) {
                    ink += a to b
                }
            }
        }
        val stats = fillOfLine.map { id ->
            id?.let { fills[it - 1] }?.let { LineFill(it.area, it.textArea.toInt(), it.edge, it.leaked) }
        }
        // Numbered in the order of their first line, so a fixture reads top to bottom
        val order = bubbleOf.filterNotNull().distinct()
        val renumbered = bubbleOf.map { it?.let(order::indexOf) }
        return Analysis(PageInk(order.map(bubbles::get), renumbered, ink), stats, lightShare)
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
    private fun fillFor(luma: Luma, line: TextBox, labels: IntArray, fills: MutableList<Fill>, queue: Queue): Int? {
        val box = luma.clip(line) ?: return null
        val cap = maxFillArea(line)
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                val index = (y - luma.top) * luma.width + (x - luma.left)
                if (labels[index] == 0 && luma.atIndex(index) >= LIGHT) {
                    fills += fill(luma, labels, index, fills.size + 1, cap, queue)
                }
            }
        }
        val counts = HashMap<Int, Int>()
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                val label = labels[(y - luma.top) * luma.width + (x - luma.left)]
                if (label != 0) counts[label] = (counts[label] ?: 0) + 1
            }
        }
        val id = counts.maxByOrNull { it.value }?.key ?: return null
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

    /** A growing queue of pixel indices, shared by the fills so each does not allocate its own. */
    private class Queue {
        var items = IntArray(QUEUE_START)
    }

    /**
     * A 4-connected flood fill of light pixels from [start], labelling them
     * [id]: the whole light area, so each pixel is filled once however many
     * lines sit on one background. It has leaked when it passes [cap] pixels
     * or reaches the region's edge.
     */
    private fun fill(luma: Luma, labels: IntArray, start: Int, id: Int, cap: Int, queue: Queue): Fill {
        val width = luma.width
        val size = luma.width * luma.height
        var items = queue.items
        var head = 0
        var tail = 0
        labels[start] = id
        items[tail++] = start
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        while (head < tail) {
            val index = items[head++]
            val x = index % width
            val y = index / width
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (tail + 4 > items.size) items = items.copyOf(items.size * 2)
            if (x > 0) {
                val next = index - 1
                if (labels[next] == 0 && luma.atIndex(next) >= LIGHT) {
                    labels[next] = id
                    items[tail++] = next
                }
            }
            if (x < width - 1) {
                val next = index + 1
                if (labels[next] == 0 && luma.atIndex(next) >= LIGHT) {
                    labels[next] = id
                    items[tail++] = next
                }
            }
            if (index >= width) {
                val next = index - width
                if (labels[next] == 0 && luma.atIndex(next) >= LIGHT) {
                    labels[next] = id
                    items[tail++] = next
                }
            }
            if (index + width < size) {
                val next = index + width
                if (labels[next] == 0 && luma.atIndex(next) >= LIGHT) {
                    labels[next] = id
                    items[tail++] = next
                }
            }
        }
        queue.items = items
        val edge = minX == 0 || minY == 0 || maxX == width - 1 || maxY == luma.height - 1
        return Fill(tail, edge, minX, minY, maxX, maxY).apply { leaked = edge || tail > cap }
    }

    /** One bubble a fill holds: its [lines], and its pixels, over the solid's box. */
    private class Lobe(val lines: List<Int>, val mask: BooleanArray)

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
    private fun artShare(luma: Luma, labels: IntArray, id: Int, solid: Solid, nearText: ByteArray): Double {
        var art = 0
        var total = 0
        for (y in 0 until solid.height) {
            for (x in 0 until solid.width) {
                if (!solid.mask[y * solid.width + x]) continue
                total++
                val index = (y + solid.top) * luma.width + x + solid.left
                if (labels[index] != id && nearText[index].toInt() == 0) art++
            }
        }
        return if (total == 0) 0.0 else art.toDouble() / total
    }

    private fun solidOf(luma: Luma, labels: IntArray, id: Int, fill: Fill): Solid {
        val left = fill.minX
        val top = fill.minY
        val width = fill.maxX - fill.minX + 1
        val height = fill.maxY - fill.minY + 1
        val inFill = BooleanArray(width * height)
        for (y in 0 until height) {
            val offset = (y + top) * luma.width + left
            for (x in 0 until width) inFill[y * width + x] = labels[offset + x] == id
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
            Lobe(parts.flatMap { groups[it] }.sorted(), mask)
        }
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

    /** [held] grouped as [OcrLayout.canJoin] would join them, ignoring ink. */
    private fun groupsOf(held: List<Int>, lines: List<TextBox>): List<List<Int>> {
        val parent = IntArray(held.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (a in held.indices) {
            for (b in a + 1 until held.size) {
                if (OcrLayout.canJoin(lines[held[a]], lines[held[b]])) parent[root(a)] = root(b)
            }
        }
        return held.indices.groupBy(::root).values.map { group -> group.map(held::get) }
    }

    /**
     * A bubble's shape from its pixels: pulled in by [ERODE_PX] so the
     * bubble's outline stays visible, kept to its largest piece, traced round
     * and simplified to within a pixel; and the largest upright rectangle
     * inside it. Null when nothing is left.
     */
    private fun shapeOf(mask: BooleanArray, distance: IntArray, solid: Solid, luma: Luma): BubbleShape? {
        val width = solid.width
        val height = solid.height
        val inside = BooleanArray(width * height) { mask[it] && distance[it] > ERODE_PX * 3 }
        val piece = largestPiece(inside, width, height) ?: return null
        val inner = largestRectangle(piece, width, height) ?: return null
        val originX = solid.left + luma.left
        val originY = solid.top + luma.top
        val outline = simplify(trace(piece, width, height), width, OUTLINE_TOLERANCE)
            .flatMap { listOf(it % width + originX, it / width + originY) }
        if (outline.size < 6) return null
        return BubbleShape(
            outline,
            TextBox(inner.left + originX, inner.top + originY, inner.right + originX, inner.bottom + originY),
        )
    }

    /** The largest 4-connected piece of [mask], null when it is empty. */
    private fun largestPiece(mask: BooleanArray, width: Int, height: Int): BooleanArray? {
        val piece = IntArray(width * height)
        var queue = IntArray(QUEUE_START)
        var best = 0
        var bestSize = 0
        var pieces = 0
        for (start in mask.indices) {
            if (!mask[start] || piece[start] != 0) continue
            pieces++
            var head = 0
            var tail = 0
            piece[start] = pieces
            queue[tail++] = start
            fun push(next: Int) {
                if (!mask[next] || piece[next] != 0) return
                piece[next] = pieces
                if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
                queue[tail++] = next
            }
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                if (x > 0) push(index - 1)
                if (x < width - 1) push(index + 1)
                if (index >= width) push(index - width)
                if (index + width < mask.size) push(index + width)
            }
            if (tail > bestSize) {
                bestSize = tail
                best = pieces
            }
        }
        if (best == 0) return null
        return BooleanArray(mask.size) { piece[it] == best }
    }

    /**
     * The pixels round [mask]'s one piece, clockwise from its top-left pixel
     * (Moore neighbour tracing), as pixel indices.
     */
    private fun trace(mask: BooleanArray, width: Int, height: Int): List<Int> {
        val start = mask.indexOfFirst { it }
        if (start < 0) return emptyList()
        val dx = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val dy = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)
        fun on(x: Int, y: Int) = x in 0 until width && y in 0 until height && mask[y * width + x]
        val contour = mutableListOf(start)
        var x = start % width
        var y = start / width
        // Came from the west: the pixel left of the first one is outside
        var from = 0
        val limit = 8 * width * height + 8
        while (contour.size < limit) {
            var next = -1
            for (k in 1..8) {
                val d = (from + k) % 8
                if (!on(x + dx[d], y + dy[d])) continue
                // The neighbour checked before this one, outside, seen from the new pixel
                val previous = (d + 7) % 8
                val bx = dx[previous] - dx[d]
                val by = dy[previous] - dy[d]
                from = (0 until 8).first { dx[it] == bx && dy[it] == by }
                next = (y + dy[d]) * width + x + dx[d]
                break
            }
            if (next < 0) break
            // About to take the first step again: round once
            if (y * width + x == start && contour.size > 1 && next == contour[1]) break
            x = next % width
            y = next / width
            contour += next
        }
        if (contour.size > 1 && contour.last() == start) contour.removeAt(contour.size - 1)
        return contour
    }

    /**
     * [points] (pixel indices round a closed shape, [width] a row) with the
     * points dropped that lie within [tolerance] pixels of the line kept past
     * them (Douglas-Peucker, from the first point and the one farthest from it).
     */
    private fun simplify(points: List<Int>, width: Int, tolerance: Double): List<Int> {
        val n = points.size
        if (n <= 4) return points
        val xs = IntArray(n) { points[it] % width }
        val ys = IntArray(n) { points[it] / width }
        var far = 0
        var farthest = -1L
        for (i in 1 until n) {
            val ddx = (xs[i] - xs[0]).toLong()
            val ddy = (ys[i] - ys[0]).toLong()
            if (ddx * ddx + ddy * ddy > farthest) {
                farthest = ddx * ddx + ddy * ddy
                far = i
            }
        }
        val keep = BooleanArray(n)
        keep[0] = true
        keep[far] = true
        val stack = ArrayDeque<IntArray>()
        stack += intArrayOf(0, far)
        stack += intArrayOf(far, n)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            val ax = xs[a].toDouble()
            val ay = ys[a].toDouble()
            val bx = xs[b % n].toDouble()
            val by = ys[b % n].toDouble()
            val length = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
            var worst = -1.0
            var at = -1
            for (i in a + 1 until b) {
                val t = if (length ==
                    0.0
                ) {
                    0.0
                } else {
                    (((xs[i] - ax) * (bx - ax) + (ys[i] - ay) * (by - ay)) / length).coerceIn(0.0, 1.0)
                }
                val px = ax + t * (bx - ax) - xs[i]
                val py = ay + t * (by - ay) - ys[i]
                val off = kotlin.math.sqrt(px * px + py * py)
                if (off > worst) {
                    worst = off
                    at = i
                }
            }
            if (worst > tolerance) {
                keep[at] = true
                stack += intArrayOf(a, at)
                stack += intArrayOf(at, b)
            }
        }
        return points.filterIndexed { index, _ -> keep[index] }
    }

    /**
     * The largest-area upright rectangle of [mask]'s pixels, in mask
     * coordinates: for each row, the heights of the runs of pixels above, and
     * the widest rectangle under that skyline (a stack, linear in the pixels).
     */
    private fun largestRectangle(mask: BooleanArray, width: Int, height: Int): TextBox? {
        val heights = IntArray(width)
        val stack = IntArray(width + 1)
        var best: TextBox? = null
        var bestArea = 0L
        for (y in 0 until height) {
            for (x in 0 until width) heights[x] = if (mask[y * width + x]) heights[x] + 1 else 0
            var top = 0
            for (x in 0..width) {
                val h = if (x == width) 0 else heights[x]
                while (top > 0 && heights[stack[top - 1]] >= h) {
                    val tall = heights[stack[--top]]
                    val left = if (top == 0) 0 else stack[top - 1] + 1
                    val area = tall.toLong() * (x - left)
                    if (tall > 0 && area > bestArea) {
                        bestArea = area
                        best = TextBox(left, y - tall + 1, x, y + 1)
                    }
                }
                stack[top++] = x
            }
        }
        return best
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

    /** A line's fill must reach this share of the line's width and height around its centre: a background, not a gap beside it. */
    private const val MIN_SURROUND = 0.8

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

    private const val QUEUE_START = 4096

    /** Pairs further apart than this many line sizes are not measured: the layout never joins them. */
    private const val MAX_CHECKED_GAP = 2f

    /** The gap is measured this far in from each line, past descenders and accents. */
    private const val GAP_MARGIN = 0.15f

    /** A grey level this far from the lines' background is something else: ink, art, an outline. */
    const val UNLIKE_LEVELS = 90
}
