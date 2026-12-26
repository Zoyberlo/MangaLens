package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Letters that touch their bubble's outline: "F" of "FROM ANY-". The two are one
 * piece of ink, so the shape found runs round the letter, and the letter stays on
 * the page beside the translation. Such a dent is closed with a straight line.
 *
 * It is told from the outline's own turns, from hair and from spikes by the way round
 * it, long for the neck it hangs on, by the smooth outline on both sides that goes on
 * the same way, by its ink, and by where it is: in a line's box, at one of its ends. It may
 * be a few letters long: small ones grow together, "THE" of "THEN LET'S". Or a whole row
 * stands on the outline ([rowOf]), and then most of the line's ink is in it. Pure; covered
 * by `OutlineDentsTest` and measured on 652 pages (`decisions.md`).
 */
internal object OutlineDents {

    /** [isCorner]: of the outline as it was found, and not only on its way. */
    private class Point(val x: Double, val y: Double, val isCorner: Boolean = true)

    /** From one end of the neck, [from], so many [steps] along the outline to the other; [gain]: how clear a dent it is. */
    private class Dent(val from: Int, val steps: Int, val gain: Double)

    /** The [outline] of a shape, x and y by turns, without the dents of the letters of its [lines]. */
    fun closed(outline: List<Int>, lines: List<TextBox>, luma: Luma): List<Int> {
        var points = dense(outline)
        var isChanged = false
        for (line in lines) {
            if (line.height > MAX_UPRIGHT * line.width || min(line.width, line.height) < MIN_SIZE) continue
            // One at each end at most, and the second is looked for on the outline without the first
            for (end in 1..2) {
                val dent = dentOf(points, line, luma) ?: rowOf(points, line, luma) ?: break
                val (first, last) = dent.from + dent.steps to dent.from + points.size
                points = (first..last).map { index ->
                    val point = points[index % points.size]
                    if (index == first || index == last) Point(point.x, point.y) else point
                }
                isChanged = true
            }
        }
        if (!isChanged) return outline
        return points.filter { it.isCorner }.flatMap { listOf(it.x.toInt(), it.y.toInt()) }
    }

    private fun dentOf(points: List<Point>, line: TextBox, luma: Luma): Dent? {
        val count = points.size
        val size = min(line.width, line.height)
        val room = max(2.0, 0.12 * size)
        val isInLine = BooleanArray(count) { index ->
            val point = points[index]
            point.x >= line.left - room && point.x <= line.right + room &&
                point.y >= line.top - room && point.y <= line.bottom + room
        }
        if (isInLine.none { it } || isInLine.all { it }) return null
        fun at(index: Int) = points[Math.floorMod(index, count)]

        val shortest = (MIN_WAY * size / STEP).toInt()
        val longest = min((MAX_WAY * size / STEP).toInt(), count - 1)
        val beside = (0.45 * size / STEP).toInt() + 1
        val further = max((0.9 * size / STEP).toInt(), 2)
        // How far the outline stays in the line's box from each point on
        val ahead = IntArray(count)
        for (index in 2 * count - 2 downTo 0) {
            ahead[index % count] =
                if (isInLine[(index + 1) % count]) min(ahead[(index + 1) % count] + 1, longest) else 0
        }
        // A sound effect as tall as a panel needs no look at every other pixel
        val stride = max(1, size / COARSE_FROM)
        val dents = mutableListOf<Dent>()
        for (from in 0 until count step stride) {
            if (!isInLine[from]) continue
            val a = points[from]
            for (steps in shortest..ahead[from] step stride) {
                val b = points[(from + steps) % count]
                val way = steps * STEP
                // The neck first, with no root to draw: there are thousands of pairs and a letter in few
                val most = min(MAX_NECK * size, way / MIN_WAY_TO_NECK)
                if ((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y) > most * most) continue
                if (!goesOn(at(from - beside), a, b, at(from + steps + beside))) continue
                dents += Dent(from, steps, way - 3 * distance(a, b))
            }
        }
        val ground by lazy { groundOf(line, luma) }
        return dents.sortedByDescending { it.gain }.take(MAX_TRIED).firstOrNull { dent ->
            val piece = (dent.from..dent.from + dent.steps).map(::at)
            isAtEnd(piece, line, size) &&
                isSmooth(at(dent.from - further), at(dent.from), further) &&
                isSmooth(at(dent.from + dent.steps), at(dent.from + dent.steps + further), further) &&
                areaOf(piece) * areaOf(points) < 0 && abs(areaOf(piece)) >= MIN_AREA * size * size &&
                inkOf(piece, ground ?: return null, luma) >= MIN_INK
        }
    }

    /**
     * The way round a whole [line] that stands on the outline, a panel's edge under "UNACCEPTABLE": from one end of it to
     * the other. What tells it from a spiky outline is that the letters are in it.
     */
    private fun rowOf(points: List<Point>, line: TextBox, luma: Luma): Dent? {
        val count = points.size
        val size = min(line.width, line.height)
        val room = max(2.0, ROW_ROOM * size)
        fun at(index: Int) = points[Math.floorMod(index, count)]
        fun isInLine(index: Int) = with(at(index)) {
            x >= line.left - room && x <= line.right + room && y >= line.top - room && y <= line.bottom + room
        }
        val further = max((0.9 * size / STEP).toInt(), 2)
        val beside = (0.45 * size / STEP).toInt() + 1
        val rows = mutableListOf<Dent>()
        for (enters in (0 until count).filter { isInLine(it) && !isInLine(it - 1) }) {
            var all = 0
            while (all < count && isInLine(enters + all + 1)) all++
            for (from in enters..enters + all) {
                for (steps in enters + all - from downTo 1) {
                    val (a, b) = at(from) to at(from + steps)
                    val neck = distance(a, b)
                    if (neck < MIN_ROW * line.width || steps * STEP < MIN_WAY_OF_ROW * neck) continue
                    if (!goesOn(at(from - beside), a, b, at(from + steps + beside))) continue
                    if (!isSmooth(at(from - further), a, further) ||
                        !isSmooth(b, at(from + steps + further), further)
                    ) {
                        continue
                    }
                    rows += Dent(from % count, steps, steps * STEP - neck)
                }
            }
        }
        if (rows.isEmpty()) return null
        val ground = groundOf(line, luma) ?: return null
        return rows.sortedByDescending { it.gain }.take(MAX_TRIED).firstOrNull { dent ->
            val piece = (dent.from..dent.from + dent.steps).map(::at)
            areaOf(piece) * areaOf(points) < 0 && widthOf(piece, MIN_DEPTH * size) >= MIN_WORD * line.width &&
                inkOf(piece, ground, luma) >= MIN_INK && shareOfLine(piece, line, luma) >= MIN_SHARE
        }
    }

    /** How long the part of [piece] is, along the straight line between its ends, that goes [depth] and more away from it. */
    private fun widthOf(piece: List<Point>, depth: Double): Double {
        val (a, b) = piece.first() to piece.last()
        val neck = distance(a, b)
        val alongs = piece.filter { abs((b.x - a.x) * (it.y - a.y) - (b.y - a.y) * (it.x - a.x)) / neck >= depth }
            .map { ((b.x - a.x) * (it.x - a.x) + (b.y - a.y) * (it.y - a.y)) / neck }
        return if (alongs.isEmpty()) 0.0 else alongs.max() - alongs.min()
    }

    /** How much of the ink in the box of [line] is in [piece]. */
    private fun shareOfLine(piece: List<Point>, line: TextBox, luma: Luma): Double {
        val box = luma.clip(line) ?: return 0.0
        val ground = groundOf(line, luma) ?: return 0.0
        val corners = piece.flatMap { listOf(it.x.toInt(), it.y.toInt()) }
        val inside = Masks.ofPolygon(corners, box.left, box.top, box.width, box.height)
        var all = 0
        var held = 0
        for (index in inside.indices) {
            val level = luma.at(box.left + index % box.width, box.top + index / box.width)
            if (abs(level - ground) <= BubbleDetector.UNLIKE_LEVELS) continue
            all++
            if (inside[index]) held++
        }
        return held.toDouble() / max(1, all)
    }

    /** Whether the outline goes on over the neck from [a] to [b] as it came from [before] and goes to [after]. */
    private fun goesOn(before: Point, a: Point, b: Point, after: Point): Boolean {
        if (distance(a, b) <= MIN_DIRECTION_PX) return turn(before, a, b, after) <= MAX_TURN_OVER_POINT
        return turn(before, a, a, b) <= MAX_TURN && turn(a, b, b, after) <= MAX_TURN
    }

    /** Whether the outline of so many [steps] between [a] and [b] is nearly a straight line. */
    private fun isSmooth(a: Point, b: Point, steps: Int) = distance(a, b) >= SMOOTH * steps * STEP

    /** Whether [piece] is at one of the ends of [line], where alone a letter can reach the outline's side. */
    private fun isAtEnd(piece: List<Point>, line: TextBox, size: Int): Boolean =
        piece.minOf { it.x } <= line.left + AT_END * size || piece.maxOf { it.x } >= line.right - AT_END * size

    /** The middle grey level of [line], whose box holds more ground than ink. */
    private fun groundOf(line: TextBox, luma: Luma): Int? {
        val text = luma.clip(line) ?: return null
        val levels = IntArray(256)
        for (y in text.top until text.bottom) for (x in text.left until text.right) levels[luma.at(x, y)]++
        var left = text.width * text.height / 2
        return levels.indexOfFirst { count ->
            left -= count
            left < 0
        }
    }

    /** How much of [piece] is unlike the [ground]. */
    private fun inkOf(piece: List<Point>, ground: Int, luma: Luma): Double {
        val box = luma.clip(
            TextBox(
                piece.minOf { it.x }.toInt(),
                piece.minOf { it.y }.toInt(),
                ceil(piece.maxOf { it.x }).toInt() + 1,
                ceil(piece.maxOf { it.y }).toInt() + 1,
            ),
        ) ?: return 0.0
        val inside = Masks.ofPolygon(
            piece.flatMap { listOf(it.x.toInt(), it.y.toInt()) },
            box.left,
            box.top,
            box.width,
            box.height,
        )
        val all = inside.count { it }
        if (all == 0) return 0.0
        val inked = inside.indices.count {
            inside[it] &&
                abs(luma.at(box.left + it % box.width, box.top + it / box.width) - ground) >
                BubbleDetector.UNLIKE_LEVELS
        }
        return inked.toDouble() / all
    }

    /** The outline's points, one every [STEP] pixels. */
    private fun dense(outline: List<Int>): List<Point> {
        val corners = outline.chunked(2).map { (x, y) -> Point(x.toDouble(), y.toDouble()) }
        return corners.indices.flatMap { index ->
            val a = corners[index]
            val b = corners[(index + 1) % corners.size]
            val parts = max(1, (distance(a, b) / STEP).toInt())
            (0 until parts).map { Point(a.x + (b.x - a.x) * it / parts, a.y + (b.y - a.y) * it / parts, it == 0) }
        }
    }

    private fun distance(a: Point, b: Point) = hypot(b.x - a.x, b.y - a.y)

    /** Between the ways from [a] to [b] and from [c] to [d], in degrees. */
    private fun turn(a: Point, b: Point, c: Point, d: Point): Double {
        val angle = abs(Math.toDegrees(atan2(d.y - c.y, d.x - c.x) - atan2(b.y - a.y, b.x - a.x))) % 360
        return min(angle, 360 - angle)
    }

    /** Its sign says which way round the points go. */
    private fun areaOf(points: List<Point>): Double = points.indices.sumOf { index ->
        val a = points[index]
        val b = points[(index + 1) % points.size]
        a.x * b.y - b.x * a.y
    } / 2

    private const val STEP = 2.0
    private const val COARSE_FROM = 60
    private const val MIN_SIZE = 8
    private const val MAX_UPRIGHT = 1.5

    // Of the line's height: the way round the letters, and the neck they hang on
    private const val MIN_WAY = 0.8
    private const val MAX_WAY = 6.0
    private const val MAX_NECK = 1.2
    private const val MIN_WAY_TO_NECK = 2.0
    private const val AT_END = 0.3
    private const val MIN_AREA = 0.06

    private const val MIN_INK = 0.3

    // A whole row: the room round its box, of its height; of its width, the straight line over it and the letters under
    // that; how much longer the way round them is; how far they stand in, of its height; and what of its ink they are
    private const val ROW_ROOM = 0.25
    private const val MIN_ROW = 0.6
    private const val MIN_WORD = 0.35
    private const val MIN_WAY_OF_ROW = 1.15
    private const val MIN_DEPTH = 0.3
    private const val MIN_SHARE = 0.25

    // Degrees; over a neck of a few pixels its own direction says nothing
    private const val MAX_TURN = 50.0
    private const val MAX_TURN_OVER_POINT = 60.0
    private const val MIN_DIRECTION_PX = 3.0
    private const val SMOOTH = 0.9

    /** Dents of one letter differ by a pixel or two: the clearest are enough. */
    private const val MAX_TRIED = 40
}
