package mihon.feature.translate

import kotlin.math.max
import kotlin.math.min

/**
 * Letters beside a line that ML Kit's box misses: it cuts a line's ends off
 * ("INVOLVED" found as "OLVED"), drops a lone "I" before a word, and passes
 * over short rows ("MAIL? IT"). Found by their ink: a connected piece about as
 * tall as a letter, with an even ground right around it. That holds in a bubble
 * and for outlined lettering over a drawing, and seldom for the drawing.
 *
 * Android-free. Covered by `MissedInkTest` on drawn pages, and on real ones by
 * `RereadPagesTest`.
 */
object MissedInk {

    /** [widened]: lines, by index, with the box that takes in their missed letters. [rows]: lines not found at all. */
    class Found(val widened: Map<Int, TextBox>, val rows: List<TextBox>)

    /** Letters missing beside [lines], in the region [luma] covers. */
    fun find(luma: Luma, lines: List<TextBox>): Found {
        // Text up and down the page has its letters on their sides
        val flat = lines.indices.filter { lines[it].height < 1.8 * lines[it].width || lines[it].height < SMALL_LINE_PX }
        if (flat.isEmpty()) return Found(emptyMap(), emptyList())
        val sizes = flat.map { lines[it].height }
        val darkText = flat.associateWith { isDarkOnLight(luma, lines[it]) }
        val widened = mutableMapOf<Int, TextBox>()
        val rows = mutableListOf<TextBox>()
        for (dark in listOf(true, false)) {
            val alike = flat.filter { darkText[it] == dark }
            if (alike.isEmpty()) continue
            val letters = letters(luma, dark, sizes.min(), sizes.max())
            val loose = takeCutLetters(letters, lines, alike, widened)
            val left = takeNextWords(loose, lines, flat, alike, widened)
            rows += rowsOf(left, lines, alike, widened)
        }
        val grown = widened.filter { (line, box) ->
            box.left < lines[line].left - 1 || box.right > lines[line].right + 1
        }
        return Found(grown, rows)
    }

    private fun isDarkOnLight(luma: Luma, line: TextBox): Boolean {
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
        val words = chain(letters, 0.35)
        while (true) {
            var closest: Triple<Double, Int, Chain>? = null
            for (word in words) {
                val box = word.box
                for (index in alike) {
                    val size = lines[index].height
                    val line = widened[index] ?: lines[index]
                    val gap = max(line.left - box.right, box.left - line.right).toDouble()
                    if (box.height <= 0.5 * size || box.height >= 1.35 * size) continue
                    if (along(box, line) <= 0.75 * box.height || gap <= -0.2 * size || gap >= 0.75 * size) continue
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
        }
        return words.flatMap { it.letters }
    }

    /** Two or more letters in a row right above or below a line are a line ML Kit missed. */
    private fun rowsOf(
        letters: List<TextBox>,
        lines: List<TextBox>,
        alike: List<Int>,
        widened: Map<Int, TextBox>,
    ): List<TextBox> = chain(letters, 0.8, ofRow = true)
        .filter { it.letters.size >= 2 }
        .map { it.box }
        .filter { row ->
            alike.any { index ->
                val size = lines[index].height
                val line = widened[index] ?: lines[index]
                val gap = max(line.top - row.bottom, row.top - line.bottom)
                row.height > 0.55 * size && row.height < 1.5 * size && gap < 1.1 * size &&
                    across(line, row) > 0.3 * min(row.width, line.width)
            }
        }

    /** Letters following one another at one height. */
    private class Chain(var box: TextBox, val letters: MutableList<TextBox>)

    /** Chains of [letters] left to right, no gap over [reach] of the taller one's height ([ofRow]: of the chain's). */
    private fun chain(letters: List<TextBox>, reach: Double, ofRow: Boolean = false): MutableList<Chain> {
        val chains = mutableListOf<Chain>()
        for (letter in letters.sortedWith(compareBy({ it.left }, { it.top }, { it.right }, { it.bottom }))) {
            val chain = chains.firstOrNull {
                val size = if (ofRow) max(it.box.height, 1) else max(letter.height, it.box.height)
                along(letter, it.box) > 0.5 * min(letter.height, it.box.height) &&
                    letter.left - it.box.right < reach * size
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
     * The connected pieces of [dark] (or light) pixels of about a letter's
     * size, for lines [smallest] to [largest] tall, whose ground right around
     * them is even: light all round a dark letter, dark round a light one.
     */
    private fun letters(luma: Luma, dark: Boolean, smallest: Int, largest: Int): List<TextBox> {
        val width = luma.width
        val height = luma.height
        val piece = IntArray(width * height)
        val queue = IntArray(width * height)
        val letters = mutableListOf<TextBox>()
        fun isInk(index: Int) = if (dark) luma.atIndex(index) < DARK_INK else luma.atIndex(index) > LIGHT_INK
        var id = 0
        for (start in piece.indices) {
            if (piece[start] != 0 || !isInk(start)) continue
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
                        if (piece[next] == 0 && isInk(next)) {
                            piece[next] = id
                            queue[tail++] = next
                        }
                    }
                }
            }
            val box = TextBox(left, top, right + 1, bottom + 1)
            val letterSized = box.height >= 0.3 * smallest && box.height <= 1.6 * largest &&
                box.width <= 5 * largest && tail >= MIN_INK_PX
            if (letterSized && hasEvenGround(luma, piece, id, box, dark)) {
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
    private fun hasEvenGround(luma: Luma, piece: IntArray, id: Int, box: TextBox, dark: Boolean): Boolean {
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
                val level = luma.atIndex((top + y) * width + left + x)
                if (if (dark) level > LIGHT_GROUND else level < DARK_GROUND) ground++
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

    private const val DARK_INK = 140
    private const val LIGHT_INK = 170
    private const val LIGHT_GROUND = 175
    private const val DARK_GROUND = 110
    private const val MIDDLE_GREY = 110
    private const val MIN_INK_PX = 6
    private const val SMALL_LINE_PX = 60
}
