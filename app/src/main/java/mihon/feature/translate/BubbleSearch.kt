package mihon.feature.translate

import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A second look at the lines [BubbleDetector]'s flood fill put in no bubble.
 * There the fill almost always leaked: the outline is dashed, fluffy, burst or
 * open at a panel's edge, or the ground is not white.
 *
 * Around each such line it takes the pixels like the line's ground, erases the
 * letters, and closes the gaps in the outline with a ball of growing radius: the
 * pixels further than the radius from any dark one, the part holding the line,
 * grown back by the radius. The first region compact enough to be a bubble, with
 * ink along its border and room round the text, is the shape.
 *
 * Every threshold was measured on 113 pages of 42 titles and held on 66 pages of
 * 20 more (`decisions.md`). Pure; covered by `BubbleSearchTest` on drawn pages
 * and `BubblePagesTest` on real ones.
 */
internal object BubbleSearch {

    /** A shape found, and the lines (indices) inside it. */
    class Found(val lines: List<Int>, val shape: BubbleShape)

    /**
     * Shapes for the lines [todo] of [lines], in [luma]'s region. [blocks] are
     * the lines outside bubbles as joined so far: a shape never takes a part of
     * one. [debug] gets a line for each search.
     */
    fun find(
        luma: Luma,
        lines: List<TextBox>,
        todo: List<Int>,
        blocks: List<List<Int>>,
        debug: ((String) -> Unit)? = null,
    ): List<Found> {
        val found = mutableListOf<Found>()
        val inside = mutableSetOf<Int>()
        // A line much larger than it needs to be is searched on a smaller picture
        val waiting = ArrayDeque(
            todo.groupBy { max(1, max(MIN_SIZE, sizeOf(lines[it])) / LINE_PX) }.toSortedMap()
                .flatMap { (factor, some) ->
                    val picture by lazy { Picture(luma, lines, some, factor) }
                    some.map { line -> line to { picture } }
                },
        )
        // Several searches run at once, but each is taken in after those before it: what one tells
        // of the lines after it holds for those that have started too
        val running = ArrayDeque<Pair<Picture.Search, Future<Unit>>>()
        while (true) {
            while (running.size < AT_ONCE && waiting.isNotEmpty()) {
                val (line, picture) = waiting.removeFirst()
                if (line in inside || picture().isHopeless(line)) continue
                val search = picture().prepare(line)
                running += search to SideBySide.start { search.run(blocks, debug != null) }
            }
            val (search, result) = running.removeFirstOrNull() ?: break
            SideBySide.wait(result)
            if (search.line in inside || search.picture.isHopeless(search.line)) {
                if (search.isFirst) {
                    // Its ground was to be the others' too, whose level the first of them sets
                    search.picture.forgetGround(search)
                    running.forEach { (_, started) -> SideBySide.wait(started) }
                    waiting.addAll(0, running.map { (later, _) -> later.line to { later.picture } })
                    running.clear()
                }
                continue
            }
            search.notes.forEach { debug?.invoke(it) }
            search.picture.learn(search)
            search.found?.let {
                found += it
                inside += it.lines
            }
        }
        return found
    }

    private fun sizeOf(line: TextBox) = if (line.height >
        1.5 * line.width
    ) {
        min(line.width, line.height)
    } else {
        line.height
    }

    /**
     * The region shrunk [factor] times, each pixel the darkest of its square, so thin
     * outlines stay closed: for the searches of [some] of its [lines].
     */
    private class Picture(
        private val luma: Luma,
        lines: List<TextBox>,
        some: List<Int>,
        private val factor: Int,
    ) {
        val width = luma.width / factor
        val height = luma.height / factor
        val grey = if (factor == 1) {
            luma
        } else {
            val small = ByteArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    var darkest = 255
                    for (dy in 0 until factor) {
                        val row = (y * factor + dy) * luma.width + x * factor
                        for (dx in 0 until factor) darkest = min(darkest, luma.atIndex(row + dx))
                    }
                    small[y * width + x] = darkest.toByte()
                }
            }
            Luma(0, 0, width, height, small)
        }
        private val boxes = lines.map { line ->
            TextBox(
                Math.floorDiv(line.left - luma.left, factor),
                Math.floorDiv(line.top - luma.top, factor),
                -Math.floorDiv(luma.left - line.right, factor),
                -Math.floorDiv(luma.top - line.bottom, factor),
            )
        }
        private val sizes = boxes.map(::sizeOf)

        /** The largest ball any of its searches has, in [Masks.PIXEL]s. */
        private val largestBall = (RADII.last() * max(MIN_SIZE, some.maxOf(sizes::get)) * Masks.PIXEL).toInt()
        private val covered = BooleanArray(width * height).also { covered ->
            boxes.forEach { box -> inPicture(box) { covered[it] = true } }
        }

        private inline fun inPicture(box: TextBox, visit: (Int) -> Unit) {
            for (y in max(box.top, 0) until min(box.bottom, height)) {
                for (x in max(box.left, 0) until min(box.right, width)) visit(y * width + x)
            }
        }

        /** One for all the lines on about the same ground (null: white): preparing it is half the work. */
        private val fields = HashMap<Int?, Field>()

        /** Lines standing where a search has failed already: one caption's black page is another's. */
        private val hopeless = BooleanArray(lines.size)

        fun isHopeless(line: Int) = hopeless[line]

        /**
         * The search for [line], ready to run. Makes the field it needs on all the
         * threads at once: every other search for this ground would wait for it.
         */
        fun prepare(line: Int): Search {
            val ground = groundOf(boxes[line], max(MIN_SIZE, sizes[line])) ?: return Search(line, null)
            // A dark or coloured one has to be more even still
            val dark = ground.level < BubbleDetector.LIGHT
            if (ground.even < if (dark) COLOUR_EVEN else MIN_EVEN) {
                return Search(line, null).also { it.notes += "    search $line: uneven %.2f".format(ground.even) }
            }
            val level = ground.level.takeIf { it < WHITE_GROUND }
            val key = level?.let { (it / SAME_GROUND).roundToInt() }
            val isFirst = key !in fields
            val field = fields.getOrPut(key) { Field(level) }
            return Search(line, ground, field, key, isFirst)
        }

        /**
         * Takes in what [search] found out for the lines after it. Those that run already do without: what a search
         * knows is settled when it is prepared, or the answer would hang on which of them was quicker.
         */
        fun learn(search: Search) {
            search.hopeless.forEach { hopeless[it] = true }
            search.field?.ragged?.addAll(search.ragged)
        }

        /** Drops the field made for [search], which was not needed after all. */
        fun forgetGround(search: Search) {
            fields -= search.key
        }

        /**
         * One line's search. It changes nothing of the picture's, so several can
         * run at once: [learn] does that afterwards.
         * [field] is known under [key], and [isFirst] says that it was made for
         * this line.
         */
        inner class Search(
            val line: Int,
            private val ground: Ground?,
            val field: Field? = null,
            val key: Int? = null,
            val isFirst: Boolean = false,
        ) {
            val picture get() = this@Picture
            var found: Found? = null
                private set
            val notes = mutableListOf<String>()
            val hopeless = mutableListOf<Int>()

            /** What it finds ragged itself, and what those taken in before it did. */
            val ragged = mutableListOf<Core>()
            private val raggedBefore = field?.ragged?.toList().orEmpty()

            fun wasRagged(core: Core): Boolean = raggedBefore.any(core::isNearly)

            fun run(blocks: List<List<Int>>, isNoted: Boolean) {
                found = search(this, ground ?: return, field!!, blocks) { if (isNoted) notes += it() }
            }
        }

        private fun search(
            search: Search,
            ground: Ground,
            field: Field,
            blocks: List<List<Int>>,
            note: (() -> String) -> Unit,
        ): Found? {
            val line = search.line
            val box = boxes[line]
            val size = max(MIN_SIZE, sizes[line])
            val reach = REACH * size + max(box.width, box.height)
            val window = TextBox(
                max(0, box.left - reach),
                max(0, box.top - reach),
                min(width, box.right + reach),
                min(height, box.bottom + reach),
            )
            val cores = field.cores(middleOf(box), size, window)
            var why = "leaks"
            val near = cores.firstOrNull()?.let(::linesNear).orEmpty()
            for (core in cores) {
                val verdict = judge(search, field, core, ground, near, blocks)
                if (verdict.shape != null) {
                    note { "    search $line: found ${verdict.held} at radius ${core.share}, ${verdict.why}" }
                    return Found(verdict.held, verdict.shape)
                }
                why = verdict.why
                if (verdict.stop) break
            }
            note { "    search $line: $why" }
            // The regions of a line as large in the same place are the same
            val last = cores.lastOrNull() ?: return null
            val ranks = last.reached!!.ranks
            for (other in boxes.indices) {
                if (other == line || max(MIN_SIZE, sizes[other]) != size) continue
                val middle = middleOf(boxes[other])
                val x = middle % width
                val y = middle / width
                val isInWindow = x >= window.left && x < window.right && y >= window.top && y < window.bottom
                if (isInWindow && ranks[(y - window.top) * window.width + x - window.left] in 1..last.count) {
                    search.hopeless += other
                }
            }
            return null
        }

        private fun middleOf(box: TextBox): Int {
            val x = ((box.left + box.right) / 2).coerceIn(0, width - 1)
            val y = ((box.top + box.bottom) / 2).coerceIn(0, height - 1)
            return y * width + x
        }

        /** The level a line stands on, and how much of what is right round it is at that level. */
        class Ground(val level: Double, val even: Double)

        private fun groundOf(box: TextBox, size: Int): Ground? {
            val margin = max(2, (0.25 * size).toInt())
            val around = TextBox(box.left - margin, box.top - margin, box.right + margin, box.bottom + margin)
            fun levels(skipLines: Boolean): IntArray {
                val counts = IntArray(256)
                inPicture(around) { index ->
                    val x = index % width
                    val y = index / width
                    val own = x >= box.left && x < box.right && y >= box.top && y < box.bottom
                    if (!own && !(skipLines && covered[index])) counts[grey.atIndex(index)]++
                }
                return counts
            }
            val counts = levels(skipLines = true).takeIf { it.sum() >= MIN_RING_PX }
                ?: levels(skipLines = false).takeIf { it.sum() >= MIN_RING_PX }
                ?: return null
            val total = counts.sum()
            fun level(rank: Int): Int {
                var seen = 0
                return counts.indexOfFirst { count ->
                    seen += count
                    seen > rank
                }
            }
            val median = (level((total - 1) / 2) + level(total / 2)) / 2.0
            val near = counts.withIndex().sumOf { (level, count) -> if (abs(level - median) <= TOLERANCE) count else 0 }
            return Ground(median, near.toDouble() / total)
        }

        /**
         * The pixels further than [share] of a line from any ink, joined to the line's
         * middle: the first [count] of those a search [reached].
         */
        class Core(
            val share: Double,
            val radius: Int,
            val count: Int,
            val box: TextBox,
            val reached: Reached?,
        ) {
            /** Whether [other] is nearly the same region, of a ball a little larger or smaller. */
            fun isNearly(other: Core): Boolean =
                abs(other.count - count) * 20 <= count && abs(other.radius - radius) <= 2 * Masks.PIXEL &&
                    abs(other.box.left - box.left) <= SAME_BOX_PX && abs(other.box.top - box.top) <= SAME_BOX_PX &&
                    abs(other.box.right - box.right) <= SAME_BOX_PX && abs(other.box.bottom - box.bottom) <= SAME_BOX_PX
        }

        /** What a search took in of the pixels in [window]: [at], one after the other. */
        class Reached(val window: TextBox) {
            /** As the how-many-th each was taken in, from 1; 0 for none. */
            val ranks = IntArray(window.width * window.height)
            var at = IntArray(0)

            /**
             * For the first [count] pixels each, how many of the first have to be there for it and
             * the four beside it to be in: past that it is no longer on the border.
             */
            private var inside: IntArray? = null

            /** How many of the first [count] have one beside them that is not among these. */
            fun borderOf(count: Int): Int {
                val from = inside?.takeIf { it.size >= count } ?: IntArray(count) { index ->
                    val pixel = at[index]
                    val x = pixel % window.width
                    // Off the window counts as never
                    if (x == 0 || x == window.width - 1 || pixel < window.width || pixel >= ranks.size - window.width) {
                        Int.MAX_VALUE
                    } else {
                        max(
                            index + 1,
                            max(
                                max(rankAt(pixel - 1), rankAt(pixel + 1)),
                                max(rankAt(pixel - window.width), rankAt(pixel + window.width)),
                            ),
                        )
                    }
                }.also { inside = it }
                var border = 0
                for (index in 0 until count) if (from[index] > count) border++
                return border
            }

            private fun rankAt(index: Int) = ranks[index].let { if (it == 0) Int.MAX_VALUE else it }

            companion object {
                const val WAITING = Int.MAX_VALUE - 1
            }
        }

        /**
         * The picture's ink, letters erased, and how far each pixel is from it.
         * Ink is what is unlike a ground of [level], or darker than a white one
         * (null).
         */
        inner class Field(level: Double?) {
            private val ink = BooleanArray(width * height) { index ->
                if (level == null) {
                    grey.atIndex(index) < BubbleDetector.LIGHT
                } else {
                    abs(grey.atIndex(index) - level) > TOLERANCE
                }
            }

            init {
                eraseLetters()
            }

            /** In [Masks.PIXEL]s, as far as the largest ball reaches. The picture's edge is a wall. */
            private val clear = Masks.distancesUpTo(largestBall, ink, width, height, edgeCounts = true)

            fun isInk(x: Int, y: Int) = ink[y * width + x]

            /**
             * Pieces of ink wholly inside a line's box, grown a little, are its
             * letters; so are specks a little further round it. Further off a
             * speck may be part of a dashed outline.
             */
            private fun eraseLetters() {
                val largest = boxes.indices.maxOf { maxOf(boxes[it].width, boxes[it].height) + 2 * sizes[it] }
                val pieces = Masks.pieces(ink, width, height)
                val isLetter = BooleanArray(pieces.boxes.size) { piece ->
                    val around = pieces.boxes[piece]
                    around.width <= largest && around.height <= largest && boxes.indices.any { line ->
                        val box = boxes[line]
                        val size = sizes[line]
                        val speck = around.width < SPECK * size && around.height < SPECK * size
                        val margin = (if (speck) SPECK_REACH else LETTER_REACH) * size
                        around.left >= box.left - margin && around.right <= box.right + margin &&
                            around.top >= box.top - margin && around.bottom <= box.bottom + margin
                    }
                }
                for (index in ink.indices) if (ink[index] && isLetter[pieces.of[index]]) ink[index] = false
            }

            /**
             * What is joined to the pixel [start] for each ball of
             * [RADII] that fits there and does not get out of [window], the
             * smallest first. The larger the ball the less it reaches, so one
             * flood from the largest down finds them all.
             */
            fun cores(start: Int, size: Int, window: TextBox): List<Core> {
                val radii = IntArray(RADII.size) { (RADII[it] * size * Masks.PIXEL).toInt() }
                if (clear[start] <= 0) return emptyList()
                val reached = Reached(window)
                val ranks = reached.ranks
                val across = window.width

                // Where the largest ball it lets through stands in [radii], -1 for ink
                fun levelOf(index: Int, now: Int): Int {
                    var level = now
                    while (level >= 0 && clear[index] <= radii[level]) level--
                    return level
                }

                // The pixels reached, as in the window, in the order they were taken in
                var at = IntArray(4096)
                var head = 0
                var tail = 0
                // Pixels reached, waiting for a ball small enough
                val waiting = Array(radii.size) { IntArray(64) }
                val waitingCount = IntArray(radii.size)
                val first = (start / width - window.top) * across + start % width - window.left
                ranks[first] = Reached.WAITING + 1
                levelOf(start, radii.size - 1).let { level -> waiting[level][waitingCount[level]++] = first }
                var minX = across
                var minY = window.height
                var maxX = -1
                var maxY = -1
                val found = mutableListOf<Core>()
                val sideways = intArrayOf(-1, 1, 0, 0)
                val downwards = intArrayOf(0, 0, -1, 1)
                for (level in radii.indices.reversed()) {
                    for (i in 0 until waitingCount[level]) {
                        if (tail == at.size) at = at.copyOf(at.size * 2)
                        val index = waiting[level][i]
                        at[tail++] = index
                        ranks[index] = tail
                    }
                    var leaked = false
                    while (head < tail && !leaked) {
                        val index = at[head++]
                        val x = index % across
                        val y = index / across
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                        leaked = (x == 0 && window.left + x > 0) || (y == 0 && window.top + y > 0) ||
                            (x == across - 1 && window.right < width) ||
                            (y == window.height - 1 && window.bottom < height)
                        for (side in 0..3) {
                            // Past the window it has leaked: the search ends there
                            val toX = x + sideways[side]
                            val toY = y + downwards[side]
                            if (toX < 0 || toY < 0 || toX >= across || toY >= window.height) continue
                            val next = toY * across + toX
                            if (ranks[next] != 0) continue
                            val fits = levelOf((window.top + toY) * width + window.left + toX, level)
                            if (fits == level) {
                                if (tail == at.size) at = at.copyOf(at.size * 2)
                                at[tail++] = next
                                ranks[next] = tail
                            } else {
                                ranks[next] = Reached.WAITING + 1
                                if (fits < 0) continue
                                val count = waitingCount[fits]++
                                if (count == waiting[fits].size) waiting[fits] = waiting[fits].copyOf(count * 2)
                                waiting[fits][count] = next
                            }
                        }
                    }
                    if (leaked) break
                    if (tail > 0) {
                        val box = TextBox(
                            window.left + minX,
                            window.top + minY,
                            window.left + maxX + 1,
                            window.top + maxY + 1,
                        )
                        found += Core(RADII[level], radii[level], tail, box, reached)
                    }
                }
                // Only now is the list whole
                reached.at = at
                return found.asReversed()
            }

            /** Regions that filled clearly too little of their hull: nearly the same one would for another line too. */
            val ragged = mutableListOf<Core>()

            /**
             * How much of its hull [core], grown back, could fill at most. Growing
             * it to see costs far more.
             */
            fun solidAtMost(core: Core): Double {
                val rows = core.box.height
                val first = IntArray(rows) { Int.MAX_VALUE }
                val last = IntArray(rows) { -1 }
                val window = core.reached!!.window
                val at = core.reached.at
                for (i in 0 until core.count) {
                    val x = window.left + at[i] % window.width
                    val row = window.top + at[i] / window.width - core.box.top
                    if (x < first[row]) first[row] = x
                    if (x > last[row]) last[row] = x
                }
                val border = core.reached.borderOf(core.count).toLong()
                val radius = core.radius.toDouble() / Masks.PIXEL
                // A border of n pixels is at most 1.5 n long, and round its ends a ball fits
                val grown = core.count + 1.5 * border * radius + 4 * radius * radius
                return grown / (1 - MAX_HOLES) / Masks.hullArea(first, last).coerceAtLeast(1.0)
            }

            /** [core] over [box] (the picture's pixels). */
            fun maskOf(core: Core, box: TextBox): BooleanArray {
                val mask = BooleanArray(box.width * box.height)
                val window = core.reached!!.window
                val at = core.reached.at
                for (i in 0 until core.count) {
                    val y = window.top + at[i] / window.width - box.top
                    mask[y * box.width + window.left + at[i] % window.width - box.left] = true
                }
                return mask
            }

            /** [core], given as [mask] over [box], grown back by its radius. */
            fun grown(core: Core, mask: BooleanArray, box: TextBox): BooleanArray {
                if (core.radius == 0) return mask
                val away = Masks.distances(mask, box.width, box.height, edgeCounts = false)
                val grown = BooleanArray(mask.size)
                for (y in 0 until box.height) {
                    val row = (box.top + y) * width + box.left
                    for (x in 0 until box.width) {
                        val index = y * box.width + x
                        grown[index] = away[index] <= core.radius && !ink[row + x]
                    }
                }
                return grown
            }
        }

        /** [stop]: no larger ball will do better. */
        private class Verdict(
            val why: String,
            val held: List<Int> = emptyList(),
            val shape: BubbleShape? = null,
            val stop: Boolean = false,
        )

        /** The lines [core], the largest of a search, comes near: no other can be in one of its regions. */
        private fun linesNear(core: Core): List<Int> = boxes.indices.filter { line ->
            val box = boxes[line]
            val spread = core.radius / Masks.PIXEL + max(MIN_SIZE, sizes[line])
            val window = core.reached!!.window
            val ranks = core.reached.ranks
            for (y in max(box.top - spread, window.top) until min(box.bottom + spread, window.bottom)) {
                val row = (y - window.top) * window.width - window.left
                for (x in max(box.left - spread, window.left) until min(box.right + spread, window.right)) {
                    if (ranks[row + x] in 1..core.count) return@filter true
                }
            }
            false
        }

        private fun judge(
            search: Search,
            field: Field,
            core: Core,
            ground: Ground,
            reached: List<Int>,
            blocks: List<List<Int>>,
        ): Verdict {
            val line = search.line
            fun noteRagged(solid: Double) {
                if (solid >= CLEARLY_RAGGED) return
                search.ragged += Core(core.share, core.radius, core.count, core.box, reached = null)
            }
            val spread = core.radius / Masks.PIXEL + 1
            val box = TextBox(
                max(0, core.box.left - spread),
                max(0, core.box.top - spread),
                min(this.width, core.box.right + spread),
                min(this.height, core.box.bottom + spread),
            )
            val width = box.width
            val height = box.height
            // No region this size is a bubble of the lines it could hold
            if (core.count > MAX_CLEAR_AREA * reached.sumOf { boxes[it].width.toLong() * boxes[it].height }) {
                return Verdict("too large")
            }
            if (search.wasRagged(core)) return Verdict("ragged as before")
            val most = field.solidAtMost(core)
            if (most < MIN_SOLID) {
                noteRagged(most)
                return Verdict("ragged, %.2f at most".format(most))
            }
            val region = field.grown(core, field.maskOf(core, box), box)
            val area = region.count { it }
            val held = reached.filter { near ->
                val of = boxes[near]
                var inside = 0
                for (y in max(of.top, box.top) until min(of.bottom, box.bottom)) {
                    for (x in max(of.left, box.left) until min(of.right, box.right)) {
                        if (region[(y - box.top) * width + x - box.left]) inside++
                    }
                }
                inside >= HELD * of.width * of.height
            }
            if (line !in held) return Verdict("the text is outside", stop = true)
            val text = held.map(boxes::get).reduce(TextBox::union)
            val textArea = held.sumOf { boxes[it].width.toLong() * boxes[it].height }.coerceAtLeast(1)
            if (area > MAX_CLEAR_AREA * textArea) return Verdict("too large")

            // The cheap tests first: most regions fail them
            val piece = Masks.largestPiece(region, width, height) ?: return Verdict("nothing left")
            val full = Masks.filled(piece, width, height)
            val fullArea = full.count { it }
            val solid = fullArea / Masks.hullArea(full, width, height).coerceAtLeast(1.0)
            val holes = 1 - area.toDouble() / fullArea
            if (holes > MAX_HOLES) return Verdict("holes %.2f".format(holes))
            if (solid < MIN_SOLID) {
                noteRagged(solid)
                return Verdict("ragged %.2f".format(solid))
            }

            // How much of its border lies on ink, and how much on the picture's edge
            val border = Masks.trace(piece, width, height)
            var onEdge = 0
            var onInk = 0
            for (index in border) {
                val x = box.left + index % width
                val y = box.top + index / width
                if (x <= 1 || y <= 1 || x >= this.width - 2 || y >= this.height - 2) {
                    onEdge++
                } else if (field.touchesInk(x, y)) {
                    onInk++
                }
            }
            val real = onInk.toDouble() / border.size
            val edge = onEdge.toDouble() / border.size
            val walled = real + edge >= CLEAR_BORDER

            // An outline without a doubt: a large one, or one the picture's edge cuts, may pass
            val clear = core.share <= CLEAR_RADIUS && walled && solid >= CLEAR_SOLID && holes <= CLEAR_HOLES
            if (area > MAX_AREA * textArea && !clear) return Verdict("too large")

            // The region's own middle, not that of the room looked at round it
            val across = border.minOf { it % width }..border.maxOf { it % width }
            val down = border.minOf { it / width }..border.maxOf { it / width }
            val shapeBox = TextBox(
                box.left + across.first,
                box.top + down.first,
                box.left + across.last + 1,
                box.top + down.last + 1,
            )
            var offX = abs(text.left + text.right - shapeBox.left - shapeBox.right) / 2.0 / shapeBox.width
            var offY = abs(text.top + text.bottom - shapeBox.top - shapeBox.bottom) / 2.0 / shapeBox.height
            if (clear && onEdge > 0) {
                // Cut by the edge, its middle says nothing along that side
                if (shapeBox.left <= 1 || shapeBox.right >= this.width - 1) offX = 0.0
                if (shapeBox.top <= 1 || shapeBox.bottom >= this.height - 1) offY = 0.0
            }
            if (max(offX, offY) > MAX_OFF_CENTRE) return Verdict("off centre %.2f".format(max(offX, offY)))
            if (ground.level < BubbleDetector.LIGHT && (ground.even < COLOUR_EVEN || solid < CLEAR_SOLID)) {
                return Verdict("art")
            }
            if ((real < MIN_REAL_BORDER || edge > MAX_EDGE_BORDER) && !(clear && edge <= MAX_CLEAR_EDGE_BORDER)) {
                return Verdict("border %.2f ink, %.2f edge".format(real, edge))
            }

            // The text's surround: how much of it is inside, and how even it is there
            val margin = SURROUND * max(MIN_SIZE, sizes[line])
            val areas = held.map { near ->
                TextBox(
                    max(0, (boxes[near].left - margin).toInt()),
                    max(0, (boxes[near].top - margin).toInt()),
                    min(this.width, (boxes[near].right + margin).toInt()),
                    min(this.height, (boxes[near].bottom + margin).toInt()),
                )
            }
            val whole = areas.reduce(TextBox::union)
            var around = 0
            var room = 0
            var seen = 0
            var other = 0
            val isAround = BooleanArray(whole.width)
            for (y in whole.top until whole.bottom) {
                isAround.fill(false)
                for (part in areas) {
                    if (y < part.top || y >= part.bottom || part.right <= part.left) continue
                    isAround.fill(true, part.left - whole.left, part.right - whole.left)
                }
                for (x in whole.left until whole.right) {
                    if (!isAround[x - whole.left]) continue
                    around++
                    if (x < box.left || y < box.top || x >= box.right || y >= box.bottom) continue
                    if (!full[(y - box.top) * width + x - box.left]) continue
                    room++
                    val index = y * this.width + x
                    if (covered[index]) continue
                    seen++
                    if (abs(grey.atIndex(index) - ground.level) > SOFT_LEVELS) other++
                }
            }
            val soft = if (seen == 0) 1.0 else other.toDouble() / seen
            // One line of many may be left out; one of four is a part of what is said
            val torn = blocks.any { block ->
                val inside = block.count { it in held }
                inside > 0 && inside * 5 < 4 * block.size
            }
            if (torn) return Verdict("tears a block")
            val enough = if (walled && soft <= TIGHT_SOFT) TIGHT_ROOM else MIN_ROOM
            if (room < enough * around) return Verdict("room %.2f".format(room.toDouble() / around))
            if (soft > MAX_SOFT) return Verdict("soft %.2f".format(soft))
            // The ball may be large for the text even when it is not for the line it was sought for: junk
            // running up the page over a note's rows, taken for lettering three times theirs
            val ofText =
                core.radius.toDouble() / Masks.PIXEL / held.map { max(MIN_SIZE, sizes[it]) }.sorted()[held.size / 2]
            if (max(core.share, ofText) > LOOSE_RADIUS && solid < CLEAR_SOLID) {
                return Verdict("loose %.2f".format(solid))
            }
            // A caption let into a picture: its ground is one, the rest of the region another. A larger
            // ball would only find a smaller part of the same
            val tinted = shareOfOtherGround(ground, full, box)
            if (tinted > MAX_OTHER_GROUND) return Verdict("other ground %.2f".format(tinted), stop = true)
            val shape = shapeOf(full, box) ?: return Verdict("nothing left")
            val notes = "ink %.2f, solid %.2f, room %.2f, ground %.0f"
                .format(real, solid, room.toDouble() / around, ground.level)
            return Verdict(notes, held, shape)
        }

        /** How much of [region], over [box], is neither lines nor ink nor of the text's [ground]. */
        private fun shareOfOtherGround(ground: Ground, region: BooleanArray, box: TextBox): Double {
            var all = 0
            var other = 0
            val level = ground.level
            for (y in 0 until box.height) {
                for (x in 0 until box.width) {
                    val at = (box.top + y) * width + box.left + x
                    if (!region[y * box.width + x] || covered[at]) continue
                    all++
                    val off = abs(grey.atIndex(at) - level)
                    if (off >= LEAST_OTHER_LEVELS && off <= MOST_OTHER_LEVELS) other++
                }
            }
            return if (all == 0) 0.0 else other.toDouble() / all
        }

        private fun Field.touchesInk(x: Int, y: Int): Boolean {
            for (ny in max(y - 1, 0)..min(y + 1, height - 1)) {
                for (nx in max(x - 1, 0)..min(x + 1, width - 1)) if (isInk(nx, ny)) return true
            }
            return false
        }

        /** [mask], over [box] of this picture, in the page's pixels, pulled in as the first search's shapes are. */
        private fun shapeOf(mask: BooleanArray, box: TextBox): BubbleShape? {
            val pull = (BubbleDetector.ERODE_PX.toDouble() / factor).roundToInt() * Masks.PIXEL
            val outside = BooleanArray(mask.size) { !mask[it] }
            val depth = Masks.distances(outside, box.width, box.height, edgeCounts = true)
            val inside = BooleanArray(mask.size) { depth[it] > pull }
            val piece = Masks.largestPiece(inside, box.width, box.height) ?: return null
            val inner = Masks.largestRectangle(piece, box.width, box.height) ?: return null

            // Of its square of page pixels, the middle one
            fun pageX(x: Int) = (x + box.left) * factor + luma.left
            fun pageY(y: Int) = (y + box.top) * factor + luma.top
            val outline = Masks.simplify(Masks.trace(piece, box.width, box.height), box.width, OUTLINE_TOLERANCE)
                .flatMap { listOf(pageX(it % box.width) + factor / 2, pageY(it / box.width) + factor / 2) }
            if (outline.size < 6) return null
            return BubbleShape(
                outline,
                TextBox(pageX(inner.left), pageY(inner.top), pageX(inner.right), pageY(inner.bottom)),
                second = true,
            )
        }
    }

    /** Lines are searched at 16 to 32 pixels tall. */
    private const val LINE_PX = 16

    /** Searches begun and not taken in yet: enough to keep the threads busy while the first of them is waited for. */
    private const val AT_ONCE = 2 * SideBySide.THREADS

    private const val MIN_SIZE = 6

    /** How far round a line to look, in its sizes. */
    private const val REACH = 22

    private const val MIN_RING_PX = 10
    private const val TOLERANCE = 28
    private const val MIN_EVEN = 0.75
    private const val WHITE_GROUND = 230

    /** Grounds this close in level are one. */
    private const val SAME_GROUND = 6

    // Letters and specks round a line, in its sizes
    private const val LETTER_REACH = 0.3
    private const val SPECK = 0.45
    private const val SPECK_REACH = 0.6

    /** The ball's radius, in the line's sizes. */
    private val RADII = doubleArrayOf(0.0, 0.04, 0.08, 0.12, 0.17, 0.23, 0.3, 0.4, 0.5, 0.65, 0.8, 1.0)

    /** Past this radius only a region as solid as [CLEAR_SOLID]. */
    private const val LOOSE_RADIUS = 0.5

    /** A line is in a region that covers this share of its box. */
    private const val HELD = 0.8

    // Areas in the text's boxes
    private const val MAX_AREA = 9
    private const val MAX_HOLES = 0.12
    private const val MIN_SOLID = 0.8

    // Not worth growing nearly the same region again
    private const val CLEARLY_RAGGED = 0.76
    private const val SAME_BOX_PX = 4
    private const val MAX_OFF_CENTRE = 0.22

    // Shares of the border: on ink, on the picture's edge
    private const val MIN_REAL_BORDER = 0.6
    private const val MAX_EDGE_BORDER = 0.3

    // The text's surround, this many line sizes wide: text over a drawing has none
    private const val SURROUND = 0.35
    private const val MIN_ROOM = 0.93
    private const val SOFT_LEVELS = 12

    // Further from the text's ground than its own shades are, and not yet ink; and how much of a shape may be so
    private const val LEAST_OTHER_LEVELS = 16.0
    private const val MOST_OTHER_LEVELS = 70.0
    private const val MAX_OTHER_GROUND = 0.28
    private const val MAX_SOFT = 0.25

    /** A burst drawn tight round its word, on an even ground. */
    private const val TIGHT_ROOM = 0.75
    private const val TIGHT_SOFT = 0.1

    /** A ground that is not white has to be this even. */
    private const val COLOUR_EVEN = 0.95

    // An outline without a doubt
    private const val CLEAR_RADIUS = 0.4
    private const val CLEAR_BORDER = 0.95
    private const val CLEAR_SOLID = 0.9
    private const val CLEAR_HOLES = 0.02
    private const val MAX_CLEAR_AREA = 25
    private const val MAX_CLEAR_EDGE_BORDER = 0.5

    private const val OUTLINE_TOLERANCE = 1.0
}
