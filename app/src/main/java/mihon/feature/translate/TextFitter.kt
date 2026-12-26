package mihon.feature.translate

import java.text.BreakIterator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The area a text may be written in: [width] × [height] cells, [free] row by
 * row. A bubble, a box, or what its neighbours leave of either. The text goes
 * round [centre] if it can be read there, or the middle of the free cells.
 */
class FitArea(
    val width: Int,
    val height: Int,
    private val free: BooleanArray,
    centre: Pair<Float, Float>? = null,
) {

    /** Whether it says itself where the text goes. */
    val isAnchored = centre != null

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

    /**
     * The widest stretch free all the way from [top] to [bottom], or the one the text's own place is in; null when
     * there is none.
     */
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
                    val stretch = start.toFloat()..x.toFloat()
                    if (isAnchored && centreX in stretch) return@getOrPut stretch
                    if (best == null || x - start > best!!.endInclusive - best!!.start) best = stretch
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

/**
 * A text at [size], its [lines] each [lineHeight] tall. [broken] words were broken between syllables. [narrow]: how wide
 * its letters are drawn, 1 as the font has them; the lines' widths are taken with it.
 */
class FittedText(
    val size: Float,
    val lineHeight: Float,
    val lines: List<FittedLine>,
    val broken: Int,
    val narrow: Float = 1f,
)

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
        // One space for each, so that a line's offsets stay the text's own
        val written = Pieces(text.replace(WHITESPACE, " "))

        // Of no use under [least]: then the search is over at once
        fun with(narrow: Float, enlarged: Float, least: Float): FittedText? {
            fun on(axis: Axis, least: Float, most: Float = Float.MAX_VALUE) =
                fit(Words(written, narrow, axis), area, enlarged, lettering, margin, moveUpAndDown, least, most)
            val fitted = on(Axis.ANY, least) ?: return null

            // At an edge, to get past a corner of its place, it looks pushed aside
            fun FittedText.inMiddle(): FittedText {
                if (lines.isEmpty() ||
                    abs(lines.map { it.centre }.average() - area.centreX) <= OFF_AXIS * size
                ) {
                    return this
                }
                val least = size * WORTH_STRAIGHT
                return on(Axis.MIDDLE, least, size)?.takeIf { it.size >= least } ?: this
            }
            if (fitted.isStraight) return fitted.inMiddle()
            // A line that stands aside from the others looks like another text
            val enough = fitted.size * WORTH_STRAIGHT
            return (on(Axis.ONE, enough, fitted.size)?.takeIf { it.size >= enough } ?: fitted).inMiddle()
        }

        val asDrawn = with(narrow = 1f, enlarged, least = 0f)
        // As large as the original, easily read, and no word broken for it: the font's own letters
        val enough = max(COMFORTABLE * lettering, SMALL_SP * unit) * NEARLY
        if (asDrawn != null && asDrawn.broken == 0 && asDrawn.size >= enough) return asDrawn
        val size = asDrawn?.size ?: 0f
        val larger = size * WORTH_NARROWING
        // Whole words are read more easily than large ones, once they are large enough
        val whole = min(size * WORTH_WHOLE, max(readable(lettering), size * STILL_LARGE))
        val brokenBefore = asDrawn?.broken ?: 0
        val least = if (brokenBefore > 0) whole else larger
        val narrow = with(NARROW, min(enlarged, COMFORTABLE), least) ?: return asDrawn
        return if (narrow.size >= if (narrow.broken < brokenBefore) whole else larger) narrow else asDrawn
    }

    private fun fit(
        words: Words,
        area: FitArea,
        enlarged: Float,
        lettering: Float,
        margin: Float,
        moveUpAndDown: Boolean,
        least: Float,
        atMost: Float,
    ): FittedText? {
        val middle = area.centreY
        val pad = min(MAX_MARGIN_DP * unit, margin * min(area.width, area.height))
        // Tiny lettering may grow until it is easily read, when there is room
        val most = min(atMost, max(enlarged * lettering, SMALL_SP * unit))

        fun largest(broken: Int, least: Float, most: Float): FittedText? {
            val centred = largestAt(words, area, middle, pad, broken, least, most)
            val enough = if (area.isAnchored) min(most, COMFORTABLE * lettering) else most
            if (!moveUpAndDown || (centred != null && centred.size >= enough * NEARLY)) return centred
            // Elsewhere only for a clear gain: the body's middle looks best
            val toBox = area.height / 2f - area.centreY
            val others = OTHER_CENTRES.map { middle + it * toBox } + SHIFTS.map { middle + it * area.height }
            var best = centred
            var worth = max(least, (centred?.size ?: 0f) * WORTH_MOVING)
            for (row in others) {
                val moved = largestAt(words, area, row, pad, broken, worth, most) ?: continue
                if (moved.size <= worth && best != null) continue
                best = moved
                worth = moved.size
            }
            return best
        }

        val fitted = whole(::largest, least, most, lettering)?.let { movedBack(it, words, area, middle, pad) }
        if (fitted == null || !moveUpAndDown || fitted.lines.isEmpty()) return fitted
        fun FittedText.away() = abs(lines.first().top + lines.size * lineHeight / 2 - middle)
        if (fitted.away() <= CLOSE * area.height) return fitted
        // Broken into other lines, and a touch smaller, it may stand nearer the middle
        val nearer = NEARER.mapNotNull { share ->
            at(words, area, fitted.size * AS_GOOD, middle + share * area.height, pad, fitted.broken)
        }.map { movedBack(it, words, area, middle, pad) }.minByOrNull { it.away() }
        return nearer?.takeIf { it.away() < fitted.away() - CLOSE * area.height } ?: fitted
    }

    /** Large enough that no word is broken for more: as large as the original, or easily read. */
    private fun readable(lettering: Float) = min(COMFORTABLE * lettering, SMALL_SP * unit)

    /**
     * The text whole, or some words broken where it would be small otherwise: [largest] tells its size with so many.
     * Null when it cannot reach [least], which spares the search.
     */
    private fun whole(
        largest: (broken: Int, least: Float, most: Float) -> FittedText?,
        least: Float,
        most: Float,
        lettering: Float,
    ): FittedText? {
        var whole = largest(0, least, most)
        val readable = readable(lettering)
        if (whole != null && (whole.size >= readable || whole.size >= most * NEARLY)) return whole
        if (whole == null && least > 0) {
            if (largest(Int.MAX_VALUE, least, least) == null) return null
            whole = largest(0, 0f, least)
        }
        // Small text: words broken between syllables, if that helps enough
        val worth = (whole?.size ?: 0f) * WORTH_BREAKING
        val broken = largest(Int.MAX_VALUE, worth, min(most, max(worth * 1.01f, readable)))
        if (broken == null || broken.size <= worth) return whole
        // With as many words broken it may be as large as any other
        return largest(broken.broken, broken.size, most)?.takeIf { it.size > broken.size } ?: broken
    }

    /**
     * [text] as near the row [middle] as its lines go. It may have been written on other rows for its size, and has
     * often fewer lines than rows were kept for it: then the empty ones are below.
     */
    private fun movedBack(text: FittedText, words: Words, area: FitArea, middle: Float, pad: Float): FittedText {
        if (text.lines.isEmpty()) return text
        val tall = text.lines.size * text.lineHeight
        val now = text.lines.first().top
        for (step in 0 until STEPS_BACK) {
            val top = middle - tall / 2 + (now - middle + tall / 2) * step / STEPS_BACK
            if (top < pad || top + tall > area.height - pad) continue
            val spans = text.lines.indices.map { line ->
                area.span(top + line * text.lineHeight, top + (line + 1) * text.lineHeight)
            }
            if (text.lines.indices.any { (spans[it]?.width ?: 0f) - 2 * pad < text.lines[it].width }) continue
            val centres = centresIn(spans.map { it!! }, text.lines.map { it.width }, area, pad)
            if (!stands(centres, text.size, words.axis, area)) continue
            return FittedText(
                size = text.size,
                lineHeight = text.lineHeight,
                lines = text.lines.mapIndexed { index, line ->
                    val top = top + index * text.lineHeight
                    FittedLine(line.text, line.start, centres[index], top, line.width, line.broken)
                },
                broken = text.broken,
                narrow = text.narrow,
            )
        }
        return text
    }

    private val ClosedFloatingPointRange<Float>.width get() = endInclusive - start

    /**
     * The middles of lines [widths] wide in their rows' [spans]: on one axis, as near the area's own as they all allow.
     * Where none goes through all rows, each as near it as its own allows: those of a slanted bubble drift like steps.
     */
    private fun centresIn(
        spans: List<ClosedFloatingPointRange<Float>>,
        widths: List<Float>,
        area: FitArea,
        pad: Float,
    ): List<Float> {
        val from = spans.indices.map { spans[it].start + pad + widths[it] / 2 }
        val to = spans.indices.map { spans[it].endInclusive - pad - widths[it] / 2 }
        val (least, most) = from.max() to to.min()
        val axis = if (least <= most) area.centreX.coerceIn(least, most) else (least + most) / 2
        return spans.indices.map { if (from[it] < to[it]) axis.coerceIn(from[it], to[it]) else (from[it] + to[it]) / 2 }
    }

    /** Whether lines with their middles at [centres] stand as [axis] asks. */
    private fun stands(centres: List<Float>, size: Float, axis: Axis, area: FitArea) = when (axis) {
        Axis.ANY -> true
        Axis.ONE -> isStraight(centres, size)
        Axis.MIDDLE -> centres.all { abs(it - area.centreX) <= OFF_AXIS * size }
    }

    private fun isStraight(centres: List<Float>, size: Float) = centres.max() - centres.min() <= OFF_AXIS * size

    private val FittedText.isStraight get() = lines.isEmpty() || isStraight(lines.map { it.centre }, size)

    private fun largestAt(
        words: Words,
        area: FitArea,
        centre: Float,
        pad: Float,
        broken: Int,
        least: Float,
        most: Float,
    ): FittedText? {
        var low = max(MIN_SIZE_SP * unit, least)
        if (low > most) return null
        // Bound to an axis a text may stand at one size and not at a smaller one, whose lines are others
        val tries = if (words.axis == Axis.ANY) 1 else AXIS_TRIES
        var best = (0 until tries).firstNotNullOfOrNull {
            at(words, area, low + (most - low) * it / tries, centre, pad, broken)
        } ?: return null
        low = best.size
        var high = most
        if (high <= low) return best
        repeat(SEARCH_STEPS) {
            val size = (low + high) / 2
            val fitted = at(words, area, size, centre, pad, broken)
            if (fitted == null) {
                high = size
            } else {
                low = size
                best = fitted
            }
        }
        return best
    }

    /**
     * The text at [size] round the row [centre], as few of its words broken as can be, [broken] at the most, in as
     * few lines as do; null when it does not fit.
     */
    private fun at(words: Words, area: FitArea, size: Float, centre: Float, pad: Float, broken: Int): FittedText? {
        val lineHeight = size * LINE_HEIGHT
        val room = max(1f, area.width - 2 * pad)
        val least = max(1, (words.width * size / room).toInt())
        var best: FittedText? = null
        for (count in least until least + MAX_LINES) {
            val top = centre - count * lineHeight / 2
            if (top < pad || top + count * lineHeight > area.height - pad) break
            val spans = List(count) { line ->
                area.span(top + line * lineHeight, top + (line + 1) * lineHeight)
            }
            if (spans.any { it == null || it.width - 2 * pad < 1 }) break
            val fewer = min(broken, (best?.broken ?: Int.MAX_VALUE) - 1)
            val lines = words.wrap(size, spans.map { it!!.width - 2 * pad }, fewer) ?: continue
            val centres = centresIn(spans.take(lines.size).map { it!! }, lines.map { it.width }, area, pad)
            if (!stands(centres, size, words.axis, area)) continue
            best = FittedText(
                size = size,
                lineHeight = lineHeight,
                lines = lines.mapIndexed { index, line ->
                    FittedLine(line.text, line.start, centres[index], top + index * lineHeight, line.width, line.broken)
                },
                broken = lines.count { it.broken },
                narrow = words.narrow,
            )
            if (best.broken == 0) break
        }
        return best
    }

    /** Where the lines' middles are to stand: anywhere, under each other, or under each other in the middle of the area. */
    private enum class Axis { ANY, ONE, MIDDLE }

    private class Line(val text: String, val start: Int, val width: Float, val broken: Boolean)

    /** Where [line] begins: at a piece of the text, or [cut] letters into it; [isBroken]: its word is already. */
    private data class Place(val line: Int, val piece: Int, val cut: Int, val isBroken: Boolean)

    /** The [line] and all [after] it, with how many words are [broken] in them. */
    private class Rest(val broken: Int, val line: Line?, val after: Rest?)

    /** A [text] cut where a line may end, measured once in the font's own width for all the ways to write it. */
    private inner class Pieces(val text: String) {

        /** From [start], [whole] with the space after it, [bare] without. */
        inner class Piece(val start: Int, val whole: String) {
            val bare = whole.trimEnd()
            val wholeWidth = widthOf(whole)
            val bareWidth = if (bare.length == whole.length) wholeWidth else widthOf(bare)
            val syllables by lazy { Hyphenation.breaks(bare) }
        }

        val all = (listOf(0) + LineBreaks.of(text)).distinct()
            .zipWithNext { from, to -> Piece(from, text.substring(from, to)) }
            .filter { it.bare.isNotEmpty() }
        val width = all.sumOf { it.wholeWidth.toDouble() }.toFloat()
        private val widths = HashMap<String, Float>()

        fun widthOfPart(part: String) = widths.getOrPut(part) { widthOf(part) }
    }

    /** The text of [measured], its letters [narrow] of the font's width; its lines are to stand on [axis]. */
    private inner class Words(private val measured: Pieces, val narrow: Float, val axis: Axis) {
        private val text = measured.text
        private val pieces = measured.all
        val width = narrow * measured.width

        /**
         * The lines of the text at [size] when they are [rooms] wide, with as few of its words broken as can be;
         * null when it needs more lines, or more than [broken] words broken.
         */
        fun wrap(size: Float, rooms: List<Float>, broken: Int): List<Line>? {
            val known = HashMap<Place, Rest?>()
            val scale = narrow * size

            /** What is left from [place] on, written from the line [number] on. */
            fun from(place: Place, number: Int): Rest? {
                if (place.piece == pieces.size) return END
                if (number == rooms.size) return null
                if (place in known) return known[place]
                val room = rooms[number] / scale
                val start = pieces[place.piece].start + place.cut
                var wide = 0f
                var bareWide = 0f
                var next = place
                // Whole words, as many as go in; the rest of the word before first
                while (next.piece < pieces.size) {
                    val piece = pieces[next.piece]
                    val width = if (next.cut == 0) piece.bareWidth else widthOfPart(piece.bare.substring(next.cut))
                    if (wide + width > room) break
                    bareWide = wide + width
                    wide = bareWide + piece.wholeWidth - piece.bareWidth
                    // "темно-" and "синій" are one word
                    val isOneWord = piece.whole.length == piece.bare.length
                    next = Place(number, next.piece + 1, cut = 0, isBroken = next.isBroken && isOneWord)
                }
                var best: Rest? = null
                if (next !== place) {
                    val end = pieces[next.piece - 1].let { it.start + it.bare.length }
                    val line = Line(text.substring(start, end), start, bareWide * scale, broken = false)
                    best = from(next.copy(line = number + 1), number + 1)?.let { Rest(it.broken, line, it) }
                }
                // One break a word: two make it hard to read
                if (broken > 0 && best?.broken != 0 && next.piece < pieces.size && !next.isBroken) {
                    val piece = pieces[next.piece]
                    val cut = piece.syllables.lastOrNull { wide + widthOfPart(piece.bare.take(it) + "-") <= room }
                    if (cut != null) {
                        val width = wide + widthOfPart(piece.bare.take(cut) + "-")
                        val line = Line(text.substring(start, piece.start + cut) + "-", start, width * scale, true)
                        val after = from(Place(number + 1, next.piece, cut, isBroken = true), number + 1)
                        if (after != null && after.broken + 1 < (best?.broken ?: Int.MAX_VALUE)) {
                            best = Rest(after.broken + 1, line, after)
                        }
                    }
                }
                known[place] = best
                return best
            }

            val first = from(Place(line = 0, piece = 0, cut = 0, isBroken = false), number = 0) ?: return null
            if (first.broken > broken) return null
            return generateSequence(first) { it.after }.mapNotNull { it.line }.toList()
        }

        private fun widthOfPart(part: String) = measured.widthOfPart(part)
    }

    private companion object {
        /** Nothing left to write. */
        val END = Rest(broken = 0, line = null, after = null)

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

        /** Letters so much narrower than the font's still look like a comic's own. */
        const val NARROW = 0.85f
        const val WORTH_NARROWING = 1.03f
        const val WORTH_WHOLE = 0.9f

        /** Whole words are not worth a text much smaller than it could be: an empty caption with tiny letters in it. */
        const val STILL_LARGE = 0.75f

        /** How far apart the lines' middles may be, in text sizes: half a capital. */
        const val OFF_AXIS = 0.35f
        const val WORTH_STRAIGHT = 0.9f
        const val AXIS_TRIES = 4

        const val WORTH_MOVING = 1.1f
        const val WORTH_BREAKING = 1.22f
        const val NEARLY = 0.98f

        /** Off the middle by so much of the area's height, a text looks as if it were there. */
        const val CLOSE = 0.03f
        const val AS_GOOD = 0.975f
        val NEARER = (-8..8).map { it * 0.02f }

        // Other rows to centre on: towards the box's middle and past it, and up and down
        val OTHER_CENTRES = listOf(0.5f, 1f, 1.5f)
        val SHIFTS = listOf(-0.16f, -0.08f, 0.08f, 0.16f)

        const val SEARCH_STEPS = 9

        /** Places tried between the row a text was moved from and the one it was moved to. */
        const val STEPS_BACK = 8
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
        // "Дідь-ко": two letters after it only where there is no other place
        return places(word, from, to, MIN_AFTER).ifEmpty { places(word, from, to, MIN_AFTER - 1) }
    }

    private fun places(word: String, from: Int, to: Int, atLeastAfter: Int): List<Int> =
        (from + MIN_BEFORE..to - atLeastAfter).filter { at ->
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

    private fun Char.isVowel() = lowercaseChar() in VOWELS

    private const val VOWELS = "аеєиіїоуюяыэёaeiouy"
    private const val NEVER_FIRST = "ьъй"
    private const val MIN_LENGTH = 5
    private const val MIN_BEFORE = 2
    private const val MIN_AFTER = 3
}
