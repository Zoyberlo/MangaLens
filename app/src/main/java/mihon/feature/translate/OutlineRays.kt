package mihon.feature.translate

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A last look for the bubble round a text that neither the flood fill nor [BubbleSearch] found one for: its inside is
 * not of one level, for art or a panel's edge shows through it, or it is hatched. What is left to go by is the outline.
 *
 * Rays go out from the text's middle. On each, a thin line is what is darker than both its sides, and an edge is where
 * light ends and dark begins. The best closed way from ray to ray along them is the outline when it is hardly broken,
 * stronger than what else is drawn inside it, has the text in its middle and runs as an oval does: a panel's corners and
 * whatever is made up of pieces of the art don't. And the ground round the text has to be light all over, or dark: a
 * translation can't be read on both. Pure; covered by `OutlineRaysTest`.
 */
internal object OutlineRays {

    /** A bubble's [shape], and the [lines] in it, by index. */
    class Found(val lines: List<Int>, val shape: BubbleShape)

    /**
     * The bubble round the [block], some of the [lines]; null when there is none. Of the [others], blocks that have no
     * bubble either, it holds those that lie in it whole: one text may come as two for a box too low. Not a note
     * written across the outline.
     */
    fun find(
        luma: Luma,
        lines: List<TextBox>,
        block: List<Int>,
        others: List<List<Int>>,
        debug: ((String) -> Unit)? = null,
    ): Found? {
        val own = block.map(lines::get)
        val text = own.reduce(TextBox::union)
        val size = own.map { min(it.width, it.height) }.sorted()[own.size / 2].coerceIn(MIN_SIZE, MAX_SIZE)
        val rays = Rays(luma, text, size)
        val way = rays.outline(debug) ?: return null

        val outline = way.flatMap { (x, y) -> listOf(x, y) }
        val box = BubbleShape(outline, text).box
        val mask = Masks.ofPolygon(outline, box.left, box.top, box.width, box.height)
        fun isIn(x: Int, y: Int) =
            x >= box.left && x < box.right && y >= box.top && y < box.bottom &&
                mask[(y - box.top) * box.width + x - box.left]

        val within = others.filter {
            it != block &&
                it.all { line -> lines[line].corners().all { (x, y) -> isIn(x, y) } }
        }
        val held = listOf((block + within.flatten()).sorted(), block).firstOrNull { held ->
            rays.isInTheMiddle(held.map(lines::get).reduce(TextBox::union), MOST_OFF)
        } ?: return null
        val whole = held.map(lines::get).reduce(TextBox::union)
        // One without a gap, and the text right in the middle, may be a little rougher
        val isSure = rays.seen >= WHOLE && rays.isInTheMiddle(whole, IN_THE_MIDDLE)
        debug?.invoke("    rays $text: holds $held${if (isSure) ", surely" else ""}")
        if (rays.rough > if (isSure) MOST_ROUGH_WHOLE else MOST_ROUGH) return null

        // As far as a translation larger than the original may reach
        val sideways = max(size.toFloat(), NEAR * whole.width).toInt()
        val upAndDown = max(size.toFloat(), NEAR * whole.height).toInt()
        val rim = (RIM * size).toInt() + 1
        val beside = max(2, (ROOM * size).toInt())
        val round = IntArray(256)
        for (y in whole.top - upAndDown until whole.bottom + upAndDown step 2) {
            for (x in whole.left - sideways until whole.right + sideways step 2) {
                if (!isIn(x - rim, y) || !isIn(x + rim, y) || !isIn(x, y - rim) || !isIn(x, y + rim)) continue
                val isLetters = held.any { line ->
                    val at = lines[line]
                    x >= at.left - beside && x < at.right + beside && y >= at.top - beside && y < at.bottom + beside
                }
                if (!isLetters) round[luma.at(x, y)]++
            }
        }
        val (darkest, lightest) = levelAt(round, FEW) to levelAt(round, 1 - FEW)
        debug?.invoke("    rays $text: round it $darkest to $lightest")
        if (darkest < LIGHT && lightest > DARK) return null

        val inner = Masks.largestRectangle(mask, box.width, box.height) ?: return null
        val room = TextBox(inner.left + box.left, inner.top + box.top, inner.right + box.left, inner.bottom + box.top)
        return Found(held, BubbleShape(outline, room, second = true, isSeeThrough = true))
    }

    /** What is seen on the rays from the middle of [text], whose letters are [size] tall. */
    private class Rays(private val luma: Luma, text: TextBox, private val size: Int) {
        private val middleX = (text.left + text.right) / 2f
        private val middleY = (text.top + text.bottom) / 2f
        private val far = min(FAR * max(text.width, text.height) / 2 + FAR_LINES * size, MOST).toInt()
        private val beside = max(3, (BESIDE * size).roundToInt())

        /** Where each ray leaves the text, and where the picture. */
        private val begins = IntArray(RAYS) { ray -> leaves(ray, text) }
        private val ends = IntArray(RAYS) { ray ->
            (0 until far).firstOrNull { at -> !luma.holds(x(ray, at), y(ray, at)) } ?: far
        }

        /** How strong a line or an edge there is at each place of each ray. */
        private val strengths = IntArray(RAYS * far)

        // The outline's box, even where it leaves the picture
        private var left = 0f
        private var top = 0f
        private var right = 0f
        private var bottom = 0f

        /** How many of the rays see the outline, and how far from smooth it is. */
        var seen = 0.0
            private set
        var rough = 0.0
            private set

        private fun x(ray: Int, at: Int) = (middleX + COS[ray] * at).roundToInt()

        private fun y(ray: Int, at: Int) = (middleY + SIN[ray] * at).roundToInt()

        private fun leaves(ray: Int, text: TextBox): Int {
            val room = ROOM * size
            val across = if (abs(COS[ray]) < 1e-6f) Float.MAX_VALUE else (text.width / 2f + room) / abs(COS[ray])
            val down = if (abs(SIN[ray]) < 1e-6f) Float.MAX_VALUE else (text.height / 2f + room) / abs(SIN[ray])
            return min(across, down).toInt()
        }

        /** Whether the middle of [text] is off the outline's by no more than [most] of its size. */
        fun isInTheMiddle(text: TextBox, most: Float) =
            abs(text.left + text.right - left - right) / 2 <= most * (right - left) &&
                abs(text.top + text.bottom - top - bottom) / 2 <= most * (bottom - top)

        /** The outline, as a point inside its stroke on each ray; null when what there is, is none. */
        fun outline(debug: ((String) -> Unit)?): List<Pair<Int, Int>>? {
            if (far <= begins.max() + 2 * beside) return null
            look()
            val way = closedWay(strengths, far, step = max(3, (STEP * size).toInt())) ?: return null

            fun strength(ray: Int) = strengths[ray * far + way[ray]]
            // Where the picture ends before the way does, a line can't be asked for
            val asked = (0 until RAYS).filter { ray -> way[ray] + beside < ends[ray] }
            val seeing = asked.filter { strength(it) > 0 }
            if (asked.size < LEAST_ASKED * RAYS || seeing.size < LEAST_SEEN * asked.size) return null
            var gap = 0
            var run = 0
            for (at in 0 until 2 * asked.size) {
                run = if (strength(asked[at % asked.size]) > 0) 0 else run + 1
                gap = max(gap, run)
            }
            val own = seeing.map(::strength).sorted()[seeing.size / 2]
            val inside = strongInside(way)
            seen = seeing.size.toDouble() / asked.size
            measure(way)
            val note = "seen ${seeing.size} of ${asked.size}, gap $gap, rough %.4f, $own against $inside".format(rough)
            debug?.invoke("    rays from ${middleX.toInt()}, ${middleY.toInt()}: $note")
            if (gap > MOST_GAP * RAYS || rough > MOST_ROUGH_WHOLE || own < STRONGER * inside) return null

            return (0 until RAYS).map { ray ->
                fun level(at: Int) = luma.at(
                    x(ray, at).coerceIn(luma.left, luma.right - 1),
                    y(ray, at).coerceIn(luma.top, luma.bottom - 1),
                )
                val ground = level(way[ray] - beside)
                val stroke = (0 until beside).firstOrNull { level(way[ray] - it) > ground - LEAST_DEPTH } ?: beside
                val at = way[ray] - stroke - EDGE
                x(ray, at).coerceIn(luma.left, luma.right - 1) to y(ray, at).coerceIn(luma.top, luma.bottom - 1)
            }
        }

        private fun look() {
            val levels = IntArray(far)
            for (ray in 0 until RAYS) {
                for (at in 0 until ends[ray]) levels[at] = luma.at(x(ray, at), y(ray, at))
                for (at in max(begins[ray], beside) until ends[ray] - beside) {
                    val (inside, outside) = levels[at - beside] to levels[at + beside]
                    val stroke = min(inside, outside) - min(levels[at], min(levels[at - 1], levels[at + 1]))
                    val edge = min(inside, levels[at - EDGE]) - max(outside, levels[at + EDGE])
                    val depth = max(stroke, edge)
                    if (depth >= LEAST_DEPTH) strengths[ray * far + at] = depth
                }
            }
        }

        /** What nineteen of twenty places between the text and the [way] stay under. */
        private fun strongInside(way: IntArray): Int {
            val counts = IntArray(256)
            for (ray in 0 until RAYS) {
                for (at in begins[ray] + beside until way[ray] - 2 * beside) counts[strengths[ray * far + at]]++
            }
            return max(1, levelAt(counts, INSIDE_SHARE))
        }

        /**
         * The outline's box, and how far it is off the nearest one that only swings slowly, as an oval's does, in its
         * mean distance. From its own middle, not the text's: that is another when a line's box is.
         */
        private fun measure(way: IntArray) {
            val xs = FloatArray(RAYS) { middleX + COS[it] * way[it] }
            val ys = FloatArray(RAYS) { middleY + SIN[it] * way[it] }
            left = xs.min()
            right = xs.max()
            top = ys.min()
            bottom = ys.max()
            val points = xs.indices.map { index ->
                val (x, y) = xs[index] - (left + right) / 2.0 to ys[index] - (top + bottom) / 2.0
                atan2(y, x) to hypot(x, y)
            }.sortedBy { it.first }
            val turned = points.map { (angle, distance) -> angle + 2 * PI to distance }
            val round = listOf(points.last().let { (angle, distance) -> angle - 2 * PI to distance }) + points + turned
            var next = 1
            val distances = DoubleArray(RAYS) { ray ->
                val angle = 2 * PI * ray / RAYS - PI
                while (round[next].first < angle) next++
                val (before, after) = round[next - 1] to round[next]
                val share = (angle - before.first) / (after.first - before.first).coerceAtLeast(1e-9)
                before.second + share * (after.second - before.second)
            }
            val mean = distances.average()
            // What the first few waves of it leave
            var rest = distances.sumOf { (it - mean) * (it - mean) } / RAYS
            for (wave in 1..WAVES) {
                val across = distances.indices.sumOf { distances[it] * COS[it * wave % RAYS] } / RAYS
                val down = distances.indices.sumOf { distances[it] * SIN[it * wave % RAYS] } / RAYS
                rest -= 2 * (across * across + down * down)
            }
            rough = sqrt(max(0.0, rest)) / mean
        }
    }

    /** Those of the letters, for the box is wider. */
    private fun TextBox.corners(): List<Pair<Int, Int>> {
        val off = min(width, height) / 8
        return listOf(left + off, right - off).flatMap { x -> listOf(x to top + off, x to bottom - off) }
    }

    private fun Luma.holds(x: Int, y: Int) = x in left until right && y in top until bottom

    /** The level [share] of what [counts] counts stay under, or are at. */
    private fun levelAt(counts: IntArray, share: Double): Int {
        val most = share * counts.sum()
        var under = 0
        return counts.indexOfFirst { count ->
            under += count
            under >= most
        }
    }

    /** For each ray, how far out the best way round is; from one to the next it moves by up to [step]. */
    private fun closedWay(strengths: IntArray, far: Int, step: Int): IntArray? {
        // The best way from any place, then the best from where that began: so it ends beside its beginning
        val first = bestWay(strengths, far, step, first = null)[0]
        return bestWay(strengths, far, step, first).takeIf { way -> way.all { it > 0 } }
    }

    private fun bestWay(strengths: IntArray, far: Int, step: Int, first: Int?): IntArray {
        fun worth(ray: Int, at: Int) = min(strengths[ray * far + at], FULL_DEPTH) / FULL_DEPTH.toFloat()
        var sums = FloatArray(far) { at -> if (first == null || at == first) worth(0, at) else NOWHERE }
        var next = FloatArray(far)
        val moves = ByteArray(RAYS * far)
        val costs = FloatArray(step + 1) { MOVE_COSTS * it / step }
        for (ray in 1 until RAYS) {
            for (at in 0 until far) {
                var best = NOWHERE
                var move = 0
                for (by in max(-step, at - far + 1)..min(step, at)) {
                    val sum = sums[at - by] - costs[abs(by)]
                    if (sum > best) {
                        best = sum
                        move = by
                    }
                }
                next[at] = best + worth(ray, at)
                moves[ray * far + at] = move.toByte()
            }
            sums = next.also { next = sums }
        }
        val last = if (first == null) 0 until far else max(0, first - step)..min(far - 1, first + step)
        val way = IntArray(RAYS)
        way[RAYS - 1] = last.maxBy { sums[it] }
        for (ray in RAYS - 1 downTo 1) way[ray - 1] = way[ray] - moves[ray * far + way[ray]]
        return way
    }

    private const val RAYS = 96
    private val COS = FloatArray(RAYS) { cos(2 * PI * it / RAYS).toFloat() }
    private val SIN = FloatArray(RAYS) { sin(2 * PI * it / RAYS).toFloat() }

    private const val MIN_SIZE = 10
    private const val MAX_SIZE = 60

    // How far out to look: in halves of the text's longer side, in heights of a line, and in pixels at the most
    private const val FAR = 2.2f
    private const val FAR_LINES = 5
    private const val MOST = 900f

    // In heights of a line: room round the text, how far beside a stroke its sides are, a move from ray to ray
    private const val ROOM = 0.25f
    private const val BESIDE = 0.22f
    private const val STEP = 0.45f
    private const val MOVE_COSTS = 0.25f
    private const val NOWHERE = -1e9f

    /** How many pixels an edge may be wide to each side. */
    private const val EDGE = 2

    // How far round the text a translation may reach, in its sizes, and how much of the outline is soft
    private const val NEAR = 0.2f
    private const val RIM = 0.3f

    // Grey levels
    private const val LEAST_DEPTH = 18
    private const val FULL_DEPTH = 60

    // All but few places round the text are as light as this, or as dark
    private const val LIGHT = 140
    private const val DARK = 130
    private const val FEW = 0.05

    // Shares of the rays
    private const val LEAST_ASKED = 0.6
    private const val LEAST_SEEN = 0.85
    private const val MOST_GAP = 0.15

    // The smoothest panel of 1,071 pages has 0.0096, and of those unbroken with the text in the middle none under 0.0122
    private const val WAVES = 8
    private const val MOST_ROUGH = 0.0095
    private const val MOST_ROUGH_WHOLE = 0.0112
    private const val WHOLE = 0.95
    private const val IN_THE_MIDDLE = 0.06f

    private const val MOST_OFF = 0.13f
    private const val STRONGER = 1.2
    private const val INSIDE_SHARE = 0.95
}
