package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How tall a line's lettering is, by the rows its own ink fills. ML Kit's box round one and the same line is a tenth to
 * two thirds taller or lower when the page is scrolled by a pixel or two, and the ink is not. Pure; covered by
 * `LetterHeightsTest`.
 */
internal object LetterHeights {

    /**
     * What ML Kit's box of [line] is tall in the mean, by its ink: everything that goes by a line's size was measured on
     * those boxes. Null when the ink can't be told.
     */
    fun boxOf(line: TextItem, page: BlockGrounds.Page): Float? {
        val height = of(line, page) ?: return null
        val letters = line.text.filter(Char::isLetter)
        val isSmall = letters.count(Char::isLowerCase) * 2 > letters.length
        return height * when {
            !isSmall -> OF_CAPITALS
            line.text.any(DESCENDERS::contains) -> WITH_DESCENDERS
            else -> OF_SMALL
        }
    }

    /** As tall as [line]'s capitals, or its tall letters, are in the pixels of [page]; null when its ink can't be told. */
    fun of(line: TextItem, page: BlockGrounds.Page): Float? {
        val box = line.box
        if (box.height < MIN_HEIGHT || box.height > MAX_UPRIGHT * box.width) return null
        val region = with(page.luma) { TextBox(left, top, right, bottom) }
        val room = max(MIN_ROOM, (ROOM * box.height).toInt())
        val corners = line.corners?.takeIf { abs(line.angle) >= MIN_LEAN }
        val beside = if (corners == null) 0 else box.height
        val around = TextBox(
            max(box.left - beside, region.left),
            max(box.top - max(room, beside), region.top),
            min(box.right + beside, region.right),
            min(box.bottom + max(room, beside), region.bottom),
        )
        if (around.width < box.height / 2 || around.height < MIN_HEIGHT) return null
        val cut = page.read(around)
        if (corners == null) return heightIn(cut, box.top - around.top, box.bottom - around.top)
        val inside = corners.mapIndexed { index, at -> at - if (index % 2 == 0) around.left else around.top }
        val flat = cut.straightened(inside, side = 0f, above = ROOM) ?: return null
        val tall = (flat.height / (1 + 2 * ROOM)).toInt()
        return heightIn(flat, (flat.height - tall) / 2, (flat.height + tall) / 2)
    }

    /** The height of the letters in [picture] whose middles lie between the rows [top] and [bottom]. */
    private fun heightIn(picture: Pixels, top: Int, bottom: Int): Float? {
        val (width, height) = picture.width to picture.height
        val tall = bottom - top
        val levels = IntArray(picture.pixels.size) { Luma.of(picture.pixels[it]) }
        val between = levelBetween(levels, max(0, top) * width, min(height, bottom) * width)
        // The letters are what stands in a row, whichever of the two is lighter
        val rows = listOf(true, false).map { isDark ->
            val ink = BooleanArray(levels.size) { if (isDark) levels[it] <= between else levels[it] > between }
            val pieces = Masks.pieces(ink, width, height).boxes.filter { piece ->
                val middle = (piece.top + piece.bottom) / 2
                middle in top until bottom && piece.height >= SHORTEST * tall && piece.height <= TALLEST * tall &&
                    piece.width <= WIDEST * tall && piece.top > 0 && piece.bottom < height
            }
            // From here on by the letters themselves: the box is what can't be relied on
            val size = tallOf(pieces) ?: return@map emptyList()
            val foot = pieces.map { it.bottom }.sorted()[pieces.size / 2]
            pieces.filter { it.height >= LOWEST * size && abs(it.bottom - foot) <= OFF_FOOT * size }
        }
        val letters = rows.maxBy { row -> row.sumOf { it.width } }
        // Letters run together are too wide to be told from art: the quotation marks beside them are not the line
        val isFilled = letters.sumOf { it.width } > LEAST_FILLED * width
        return if (letters.size < MIN_LETTERS || !isFilled) null else tallOf(letters)?.toFloat()
    }

    private fun tallOf(letters: List<TextBox>): Int? =
        letters.map { it.height }.sorted().let { it.getOrNull((it.size * TALL_ONES).toInt()) }

    /** The grey level that parts those of [levels] at [from] until [to] into the two most different halves (Otsu). */
    private fun levelBetween(levels: IntArray, from: Int, to: Int): Int {
        val counts = IntArray(256)
        for (index in from until to) counts[levels[index]]++
        val total = (to - from).toDouble()
        val sum = counts.indices.sumOf { it.toDouble() * counts[it] }
        var below = 0.0
        var sumBelow = 0.0
        var best = 0
        var most = -1.0
        for (level in counts.indices) {
            below += counts[level]
            if (below == 0.0) continue
            if (below == total) break
            sumBelow += level.toDouble() * counts[level]
            val apart = sumBelow / below - (sum - sumBelow) / (total - below)
            val parted = below * (total - below) * apart * apart
            if (parted > most) {
                most = parted
                best = level
            }
        }
        return best
    }

    private const val MIN_HEIGHT = 8
    private const val MAX_UPRIGHT = 1.2f
    private const val MIN_LEAN = 3f

    // Over and under the box, in its heights: it may be a third too low
    private const val ROOM = 0.4f
    private const val MIN_ROOM = 3

    // A letter, in the box's heights
    private const val SHORTEST = 0.25
    private const val TALLEST = 1.5
    private const val WIDEST = 1.8

    // And in those of the tall ones: marks are lower. How many make a row
    private const val LOWEST = 0.5
    private const val OFF_FOOT = 0.25
    private const val MIN_LETTERS = 2

    /** The share of the line's width its letters take together: 0.82 in the middle, less than this for one of a hundred. */
    private const val LEAST_FILLED = 0.35

    // The box in heights of its tall letters: the middle of 18,670, 1,841 and 1,344 level lines
    private const val OF_CAPITALS = 1.09f
    private const val OF_SMALL = 1.2f
    private const val WITH_DESCENDERS = 1.41f
    private const val DESCENDERS = "gjpqy"

    /** Of small letters a quarter at the least are as tall as capitals. */
    private const val TALL_ONES = 0.75
}
