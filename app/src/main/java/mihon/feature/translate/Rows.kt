package mihon.feature.translate

import kotlin.math.max
import kotlin.math.min

// What RowSearch and RegionFit have in common: pieces of the page read once more, and how good a reading is.

/**
 * A piece of the page to read, with so much room at its ends and above and
 * below; [corners] as [FoundLine.corners], when known.
 */
class RowCrop(
    val box: TextBox,
    val sideRoom: Float,
    val roomAbove: Float = OcrLayout.CROP_VERTICAL_PADDING,
    val corners: List<Float>? = null,
) {
    companion object {
        // The second finder's regions reach past their text on every side already
        private const val REGION_SIDE_ROOM = 0.15f
        private const val REGION_ROOM_ABOVE = 0.02f

        /** The [region], in [box] of the page, cut out as it leans. */
        fun of(region: TextRegion, box: TextBox) = RowCrop(box, REGION_SIDE_ROOM, REGION_ROOM_ABOVE, region.corners)

        /** The same as far as it is on the page [grey]; null when it is not. */
        fun of(region: TextRegion, grey: Luma): RowCrop? =
            region.box.within(grey.right, grey.bottom)?.let { of(region, it) }
    }
}

/** What to do about a piece of the page once the first recognizer has read it. */
enum class Look {
    /** It is no text, or none that helps. */
    DROP,

    /** Have the second recognizer read it too, which takes ten times as long. */
    ASK,

    /** It needs no second opinion. */
    TAKE,
}

/** A piece of the page as the recognizers read it, [second] only if it was asked, and the [text] decided on. */
class CropReading(val text: String, val first: LineReading?, val second: LineReading?) {

    val confidence: Float get() = (second ?: first)?.confidence ?: 0f

    /** Whether both read the same words, or the first was sure of them. */
    val isAgreed: Boolean
        get() = second == null || (first != null && ReadWords.of(first.text) == ReadWords.of(second.text))
}

/** What the words of a reading say about it. */
internal class RowJudge(private val costs: WordCosts) {

    /** Whether the words of [text] are known and one is common; [isSame]: both recognizers read it so. */
    fun hasKnownWords(text: String, isSame: Boolean): Boolean {
        fun isBroken(word: String) = isSame && word.length > 3 && word.endsWith('-') &&
            costs.isStart(word.dropLast(1).lowercase())

        val words = text.split(' ').filter { word -> word.any(Char::isLetter) }
        return text.count(Char::isLetter) >= 2 && words.isNotEmpty() &&
            words.all { costs.of(it) <= WordCosts.RARE || isBroken(it) } &&
            words.any { costs.of(it) == 0.0 || isBroken(it) }
    }

    /** What the first recognizer made of a piece; null: it could not tell. */
    fun lookAt(first: LineReading?): Look = when {
        first == null -> Look.ASK
        first.confidence < MIN_FIRST_CONFIDENCE -> Look.DROP
        first.confidence >= WordVote.SURE && hasKnownWords(first.text, isSame = true) &&
            !WordVote.hasStuckMark(first.text) && first.text.split(' ').none(costs::isGlued) -> Look.TAKE
        else -> Look.ASK
    }

    /** The same for a wider reading, which has to be a better one. */
    fun lookAt(first: LineReading?, isBetter: (String) -> Boolean): Look =
        if (first == null || !isBetter(first.text)) Look.DROP else lookAt(first)

    private companion object {
        /** Below it, the first recognizer saw the drawing: of the rows of text on 85 pages the lowest had 0.58. */
        const val MIN_FIRST_CONFIDENCE = 0.5f
    }
}

/** The row [box] with all that [region] has of it on the page [grey]. */
internal fun reachOf(box: TextBox, region: TextRegion, grey: Luma): TextBox? =
    box.union(region.textBox).within(grey.right, grey.bottom)

/** The letters and digits of [text], case aside. */
internal fun plain(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

internal fun lettersOf(text: String) = text.count(Char::isLetterOrDigit)

/** How far [a] and [b] overlap down the page, below zero the gap between them. */
internal fun along(a: TextBox, b: TextBox) = min(a.bottom, b.bottom) - max(a.top, b.top)

/** The same across the page. */
internal fun across(a: TextBox, b: TextBox) = min(a.right, b.right) - max(a.left, b.left)
