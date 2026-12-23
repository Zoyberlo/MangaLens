package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Letters beside a line that ML Kit's box misses: it cuts a line's ends off
 * ("INVOLVED" found as "OLVED"), drops a lone "I" before a word, and passes
 * over short rows ("MAIL? IT"). Found by their ink: a connected piece about as
 * tall as a letter, with an even ground right around it. That holds in a bubble
 * and for outlined lettering over a drawing, and seldom for the drawing.
 *
 * Looks in the region [luma] covers. Android-free. Covered by `MissedInkTest` on
 * drawn pages, and on real ones by `RereadPagesTest`.
 */
class MissedInk(private val luma: Luma) {

    /**
     * Letters in a row right above or below a line; [isSingle]: one letter between
     * two, an "I" or an "A"; [isFirst]: one over the middle of a line, with none above.
     */
    class Row(val box: TextBox, val isSingle: Boolean, val isFirst: Boolean = false)

    /** [widened]: lines, by index, with the box that takes in their missed letters. [rows]: lines not found at all. */
    class Found(val widened: Map<Int, TextBox>, val rows: List<Row>)

    /** The page's letters, dark ones and light ones; the lines of the first search set what size they are. */
    private val letters = HashMap<Boolean, List<TextBox>>()

    /** Letters missing beside [lines]. To be called again with the lines found since: the pixels are gone over once. */
    fun find(lines: List<TextBox>): Found {
        // Text up and down the page has its letters on their sides
        val flat = lines.indices.filter { lines[it].height < 1.8 * lines[it].width || lines[it].height < SMALL_LINE_PX }
        if (flat.isEmpty()) return Found(emptyMap(), emptyList())
        val sizes = flat.map { lines[it].height }
        val darkText = flat.associateWith { isDarkOnLight(lines[it]) }
        val widened = mutableMapOf<Int, TextBox>()
        val rows = mutableListOf<Row>()
        findLetters(darkText.values.toSet() - letters.keys, sizes.min(), sizes.max())
        for (dark in listOf(true, false)) {
            val alike = flat.filter { darkText[it] == dark }
            if (alike.isEmpty()) continue
            val letters = letters.getValue(dark)
            val loose = takeCutLetters(letters, lines, alike, widened)
            val left = takeNextWords(loose, lines, flat, alike, widened)
            rows += rowsOf(left, lines, alike, widened)
        }
        val grown = widened.filter { (line, box) ->
            box.left < lines[line].left - 1 || box.right > lines[line].right + 1
        }
        return Found(grown, rows)
    }

    private fun isDarkOnLight(line: TextBox): Boolean {
        val box = luma.clip(line) ?: return false
        val counts = IntArray(256)
        for (y in box.top until box.bottom) for (x in box.left until box.right) counts[luma.at(x, y)]++
        // The median level: a line's box holds more ground than ink
        var seen = 0
        val half = box.width * box.height / 2
        return counts.indexOfFirst { count ->
            seen += count
            seen > half
        } > MIDDLE_GREY
    }

    /** A letter the box of a line cuts through widens it; returns the letters no line's box reaches. */
    private fun takeCutLetters(
        letters: List<TextBox>,
        lines: List<TextBox>,
        alike: List<Int>,
        widened: MutableMap<Int, TextBox>,
    ): List<TextBox> {
        val loose = mutableListOf<TextBox>()
        for (letter in letters) {
            var covered = 0.0
            var owner = -1
            var ownerShare = 0.0
            for ((index, line) in lines.withIndex()) {
                if (across(letter, line) <= 0 || along(letter, line) <= 0.4 * letter.height) continue
                val inRow = along(letter, line).toDouble() / letter.height
                val share = across(letter, line).toDouble() / letter.width * min(1.0, inRow)
                covered += share
                if (index in alike && inRow > 0.7 && isLetterOf(letter, line.height) && share > ownerShare) {
                    owner = index
                    ownerShare = share
                }
            }
            if (owner >= 0 && covered < 0.95 && ownerShare > 0.15) {
                widened[owner] = (widened[owner] ?: lines[owner]).reachingTo(letter)
            } else if (covered < 0.15) {
                loose += letter
            }
        }
        return loose
    }

    /**
     * Words standing on at a line's height, less than three quarters of it away,
     * join the line, the closest first, never across another line's box;
     * returns the letters left over.
     */
    private fun takeNextWords(
        letters: List<TextBox>,
        lines: List<TextBox>,
        flat: List<Int>,
        alike: List<Int>,
        widened: MutableMap<Int, TextBox>,
    ): List<TextBox> {
        val words = chain(letters)
        // A line grows only sideways: which words stand in its row is settled once, and few of a tone's specks do
        val inRow = words.associateWith { word ->
            alike.filter { index ->
                val size = lines[index].height
                word.box.height > 0.5 * size && word.box.height < 1.35 * size &&
                    along(word.box, lines[index]) > 0.75 * word.box.height
            }
        }.filterValues { it.isNotEmpty() }.toMutableMap()
        while (true) {
            var closest: Triple<Double, Int, Chain>? = null
            for ((word, near) in inRow) {
                val box = word.box
                for (index in near) {
                    val size = lines[index].height
                    val line = widened[index] ?: lines[index]
                    val gap = max(line.left - box.right, box.left - line.right).toDouble()
                    if (gap <= -0.2 * size || gap >= 0.75 * size) continue
                    if (closest != null && gap >= closest.first) continue
                    val joined = line.union(box)
                    val crosses = flat.any { other ->
                        other != index && across(joined, widened[other] ?: lines[other]) > 0 &&
                            along(box, lines[other]) > 0.5 * box.height
                    }
                    if (!crosses) closest = Triple(gap, index, word)
                }
            }
            val (_, index, word) = closest ?: break
            widened[index] = (widened[index] ?: lines[index]).reachingTo(word.box)
            words -= word
            inRow -= word
        }
        return words.flatMap { it.letters }
    }

    /** Letters in a row right above or below a line are a line ML Kit missed; one alone only between two lines. */
    private fun rowsOf(
        letters: List<TextBox>,
        lines: List<TextBox>,
        alike: List<Int>,
        widened: Map<Int, TextBox>,
    ): List<Row> {
        val rows = mutableListOf<LetterRow>()
        for (letter in letters.sortedWith(READING_ORDER)) {
            rows.firstOrNull { it.goesOnWith(letter) }?.add(letter) ?: rows.add(LetterRow(letter))
        }
        return rows.mapNotNull { row ->
            val box = row.box
            var isUnderLine = false
            var isOverLine = false
            var isOverMiddle = false
            for (index in alike) {
                val size = lines[index].height
                val line = widened[index] ?: lines[index]
                val gap = max(line.top - box.bottom, box.top - line.bottom)
                if (box.height <= 0.55 * size || box.height >= 1.5 * size || gap >= 1.1 * size) continue
                if (across(line, box) <= 0.3 * min(box.width, line.width)) continue
                if (line.bottom - box.top < 0.5 * box.height) isUnderLine = true
                if (box.bottom - line.top < 0.5 * box.height) {
                    isOverLine = true
                    val offAxis = abs(box.left + box.right - line.left - line.right) / 2.0
                    if (offAxis < 0.5 * size && gap < 0.9 * size && box.height > 0.6 * size) isOverMiddle = true
                }
            }
            when {
                row.letters.size >= 2 -> Row(box, isSingle = false).takeIf { isUnderLine || isOverLine }
                box.width < 0.8 * box.height -> when {
                    isUnderLine && isOverLine -> Row(box, isSingle = true)
                    isOverMiddle -> Row(box, isSingle = true, isFirst = true)
                    else -> null
                }
                else -> null
            }
        }
    }

    /** Letters of one row, compared by where most of them sit: a "p" may have grown together with the row below. */
    private class LetterRow(first: TextBox) {
        val letters = mutableListOf(first)
        private var whole = first

        // The middle ones of its letters, asked for with every letter of the page
        private var top = first.top
        private var bottom = first.bottom
        private var middleHeight = first.height.toDouble()

        fun add(letter: TextBox) {
            letters += letter
            whole = whole.union(letter)
            top = letters.map { it.top }.sorted()[letters.size / 2]
            bottom = letters.map { it.bottom }.sorted()[(letters.size - 1) / 2]
            val heights = letters.map { it.height }.sorted()
            middleHeight = (heights[heights.size / 2] + heights[(heights.size - 1) / 2]) / 2.0
        }

        fun goesOnWith(letter: TextBox): Boolean {
            val size = max(min(whole.height, letter.height).toDouble(), middleHeight)
            return min(letter.bottom, bottom) - max(letter.top, top) > 0.5 * min(letter.height, bottom - top) &&
                letter.left - whole.right < 0.8 * size
        }

        /** The row's box, letters grown into another row left out of its height. */
        val box: TextBox
            get() {
                val own = letters.filter { it.height <= 1.5 * middleHeight }
                return TextBox(whole.left, own.minOf { it.top }, whole.right, own.maxOf { it.bottom })
            }
    }

    /** Letters following one another at one height. */
    private class Chain(var box: TextBox, val letters: MutableList<TextBox>)

    /** Chains of [letters] left to right, no gap over [WORD_REACH] of the taller one's height. */
    private fun chain(letters: List<TextBox>): MutableList<Chain> {
        val chains = mutableListOf<Chain>()
        for (letter in letters.sortedWith(READING_ORDER)) {
            val chain = chains.firstOrNull {
                along(letter, it.box) > 0.5 * min(letter.height, it.box.height) &&
                    letter.left - it.box.right < WORD_REACH * max(letter.height, it.box.height)
            }
            if (chain == null) {
                chains += Chain(letter, mutableListOf(letter))
            } else {
                chain.box = chain.box.union(letter)
                chain.letters += letter
            }
        }
        return chains
    }

    private fun isLetterOf(letter: TextBox, size: Int) =
        letter.height > 0.5 * size && letter.height < 1.35 * size && letter.width < 1.6 * size

    /**
     * Fills [letters] for dark text (true) and light. Dark ones are looked for on
     * a coloured ground too, which is too dark for the first look. The looks go
     * over every pixel, so they run side by side.
     */
    private fun findLetters(kinds: Set<Boolean>, smallest: Int, largest: Int) {
        val looks = kinds.flatMap { dark -> if (dark) listOf(Look.ON_LIGHT, Look.ON_COLOUR) else listOf(Look.ON_DARK) }
        val found = looks.zip(
            SideBySide.map(looks) { look ->
                when (look) {
                    Look.ON_LIGHT -> pieces(smallest, largest, { it < DARK_INK }, { it > LIGHT_GROUND })
                    Look.ON_COLOUR -> pieces(smallest, largest, { it < BLACK_INK }, { it > COLOURED_GROUND })
                    Look.ON_DARK -> pieces(smallest, largest, { it > LIGHT_INK }, { it < DARK_GROUND })
                }
            },
        ).toMap()
        found[Look.ON_DARK]?.let { letters[false] = it }
        val onLight = found[Look.ON_LIGHT] ?: return
        letters[true] = onLight + found.getValue(Look.ON_COLOUR)
            .filter { piece -> onLight.none { across(piece, it) > 0 && along(piece, it) > 0 } }
    }

    private enum class Look { ON_LIGHT, ON_COLOUR, ON_DARK }

    /**
     * The connected pieces of [isInk] levels of about a letter's size, for lines
     * [smallest] to [largest] tall, with [isGround] levels right around them.
     */
    private inline fun pieces(
        smallest: Int,
        largest: Int,
        isInk: (Int) -> Boolean,
        isGround: (Int) -> Boolean,
    ): List<TextBox> {
        val width = luma.width
        val height = luma.height
        val piece = IntArray(width * height)
        val queue = IntArray(width * height)
        val letters = mutableListOf<TextBox>()
        var id = 0
        for (start in piece.indices) {
            if (piece[start] != 0 || !isInk(luma.atIndex(start))) continue
            id++
            var head = 0
            var tail = 0
            queue[tail++] = start
            piece[start] = id
            var left = width
            var right = -1
            var top = height
            var bottom = -1
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
                for (ny in max(y - 1, 0)..min(y + 1, height - 1)) {
                    for (nx in max(x - 1, 0)..min(x + 1, width - 1)) {
                        val next = ny * width + nx
                        if (piece[next] == 0 && isInk(luma.atIndex(next))) {
                            piece[next] = id
                            queue[tail++] = next
                        }
                    }
                }
            }
            val box = TextBox(left, top, right + 1, bottom + 1)
            val letterSized = box.height >= 0.3 * smallest && box.height <= 1.6 * largest &&
                box.width <= 5 * largest && tail >= MIN_INK_PX
            if (letterSized && hasEvenGround(piece, id, box, isGround)) {
                letters += TextBox(
                    luma.left + box.left,
                    luma.top + box.top,
                    luma.left + box.right,
                    luma.top + box.bottom,
                )
            }
        }
        return letters
    }

    /** Whether over 80% of the pixels two away from the [id] piece, in region pixels [box], are its ground's. */
    private inline fun hasEvenGround(piece: IntArray, id: Int, box: TextBox, isGround: (Int) -> Boolean): Boolean {
        val width = luma.width
        val left = max(box.left - 2, 0)
        val right = min(box.right + 2, width)
        val top = max(box.top - 2, 0)
        val bottom = min(box.bottom + 2, luma.height)
        val columns = right - left
        val rows = bottom - top
        // How far each pixel is from the piece, up to 3: first along its row, then across the rows
        val near = ByteArray(columns * rows)
        for (y in 0 until rows) {
            for (x in 0 until columns) {
                var closest = 3
                for (step in -2..2) {
                    val at = x + step
                    if (at in 0 until columns && piece[(top + y) * width + left + at] == id) {
                        closest = min(closest, if (step < 0) -step else step)
                    }
                }
                near[y * columns + x] = closest.toByte()
            }
        }
        var ring = 0
        var ground = 0
        for (y in 0 until rows) {
            for (x in 0 until columns) {
                var closest = 3
                for (step in -2..2) {
                    val at = y + step
                    if (at !in 0 until rows) continue
                    closest = min(closest, max(if (step < 0) -step else step, near[at * columns + x].toInt()))
                }
                if (closest != 2) continue
                ring++
                if (isGround(luma.atIndex((top + y) * width + left + x))) ground++
            }
        }
        return ring > 0 && ground > 0.8 * ring
    }

    private fun along(a: TextBox, b: TextBox) = min(a.bottom, b.bottom) - max(a.top, b.top)

    private fun across(a: TextBox, b: TextBox) = min(a.right, b.right) - max(a.left, b.left)

    /** This line's box, its height kept, as wide as takes in [other]. */
    private fun TextBox.reachingTo(
        other: TextBox,
    ) = TextBox(min(left, other.left), top, max(right, other.right), bottom)

    private companion object {
        // Grey levels
        const val DARK_INK = 140
        const val LIGHT_GROUND = 175
        const val BLACK_INK = 90
        const val COLOURED_GROUND = 120
        const val LIGHT_INK = 170
        const val DARK_GROUND = 110
        const val MIDDLE_GREY = 110

        const val MIN_INK_PX = 6
        const val SMALL_LINE_PX = 60
        const val WORD_REACH = 0.35

        val READING_ORDER = compareBy<TextBox>({ it.left }, { it.top }, { it.right }, { it.bottom })
    }
}
