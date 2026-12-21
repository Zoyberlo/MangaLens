package mihon.feature.translate

import java.text.BreakIterator
import kotlin.math.ceil

/**
 * The pure sizing rules of a translation box (`TranslationOverlayView.drawBlock`):
 * the pieces a wrapped line keeps whole, how far a box widens so its widest
 * piece fits, and where a widened box goes. Android-free; covered by
 * `OverlayTextFitTest`.
 *
 * A piece wider than its line makes `StaticLayout` cut it at any letter:
 * "назива / ється", "елегантн / о". So the text size is capped by the widest
 * piece, and a box too narrow for it even at the smallest size is widened.
 */
object OverlayTextFit {

    /**
     * The pieces of [text] between the places a line may break, without the
     * spaces that end them: words, a hyphenated word's halves ("темно-",
     * "синій"), and single ideographs in Japanese or Chinese.
     *
     * The breaks come from the platform's line-break rules, the ones
     * `StaticLayout` wraps by, so a script written without spaces (Thai,
     * Japanese) is not taken for one long word, which would widen its box to
     * the screen and shrink its text to the minimum.
     */
    fun unbreakablePieces(text: String): List<String> {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        val pieces = mutableListOf<String>()
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            text.substring(start, end).trimEnd().takeIf { it.isNotEmpty() }?.let(pieces::add)
            start = end
            end = breaks.next()
        }
        return pieces
    }

    /**
     * The box width at which a piece [widestPiece] wide fits between the
     * [padding] on both sides: [boxWidth] when it already does, wider
     * otherwise, but never past [maxWidth], the screen less its margins. Never
     * narrower than [boxWidth]. One pixel of slack keeps the line's whole-pixel
     * width from rounding the piece out again.
     */
    fun widthForWidestPiece(boxWidth: Float, widestPiece: Float, padding: Float, maxWidth: Float): Float {
        val needed = ceil(widestPiece) + 1 + 2 * padding
        return maxOf(boxWidth, minOf(needed, maxWidth))
    }

    /**
     * The left edge of a box [boxWidth] wide centred on [centerX], moved to
     * stay [margin] inside a screen [screenWidth] wide. A box wider than the
     * screen keeps its right edge on screen.
     */
    fun keptOnScreen(centerX: Float, boxWidth: Float, screenWidth: Float, margin: Float): Float =
        keptWithin(centerX, boxWidth, 0f, screenWidth, margin)

    /**
     * The start of a box [size] long centred on [center], moved to stay
     * [margin] inside [start]..[end]. A box longer than that keeps its far end
     * inside. Vertically, in the long strip: a grown box stays on its own page
     * rather than reach under the next one (DEF-17).
     */
    fun keptWithin(center: Float, size: Float, start: Float, end: Float, margin: Float): Float {
        var low = center - size / 2
        if (low < start + margin) low = start + margin
        if (low + size > end - margin) low = end - margin - size
        return low
    }
}
