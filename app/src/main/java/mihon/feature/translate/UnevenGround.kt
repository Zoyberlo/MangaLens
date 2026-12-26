package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The page as it would be without a block's letters: [pixels] (ARGB) of [box], see-through where nothing was lettered.
 * [isTextLight]: outside bubbles, whether a light text is read there or a dark one ([SmoothGrounds]). [art]: in a bubble,
 * what clearly shows in it beside the letters ([UnevenGround.artIn]). [room]: outside bubbles, the ground round them a
 * text may be written on.
 */
class GroundPatch(
    val box: TextBox,
    val pixels: IntArray,
    val isTextLight: Boolean = false,
    val art: PixelMask? = null,
    val room: PixelMask? = null,
)

/**
 * Bubbles whose inside is not one colour: the art shows through, or fades into them, or the shape found is no bubble
 * but the light ground of a drawing. Painted over whole, such a one loses all that. So only the letters go, each pixel
 * in the colours round it. Pure; covered by `UnevenGroundTest`.
 */
internal object UnevenGround {

    /**
     * Whether the inside of [shape], in the colours of [read], differs from its middle colour in more than a few
     * places, away from the [lines] in it, their capitals [lettering] pixels tall, and from its drawings, which stay
     * anyway. [region]: what of the page can be read, [unread]: rows of letters there, which are no art.
     */
    fun isUneven(
        shape: BubbleShape,
        lines: List<TextBox>,
        lettering: Int,
        region: TextBox,
        unread: List<TextBox> = emptyList(),
        read: (TextBox) -> Pixels,
    ): Boolean {
        val box = clip(with(shape.box) { TextBox(left, top, right + 1, bottom + 1) }, region) ?: return false
        val pixels = read(box).pixels
        val step = max(1, max(box.width, box.height) / SAMPLES)
        val width = (box.width + step - 1) / step
        val height = (box.height + step - 1) / step
        val inside = Masks.ofPolygon(
            List(shape.outline.size) { (shape.outline[it] - if (it % 2 == 0) box.left else box.top) / step },
            0,
            0,
            width,
            height,
        )
        // The outline is soft, and so is a drawing's
        val rim = (max(MIN_RIM, (RIM * lettering).roundToInt()) + step - 1) / step
        // Which line's room each place is in, and -1 - line for the line itself
        val lineAt = IntArray(inside.size)
        fun mark(zone: TextBox, sign: Int) {
            for (y in max(0, (zone.top - box.top + step - 1) / step) until height) {
                if (box.top + y * step >= zone.bottom) break
                for (x in max(0, (zone.left - box.left + step - 1) / step) until width) {
                    if (box.left + x * step >= zone.right) break
                    lineAt[y * width + x] = sign
                }
            }
        }
        lines.forEachIndexed { index, line -> mark(zoneOf(line, AWAY), index + 1) }
        lines.forEachIndexed { index, line -> mark(zoneOf(line, CLOSE), -1 - index) }
        val isFree = BooleanArray(inside.size)
        for (index in inside.indices) {
            isFree[index] = inside[index] &&
                shape.drawings?.at(box.left + index % width * step, box.top + index / width * step) != true
        }
        val rows = unread.map { zoneOf(it, AWAY) }
        val seen = IntArray(inside.size)
        val isArt = BooleanArray(inside.size)
        val beside = Array(lines.size) { mutableListOf<Int>() }
        var count = 0
        var all = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                if (!inside[index]) continue
                all++
                if (lineAt[index] < 0 || x < rim || y < rim || x + rim >= width || y + rim >= height) continue
                if (!isFree[index - rim] || !isFree[index + rim]) continue
                if (!isFree[index - rim * width] || !isFree[index + rim * width]) continue
                val colour = pixels[y * step * box.width + x * step]
                if (lineAt[index] > 0) {
                    beside[lineAt[index] - 1] += colour
                } else {
                    isArt[count] = rows.none { it.has(box.left + x * step, box.top + y * step) }
                    seen[count++] = colour
                }
            }
        }
        if (count < MIN_SEEN) return false
        val middle = middleOf(seen, count)
        val other = (0 until count).filter { distance(seen[it], middle) > EVEN_LEVELS }
        if (other.size > MAX_UNEVEN * all) return true
        if (other.count(isArt::get) * step * step > MOST_ART * lettering * lettering) return true
        // The text may stand on the one part that is another colour
        return beside.any { round ->
            round.size >= MIN_BESIDE && distance(middleOf(round.toIntArray(), round.size), middle) > STRONG_LEVELS
        }
    }

    /**
     * The rows of letters in [shape] that nobody read, right over one of the [lines] or under it: "?!" below "WHAT".
     * They go with the text, or would stand under its translation. A row of dots that is a drawing stays.
     */
    fun unreadRows(
        shape: BubbleShape,
        lines: List<TextBox>,
        region: TextBox,
        read: (TextBox) -> Pixels,
    ): List<TextBox> {
        val box = clip(with(shape.box) { TextBox(left, top, right + 1, bottom + 1) }, region) ?: return emptyList()
        val pixels = read(box).pixels
        val inside = Masks.ofPolygon(shape.outline, box.left, box.top, box.width, box.height)
        val within = IntArray(pixels.size)
        var count = 0
        for (index in pixels.indices) if (inside[index]) within[count++] = pixels[index]
        if (count == 0) return emptyList()
        val ground = middleOf(within, count)
        val isInk = BooleanArray(pixels.size) { inside[it] && distance(pixels[it], ground) > STRONG_LEVELS }
        val marks = Masks.pieces(isInk, box.width, box.height).boxes
            .map { TextBox(it.left + box.left, it.top + box.top, it.right + box.left, it.bottom + box.top) }
            .filter { mark ->
                val (x, y) = (mark.left + mark.right) / 2 to (mark.top + mark.bottom) / 2
                lines.none { it.has(x, y) } && shape.drawings?.at(x, y) != true
            }
        return lines.flatMap { line ->
            val size = line.height
            val over = line.top - (UNREAD * size).toInt() until line.top
            val under = line.bottom until line.bottom + (UNREAD * size).toInt()
            listOf(over, under).mapNotNull { rows ->
                val row = marks.filter { mark ->
                    mark.height <= LARGEST_MARK * size && (mark.top + mark.bottom) / 2 in rows &&
                        mark.right > line.left - size / 2 && mark.left < line.right + size / 2
                }
                val whole = row.reduceOrNull(TextBox::union) ?: return@mapNotNull null
                // One long piece may be letters run together, or a line; small ones by themselves are a screen
                val letters = row.filter { it.height >= LEAST_MARK * size }
                val isRow = letters.size > 1 || letters.any { it.width >= (if (row.size > 1) 1 else 2) * size }
                val off = abs(whole.left + whole.right - line.left - line.right) / 2
                whole.takeIf { isRow && it.height <= LARGEST_MARK * size && off <= max(size, line.width / 4) }
            }
        }.distinct()
    }

    /**
     * The ground under the letters of the [lines] of one block in the bubble [outline]; null when there is nothing to
     * paint out. [read] gives the pixels of a part of [region], where [others] are written too and [drawings] stay: they
     * are no ground.
     */
    fun patchOf(
        outline: List<Int>,
        lines: List<TextBox>,
        region: TextBox,
        others: List<TextBox> = emptyList(),
        drawings: PixelMask? = null,
        read: (TextBox) -> Pixels,
    ): GroundPatch? {
        val whole = lines.map { line -> withEnds(line, others, region, read) }
        val zones = whole.map { zoneOf(it, LETTERS) }
        val round = zones.reduceOrNull { a, b ->
            TextBox(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))
        } ?: return null
        val box = clip(round.grownBy(EDGE), region) ?: return null
        val (width, height) = box.width to box.height
        val pixels = read(box).pixels
        val inside = Masks.ofPolygon(outline, box.left, box.top, width, height)

        val letters = BooleanArray(pixels.size)
        for ((line, zone) in whole.zip(zones)) {
            val at = clip(zone, box) ?: continue
            val own = line.grownBy(1)
            val round = IntArray(at.width * at.height)
            var count = 0
            at.forEach { x, y ->
                if (!own.has(x, y)) box.index(x, y).let { if (inside[it]) round[count++] = pixels[it] }
            }
            if (count == 0) continue
            val ground = middleOf(round, count)
            val soft = max(1, (SOFT * min(line.width, line.height)).roundToInt())
            // As much round the line as the rim of its letters may reach
            val part = clip(at.grownBy(soft), box) ?: at
            val apart = IntArray(part.width * part.height)
            at.forEach { x, y -> apart[part.index(x, y)] = distance(pixels[box.index(x, y)], ground) }
            val other = Masks.grown(BooleanArray(apart.size) { apart[it] > INK_LEVELS }, part.width, part.height, soft)
            var beside = 0
            at.forEach { x, y -> if (!own.has(x, y) && inside[box.index(x, y)] && other[part.index(x, y)]) beside++ }
            val grown = if (beside > MAX_DOTS * count) {
                // On a screen of dots no pixel tells a letter: there the whole line goes, in the dots' mean
                val whole = zoneOf(line, WHOLE_LINE)
                BooleanArray(apart.size).also { all ->
                    at.forEach { x, y -> all[part.index(x, y)] = whole.has(x, y) }
                }
            } else {
                lettersIn(apart, part, at, zoneOf(line, WHOLE_LINE), soft)
            }
            part.forEach { x, y ->
                if (grown[part.index(x, y)]) box.index(x, y).let { if (inside[it]) letters[it] = true }
            }
        }
        if (letters.none { it }) return null

        // What may be gone by: the ground beside the letters, not the outline or what is behind it
        val isGround = BooleanArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                isGround[index] = !letters[index] && inside[index] && drawings?.at(box.left + x, box.top + y) != true &&
                    (x < EDGE || inside[index - EDGE]) && (x + EDGE >= width || inside[index + EDGE]) &&
                    (y < EDGE || inside[index - EDGE * width]) &&
                    (y + EDGE >= height || inside[index + EDGE * width])
            }
        }
        for (other in others) {
            clip(zoneOf(other, WHOLE_LINE), box)?.forEach { x, y -> isGround[box.index(x, y)] = false }
        }
        if (isGround.none { it }) return null
        return GroundPatch(box, filled(pixels, isGround, letters, width, height))
    }

    /**
     * What clearly shows in the bubble [outline] once the [lines] in it are painted out: pieces far from its middle
     * colour, a quarter of a letter long and more. A translation keeps off it if it can. Null when there is none.
     */
    fun artIn(outline: List<Int>, lines: List<TextBox>, region: TextBox, read: (TextBox) -> Pixels): PixelMask? {
        if (lines.isEmpty()) return null
        val whole = BubbleShape(outline, lines.first()).box
        val box = clip(with(whole) { TextBox(left, top, right + 1, bottom + 1) }.grownBy(EDGE), region) ?: return null
        val pixels = read(box).pixels
        val inside = Masks.ofPolygon(outline, box.left, box.top, box.width, box.height)
        val within = IntArray(pixels.size)
        var count = 0
        for (index in pixels.indices) if (inside[index]) within[count++] = pixels[index]
        if (count == 0) return null
        val ground = middleOf(within, count)
        // The outline's own pixels are inside
        val isAtEdge = Masks.grown(BooleanArray(pixels.size) { !inside[it] }, box.width, box.height, by = EDGE)
        val isArt = BooleanArray(pixels.size) { !isAtEdge[it] && distance(pixels[it], ground) > STRONG_LEVELS }
        for (line in lines) clip(zoneOf(line, LETTERS), box)?.forEach { x, y -> isArt[box.index(x, y)] = false }
        val size = lines.map { min(it.width, it.height) }.sorted()[lines.size / 2]
        val pieces = Masks.pieces(isArt, box.width, box.height)
        val isLong = pieces.boxes.map { max(it.width, it.height) >= LEAST_ART * size }
        for (index in isArt.indices) if (isArt[index]) isArt[index] = isLong[pieces.of[index]]
        return PixelMask(box, isArt).takeUnless { it.isEmpty }
    }

    /** The [line] with the letters and dots right before and after it that its box leaves out: "A" of "A CONTRACT". */
    private fun withEnds(line: TextBox, others: List<TextBox>, region: TextBox, read: (TextBox) -> Pixels): TextBox {
        val at =
            clip(zoneOf(line, WITH_ENDS), region)?.takeIf { line.height <= MAX_UPRIGHT * line.width } ?: return line
        val pixels = read(at).pixels
        val round = IntArray(pixels.size)
        var count = 0
        at.forEach { x, y -> if (!line.has(x, y)) round[count++] = pixels[at.index(x, y)] }
        if (count == 0) return line
        val ground = middleOf(round, count)
        val isInk = BooleanArray(pixels.size) { distance(pixels[it], ground) > STRONG_LEVELS }
        val pieces = Masks.pieces(isInk, at.width, at.height)
        val inked = IntArray(pieces.boxes.size)
        pieces.of.forEach { if (it >= 0) inked[it]++ }
        val own = TextBox(line.left - at.left, line.top - at.top, line.right - at.left, line.bottom - at.top)
        val atEnds = EndLetters.of(pieces.boxes, inked, listOf(own)) +
            EndLetters.dotsOf(pieces.boxes, listOf(own), line.height) { _, _ -> false }
        val ends = atEnds.map { pieces.boxes[it] }
            .map { TextBox(it.left + at.left, line.top, it.right + at.left, line.bottom) }
            .filter { end -> others.none { it.has((end.left + end.right) / 2, (end.top + end.bottom) / 2) } }
        return ends.fold(line, TextBox::union)
    }

    /**
     * The ground under the letters of [lines] that stand outside the shape [outline] found for their bubble: one that
     * touches the drawn outline cuts itself off, and a shape may end before its text does. Letters of other lines,
     * strokes of the art and the outline itself stay. Null when there are none.
     */
    fun outsideOf(
        outline: List<Int>,
        lines: List<TextBox>,
        others: List<TextBox>,
        region: TextBox,
        read: (TextBox) -> Pixels,
    ): GroundPatch? {
        val zones = lines.map { zoneOf(it, OUTSIDE) }
        val round = zones.reduceOrNull { a, b ->
            TextBox(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))
        } ?: return null
        val box = clip(round, region) ?: return null
        val (width, height) = box.width to box.height
        val inside = Masks.ofPolygon(outline, box.left, box.top, width, height)
        fun isOut(line: TextBox) = clip(line, box)?.let { at ->
            var out = 0
            at.forEach { x, y -> if (!inside[box.index(x, y)]) out++ }
            out > MIN_OUT * at.width * at.height
        } == true
        val cut = lines.zip(zones).filter { (line, _) ->
            line.height <= MAX_UPRIGHT * line.width && isOut(zoneOf(line, BESIDE))
        }
        if (cut.isEmpty()) return null

        val pixels = read(box).pixels
        val letters = BooleanArray(pixels.size)
        val isDrawn = BooleanArray(pixels.size)
        for ((line, zone) in cut) {
            val at = clip(zone, box) ?: continue
            val levels = IntArray(at.width * at.height)
            var count = 0
            at.forEach { x, y -> if (!line.has(x, y)) levels[count++] = pixels[box.index(x, y)] }
            if (count == 0) continue
            val ground = middleOf(levels, count)
            val strong = BooleanArray(at.width * at.height) {
                distance(pixels[box.index(at.left + it % at.width, at.top + it / at.width)], ground) > STRONG_LEVELS
            }
            val pieces = Masks.pieces(strong, at.width, at.height)
            val all = IntArray(pieces.boxes.size)
            val inLine = IntArray(all.size)
            val own = zoneOf(line, CLOSE)
            at.forEach { x, y ->
                val piece = pieces.of[at.index(x, y)]
                if (piece >= 0) {
                    all[piece]++
                    if (own.has(x, y)) inLine[piece]++
                }
            }
            val shifted = TextBox(line.left - at.left, line.top - at.top, line.right - at.left, line.bottom - at.top)
            val atEnds = EndLetters.of(pieces.boxes, all, listOf(shifted)).filter { piece ->
                val x = pieces.boxes[piece].run { (left + right) / 2 } + at.left
                val y = pieces.boxes[piece].run { (top + bottom) / 2 } + at.top
                others.none { it.has(x, y) }
            }
            val isLetter = pieces.boxes.mapIndexed { piece, bounds ->
                // The outline or a stroke of the art goes on past the line's room
                val goesOn = (bounds.left == 0 && at.left > region.left) || (bounds.top == 0 && at.top > region.top) ||
                    (bounds.right == at.width && at.right < region.right) ||
                    (bounds.bottom == at.height && at.bottom < region.bottom)
                !goesOn && (
                    piece in atEnds || (
                        inLine[piece] >= MOSTLY * all[piece] && all[piece] >= LEAST_INK * line.height * line.height &&
                            max(bounds.width, bounds.height) <= LONGEST * line.height
                        )
                    )
            }
            at.forEach { x, y ->
                val piece = pieces.of[at.index(x, y)]
                if (piece >= 0) (if (isLetter[piece]) letters else isDrawn)[box.index(x, y)] = true
            }
        }
        val soft = max(1, (SOFT * cut.minOf { (line, _) -> line.height }).roundToInt())
        val drawn = Masks.grown(isDrawn, width, height, 1)
        val out = Masks.grown(letters, width, height, soft).also { grown ->
            for (index in grown.indices) if (inside[index] || (drawn[index] && !letters[index])) grown[index] = false
        }
        if (out.none { it }) return null
        val near = Masks.grown(letters, width, height, soft + 1)
        val isGround = BooleanArray(pixels.size) { !near[it] && !drawn[it] }
        for (other in others) clip(other.grownBy(1), box)?.forEach { x, y -> isGround[box.index(x, y)] = false }
        if (isGround.none { it }) return null
        return GroundPatch(box, filled(pixels, isGround, out, width, height))
    }

    /**
     * Which pixels of [part] are letters, with their rim: those far [apart] from the ground, but for a stroke of the
     * art that goes on past [room] and is mostly outside the [line]; and close to them what is a little apart too, a
     * glow. What is a little apart by itself is another tone of the ground.
     */
    private fun lettersIn(apart: IntArray, part: TextBox, room: TextBox, line: TextBox, soft: Int): BooleanArray {
        val (width, height) = part.width to part.height
        val strong = BooleanArray(apart.size) { apart[it] > STRONG_LEVELS }
        val pieces = Masks.pieces(strong, width, height)
        val all = IntArray(pieces.boxes.size)
        val inLine = IntArray(all.size)
        part.forEach { x, y ->
            val piece = pieces.of[part.index(x, y)]
            if (piece >= 0) {
                all[piece]++
                if (line.has(x, y)) inLine[piece]++
            }
        }
        val goesOn = pieces.boxes.map { piece ->
            piece.left + part.left <= room.left || piece.top + part.top <= room.top ||
                piece.right + part.left >= room.right || piece.bottom + part.top >= room.bottom
        }
        val letters = BooleanArray(strong.size) { index ->
            val piece = pieces.of[index]
            piece >= 0 && (inLine[piece] * 2 >= all[piece] || !goesOn[piece])
        }
        val rim = Masks.grown(letters, width, height, soft)
        val glow = Masks.grown(letters, width, height, 2 * soft)
        return BooleanArray(rim.size) { rim[it] || (glow[it] && apart[it] > INK_LEVELS) }
    }

    /**
     * What to paint where [wanted], see-through elsewhere, made up from the [known] ones of [pixels] round it: the
     * picture is halved until every square has some, and each gap takes what the smaller picture has there.
     */
    private fun filled(
        pixels: IntArray,
        known: BooleanArray,
        wanted: BooleanArray,
        width: Int,
        height: Int,
    ): IntArray {
        val half = Level((width + 1) / 2, (height + 1) / 2)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                if (!known[index]) continue
                val colour = pixels[index]
                half.add(
                    y / 2 * half.width + x / 2,
                    1f,
                    (colour shr 16 and 0xFF).toFloat(),
                    (colour shr 8 and 0xFF).toFloat(),
                    (colour and 0xFF).toFloat(),
                )
            }
        }
        half.toMeans()
        val levels = mutableListOf(half)
        while (levels.last().run { max(this.width, this.height) } > 1) levels += levels.last().halved()
        for (at in levels.size - 2 downTo 0) levels[at].fillFrom(levels[at + 1])
        val filled = IntArray(pixels.size)
        half.forTwiceAsLarge(width, height, wanted::get) { index, r, g, b ->
            filled[index] = (0xFF shl 24) or (levelOf(r) shl 16) or (levelOf(g) shl 8) or levelOf(b)
        }
        return filled
    }

    private fun levelOf(mean: Float) = mean.roundToInt().coerceIn(0, 255)

    /** A picture of mean colours, and how many known pixels are in each. */
    private class Level(val width: Int, val height: Int) {
        val weight = FloatArray(width * height)
        val r = FloatArray(width * height)
        val g = FloatArray(width * height)
        val b = FloatArray(width * height)

        fun add(index: Int, count: Float, r: Float, g: Float, b: Float) {
            weight[index] += count
            this.r[index] += r * count
            this.g[index] += g * count
            this.b[index] += b * count
        }

        /** Once all is added. */
        fun toMeans() {
            for (index in weight.indices) {
                val count = weight[index]
                if (count == 0f) continue
                r[index] /= count
                g[index] /= count
                b[index] /= count
                // The nearest count, not the most
                weight[index] = min(count, 1f)
            }
        }

        fun halved(): Level {
            val small = Level((width + 1) / 2, (height + 1) / 2)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val index = y * width + x
                    if (weight[index] == 0f) continue
                    small.add(y / 2 * small.width + x / 2, weight[index], r[index], g[index], b[index])
                }
            }
            return small.also(Level::toMeans)
        }

        /** Gives the gaps the colours of [small], half as large and without any. */
        fun fillFrom(small: Level) = small.forTwiceAsLarge(width, height, { weight[it] == 0f }) { index, r, g, b ->
            this.r[index] = r
            this.g[index] = g
            this.b[index] = b
        }

        /** The colours here at each [wanted] pixel of a picture twice as large, going over evenly from one to the next. */
        inline fun forTwiceAsLarge(
            wide: Int,
            high: Int,
            wanted: (index: Int) -> Boolean,
            give: (index: Int, r: Float, g: Float, b: Float) -> Unit,
        ) {
            for (y in 0 until high) {
                val inY = (y - 0.5f) / 2
                val top = inY.toInt().coerceIn(0, height - 1)
                val down = (inY - top).coerceIn(0f, 1f)
                val above = top * width
                val below = min(top + 1, height - 1) * width
                for (x in 0 until wide) {
                    val index = y * wide + x
                    if (!wanted(index)) continue
                    val inX = (x - 0.5f) / 2
                    val left = inX.toInt().coerceIn(0, width - 1)
                    val right = min(left + 1, width - 1)
                    val across = (inX - left).coerceIn(0f, 1f)
                    give(
                        index,
                        r.between(above + left, above + right, below + left, below + right, across, down),
                        g.between(above + left, above + right, below + left, below + right, across, down),
                        b.between(above + left, above + right, below + left, below + right, across, down),
                    )
                }
            }
        }

        /** Between four neighbours of [this]: [across] of the way to the right ones, [down] of it to the lower ones. */
        fun FloatArray.between(a: Int, b: Int, c: Int, d: Int, across: Float, down: Float): Float {
            val above = this[a] * (1 - across) + this[b] * across
            val below = this[c] * (1 - across) + this[d] * across
            return above * (1 - down) + below * down
        }
    }

    /** The middle level of each channel of the first [count] of [colours]. */
    private fun middleOf(colours: IntArray, count: Int): Int {
        // All three in one go: this is asked of every pixel of a bubble
        val levels = IntArray(3 * 256)
        for (index in 0 until count) {
            val colour = colours[index]
            levels[colour shr 16 and 0xFF]++
            levels[256 + (colour shr 8 and 0xFF)]++
            levels[512 + (colour and 0xFF)]++
        }
        return (0..2).fold(0) { middle, channel ->
            var seen = 0
            var level = -1
            while (seen * 2 <= count) seen += levels[256 * channel + ++level]
            middle shl 8 or level
        }
    }

    /** By the channel they differ in the most. */
    fun distance(a: Int, b: Int): Int =
        max(abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)), abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)))
            .coerceAtLeast(abs((a and 0xFF) - (b and 0xFF)))

    /** Where the letters of [line] may be: missed ones at its ends, and what of them its box cut. */
    private fun zoneOf(line: TextBox, share: Pair<Float, Float>): TextBox {
        val size = min(line.width, line.height)
        val sideways = (share.first * size).roundToInt()
        val upAndDown = (share.second * size).roundToInt()
        return TextBox(line.left - sideways, line.top - upAndDown, line.right + sideways, line.bottom + upAndDown)
    }

    private fun clip(box: TextBox, to: TextBox): TextBox? =
        TextBox(max(box.left, to.left), max(box.top, to.top), min(box.right, to.right), min(box.bottom, to.bottom))
            .takeIf { it.left < it.right && it.top < it.bottom }

    private fun TextBox.grownBy(by: Int) = TextBox(left - by, top - by, right + by, bottom + by)

    private fun TextBox.has(x: Int, y: Int) = x in left until right && y in top until bottom

    private fun TextBox.index(x: Int, y: Int) = (y - top) * width + x - left

    private inline fun TextBox.forEach(visit: (x: Int, y: Int) -> Unit) {
        for (y in top until bottom) for (x in left until right) visit(x, y)
    }

    private const val SAMPLES = 96
    private const val MIN_SEEN = 40
    private const val MIN_BESIDE = 30

    // Kept from the outline and the drawings, in letter heights and in pixels
    private const val RIM = 0.15f
    private const val MIN_RIM = 2
    private const val EDGE = 2

    // Round a line, in its sizes, sideways and up and down: what is not looked at, where its letters are, and what
    // goes when they can't be told
    private val AWAY = 0.6f to 0.4f
    private val CLOSE = 0.2f to 0.15f
    private val LETTERS = 1.2f to 0.3f
    private val WITH_ENDS = 1.7f to 0.3f
    private val WHOLE_LINE = 0.3f to 0.2f

    // Letters outside the shape: how far to look for them, how much of a line has to be there, and what of a piece
    // of ink in the line, how long at the most and how much at least in its heights, for a letter
    private val OUTSIDE = 1.3f to 0.35f
    private val BESIDE = 0.8f to 0.1f
    private const val MIN_OUT = 0.04
    private const val MOSTLY = 0.7
    private const val LONGEST = 1.6
    private const val LEAST_INK = 0.01
    private const val MAX_UPRIGHT = 1.5

    /** A JPEG's noise away from the letters stays under it. */
    private const val EVEN_LEVELS = 6

    /** The share of a bubble that may be of another colour. */
    private const val MAX_UNEVEN = 0.04

    /** And so much of it at the most, in the letters' heights squared: in a large bubble a face is a small share. */
    private const val MOST_ART = 0.6

    /** A piece of art a text keeps off, in the letters' heights: shorter ones are specks. */
    private const val LEAST_ART = 0.25

    // A row of letters nobody read, in the heights of the line beside it: how tall a letter, the row, and how far its middle
    private const val LEAST_MARK = 0.5
    private const val LARGEST_MARK = 1.5
    private const val UNREAD = 1.6

    /** This far from the ground beside a line a pixel is not it, and this far it is a letter's. */
    private const val INK_LEVELS = 16
    private const val STRONG_LEVELS = 48

    /** The rim round letters that goes with them, in the line's sizes. */
    private const val SOFT = 0.18f

    /** The share of the ground beside a line that would go with the letters on a screen of dots. */
    private const val MAX_DOTS = 0.6
}
