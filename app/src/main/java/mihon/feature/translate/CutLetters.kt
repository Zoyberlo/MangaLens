package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The first and last letters of a block that the recognizer's boxes cut through or leave out:
 * a box over the block must cover them whole, or half a letter stays beside it.
 * Of any colour, unlike [MissedInk], which reads letters and needs black or white.
 * Pure; covered by `CutLettersTest`.
 */
internal object CutLetters {

    /**
     * The box round a block's level [lines] with the letters its left and right
     * edges cut. [region]: what of the page [read] can give the pixels of. [isDotted]: which lines are known to
     * begin or end with dots.
     */
    fun takeIn(
        lines: List<TextBox>,
        lettering: Int,
        region: TextBox,
        read: (TextBox) -> Pixels,
        isDotted: (line: Int, isBefore: Boolean) -> Boolean = { _, _ -> false },
    ): TextBox {
        val text = lines.reduce(TextBox::union)
        val reach = (REACH * lettering).toInt()
        val area = TextBox(
            max(region.left, text.left - reach),
            max(region.top, text.top - lettering / 2),
            min(region.right, text.right + reach),
            min(region.bottom, text.bottom + lettering / 2),
        )
        if (area.width <= 0 || area.height <= 0) return text
        val width = area.width
        val levels = read(area).pixels.let { pixels -> IntArray(pixels.size) { Luma.of(pixels[it]) } }

        var (left, _, right, _) = text
        // Most lines of a block have the same ground, and with it the same ink
        val known = HashMap<Pair<Int, Boolean>, Pair<List<TextBox>, IntArray>>()
        fun piecesOf(ground: Int, isLight: Boolean) = known.getOrPut(ground to isLight) {
            val isInk = BooleanArray(levels.size) {
                abs(levels[it] - ground) >= CONTRAST && (levels[it] > ground) == isLight
            }
            val pieces = Masks.pieces(isInk, width, area.height)
            val inked = IntArray(pieces.boxes.size)
            pieces.of.forEach { if (it >= 0) inked[it]++ }
            pieces.boxes to inked
        }
        for ((row, line) in lines.withIndex()) {
            val counts = IntArray(256)
            var count = 0
            for (y in max(line.top, area.top) until min(line.bottom, area.bottom)) {
                for (x in max(line.left, area.left) until min(line.right, area.right)) {
                    counts[levels[(y - area.top) * width + x - area.left]]++
                    count++
                }
            }
            if (count == 0) continue
            // A line's box holds more ground than ink, and the ink is what differs the most
            var seen = 0
            val ground = counts.indexOfFirst { level ->
                seen += level
                seen > count / 2
            }
            val lighter = (ground + CONTRAST until 256).sumOf { counts[it] }
            val darker = (0..ground - CONTRAST).sumOf { counts[it] }
            val isLight = lighter > darker
            val (pieces, inked) = piecesOf(ground, isLight)
            // And those it leaves out whole: the "O" of "OR GET LOST", the dots of "...REALLY?"
            val shifted = TextBox(
                line.left - area.left,
                line.top - area.top,
                line.right - area.left,
                line.bottom - area.top,
            )
            val atEnds = EndLetters.of(pieces, inked, listOf(shifted)) +
                EndLetters.dotsOf(pieces, listOf(shifted), lettering) { _, isBefore -> isDotted(row, isBefore) }
            for (index in atEnds) {
                left = min(left, pieces[index].left + area.left)
                right = max(right, pieces[index].right + area.left)
            }
            // The white round black letters may be more than they are, and is taken for the ink
            if (isDotted(row, true) || isDotted(row, false)) {
                val others = piecesOf(ground, !isLight).first
                for (index in EndLetters.dotsOf(others, listOf(shifted), lettering) { _, side ->
                    isDotted(row, side)
                }) {
                    val isBefore = others[index].right <= shifted.left
                    if (!isDotted(row, isBefore)) continue
                    left = min(left, others[index].left + area.left)
                    right = max(right, others[index].right + area.left)
                }
            }
            for ((index, piece) in pieces.withIndex()) {
                val letter = with(piece) {
                    TextBox(this.left + area.left, top + area.top, this.right + area.left, bottom + area.top)
                }
                val inRow = min(letter.bottom, line.bottom) - max(letter.top, line.top)
                val inside = min(letter.right, line.right) - max(letter.left, line.left)
                if (inRow < MIN_IN_ROW * letter.height || inside < 1) continue
                // A stroke of a drawing may touch the line's end as well: only what is surely a letter
                if (inside < MIN_INSIDE * letter.width && !EndLetters.isLetterOf(line, letter, inked[index])) continue
                if (letter.height !in (0.5 * line.height).toInt()..(1.35 * line.height).toInt()) continue
                if (letter.width > MAX_WIDTH * line.height) continue
                left = min(left, letter.left)
                right = max(right, letter.right)
            }
        }
        return TextBox(left, text.top, right, text.bottom)
    }

    /** Grey levels between ink and ground. */
    private const val CONTRAST = 60

    // Of a letter: how far beside the text to look, in its heights; how much of it lies in the line
    private const val REACH = 1.6
    private const val MIN_IN_ROW = 0.7
    private const val MIN_INSIDE = 0.15
    private const val MAX_WIDTH = 1.6
}
