package mihon.feature.translate

import java.text.BreakIterator
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The area a text may be written in: [width] × [height] cells, [free] row by
 * row. A bubble, a box, or what its neighbours leave of either. The text goes
 * round [centre], or the middle of the free cells.
 */
class FitArea(
    val width: Int,
    val height: Int,
    private val free: BooleanArray,
    centre: Pair<Float, Float>? = null,
) {

    /** For each cell, how many are free from it straight down. */
    private val below = IntArray(free.size).also { below ->
        for (index in free.indices.reversed()) {
            if (free[index]) below[index] = 1 + if (index + width < free.size) below[index + width] else 0
        }
    }

    /** The middle of the free cells: a bubble's body, whatever its tail does to its bounds. */
    val centreX: Float
    val centreY: Float

    init {
        var count = 0L
        var sumX = 0L
        var sumY = 0L
        for (index in free.indices) {
            if (!free[index]) continue
            count++
            sumX += index % width
            sumY += index / width
        }
        centreX = centre?.first ?: if (count == 0L) width / 2f else sumX.toFloat() / count
        centreY = centre?.second ?: if (count == 0L) height / 2f else sumY.toFloat() / count
    }

    private val spans = HashMap<Long, ClosedFloatingPointRange<Float>?>()

    /** Whether ([x], [y]) is a free cell. */
    fun isFree(x: Float, y: Float): Boolean {
        val column = floor(x).toInt()
        val row = floor(y).toInt()
        return column in 0 until width && row in 0 until height && free[row * width + column]
    }

    /** The widest stretch free all the way from [top] to [bottom]; null when there is none. */
    fun span(top: Float, bottom: Float): ClosedFloatingPointRange<Float>? {
        val from = floor(top).toInt()
        val to = ceil(bottom).toInt()
        if (from < 0 || to > height || to <= from) return null
        return spans.getOrPut(from.toLong() shl 32 or to.toLong()) {
            var best: ClosedFloatingPointRange<Float>? = null
            var start = -1
            for (x in 0..width) {
                if (x < width && below[from * width + x] >= to - from) {
                    if (start < 0) start = x
                } else if (start >= 0) {
                    if (best == null || x - start > best!!.endInclusive - best!!.start) {
                        best = start.toFloat()..x.toFloat()
                    }
                    start = -1
                }
            }
            best
        }
    }
}

/**
 * One written line: [text], a hyphen added when its last word was [broken], the
 * characters from [start] to [end] of the whole text; [centre] across and [top]
 * down the area.
 */
class FittedLine(
    val text: String,
    val start: Int,
    val centre: Float,
    val top: Float,
    val width: Float,
    val broken: Boolean,
) {
    val end: Int get() = start + if (broken) text.length - 1 else text.length
}

/** A text at [size], its [lines] each [lineHeight] tall. [broken] words were broken between syllables. */
class FittedText(val size: Float, val lineHeight: Float, val lines: List<FittedLine>, val broken: Int)

/**
 * Fits a translation into a bubble or a box: the largest size at which its
 * lines, each as wide as the area is there, hold it whole. [widthOf] measures a
 * text at size 1, [unit] is a dp and an sp in the area's cells, taken with the
 * page as wide as the screen, so zooming in changes no line break.
 *
 * Lines are broken here, not by `StaticLayout`: that one breaks after a hyphen
 * only sometimes, never at a width of its own for each line without being laid
 * out again, and cuts a word anywhere when it runs out of room.
 *
 * The rules were measured on 979 bubbles and 212 boxes of 62 titles
 * (`decisions.md`). Pure; covered by `TextFitterTest`.
 */
class TextFitter(private val unit: Float, private val widthOf: (String) -> Float) {

    /** [text] in a bubble whose original letters are [lettering] cells tall; null when it does not fit at all. */
    fun inBubble(text: String, area: FitArea, lettering: Float): FittedText? =
        fit(text, area, MAX_ENLARGED, lettering, BUBBLE_MARGIN, moveUpAndDown = true)

    /** [text] in a box, round its middle. A box has a border to keep off. */
    fun inBox(text: String, area: FitArea, lettering: Float): FittedText? =
        fit(text, area, MAX_ENLARGED, lettering, BOX_MARGIN, moveUpAndDown = false)

    /** [text] on plain ground, round the area's centre, no larger than the original: nothing frames it there. */
    fun onGround(text: String, area: FitArea, lettering: Float): FittedText? =
        fit(text, area, AS_LARGE, lettering, margin = 0f, moveUpAndDown = false)

    private fun fit(
        text: String,
        area: FitArea,
        enlarged: Float,
        lettering: Float,
        margin: Float,
        moveUpAndDown: Boolean,
    ): FittedText? {
        val middle = area.centreY
        val pad = min(MAX_MARGIN_DP * unit, margin * min(area.width, area.height))
        // One space for each, so that a line's offsets stay the text's own
        val words = Words(text.replace(WHITESPACE, " "))
        // Tiny lettering may grow until it is easily read, when there is room
        val most = max(enlarged * lettering, SMALL_SP * unit)

        fun largest(hyphens: Boolean, most: Float): FittedText? {
            val centred = largestAt(words, area, middle, pad, hyphens, most)
            if (!moveUpAndDown || (centred != null && centred.size >= most * NEARLY)) return centred
            // Elsewhere only for a clear gain: the body's middle looks best
            val toBox = area.height / 2f - area.centreY
            val others = OTHER_CENTRES.map { middle + it * toBox } + SHIFTS.map { middle + it * area.height }
            val moved = others.mapNotNull { largestAt(words, area, it, pad, hyphens, most) }.maxByOrNull { it.size }
            return if (moved != null && moved.size > (centred?.size ?: 0f) * WORTH_MOVING) moved else centred
        }

        val whole = largest(hyphens = false, most)
        val readable = min(COMFORTABLE * lettering, SMALL_SP * unit)
        if (whole != null && (whole.size >= readable || whole.size >= most * NEARLY)) return whole
        // Small text: words broken between syllables, if that helps enough
        val size = whole?.size ?: 0f
        val broken = largest(hyphens = true, min(most, max(size * WORTH_BREAKING * 1.01f, readable)))
        return if (broken != null && broken.size > size * WORTH_BREAKING) broken else whole
    }

    private fun largestAt(
        words: Words,
        area: FitArea,
        centre: Float,
        pad: Float,
        hyphens: Boolean,
        most: Float,
    ): FittedText? {
        var low = MIN_SIZE_SP * unit
        var best = at(words, area, low, centre, pad, hyphens) ?: return null
        var high = most
        repeat(SEARCH_STEPS) {
            val size = (low + high) / 2
            val fitted = at(words, area, size, centre, pad, hyphens)
            if (fitted == null) {
                high = size
            } else {
                low = size
                best = fitted
            }
        }
        return best
    }

    /** The text at [size], as few lines as do, round the row [centre]; null when it does not fit. */
    private fun at(words: Words, area: FitArea, size: Float, centre: Float, pad: Float, hyphens: Boolean): FittedText? {
        val lineHeight = size * LINE_HEIGHT
        val room = max(1f, area.width - 2 * pad)
        var count = max(1, (words.width * size / room).toInt())
        repeat(MAX_LINES) {
            val top = centre - count * lineHeight / 2
            if (top < pad || top + count * lineHeight > area.height - pad) return null
            val spans = List(count) { line ->
                area.span(top + line * lineHeight, top + (line + 1) * lineHeight) ?: return null
            }
            if (spans.any { it.endInclusive - it.start - 2 * pad < 1 }) return null
            val lines = words.wrap(size, spans.map { it.endInclusive - it.start - 2 * pad }, hyphens)
            if (lines != null) {
                return FittedText(
                    size = size,
                    lineHeight = lineHeight,
                    lines = lines.mapIndexed { index, line ->
                        // As near one axis as each row allows: the rows of a slanted bubble drift like steps
                        val half = line.width / 2
                        val from = spans[index].start + pad + half
                        val to = spans[index].endInclusive - pad - half
                        val middle = if (from < to) area.centreX.coerceIn(from, to) else (from + to) / 2
                        FittedLine(line.text, line.start, middle, top + index * lineHeight, line.width, line.broken)
                    },
                    broken = lines.count { it.broken },
                )
            }
            count++
        }
        return null
    }

    private class Line(val text: String, val start: Int, val width: Float, val broken: Boolean)

    /** A text cut where a line may end, with the widths of the pieces. */
    private inner class Words(private val text: String) {

        /** From [start], [whole] with the space after it, [bare] without. */
        private inner class Piece(val start: Int, val whole: String) {
            val bare = whole.trimEnd()
            val wholeWidth = widthOf(whole)
            val bareWidth = if (bare.length == whole.length) wholeWidth else widthOf(bare)
            val syllables by lazy { Hyphenation.breaks(bare) }
        }

        private val pieces = (listOf(0) + LineBreaks.of(text)).distinct()
            .zipWithNext { from, to -> Piece(from, text.substring(from, to)) }
        private val widths = HashMap<String, Float>()

        val width = pieces.sumOf { it.wholeWidth.toDouble() }.toFloat()

        /** The lines of the text at [size] when they are [rooms] wide, null when it needs more. */
        fun wrap(size: Float, rooms: List<Float>, hyphens: Boolean): List<Line>? {
            val lines = mutableListOf<Line>()
            val line = StringBuilder()
            var start = 0
            var wide = 0f
            fun end(broken: Boolean, width: Float) {
                lines += Line(line.toString().trimEnd(), start, width * size, broken)
                line.clear()
                wide = 0f
            }

            var bareWide = 0f
            var wasBroken = false
            for (piece in pieces) {
                if (piece.bare.isEmpty()) continue
                var rest = piece.bare
                var restStart = piece.start
                var restWidth = piece.bareWidth
                while (true) {
                    if (lines.size >= rooms.size) return null
                    val room = rooms[lines.size] / size
                    if (wide + restWidth <= room) {
                        if (line.isEmpty()) start = restStart
                        line.append(rest).append(piece.whole, piece.bare.length, piece.whole.length)
                        bareWide = wide + restWidth
                        wide = bareWide + piece.wholeWidth - piece.bareWidth
                        // "темно-" and "синій" are one word
                        if (piece.whole.length > piece.bare.length) wasBroken = false
                        break
                    }
                    // One break a word: two make it hard to read
                    val cut = if (hyphens && !wasBroken) {
                        piece.syllables.lastOrNull { wide + widthOfPart(rest.take(it) + "-") <= room }
                    } else {
                        null
                    }
                    if (cut != null) {
                        if (line.isEmpty()) start = restStart
                        line.append(rest, 0, cut).append('-')
                        end(broken = true, wide + widthOfPart(rest.take(cut) + "-"))
                        rest = rest.substring(cut)
                        restStart += cut
                        restWidth = widthOfPart(rest)
                        wasBroken = true
                    } else {
                        if (line.isEmpty()) return null
                        end(broken = false, bareWide)
                    }
                }
            }
            if (line.isNotEmpty()) end(broken = false, bareWide)
            return lines
        }

        private fun widthOfPart(part: String) = widths.getOrPut(part) { widthOf(part) }
    }

    private companion object {
        // Shares of the area's shorter side, up to so many dp
        const val BUBBLE_MARGIN = 0.035f
        const val BOX_MARGIN = 0.06f
        const val MAX_MARGIN_DP = 3f

        /** In text sizes. Roboto's own is 1.17. */
        const val LINE_HEIGHT = 1.05f

        // Against the original's capitals: no larger than this, and small only below that
        const val MAX_ENLARGED = 1.8f
        const val AS_LARGE = 1.42f
        const val COMFORTABLE = 1.3f

        const val SMALL_SP = 10f
        const val MIN_SIZE_SP = 1f

        const val WORTH_MOVING = 1.1f
        const val WORTH_BREAKING = 1.2f
        const val NEARLY = 0.98f

        // Other rows to centre on: towards the box's middle and past it, and up and down
        val OTHER_CENTRES = listOf(0.5f, 1f, 1.5f)
        val SHIFTS = listOf(-0.16f, -0.08f, 0.08f, 0.16f)

        const val SEARCH_STEPS = 9
        const val MAX_LINES = 40

        val WHITESPACE = Regex("\\s")
    }
}

/** Where a line of text may end. */
object LineBreaks {

    /**
     * The offsets in [text] after which a line may end, in order, the text's end
     * included: after a space, after a hyphen or a dash, and between the letters
     * of a script written without spaces.
     *
     * Of the platform's own line-break rules only those: a JVM's also end a line
     * inside "...ТАК?" and "сором’язливим", Android's do not.
     */
    fun of(text: String): List<Int> {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        return generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }
            .filter { at -> !text.hasLoneDashAt(at) }
            .filter { at ->
                at == text.length || text[at - 1].let { it.isWhitespace() || it in DASHES || it.isSpaceless() } ||
                    text[at].isSpaceless()
            }
            .toList()
    }

    /** A dash between spaces ends the line before it: at the start of the next it looks like a list's mark. */
    private fun String.hasLoneDashAt(at: Int) = at in 1..<length && this[at - 1].isWhitespace() && this[at] in DASHES &&
        getOrNull(at + 1)?.isWhitespace() != false

    private fun Char.isSpaceless() = Character.UnicodeScript.of(code) in SPACELESS

    private const val DASHES = "-‐–—"
    private val SPACELESS = setOf(
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO,
        Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
    )
}

/**
 * Where a word may be broken with a hyphen: between syllables, by the letters
 * alone. Before a consonant that a vowel follows, after a vowel or another
 * consonant; two letters before the break at least and three after it.
 */
object Hyphenation {

    /** Offsets into [word], which may have punctuation round it. */
    fun breaks(word: String): List<Int> {
        val from = word.indexOfFirst(Char::isLetter)
        val to = word.indexOfLast(Char::isLetter) + 1
        if (to - from < MIN_LENGTH || (from until to).any { !word[it].isLetter() }) return emptyList()
        return (from + MIN_BEFORE..to - MIN_AFTER).filter { at ->
            val before = word[at - 1]
            val after = word[at]
            val then = word[at + 1]
            when {
                after.isVowel() || after.lowercaseChar() in NEVER_FIRST -> false
                (from until at).none { word[it].isVowel() } -> false
                before.isVowel() -> then.isVowel()
                before.lowercaseChar() == 'ь' -> true
                else -> then.isVowel() && word[at - 2].isVowel()
            }
        }
    }

    private fun Char.isVowel() = lowercaseChar() in VOWELS

    private const val VOWELS = "аеєиіїоуюяыэёaeiouy"
    private const val NEVER_FIRST = "ьъй"
    private const val MIN_LENGTH = 5
    private const val MIN_BEFORE = 2
    private const val MIN_AFTER = 3
}
