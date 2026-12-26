package mihon.feature.translate

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Axis-aligned box in image pixels — the Android-free half of a
 * [RecognizedBlock]. The recognizer hands back boxes and strings; everything
 * this app then decides about them is plain arithmetic, so it lives here where
 * a test can reach it without a device or an image.
 */
data class TextBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {

    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun union(other: TextBox) = TextBox(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )

    /** The box with [change] done to each of its edges. */
    fun map(change: (Int) -> Int) = TextBox(change(left), change(top), change(right), change(bottom))

    /** Whether the two share any area, as `android.graphics.Rect.intersects` decides it. */
    fun intersects(other: TextBox): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/**
 * A recognized string and where it sat on the page; [corners] as
 * `RecognizedBlock.corners`, when they are known, and [isDoubtful] as
 * [ReadLine.isDoubtful]. [cutFrom]: the box of the line over two texts that it is
 * a piece of ([FoundLine.cutFrom]). [isByRegion]: ML Kit has no line there, only
 * the second finder ([ReadLine.region]).
 */
data class TextItem(
    val text: String,
    val box: TextBox,
    val corners: List<Float>? = null,
    val isDoubtful: Boolean = false,
    val cutFrom: TextBox? = null,
    val isByRegion: Boolean = false,
) {

    /** Which way it runs, in degrees clockwise from level. */
    val angle: Float get() = corners?.let(LineReader::angleOf) ?: 0f

    /** Its corners, or its box's when it has none. */
    val outline: List<Float> get() =
        corners ?: with(box) { listOf(left, top, right, top, right, bottom, left, bottom) }.map(Int::toFloat)
}

/**
 * A block [OcrLayout.cluster] built: [members] are the indices of the items it
 * was joined from, in the order they are read.
 */
data class Cluster(val members: List<Int>, val text: String, val box: TextBox)

/**
 * What [OcrLayout.layOut] made of a selection's lines: the lines
 * [OcrLayout.dedupeIndices] kept, and every block, its members indexing the
 * lines given, with [skipped] saying why a block is not translated (null when
 * it is).
 */
data class SelectionLayout(val deduped: List<Int>, val blocks: List<Cluster>, val skipped: List<String?>) {
    /** Indices into [blocks] of the ones translated, in order. */
    val kept: List<Int> get() = blocks.indices.filter { skipped[it] == null }

    /** The lines that are no text: something drawn that a recognizer took for letters. */
    val drawn: Set<Int> get() = blocks.indices
        .filter { skipped[it] == OcrLayout.INK_OF_THE_DRAWING || skipped[it] == OcrLayout.SOUND_ON_THE_DRAWING }
        .flatMap { blocks[it].members }.toSet()
}

/**
 * Turns the boxes a recognizer returns into the blocks the reader shows.
 *
 * ML Kit reports a speech bubble as one box per line, which would be
 * translated a line at a time — badly, since each line is a sentence fragment.
 * These rules put the bubble back together.
 */
object OcrLayout {

    /** [cluster] without the members. */
    fun merge(
        items: List<TextItem>,
        language: TranslationSourceLanguage,
        ink: PageInk = PageInk.NONE,
    ): List<TextItem> = cluster(items, language, ink).map { TextItem(it.text, it.box) }

    /**
     * Groups lines into the blocks a reader sees, keeping which of [items]
     * went into each, in reading order: the regression fixtures and the debug
     * view need to say which lines a block was built from.
     *
     * Lines in different bubbles ([ink], by item index) are never one block.
     * One bubble's shape may hold several utterances, bubbles drawn joined:
     * its lines join one under the other ([sameColumn]), then the pieces of a
     * row. Lines outside bubbles join pairwise when
     * [canJoin] says so and nothing lies between them, compared box to box,
     * never through a block's grown box: a grown box reached across the gap
     * between two bubbles and joined them (DEF-15).
     */
    fun cluster(
        items: List<TextItem>,
        language: TranslationSourceLanguage,
        ink: PageInk = PageInk.NONE,
    ): List<Cluster> {
        // Japanese and Chinese do not put spaces between the lines of a bubble
        val separator = when (language) {
            TranslationSourceLanguage.JAPANESE, TranslationSourceLanguage.CHINESE -> ""
            else -> " "
        }

        /** Pieces of one line that ran across two texts: no word's gap joins them again. */
        fun areCutApart(i: Int, j: Int) = items[i].cutFrom != null && items[i].cutFrom == items[j].cutFrom
        val gaps = items.indices.filter { ink.bubble(it) != null }.groupBy { ink.bubble(it) }
            .mapValues { (_, lines) -> usualGap(lines.map { items[it].box }) }

        /** Outside bubbles: whatever their boxes say. */
        fun mayJoin(i: Int, j: Int) =
            !leanApart(items[i], items[j]) && !startsNote(items[i], items[j]) && !ink.hasInkBetween(i, j) &&
                !areCutApart(i, j)
        val parent = IntArray(items.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (i in items.indices) {
            for (j in i + 1 until items.size) {
                val bubbleI = ink.bubble(i)
                val bubbleJ = ink.bubble(j)
                val joins = if (bubbleI != null || bubbleJ != null) {
                    bubbleI == bubbleJ && !isNoteBeside(items[i], items[j]) &&
                        (
                            sameColumn(items[i].box, items[j].box, gaps.getValue(bubbleI)) ||
                                canJoinLeaning(items[i], items[j])
                            )
                } else {
                    val (a, b) = items[i].box to items[j].box
                    val fits = canJoin(a, b) || canJoin(items[i].tallBox(), items[j].tallBox())
                    mayJoin(i, j) && ((fits && !areColumnsApart(a, b)) || canJoinLeaning(items[i], items[j]))
                }
                if (joins) parent[root(i)] = root(j)
            }
        }
        for ((i, j) in evenRows(items.indices.filter { ink.bubble(it) == null }, items, ::mayJoin)) {
            parent[root(i)] = root(j)
        }
        // A row's pieces, unless both sides are columns of their own
        val held = items.indices.groupingBy(::root).eachCount()
        val alone = items.indices.map { held.getValue(root(it)) == 1 }
        for (i in items.indices) {
            for (j in i + 1 until items.size) {
                if (ink.bubble(i) != ink.bubble(j) || root(i) == root(j) || !(alone[i] || alone[j])) continue
                val joins = if (ink.bubble(i) != null) {
                    fun rowsOf(line: Int) = items.indices.filter { root(it) == root(line) }.map { items[it].box }
                    onOneRow(items[i].box, items[j].box) && !areCutApart(i, j) &&
                        !isNoteBeside(items[i], items[j]) &&
                        !standsBeside(items[i].box, items[j].box, rowsOf(j)) &&
                        !standsBeside(items[j].box, items[i].box, rowsOf(i))
                } else {
                    canJoin(items[i].box, items[j].box) && mayJoin(i, j)
                }
                if (joins) parent[root(i)] = root(j)
            }
        }
        if (separator.isNotEmpty()) {
            for ((i, j) in goingOn(items, ink, ::root)) parent[root(i)] = root(j)
        }
        return items.indices.groupBy(::root).values
            .map { group -> inReadingOrder(group, items, language) }
            .sortedBy { it.min() }
            .map { members ->
                Cluster(
                    members = members,
                    text = OcrText.mended(members.joinToString(separator) { items[it].text }),
                    box = members.map { items[it].box }.reduce(TextBox::union),
                )
            }
    }

    /**
     * What of the page is cut out around [line] for the line recognizers, in a
     * [width] × [height] image; null when nothing is left.
     *
     * ML Kit's box hugs the glyphs it found, and the recognizer is handed
     * exactly that, so a box a few pixels tight costs a whole letter: "SAID
     * SHE" came back as "AID SHE", with the S still visible on the page beside
     * the overlay. The pixels were never in the image the model was given.
     *
     * Sideways is where it matters, because that is where a line begins and
     * ends, and where the detector clips a letter, it clips a whole one, so the
     * margin must be letter-sized: 12% of the height recovered only a sliver
     * of a clipped S, which the model then read as P. Vertically the margin
     * stays small so it cannot drag in the line above.
     */
    fun lineCrop(
        line: TextBox,
        width: Int,
        height: Int,
        side: Float = CROP_SIDE_PADDING,
        above: Float = CROP_VERTICAL_PADDING,
    ): TextBox? {
        val sideways = sideRoom(line.height.toFloat(), side).toInt()
        val vertical = roomAbove(line.height.toFloat(), above).toInt()
        return TextBox(
            (line.left - sideways).coerceAtLeast(0),
            (line.top - vertical).coerceAtLeast(0),
            (line.right + sideways).coerceAtMost(width),
            (line.bottom + vertical).coerceAtMost(height),
        ).takeIf { it.width > 0 && it.height > 0 }
    }

    /** How much page a line [size] tall is cut out with at each end. */
    fun sideRoom(
        size: Float,
        share: Float = CROP_SIDE_PADDING,
    ): Float = (size * share).coerceAtLeast(MIN_CROP_PADDING_PX)

    /** And above and below it. */
    fun roomAbove(
        size: Float,
        share: Float = CROP_VERTICAL_PADDING,
    ): Float = (size * share).coerceAtLeast(MIN_CROP_PADDING_PX)

    /**
     * Whether [lines] are lettering set vertically: each stands on its side, at
     * least [OcrText.VERTICAL_LINE_ASPECT] times taller than wide, and holds a
     * few letters. One letter or a "!" can be that narrow too; a word laid
     * flat never is. The overlay turns such a block's translation along it.
     */
    fun isVerticalLettering(lines: List<TextItem>): Boolean = lines.isNotEmpty() && lines.all { line ->
        line.box.height >= line.box.width * OcrText.VERTICAL_LINE_ASPECT &&
            line.text.count(Char::isLetterOrDigit) >= MIN_VERTICAL_LETTERS
    }

    /** Whether the lower of two lines starts a translator's note, "SFX: DORO": it goes on with no line above it. */
    private fun startsNote(a: TextItem, b: TextItem): Boolean =
        EnglishText.SOUND_NOTE.containsMatchIn((if (a.box.top > b.box.top) a else b).text)

    /** Whether two lines lean so differently that they are not one text: a number on a sign, and speech. */
    private fun leanApart(a: TextItem, b: TextItem): Boolean {
        // ML Kit gives a column's corners now upright, now along it
        if (a.box.isColumn() && b.box.isColumn()) return false
        return listOf(a, b).all { item -> item.text.count(Char::isLetter) >= MIN_LEANING_LETTERS } &&
            kotlin.math.abs(a.angle - b.angle) > MAX_LEAN_SPREAD
    }

    /**
     * Whether one of two lines in a bubble is level speech and the other a slanted note.
     * Not where both lean, each its own way: handwriting does.
     */
    private fun isNoteBeside(a: TextItem, b: TextItem): Boolean =
        leanApart(a, b) && minOf(kotlin.math.abs(a.angle), kotlin.math.abs(b.angle)) < MIN_LEAN

    private fun TextBox.isColumn() = height > width * VERTICAL_ASPECT

    /**
     * How tall the lettering of a block of [lines] is: its middle line's size. [heightOf]: a line's by its ink
     * ([LetterHeights]), which its box only comes near.
     */
    fun lettering(lines: List<TextItem>, turned: TurnedBox?, heightOf: (TextItem) -> Float? = { null }): Int {
        val leans = turned != null && !isVerticalLettering(lines)
        return lines.map { line ->
            heightOf(line)?.roundToInt()
                ?: line.corners?.takeIf { leans }?.let { hypot(it[6] - it[0], it[7] - it[1]).roundToInt() }
                ?: minOf(line.box.width, line.box.height)
        }.sorted()[lines.size / 2]
    }

    /**
     * The box along the text of a block of [lines] outside bubbles, when that
     * is not level: a straight one hides twice as much of the picture under a
     * slanted sound effect. Null when it is level, or its lines lean differently.
     */
    fun turnedBox(lines: List<TextItem>): TurnedBox? {
        val size = lettering(lines, turned = null)
        if (isVerticalLettering(lines)) {
            val box = lines.map { it.box }.reduce(TextBox::union)
            return TurnedBox(
                centreX = (box.left + box.right) / 2f,
                centreY = (box.top + box.bottom) / 2f,
                width = box.height.toFloat(),
                height = box.width.toFloat(),
                angle = VERTICAL_TURN,
                ends = size * TURNED_SIDES,
                sides = size * TURNED_SIDES,
            )
        }
        val angles = lines.map { it.angle }
        if (angles.max() - angles.min() > MAX_LEAN_SPREAD) return null
        val lengths = lines.map { line ->
            line.corners?.let { hypot(it[2] - it[0], it[3] - it[1]) } ?: line.box.width.toFloat()
        }
        val angle = angles.zip(lengths) { lean, length -> lean * length }.sum() / lengths.sum().coerceAtLeast(1f)
        if (kotlin.math.abs(angle) !in MIN_LEAN..MAX_LEAN) return null
        val along = cos(Math.toRadians(angle.toDouble())).toFloat()
        val down = sin(Math.toRadians(angle.toDouble())).toFloat()
        val points = lines.flatMap { it.outline.chunked(2) }
        // Along the text and across it
        val xs = points.map { (x, y) -> x * along + y * down }
        val ys = points.map { (x, y) -> y * along - x * down }
        val x = (xs.min() + xs.max()) / 2
        val y = (ys.min() + ys.max()) / 2
        val tall = lines.map { line ->
            line.corners?.let { hypot(it[6] - it[0], it[7] - it[1]) } ?: line.box.height.toFloat()
        }.sorted()[lines.size / 2]
        return TurnedBox(
            centreX = x * along - y * down,
            centreY = x * down + y * along,
            width = xs.max() - xs.min(),
            height = ys.max() - ys.min(),
            angle = angle,
            ends = tall * TURNED_ENDS,
            sides = tall * TURNED_SIDES,
        )
    }

    /**
     * Whether two lines outside bubbles can be lines of one block, box to box:
     * heights within [MAX_HEIGHT_RATIO]; on one row with at most a word's gap,
     * or stacked less than [VERTICAL_GAP_RATIO] of a line apart on a shared
     * axis (left edges, centres or right edges aligned). Distances are in
     * lines, so the rule holds at any zoom and lettering size; vertical text
     * is measured the same way turned a quarter.
     */
    fun canJoin(a: TextBox, b: TextBox): Boolean {
        val vertical = a.isColumn() && b.isColumn()
        val x = if (vertical) a.transposed() else a
        val y = if (vertical) b.transposed() else b
        val size = minOf(x.height, y.height).coerceAtLeast(1)
        if (maxOf(x.height, y.height) > size * MAX_HEIGHT_RATIO) return false
        val overlap = minOf(x.bottom, y.bottom) - maxOf(x.top, y.top)
        if (overlap >= size * SAME_ROW_OVERLAP) {
            return maxOf(x.left, y.left) - minOf(x.right, y.right) < size * ROW_GAP_RATIO
        }
        if (-overlap >= size * VERTICAL_GAP_RATIO) return false
        val tolerance = size * AXIS_TOLERANCE
        return kotlin.math.abs(x.left - y.left) <= tolerance ||
            kotlin.math.abs(x.right - y.right) <= tolerance ||
            kotlin.math.abs((x.left + x.right) - (y.left + y.right)) <= tolerance * 2
    }

    /**
     * [canJoin] for two lines that lean alike, "That surprised | me...": by their boxes
     * laid level, for the page's are far taller than the letters. The longer one says
     * how they lean, for a word of two letters gives no good angle.
     */
    private fun canJoinLeaning(a: TextItem, b: TextItem): Boolean {
        val (short, long) = listOf(a, b).sortedBy { it.box.width }
        if (kotlin.math.abs(long.angle) !in MIN_LEAN..MAX_LEAN_ACROSS) return false
        // A word of a few letters hardly shows a small lean
        val mayLean = kotlin.math.abs(long.angle) < SMALL_LEAN && short.text.count(Char::isLetter) <= FEW_LETTERS
        if (kotlin.math.abs(short.angle) < LineReader.MIN_ANGLE && !mayLean) return false
        if (kotlin.math.abs(short.angle - long.angle) > MAX_LEAN_ALIKE) return false
        val lean = Math.toRadians(long.angle.toDouble())
        val (x, y) = listOf(a, b).map { item ->
            val corners = item.outline.chunked(2)
            val alongs = corners.map { (x, y) -> (x * cos(lean) + y * sin(lean)).roundToInt() }
            val downs = corners.map { (x, y) -> (y * cos(lean) - x * sin(lean)).roundToInt() }
            TextBox(alongs.min(), downs.min(), alongs.max(), downs.max())
        }
        return canJoin(x, y) && !areColumnsApart(x, y)
    }

    /** The box of a line as if it had a tall letter: "an" between "What" and "idiot..." is as large as they are. */
    private fun TextItem.tallBox(): TextBox =
        if (LOW_LETTERS.matches(text)) box.copy(top = box.top - (box.height * 0.4).roundToInt()) else box

    /** On one row, further apart than words are: outside bubbles these may be two columns. */
    private fun areColumnsApart(a: TextBox, b: TextBox): Boolean {
        val size = minOf(a.height, b.height)
        return !(a.isColumn() && b.isColumn()) &&
            minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) >= size * SAME_ROW_OVERLAP &&
            maxOf(a.left, b.left) - minOf(a.right, b.right) >= size * WORD_GAP_RATIO
    }

    /**
     * Pairs of rows, one under the other among [rows], in runs of three and more
     * evenly spaced on one axis. ML Kit's boxes of one lettering may be 12 pixels
     * tall and 20, so that by the gaps between them such rows look apart; their
     * middles are not misled.
     */
    private fun evenRows(
        rows: List<Int>,
        items: List<TextItem>,
        mayJoin: (Int, Int) -> Boolean,
    ): List<Pair<Int, Int>> {
        fun middle(row: Int) = items[row].box.let { it.top + it.bottom } / 2f
        fun followers(row: Int): List<Int> = rows.filter { next ->
            val a = items[row].box
            val b = items[next].box
            val size = minOf(a.height, b.height)
            middle(next) - middle(row) in size * SAME_ROW_OVERLAP..size * EVEN_PITCH_RATIO &&
                !a.isColumn() && !b.isColumn() && maxOf(a.height, b.height) <= size * EVEN_HEIGHT_RATIO &&
                kotlin.math.abs(a.left + a.right - b.left - b.right) <= size * AXIS_TOLERANCE * 2 && mayJoin(row, next)
        }
        return rows.flatMap { first ->
            followers(first).flatMap { second ->
                val pitch = middle(second) - middle(first)
                followers(second).filter {
                    kotlin.math.abs(middle(it) - middle(second) - pitch) <= pitch * EVEN_PITCH_TOLERANCE
                }.flatMap { third -> listOf(first to second, second to third) }
            }
        }
    }

    /**
     * Whether two lines of one bubble's shape are one utterance, one above the
     * other: no further apart than the shape's lines usually are ([usualGap]).
     * On one axis they may be further, a line missing between them; bubbles drawn
     * joined stand askew.
     */
    private fun sameColumn(a: TextBox, b: TextBox, usualGap: Int): Boolean {
        val size = minOf(a.height, b.height).coerceAtLeast(1)
        if (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) >= size * SAME_ROW_OVERLAP) return false
        // A sound effect beside the speech
        if (maxOf(a.height, b.height) > size * 2) return false
        if (!overlapAcross(a, b)) return false
        val gap = maxOf(a.top, b.top) - minOf(a.bottom, b.bottom)
        val sameAxis = kotlin.math.abs((a.left + a.right) - (b.left + b.right)) <= size * SAME_AXIS * 2
        // Of two lines alone their own gap is the usual one, however far apart they stand: "SORRY." and "I-"
        val usual = minOf(usualGap * 2f + size * 0.3f, size * MOST_USUAL_GAP)
        return gap < maxOf(size * if (sameAxis) AXIS_GAP_RATIO else VERTICAL_GAP_RATIO, usual)
    }

    private fun overlapAcross(a: TextBox, b: TextBox) =
        minOf(a.right, b.right) - maxOf(a.left, b.left) >= COLUMN_OVERLAP * minOf(a.width, b.width)

    /**
     * Whether the word [alone] is a text of its own beside a [column], and not a
     * piece of its row [other]: the column's other rows stand on that row's axis,
     * and are off the axis the two would have together.
     */
    private fun standsBeside(alone: TextBox, other: TextBox, column: List<TextBox>): Boolean {
        val rows = column.filter { it != other && !onOneRow(it, other) }
        val whole = other.union(alone)
        fun rowOffAxis(row: TextBox, line: TextBox) =
            offAxis(row, line) / minOf(row.height, other.height).coerceAtLeast(1)
        return rows.size >= 2 &&
            rows.all { rowOffAxis(it, other) <= OWN_ROW_AXIS && rowOffAxis(it, whole) >= OTHER_ROW_AXIS }
    }

    /** Between the middles of [a] and [b] across the page. */
    private fun offAxis(a: TextBox, b: TextBox) = kotlin.math.abs(a.left + a.right - b.left - b.right) / 2f

    /**
     * Blocks that one sentence runs through, as pairs of lines, the last of the one
     * and the first of the other: the upper one ends without a mark, and the lower
     * is right under it. They were left apart for one line's box, far too tall or in
     * a false bubble. Two bubbles stay two; over a bubble's edge, or ink, only what
     * cannot be a sentence's end goes on.
     */
    private fun goingOn(items: List<TextItem>, ink: PageInk, root: (Int) -> Int): List<Pair<Int, Int>> {
        val blocks = items.indices.groupBy(root).values.map { lines -> lines.sortedBy { items[it].box.top } }

        // One line's box may be too tall: no taller than its block's usually are
        fun sizeOf(line: Int, block: List<Int>) =
            minOf(items[line].box.height.toDouble(), block.map { items[it].box.height }.average()).toFloat()

        fun goesOn(upper: List<Int>, lower: List<Int>): Boolean {
            val last = upper.last()
            val first = lower.first()
            if (ink.bubble(last) != null && ink.bubble(first) != null) return false
            val isUnfinished = OcrText.isUnfinished(items[last].text)
            val isOpen = ink.bubble(last) == null && ink.bubble(first) == null && !ink.hasInkBetween(last, first)
            if (!isOpen && !isUnfinished) return false
            if (items[first].text.none(Char::isLetter) || startsNote(items[last], items[first])) return false

            val a = items[last].box
            val b = items[first].box
            val sizes = listOf(sizeOf(last, upper), sizeOf(first, lower))
            val size = sizes.min().coerceAtLeast(1f)
            val gap = b.top - a.bottom
            val offEdge = kotlin.math.abs(a.left - b.left) * EDGE_AGAINST_AXIS
            return sizes.max() < size * (if (isUnfinished) UNFINISHED_HEIGHT_RATIO else GOING_ON_HEIGHT_RATIO) &&
                b.top > a.top + size * MIN_LOWER && gap < size * VERTICAL_GAP_RATIO &&
                gap > -maxOf(a.height, b.height) * MAX_ROWS_OVERLAP &&
                minOf(offAxis(a, b), offEdge) < size * SAME_AXIS
        }

        return blocks.mapNotNull { upper ->
            val said = upper.joinToString(" ") { items[it].text }
            if (OcrText.endsSentence(items[upper.last()].text) || said.count(Char::isLetter) < MIN_LETTERS) {
                return@mapNotNull null
            }
            blocks.firstOrNull { it !== upper && goesOn(upper, it) }?.let { upper.last() to it.first() }
        }
    }

    /** Side by side on one row, less than one and a half lines apart. */
    private fun onOneRow(a: TextBox, b: TextBox): Boolean {
        val size = minOf(a.height, b.height).coerceAtLeast(1)
        return minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) >= size * SAME_ROW_OVERLAP &&
            maxOf(a.left, b.left) - minOf(a.right, b.right) < size * PIECE_GAP_RATIO
    }

    /** The middle one of the gaps between each of [lines] and the next under it. */
    private fun usualGap(lines: List<TextBox>): Int {
        val gaps = lines.mapNotNull { line ->
            lines.filter { next ->
                next.top > line.top && overlapAcross(line, next) &&
                    minOf(line.bottom, next.bottom) - maxOf(line.top, next.top) <
                    minOf(line.height, next.height) * SAME_ROW_OVERLAP
            }.minOfOrNull { it.top - line.bottom }
        }.sorted()
        return if (gaps.isEmpty()) 0 else gaps[(gaps.size - 1) / 2].coerceAtLeast(0)
    }

    private fun TextBox.transposed() = TextBox(top, left, bottom, right)

    /**
     * A block's lines in reading order: rows top to bottom, a row right to
     * left for Japanese, whose vertical columns run that way, and left to
     * right otherwise. A line starting less than half a line below the row's
     * first is on that row. Text that leans is levelled first: the box of one of
     * its lines reaches far past the next one's top.
     */
    private fun inReadingOrder(
        group: List<Int>,
        items: List<TextItem>,
        language: TranslationSourceLanguage,
    ): List<Int> {
        val rows = mutableListOf<MutableList<Int>>()
        val boxes = group.zip(levelled(group.map(items::get))).toMap()
        for (line in group.sortedBy { boxes.getValue(it).top }) {
            val row = rows.lastOrNull()
            val first = row?.first()?.let(boxes::getValue)
            val box = boxes.getValue(line)
            if (first != null &&
                kotlin.math.abs(box.top - first.top) < minOf(first.height, box.height).coerceAtLeast(1) / 2
            ) {
                row += line
            } else {
                rows += mutableListOf(line)
            }
        }
        return rows.flatMap { row ->
            if (language == TranslationSourceLanguage.JAPANESE) {
                row.sortedByDescending { boxes.getValue(it).left }
            } else {
                row.sortedBy { boxes.getValue(it).left }
            }
        }
    }

    /** The boxes of a block's [lines], turned back by as much as the block leans. */
    private fun levelled(lines: List<TextItem>): List<TextBox> {
        val angle = lines.takeIf { it.size > 1 }?.let(::turnedBox)?.angle?.takeIf { it != VERTICAL_TURN }
            ?: return lines.map { it.box }
        val along = cos(Math.toRadians(angle.toDouble()))
        val down = sin(Math.toRadians(angle.toDouble()))
        return lines.map { line ->
            val points = line.outline.chunked(2)
            val xs = points.map { (x, y) -> (x * along + y * down).roundToInt() }
            val ys = points.map { (x, y) -> (y * along - x * down).roundToInt() }
            TextBox(xs.min(), ys.min(), xs.max(), ys.max())
        }
    }

    /**
     * How many times smaller a page of this size is read: a very large one at half its
     * size. Not a long strip: there the width counts, and it is read in bands.
     */
    fun shrinkOf(width: Int, height: Int): Int =
        if (height > MAX_FULL_HEIGHT && RegionReader.stripWidth(width, height) == null) 2 else 1

    /**
     * Splits a tall region into horizontal bands no taller than [maxHeight],
     * overlapping by [overlap] so no line of text falls on a seam.
     *
     * Without this a generous selection is downsampled to fit the recognizer's
     * input limit, which shrinks the lettering and loses the smaller lines
     * outright — selecting *more* of a bubble made it read *worse*, which is
     * the opposite of what anyone expects.
     */
    fun splitIntoBands(region: TextBox, maxHeight: Int, overlap: Int): List<TextBox> {
        if (region.height <= maxHeight || maxHeight <= 0) return listOf(region)
        val step = (maxHeight - overlap).coerceAtLeast(1)
        val bands = mutableListOf<TextBox>()
        var top = region.top
        while (top < region.bottom) {
            val bottom = (top + maxHeight).coerceAtMost(region.bottom)
            bands += TextBox(region.left, top, region.right, bottom)
            if (bottom >= region.bottom) break
            top += step
        }
        return bands
    }

    /**
     * Drops repeats of the same text produced by the overlap between bands.
     * Without it a line caught by two bands is merged into "TEXT TEXT".
     */
    fun dedupeOverlapping(items: List<TextItem>): List<TextItem> = dedupeIndices(items).map(items::get)

    /** [dedupeOverlapping], as the indices of the items it keeps, in order. */
    fun dedupeIndices(items: List<TextItem>): List<Int> {
        val kept = mutableListOf<Int>()
        items.forEachIndexed { index, item ->
            val twin = kept.indexOfFirst { isSameLine(items[it], item) }
            if (twin < 0) {
                kept += index
            } else if (lettersOf(item.text).length > lettersOf(items[kept[twin]].text).length) {
                kept[twin] = index
            }
        }
        return kept.sorted()
    }

    /** One line read twice, the second time perhaps only in part: "ESE ARROWS WAS" and "THESE ARROWS WAS". */
    private fun isSameLine(a: TextItem, b: TextItem): Boolean {
        if (overlapRatio(a.box, b.box) <= DUPLICATE_OVERLAP) return false
        val (inner, outer) = listOf(a, b).sortedBy { lettersOf(it.text).length }
        val short = lettersOf(inner.text)
        val long = lettersOf(outer.text)
        if (short == long) return short.isNotEmpty() || a.text.equals(b.text, ignoreCase = true)
        if (short.length < 3 || short !in long) return false
        // Inside the whole line's box any scrap of it is that line: one off a band's edge may be short
        return short.length >= DUPLICATE_SHARE * long.length || holds(outer.box, inner.box)
    }

    /** Whether [inner] lies in [outer], but for a pixel or two. */
    private fun holds(outer: TextBox, inner: TextBox) =
        inner.left >= outer.left - EDGE_PX && inner.right <= outer.right + EDGE_PX &&
            inner.top >= outer.top - EDGE_PX && inner.bottom <= outer.bottom + EDGE_PX

    private fun lettersOf(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

    /**
     * Why a merged block is not worth translating, or null when it is: it lies
     * outside the selection (the padded area around it only helps rebuild
     * bubbles the selection cuts), or it is shorter than two characters or has
     * no letters. Merge first, filter second: see `PageTranslator`.
     */
    fun skipReason(item: TextItem, selection: TextBox): String? = when {
        !item.box.intersects(selection) -> "outside the selection"
        item.text.length < 2 || item.text.none { it.isLetter() } -> "no letters"
        else -> null
    }

    /** Blocks translated per selection at most; the rest are dropped as "over the block limit". */
    const val MAX_BLOCKS_PER_SELECTION = 60

    /**
     * The whole pure step between recognition and translation: drop band
     * repeats, group the lines into blocks ([ink], by line index: the bubbles
     * `BubbleDetector` found), then skip the blocks outside
     * [selection] or without letters, those outside a bubble that no reader is
     * sure of or that are but [sounds] drawn there, in no small bubble of their own
     * either ([isFramed], see [SoundFrame]), those in what only looks like a bubble,
     * and those past the cap.
     * `PageTranslator` runs this, and the regression fixtures replay it.
     *
     * Merge first, filter second. The other way round drops a bubble's first
     * line whenever the selection starts just below it — the line is discarded
     * before merging can rejoin it, and the padded area that was supposed to
     * make selections forgiving never gets a say. That is why "I KNEW IT" kept
     * vanishing off the top of its own bubble.
     */
    fun layOut(
        lines: List<TextItem>,
        language: TranslationSourceLanguage,
        selection: TextBox,
        ink: PageInk = PageInk.NONE,
        isStrip: Boolean = false,
        sounds: SoundWords = SoundWords(),
        isWord: ((String) -> Boolean)? = null,
        isFramed: (TextBox) -> Boolean = { false },
    ): SelectionLayout {
        val deduped = dedupeIndices(lines)
        val position = deduped.withIndex().associate { it.value to it.index }
        val dedupedInk = PageInk(
            bubbles = ink.bubbles,
            bubbleOf = deduped.map(ink::bubble),
            inkBetween = ink.inkBetween.mapNotNull { (a, b) ->
                val x = position[a] ?: return@mapNotNull null
                val y = position[b] ?: return@mapNotNull null
                minOf(x, y) to maxOf(x, y)
            }.toSet(),
        )
        val blocks = cluster(deduped.map(lines::get), language, dedupedInk)
            .map { it.copy(members = it.members.map(deduped::get)) }
        var translated = 0
        val skipped = blocks.map { block ->
            // The first search's bubbles hold speech; a shape round an address is a badge
            val bubble = ink.bubble(block.members.first())?.let(ink.bubbles::getOrNull)
            val spoken = bubble?.second == false
            val isOutside = ink.bubble(block.members.first()) == null
            skipReason(TextItem(block.text, block.box), selection)
                ?: "a site's address".takeIf {
                    OcrText.isSiteAddress(block.text) || (!spoken && OcrText.holdsSiteAddress(block.text))
                }
                ?: "a group's mark".takeIf { !spoken && OcrText.isGroupMark(block.text) }
                ?: "no English".takeIf {
                    isOutside && isWord != null && language == TranslationSourceLanguage.ENGLISH &&
                        OcrText.isNoEnglish(block.text, isWord)
                }
                ?: INK_OF_THE_DRAWING.takeIf { isOutside && block.members.all { lines[it].isDoubtful } }
                ?: SOUND_ON_THE_DRAWING.takeIf {
                    isOutside && (sounds.areAll(block.text) || (isStrip && isLoneWord(block, lines))) &&
                        !isFramed(block.box)
                }
                ?: SOUND_ON_THE_DRAWING.takeIf {
                    bubble != null && sounds.areAll(block.text) &&
                        !SoundFrame.isBubble(partOf(bubble, block, blocks, ink), sounds.isLaughter(block.text))
                }
                ?: "over the block limit".takeIf { ++translated > MAX_BLOCKS_PER_SELECTION }
        }
        return SelectionLayout(deduped, blocks, skipped)
    }

    /** What of [bubble] is [block]'s: those drawn joined are one shape, and only together have they bays. */
    private fun partOf(bubble: BubbleShape, block: Cluster, blocks: List<Cluster>, ink: PageInk): BubbleShape {
        val held = blocks.filter { ink.bubble(it.members.first()) == ink.bubble(block.members.first()) }
        return BubbleParts.split(bubble, held.map { it.box })[held.indexOf(block)] ?: bubble
    }

    /**
     * Whether [block] is one word, said once or more, that ML Kit doesn't take for text,
     * and with no mark after it: "GRIT", "Tremble Tremble", but not "HEY!".
     */
    private fun isLoneWord(block: Cluster, lines: List<TextItem>): Boolean =
        block.members.all { lines[it].isByRegion } && !OcrText.endsSentence(block.text) &&
            block.text.split(' ').map(::plain).distinct().size == 1

    /**
     * True when [old] is being re-translated by [new] and must yield.
     *
     * Selections accumulate on a page on purpose — bubble A's overlay must
     * survive translating bubble B. But a *repeat* of the same bubble arrives
     * as a slightly different box with slightly different text, so equality
     * never catches it and every retry stacked another copy on the page, the
     * previous attempts ghosting through behind the newest one.
     */
    fun replacedBy(old: TextBox, new: TextBox): Boolean = overlapRatio(old, new) > REPLACED_OVERLAP

    /** Shared area over the smaller box, so a sliver never counts as a repeat. */
    private fun overlapRatio(a: TextBox, b: TextBox): Float {
        val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (width <= 0 || height <= 0) return 0f
        val smaller = minOf(a.width * a.height, b.width * b.height)
        if (smaller <= 0) return 0f
        return width.toFloat() * height / smaller
    }

    private const val DUPLICATE_OVERLAP = 0.5f
    private const val EDGE_PX = 2
    private const val DUPLICATE_SHARE = 0.6

    // Half of the smaller box: a repeat selection never lands pixel-perfect,
    // but the same bubble's text region overlaps far more than half
    private const val REPLACED_OVERLAP = 0.5f

    /** Stacked lines further apart than this many lines are two blocks. */
    const val VERTICAL_GAP_RATIO = 0.9f

    // Around a line's crop, as shares of its height. Comic capitals are roughly
    // 0.6 of their height wide, so the sideways margin fits about one whole
    // letter: the unit the detector clips in
    const val CROP_SIDE_PADDING = 0.55f
    const val CROP_VERTICAL_PADDING = 0.12f
    private const val MIN_CROP_PADDING_PX = 3f

    /** A page taller than this many pixels has lettering twice as large as it takes to read it. */
    private const val MAX_FULL_HEIGHT = 3000

    /** A reason to skip a block, see [SelectionLayout.drawn]. */
    const val INK_OF_THE_DRAWING = "ink of the drawing"

    /** The same of sounds and cries lettered over the art: a box there hides more than it tells. */
    const val SOUND_ON_THE_DRAWING = "a sound effect on the drawing"

    /** A line on its side holds at least this many letters or digits to count as vertical lettering. */
    private const val MIN_VERTICAL_LETTERS = 3

    /** Lines whose heights differ more than this are two blocks: a caption and its heading. */
    const val MAX_HEIGHT_RATIO = 1.6f

    /** Two boxes overlapping this many lines vertically are on one row. */
    private const val SAME_ROW_OVERLAP = 0.5f

    // One utterance's lines inside a bubble's shape, in line sizes
    private const val COLUMN_OVERLAP = 0.35f
    private const val SAME_AXIS = 0.6f
    private const val AXIS_GAP_RATIO = 2.2f
    private const val MOST_USUAL_GAP = 3f

    // How far a column's rows are off the axis of its own row, and off that of a row that is not its own
    private const val OWN_ROW_AXIS = 0.35f
    private const val OTHER_ROW_AXIS = 0.6f

    // A sentence that goes on in the next block: how unlike in height the two may be, how much lower
    // the second starts, how far their boxes overlap; a shared left edge counts for less than an axis
    private const val GOING_ON_HEIGHT_RATIO = 1.7f
    private const val UNFINISHED_HEIGHT_RATIO = 2.4f
    private const val MIN_LOWER = 0.4f
    private const val MAX_ROWS_OVERLAP = 0.6f
    private const val EDGE_AGAINST_AXIS = 1.5f
    private const val MIN_LETTERS = 3
    private const val PIECE_GAP_RATIO = 1.5f

    /** Pieces of one row further apart than this many lines are two blocks. */
    const val ROW_GAP_RATIO = 1f

    /** Between two words of a row there is less. */
    private const val WORD_GAP_RATIO = 0.5f

    // Rows of one text: how far apart their middles are at most, in the lower box's heights
    private const val EVEN_PITCH_RATIO = 2.2f
    private const val EVEN_PITCH_TOLERANCE = 0.12f
    private const val EVEN_HEIGHT_RATIO = 2f

    /** Edges or centres within this many lines of each other share an axis. */
    const val AXIS_TOLERANCE = 1f

    /** A box this much taller than wide is a line of vertical text. */
    private const val VERTICAL_ASPECT = 1.5f

    // A leaning block outside bubbles, in degrees: its lines within the spread of each other
    private const val MIN_LEAN = 5f
    private const val MAX_LEAN = 80f
    private const val MAX_LEAN_SPREAD = 15f

    private val LOW_LETTERS = Regex("""[acemnorsuvwxz]+[.,…]*""", RegexOption.IGNORE_CASE)

    // Two lines to be laid level together: how alike they lean, and how much at most to be read across the page
    private const val MAX_LEAN_ALIKE = 9f
    private const val SMALL_LEAN = 9f
    private const val FEW_LETTERS = 5
    private const val MAX_LEAN_ACROSS = 45f

    /** Shorter readings lean by chance: "38", "I". */
    private const val MIN_LEANING_LETTERS = 3

    // What a turned box adds to its text, in lines: with a fifth at the ends letters stuck out
    private const val TURNED_ENDS = 0.4f
    private const val TURNED_SIDES = 0.2f

    // A vertical column's translation runs bottom to top, its letters turned
    // counter-clockwise, as the originals in the set are lettered (page 6). One
    // direction for every column, whatever ML Kit's corners say. The owner's
    // call, 2026-12-22
    private const val VERTICAL_TURN = -90f
}
