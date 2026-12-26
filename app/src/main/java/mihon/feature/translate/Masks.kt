package mihon.feature.translate

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Some of a page's pixels: those of [box] set in [bits], row by row. Compared by identity, as it never changes. */
class PixelMask private constructor(val box: TextBox, private val bits: BitSet) {

    /** [on]: [box]'s pixels, row by row. */
    constructor(box: TextBox, on: BooleanArray) : this(
        box,
        BitSet(on.size).also { bits -> on.indices.forEach { if (on[it]) bits.set(it) } },
    )

    /** Whether the page's pixel ([x], [y]) is one of them. */
    fun at(x: Int, y: Int): Boolean =
        x in box.left until box.right && y in box.top until box.bottom &&
            bits[(y - box.top) * box.width + x - box.left]

    val isEmpty: Boolean get() = bits.isEmpty

    /** How many pixels it has. */
    val count: Int get() = bits.cardinality()

    /** One byte a pixel, 255 where set, [stride] bytes a row: an alpha bitmap's pixels. */
    fun toAlpha(stride: Int): ByteArray {
        val alpha = ByteArray(stride * box.height)
        var index = bits.nextSetBit(0)
        while (index >= 0) {
            alpha[index / box.width * stride + index % box.width] = -1
            index = bits.nextSetBit(index + 1)
        }
        return alpha
    }
}

/**
 * Arithmetic on pixel masks, `width` × `height` booleans row by row, that the
 * bubble searches share: pieces, distances, outlines and what fits inside.
 */
internal object Masks {

    /** One pixel in what [distances] returns. */
    const val PIXEL = 1000
    private const val STRAIGHT = 1000
    private const val DIAGONAL = 1400
    private const val KNIGHT = 2197

    /**
     * Each pixel's distance to the nearest one of [near], in thousandths of a
     * pixel (OpenCV's 5 × 5 chamfer for the Euclidean distance, which the
     * thresholds were measured with). With [edgeCounts] the pixels just past
     * the picture's edge are such ones too.
     */
    fun distances(near: BooleanArray, width: Int, height: Int, edgeCounts: Boolean): IntArray =
        IntArray(width * height).also { distancesOf(near, width, height, edgeCounts, 0, height, 0, it) }

    /**
     * The same on several threads, for a whole page: right up to [most], and more than
     * that wherever it is more. A part of the rows is enough for it, with as many more
     * above and below as a pixel [most] away may be. Not for work of [SideBySide]'s own.
     */
    fun distancesUpTo(most: Int, near: BooleanArray, width: Int, height: Int, edgeCounts: Boolean): IntArray {
        val rows = height / SideBySide.THREADS + 1
        val all = IntArray(width * height)
        SideBySide.map((0 until height step rows).toList()) { from ->
            distancesOf(near, width, height, edgeCounts, from, minOf(from + rows, height), most / PIXEL + 1, all)
        }
        return all
    }

    /** Of the rows from [from] to before [to], and [more] either side for them, into [into]. */
    private fun distancesOf(
        near: BooleanArray,
        width: Int,
        height: Int,
        edgeCounts: Boolean,
        from: Int,
        to: Int,
        more: Int,
        into: IntArray,
    ) {
        val top = maxOf(from - more, 0)
        val bottom = minOf(to + more, height)
        // Two pixels of margin all round, so no neighbour needs a bounds check
        val stride = width + 4
        val far = Int.MAX_VALUE / 2
        val distance = IntArray(stride * (bottom - top + 4)) { far }
        if (edgeCounts) {
            if (top == 0) distance.fill(0, stride + 1, stride + width + 3)
            if (bottom == height) (bottom - top + 2).let { distance.fill(0, it * stride + 1, it * stride + width + 3) }
            for (row in 2 until bottom - top + 2) {
                distance[row * stride + 1] = 0
                distance[row * stride + width + 2] = 0
            }
        }
        for (y in top until bottom) {
            var at = (y - top + 2) * stride + 2
            for (x in y * width until (y + 1) * width) {
                if (near[x]) {
                    distance[at] = 0
                } else {
                    var d = far
                    d = minOf(d, distance[at - 1] + STRAIGHT, distance[at - stride] + STRAIGHT)
                    d = minOf(d, distance[at - stride - 1] + DIAGONAL, distance[at - stride + 1] + DIAGONAL)
                    d = minOf(d, distance[at - stride - 2] + KNIGHT, distance[at - stride + 2] + KNIGHT)
                    d = minOf(d, distance[at - 2 * stride - 1] + KNIGHT, distance[at - 2 * stride + 1] + KNIGHT)
                    distance[at] = d
                }
                at++
            }
        }
        for (y in bottom - 1 downTo from) {
            var at = (y - top + 2) * stride + width + 1
            for (x in (y + 1) * width - 1 downTo y * width) {
                var d = distance[at]
                if (d > 0) {
                    d = minOf(d, distance[at + 1] + STRAIGHT, distance[at + stride] + STRAIGHT)
                    d = minOf(d, distance[at + stride + 1] + DIAGONAL, distance[at + stride - 1] + DIAGONAL)
                    d = minOf(d, distance[at + stride + 2] + KNIGHT, distance[at + stride - 2] + KNIGHT)
                    d = minOf(d, distance[at + 2 * stride + 1] + KNIGHT, distance[at + 2 * stride - 1] + KNIGHT)
                    distance[at] = d
                }
                if (y < to) into[x] = d
                at--
            }
        }
    }

    /** [mask] with its holes filled: all but what the picture's edge reaches without crossing it. */
    fun filled(mask: BooleanArray, width: Int, height: Int): BooleanArray {
        val gaps = Runs(mask, width, height, value = false, byCorners = false)
        val isOutside = BooleanArray(gaps.count)
        gaps.forEach { run, y, from, to ->
            if (y == 0 || y == height - 1 || from == 0 || to == width) isOutside[gaps.rootOf(run)] = true
        }
        val filled = BooleanArray(mask.size) { true }
        gaps.forEach { run, y, from, to ->
            if (isOutside[gaps.rootOf(run)]) filled.fill(false, y * width + from, y * width + to)
        }
        return filled
    }

    /** The area of the convex hull round the pixel centres of [mask]. */
    fun hullArea(mask: BooleanArray, width: Int, height: Int): Double {
        // Only a row's first and last pixels can be on it
        val firsts = IntArray(height) { y ->
            var x = 0
            while (x < width && !mask[y * width + x]) x++
            x
        }
        val lasts = IntArray(height) { y ->
            var x = width - 1
            while (x >= 0 && !mask[y * width + x]) x--
            x
        }
        return hullArea(firsts, lasts)
    }

    /** The same from each row's first and last pixel; the last before the first in an empty row. */
    fun hullArea(firsts: IntArray, lasts: IntArray): Double {
        val height = firsts.size
        val lefts = IntArray(2 * height)
        val rights = IntArray(2 * height)
        var leftCount = 0
        var rightCount = 0
        fun IntArray.add(count: Int, x: Int, y: Int, side: Int): Int {
            var kept = count
            while (kept > 1) {
                val ax = this[2 * kept - 4].toLong()
                val ay = this[2 * kept - 3].toLong()
                val bx = this[2 * kept - 2]
                val by = this[2 * kept - 1]
                val turn = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
                if (turn * side < 0) break
                kept--
            }
            this[2 * kept] = x
            this[2 * kept + 1] = y
            return kept + 1
        }
        for (y in 0 until height) {
            if (lasts[y] < firsts[y]) continue
            leftCount = lefts.add(leftCount, firsts[y], y, side = 1)
            rightCount = rights.add(rightCount, lasts[y], y, side = -1)
        }
        // Up the left side and down the right one
        var twice = 0L
        fun x(i: Int) = if (i < rightCount) rights[2 * i] else lefts[2 * (leftCount - 1 - (i - rightCount))]
        fun y(i: Int) = if (i < rightCount) rights[2 * i + 1] else lefts[2 * (leftCount - 1 - (i - rightCount)) + 1]
        val count = leftCount + rightCount
        for (i in 0 until count) {
            val next = (i + 1) % count
            twice += x(i).toLong() * y(next) - x(next).toLong() * y(i)
        }
        return abs(twice) / 2.0
    }

    /** The pixels inside [polygon] (x, y pairs), its border included, over a picture whose origin is ([left], [top]). */
    fun ofPolygon(polygon: List<Int>, left: Int, top: Int, width: Int, height: Int): BooleanArray =
        BooleanArray(width * height).also { mask ->
            val points = FloatArray(polygon.size) { polygon[it] - if (it % 2 == 0) left.toFloat() else top.toFloat() }
            paint(mask, width, height, points, true)
        }

    /** Sets what of [mask] lies inside [polygon] (x, y pairs), its border included, to [value]. */
    fun paint(mask: BooleanArray, width: Int, height: Int, polygon: FloatArray, value: Boolean) {
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (i in 1 until polygon.size step 2) {
            top = minOf(top, polygon[i])
            bottom = maxOf(bottom, polygon[i])
        }
        for (y in ceil(top).toInt().coerceAtLeast(0)..floor(bottom).toInt().coerceAtMost(height - 1)) {
            // Just off the row, so that a corner on it does not count twice
            for (off in floatArrayOf(0.01f, -0.01f)) {
                for (span in insideAt(polygon, y + off)) {
                    val from = ceil(span.start - 0.02f).toInt().coerceAtLeast(0)
                    val to = floor(span.endInclusive + 0.02f).toInt().coerceAtMost(width - 1)
                    for (x in from..to) mask[y * width + x] = value
                }
            }
        }
    }

    /** The stretches of row [y] inside [polygon], by the even-odd rule. */
    fun insideAt(polygon: FloatArray, y: Float): List<ClosedFloatingPointRange<Float>> {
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

    /** The area inside [polygon] (x, y pairs). */
    fun areaOf(polygon: FloatArray): Float {
        var twice = 0f
        for (i in polygon.indices step 2) {
            val next = (i + 2) % polygon.size
            twice += polygon[i] * polygon[next + 1] - polygon[next] * polygon[i + 1]
        }
        return abs(twice) / 2
    }

    /** [mask] grown [by] pixels to every side, corners too. */
    fun grown(mask: BooleanArray, width: Int, height: Int, by: Int): BooleanArray {
        // Along the rows, then down the columns: how many rows since the last one set, and until the next
        val along = BooleanArray(mask.size)
        for (y in 0 until height) {
            val row = y * width
            var done = 0
            var x = 0
            while (x < width) {
                if (!mask[row + x]) {
                    x++
                    continue
                }
                val start = maxOf(x - by, done)
                while (x < width && mask[row + x]) x++
                done = minOf(x + by, width)
                along.fill(true, row + start, row + done)
            }
        }
        // All columns at once, a row at a time: that is how the pixels lie in memory
        val grown = BooleanArray(mask.size)
        val reaches = IntArray(width) { -1 }
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (along[row + x]) reaches[x] = y + by
                if (y <= reaches[x]) grown[row + x] = true
            }
        }
        reaches.fill(height)
        for (y in height - 1 downTo 0) {
            val row = y * width
            for (x in 0 until width) {
                if (along[row + x]) reaches[x] = y - by
                if (y >= reaches[x]) grown[row + x] = true
            }
        }
        return grown
    }

    /** The 8-connected pieces of a mask: [of] each pixel, -1 outside any, and the bounds of each. */
    class Pieces(val of: IntArray, val boxes: List<TextBox>)

    /** The pieces of [mask], corners touching counted as joined, in the order their first pixels are read in. */
    fun pieces(mask: BooleanArray, width: Int, height: Int): Pieces {
        val runs = Runs(mask, width, height, value = true, byCorners = true)
        val piece = IntArray(mask.size) { -1 }
        val numbers = IntArray(runs.count)
        val bounds = mutableListOf<IntArray>()
        runs.forEach { run, y, from, to ->
            val root = runs.rootOf(run)
            if (root == run) {
                numbers[run] = bounds.size
                bounds += intArrayOf(from, y, to, y + 1)
            }
            val number = numbers[root]
            piece.fill(number, y * width + from, y * width + to)
            val box = bounds[number]
            box[0] = minOf(box[0], from)
            box[2] = maxOf(box[2], to)
            box[3] = y + 1
        }
        return Pieces(piece, bounds.map { (left, top, right, bottom) -> TextBox(left, top, right, bottom) })
    }

    /** The largest 4-connected piece of [mask], the first of those as large; null when it is empty. */
    fun largestPiece(mask: BooleanArray, width: Int, height: Int): BooleanArray? {
        val runs = Runs(mask, width, height, value = true, byCorners = false)
        if (runs.count == 0) return null
        val sizes = IntArray(runs.count)
        runs.forEach { run, _, from, to -> sizes[runs.rootOf(run)] += to - from }
        var best = 0
        for (root in sizes.indices) if (sizes[root] > sizes[best]) best = root
        val largest = BooleanArray(mask.size)
        runs.forEach { run, y, from, to ->
            if (runs.rootOf(run) == best) largest.fill(true, y * width + from, y * width + to)
        }
        return largest
    }

    /**
     * The runs of [value] in a mask's rows, and which belong together: those of two
     * rows that touch, with [byCorners] at a corner too. Far fewer than the pixels are.
     */
    private class Runs(mask: BooleanArray, width: Int, private val height: Int, value: Boolean, byCorners: Boolean) {
        private var starts = IntArray(1024)
        private var ends = IntArray(1024)
        private var parents = IntArray(1024)
        private val rows = IntArray(height + 1)
        val count: Int

        init {
            // How far apart two may be and still touch
            val gap = if (byCorners) 0 else 1
            var count = 0
            for (y in 0 until height) {
                val row = y * width
                var above = if (y == 0) 0 else rows[y - 1]
                var x = 0
                while (x < width) {
                    if (mask[row + x] != value) {
                        x++
                        continue
                    }
                    val start = x
                    while (x < width && mask[row + x] == value) x++
                    if (count == starts.size) {
                        starts = starts.copyOf(count * 2)
                        ends = ends.copyOf(count * 2)
                        parents = parents.copyOf(count * 2)
                    }
                    starts[count] = start
                    ends[count] = x
                    parents[count] = count
                    while (above < rows[y] && ends[above] < start + gap) above++
                    var touching = above
                    while (touching < rows[y] && starts[touching] <= x - gap) {
                        // The earlier of two roots stays: it has the piece's first pixel
                        val one = rootOf(touching)
                        val other = rootOf(count)
                        if (one < other) parents[other] = one else parents[one] = other
                        touching++
                    }
                    count++
                }
                rows[y + 1] = count
            }
            this.count = count
        }

        /** The first run of the piece [run] is of. */
        fun rootOf(run: Int): Int {
            var root = run
            while (parents[root] != root) {
                parents[root] = parents[parents[root]]
                root = parents[root]
            }
            return root
        }

        /** Each run in order: its number, its row, and from which to before which pixel it goes. */
        inline fun forEach(visit: (run: Int, y: Int, from: Int, to: Int) -> Unit) {
            for (y in 0 until height) {
                for (run in rows[y] until rows[y + 1]) visit(run, y, starts[run], ends[run])
            }
        }
    }

    /**
     * The pixels round [mask]'s one piece, clockwise from its top-left pixel
     * (Moore neighbour tracing), as pixel indices.
     */
    fun trace(mask: BooleanArray, width: Int, height: Int): List<Int> {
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
    fun simplify(points: List<Int>, width: Int, tolerance: Double): List<Int> {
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
    fun largestRectangle(mask: BooleanArray, width: Int, height: Int): TextBox? {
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
}
