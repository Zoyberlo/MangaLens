package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A place that looks like a line of text to [RegionReader]: its [corners], x, y
 * pairs clockwise from where the text starts, and how sure of it the model is.
 */
class TextRegion(val corners: List<Float>, val score: Float) {

    val box: TextBox = boxAround(corners)

    /** The same in a picture that begins [by] pixels further up. */
    fun movedDown(by: Int) = TextRegion(corners.mapIndexed { index, at -> if (index % 2 == 0) at else at + by }, score)

    /** The corners of the letters alone: the model's region goes past them, on every side alike. */
    val textCorners: List<Float> = run {
        val room = AROUND_TEXT * hypot(corners[6] - corners[0], corners[7] - corners[1])
        val length = hypot(corners[2] - corners[0], corners[3] - corners[1]).coerceAtLeast(1f)
        val alongX = (corners[2] - corners[0]) / length * room
        val alongY = (corners[3] - corners[1]) / length * room
        // Each corner inwards: along the text, and at right angles to it
        listOf(
            corners[0] + alongX - alongY,
            corners[1] + alongY + alongX,
            corners[2] - alongX - alongY,
            corners[3] - alongY + alongX,
            corners[4] - alongX + alongY,
            corners[5] - alongY - alongX,
            corners[6] + alongX + alongY,
            corners[7] + alongY - alongX,
        )
    }

    /** The box round the letters, to put in the place of an ML Kit line's. */
    val textBox: TextBox = boxAround(textCorners)

    private companion object {
        /** In the region's heights. */
        const val AROUND_TEXT = 0.15f

        fun boxAround(corners: List<Float>) = TextBox(
            min(min(corners[0], corners[2]), min(corners[4], corners[6])).roundToInt(),
            min(min(corners[1], corners[3]), min(corners[5], corners[7])).roundToInt(),
            max(max(corners[0], corners[2]), max(corners[4], corners[6])).roundToInt(),
            max(max(corners[1], corners[3]), max(corners[5], corners[7])).roundToInt(),
        )
    }
}

/** This box without what lies past the edges of a [width] × [height] page; null when nothing is left. */
internal fun TextBox.within(width: Int, height: Int): TextBox? = TextBox(
    left.coerceAtLeast(0),
    top.coerceAtLeast(0),
    right.coerceAtMost(width),
    bottom.coerceAtMost(height),
).takeIf { it.width > 0 && it.height > 0 }

/**
 * From the text finder's map, how likely each pixel is text, to the lines on the
 * page: PaddleOCR's own steps and numbers for PP-OCRv6. Android-free and without
 * the model; covered by `TextRegionsTest`.
 */
object TextRegions {

    /**
     * The [height] rows of [width] probabilities in [map], as regions of a
     * picture [scaleX] and [scaleY] times as large.
     */
    fun decode(map: FloatArray, width: Int, height: Int, scaleX: Float, scaleY: Float): List<TextRegion> {
        val regions = mutableListOf<TextRegion>()
        val seen = BooleanArray(width * height)
        val queue = IntArray(width * height)
        // The leftmost and rightmost pixel of a piece in each row: all its outline can turn on
        val lefts = IntArray(height)
        val rights = IntArray(height)
        for (start in map.indices) {
            if (seen[start] || map[start] <= THRESHOLD) continue
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            val top = start / width
            var bottom = top
            lefts[top] = start % width
            rights[top] = lefts[top]
            var head = 0
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                if (y > bottom) {
                    bottom = y
                    lefts[y] = x
                    rights[y] = x
                } else {
                    lefts[y] = min(lefts[y], x)
                    rights[y] = max(rights[y], x)
                }
                for (ny in max(y - 1, 0)..min(y + 1, height - 1)) {
                    for (nx in max(x - 1, 0)..min(x + 1, width - 1)) {
                        val next = ny * width + nx
                        if (seen[next] || map[next] <= THRESHOLD) continue
                        seen[next] = true
                        queue[tail++] = next
                    }
                }
            }
            val outline = (top..bottom).flatMap { y ->
                listOf(floatArrayOf(lefts[y].toFloat(), y.toFloat()), floatArrayOf(rights[y].toFloat(), y.toFloat()))
            }
            val rectangle = smallestAround(outline) ?: continue
            if (min(rectangle.width, rectangle.height) < MIN_SIDE_PX) continue
            val score = rectangle.meanOf(map, width, height)
            if (score < MIN_SCORE) continue
            regions += TextRegion(rectangle.grown().corners(scaleX, scaleY), score)
        }
        return regions
    }

    /** [regions] without those that lie, over 60% of their area, in a larger one. */
    fun withoutDoubles(regions: List<TextRegion>): List<TextRegion> {
        val kept = mutableListOf<TextRegion>()
        for (region in regions.sortedByDescending { it.box.area }) {
            if (kept.none { it.box.overlapWith(region.box) > MAX_INSIDE * region.box.area }) kept += region
        }
        return kept
    }

    internal val TextBox.area: Double get() = width.toDouble() * height

    /** How many pixels [other] has in common with this box. */
    internal fun TextBox.overlapWith(other: TextBox): Double =
        (min(right, other.right) - max(left, other.left)).coerceAtLeast(0).toDouble() *
            (min(bottom, other.bottom) - max(top, other.top)).coerceAtLeast(0)

    /** A turned rectangle: its centre, its sides, and the direction its [width] runs in, one long. */
    private class Rectangle(
        val centreX: Float,
        val centreY: Float,
        val width: Float,
        val height: Float,
        val alongX: Float,
        val alongY: Float,
    ) {
        /** The map holds a line's core only: the text round it reaches so much further on every side. */
        fun grown(): Rectangle {
            val room = GROWTH * width * height / (2 * (width + height))
            return Rectangle(centreX, centreY, width + 2 * room, height + 2 * room, alongX, alongY)
        }

        fun meanOf(map: FloatArray, mapWidth: Int, mapHeight: Int): Float {
            val reachX = (abs(alongX) * width + abs(alongY) * height) / 2
            val reachY = (abs(alongY) * width + abs(alongX) * height) / 2
            var sum = 0.0
            var count = 0
            for (y in max(floor(centreY - reachY).toInt(), 0)..min((centreY + reachY).toInt() + 1, mapHeight - 1)) {
                for (x in max(floor(centreX - reachX).toInt(), 0)..min((centreX + reachX).toInt() + 1, mapWidth - 1)) {
                    val along = (x - centreX) * alongX + (y - centreY) * alongY
                    val across = (y - centreY) * alongX - (x - centreX) * alongY
                    if (abs(along) > width / 2 + EDGE || abs(across) > height / 2 + EDGE) continue
                    sum += map[y * mapWidth + x]
                    count++
                }
            }
            return if (count == 0) 0f else (sum / count).toFloat()
        }

        /** The corners on the page, clockwise, from the one closest to its top left. */
        fun corners(scaleX: Float, scaleY: Float): List<Float> {
            val halfX = alongX * width / 2 to alongY * width / 2
            val halfY = -alongY * height / 2 to alongX * height / 2
            val points = listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).map { (along, across) ->
                floatArrayOf(
                    (centreX + along * halfX.first + across * halfY.first) * scaleX,
                    (centreY + along * halfX.second + across * halfY.second) * scaleY,
                )
            }
            val middleX = centreX * scaleX
            val middleY = centreY * scaleY
            val clockwise = points.sortedBy { atan2(it[1] - middleY, it[0] - middleX) }
            val first = clockwise.indices.minBy { clockwise[it][0] + clockwise[it][1] }
            return (clockwise.drop(first) + clockwise.take(first)).flatMap { it.toList() }
        }
    }

    /** The smallest rectangle round [points], given row by row from the top: one of its sides lies on their hull. */
    private fun smallestAround(points: List<FloatArray>): Rectangle? {
        val hull = hullOf(points)
        if (hull.size < 3) return null
        var smallest: Rectangle? = null
        for (index in hull.indices) {
            val from = hull[index]
            val to = hull[(index + 1) % hull.size]
            val length = hypot(to[0] - from[0], to[1] - from[1])
            if (length == 0f) continue
            val alongX = (to[0] - from[0]) / length
            val alongY = (to[1] - from[1]) / length
            var left = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (point in hull) {
                val along = point[0] * alongX + point[1] * alongY
                val across = point[1] * alongX - point[0] * alongY
                left = min(left, along)
                right = max(right, along)
                top = min(top, across)
                bottom = max(bottom, across)
            }
            if (smallest != null && (right - left) * (bottom - top) >= smallest.width * smallest.height) continue
            val along = (left + right) / 2
            val across = (top + bottom) / 2
            smallest = Rectangle(
                centreX = along * alongX - across * alongY,
                centreY = along * alongY + across * alongX,
                width = right - left,
                height = bottom - top,
                alongX = alongX,
                alongY = alongY,
            )
        }
        return smallest
    }

    /** The convex hull of [points], in order round it (Andrew's monotone chain). */
    private fun hullOf(points: List<FloatArray>): List<FloatArray> {
        val sorted = points.sortedWith(compareBy({ it[0] }, { it[1] }))
        fun chain(points: List<FloatArray>): List<FloatArray> {
            val chain = mutableListOf<FloatArray>()
            for (point in points) {
                while (chain.size >= 2 && turn(chain[chain.size - 2], chain.last(), point) <= 0) {
                    chain.removeAt(chain.lastIndex)
                }
                chain += point
            }
            return chain.dropLast(1)
        }
        return chain(sorted) + chain(sorted.asReversed())
    }

    private fun turn(a: FloatArray, b: FloatArray, c: FloatArray) =
        (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])

    // From the model's inference.yml
    private const val THRESHOLD = 0.2f
    private const val MIN_SCORE = 0.45f
    private const val GROWTH = 1.4f

    private const val MIN_SIDE_PX = 3
    private const val MAX_INSIDE = 0.6
    private const val EDGE = 0.01f
}
