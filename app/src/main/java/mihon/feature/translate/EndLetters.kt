package mihon.feature.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The letters and dots right before and after a level line that the recognizer's box leaves out whole: the "A" of
 * "A FEW", the "I" of "I SHOULD", the "..." of "...REALLY?". They are read, for a line is cut out with room, but would
 * stay beside the translation.
 * Pure; covered by `EndLettersTest`.
 */
internal object EndLetters {

    /**
     * Which of [pieces], the pieces of ink round the [lines] of one block, are such letters. [count]: how many pixels
     * each has. All in the same pixels.
     */
    fun of(pieces: List<TextBox>, count: IntArray, lines: List<TextBox>): Set<Int> {
        val found = mutableSetOf<Int>()
        // What stands in a line is lettering, not a drawing beside it
        val drawn = pieces.filter { piece ->
            val x = (piece.left + piece.right) / 2
            val y = (piece.top + piece.bottom) / 2
            lines.none { x in it.left until it.right && y in it.top until it.bottom }
        }
        for (line in lines) {
            val size = line.height
            if (size <= 0 || line.width < NARROWEST * size) continue
            for (isBefore in listOf(true, false)) {
                var end = if (isBefore) line.left else line.right
                // Two at the most: with more the line itself was found wrong
                repeat(MOST) {
                    val next = pieces.indices.filter { index ->
                        val piece = pieces[index]
                        val apart = if (isBefore) end - piece.right else piece.left - end
                        apart >= -OVER * size && apart <= REACH * size && isLetterOf(line, piece, count[index])
                    }.minByOrNull { if (isBefore) end - pieces[it].right else pieces[it].left - end } ?: return@repeat
                    if (next in found || !standsAlone(pieces[next], drawn, size)) return@repeat
                    // The line's box may reach over a bubble's outline
                    val over = (OVER_OUTLINE * size).toInt()
                    val between = if (isBefore) {
                        pieces[next].right until end + over
                    } else {
                        end - over until
                            pieces[next].left
                    }
                    if (isParted(pieces[next], between, drawn)) return@repeat
                    found += next
                    end = if (isBefore) pieces[next].left else pieces[next].right
                }
            }
        }
        return found
    }

    /**
     * Of [pieces] the dots before and after the [lines], whose letters are [lettering] tall: two or more alike on a
     * line's foot, each close to the line or to the one before. Small ones run together into one piece. [isDotted]:
     * where a line is known to have them; elsewhere only [areSure] ones count, or a screen's dots would.
     */
    fun dotsOf(
        pieces: List<TextBox>,
        lines: List<TextBox>,
        lettering: Int,
        isDotted: (line: Int, isBefore: Boolean) -> Boolean = { _, _ -> true },
    ): Set<Int> {
        val least = max(2.0, LEAST_DOT * lettering)
        val most = LARGEST_DOT * lettering + SOFT_EDGES_PX
        val small = pieces.indices.filter { index ->
            pieces[index].run { min(width, height) >= least && height <= most && width <= MOST_DOTS * height }
        }
        val dots = mutableSetOf<Int>()
        for ((index, line) in lines.withIndex()) {
            val foot = line.bottom - (DOT_FOOT * lettering).toInt()..line.bottom + lettering / 4
            val onFoot = small.filter { pieces[it].bottom in foot }
            for (isBefore in listOf(true, false)) {
                val run = mutableListOf<Int>()
                var end = if (isBefore) line.left else line.right
                for (dot in onFoot.sortedBy { if (isBefore) -pieces[it].right else pieces[it].left }) {
                    val box = pieces[dot]
                    val apart = if (isBefore) end - box.right else box.left - end
                    val before = run.lastOrNull()?.let { pieces[it].height } ?: box.height
                    val isAlike = max(box.height, before) <= DOTS_ALIKE * min(box.height, before)
                    if (apart < 0 || apart > DOT_REACH * lettering || !isAlike) continue
                    run += dot
                    end = if (isBefore) box.left else box.right
                }
                val count = run.sumOf { (pieces[it].width.toDouble() / pieces[it].height).roundToInt() }
                if (count >= 2 && (isDotted(index, isBefore) || areSure(run, small, pieces, lettering))) dots += run
            }
        }
        return dots
    }

    /** Whether the dots of a [run] are no part of a screen: few, and nothing as [small] right over or under them. */
    private fun areSure(run: List<Int>, small: List<Int>, pieces: List<TextBox>, lettering: Int): Boolean {
        val whole = run.map(pieces::get).reduce(TextBox::union)
        val room = max(2, (DOTS_ALONE * lettering).toInt())
        return run.size <= MOST_IN_ROW && small.none { index ->
            val piece = pieces[index]
            index !in run && piece.right > whole.left - room && piece.left < whole.right + room &&
                piece.bottom > whole.top - room && piece.top < whole.bottom + room
        }
    }

    /** As tall as a letter of [line], on its foot, and with a letter's ink. */
    fun isLetterOf(line: TextBox, piece: TextBox, count: Int): Boolean {
        val size = line.height
        return piece.height >= SHORTEST * size && piece.height <= TALLEST * size && piece.width <= WIDEST * size &&
            abs(piece.bottom - line.bottom) <= OFF_FOOT * size && piece.top >= line.top - OFF_FOOT * size &&
            count >= LEAST_INK * size * size && count >= LEAST_FILLED * piece.width * piece.height
    }

    /** Whether nothing [drawn] is close over or under [own]: strokes of a drawing come several at a time. */
    private fun standsAlone(own: TextBox, drawn: List<TextBox>, size: Int): Boolean {
        val room = max(2, (ROUND * size).toInt())
        return drawn.none { piece ->
            piece !== own && max(piece.width, piece.height) > ROUND * size &&
                piece.left < own.right && piece.right > own.left &&
                piece.top < own.bottom + room && piece.bottom > own.top - room
        }
    }

    /** Whether something [drawn], a bubble's outline, runs [between] the line and the piece [own]. */
    private fun isParted(own: TextBox, between: IntRange, drawn: List<TextBox>): Boolean = drawn.any { piece ->
        piece !== own && piece.top < own.top && piece.bottom > own.bottom &&
            piece.left <= between.last && piece.right > between.first
    }

    private const val MOST = 2

    // All in line heights: from the line's end or the letter before, and how far into the line's box
    private const val REACH = 0.75
    private const val OVER = 0.1
    private const val OVER_OUTLINE = 0.4

    /** A line: "ll" of "All", but no lone stroke. */
    private const val NARROWEST = 0.6

    private const val SHORTEST = 0.42
    private const val TALLEST = 1.15
    private const val WIDEST = 1.25
    private const val OFF_FOOT = 0.25
    private const val ROUND = 0.15

    // Its pixels: of the line's height squared, and of its own box
    private const val LEAST_INK = 0.04
    private const val LEAST_FILLED = 0.22

    // Dots, in the letters' heights
    private const val LEAST_DOT = 0.08
    private const val LARGEST_DOT = 0.35
    private const val DOT_FOOT = 0.45
    private const val DOT_REACH = 0.6
    private const val DOTS_ALIKE = 1.6
    private const val SOFT_EDGES_PX = 2
    private const val MOST_DOTS = 3
    private const val MOST_IN_ROW = 6
    private const val DOTS_ALONE = 0.5
}
