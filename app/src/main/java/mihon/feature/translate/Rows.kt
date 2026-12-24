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

    /**
     * What the first recognizer made of a piece; null: it could not tell. When it is
     * sure of known words that is enough, and of common ones when it is [nearlySure].
     */
    fun lookAt(first: LineReading?, nearlySure: Float = WordVote.SURE): Look {
        if (first == null) return Look.ASK
        if (first.confidence < MIN_FIRST_CONFIDENCE) return Look.DROP
        val words = first.text.split(' ')
        val isSure = first.confidence >= WordVote.SURE ||
            (first.confidence >= nearlySure && words.all { costs.of(it) == 0.0 })
        val isClean = !WordVote.hasStuckMark(first.text) && words.none(costs::isGlued)
        return if (isSure && isClean && hasKnownWords(first.text, isSame = true)) Look.TAKE else Look.ASK
    }

    /** The same for a wider reading, which has to be a better one. */
    fun lookAt(first: LineReading?, isBetter: (String) -> Boolean): Look =
        if (first == null || !isBetter(first.text)) Look.DROP else lookAt(first)

    /**
     * Whether a text reads better as [now] than as it did [before]: more of its letters
     * are of known words, hardly any are gone and none came that no word explains.
     */
    fun isBetter(now: List<String>, before: List<String>): Boolean {
        val (words, had) = wordsOf(now) to wordsOf(before)
        return known(words) - known(had) >= MIN_GAIN && unknown(words) <= unknown(had) + 1 &&
            words.sumOf { it.length } >= MIN_KEPT * had.sumOf { it.length }
    }

    /** Whether a first glance at a text, [now], has more than it had [before], though a word of it may be wrong. */
    fun mayBeBetter(now: List<String>, before: List<String>): Boolean {
        val (words, had) = wordsOf(now) to wordsOf(before)
        return known(words) >= known(had) + MIN_GAIN || words.sumOf { it.length } >= had.sumOf { it.length } + MIN_GAIN
    }

    /** Whether [now] has every longer word that it had [before]. */
    fun keepsWords(now: List<String>, before: List<String>): Boolean =
        wordsOf(now).containsAll(wordsOf(before).filter { it.length >= LONG_WORD })

    /** Whether [now] is [before] without scraps of words that are still there. */
    fun isTidier(now: List<String>, before: List<String>): Boolean {
        val (words, had) = wordsOf(now) to wordsOf(before)
        val gone = had.toMutableList().also { left -> words.forEach { left.remove(it) } }
        val isNew = words.toMutableList().also { left -> had.forEach { left.remove(it) } }.isNotEmpty()
        val isStammer = before.any { STAMMER.containsMatchIn(it) }
        return !isNew && !isStammer && gone.isNotEmpty() &&
            gone.all { scrap -> scrap != "i" && scrap != "a" && words.any { scrap in it } }
    }

    private fun wordsOf(texts: List<String>) = texts.flatMap { it.split(' ') }.map(::plain).filter { it.isNotEmpty() }

    // "O" is a word to the list, but on a page rather a piece of one, as the rare "es" is
    private fun isKnown(word: String) = costs.of(word) == 0.0 && word.any(Char::isLetter) &&
        (word.length > 1 || word == "i" || word == "a")

    private fun known(words: List<String>) = words.filter(::isKnown).sumOf { it.length }

    private fun unknown(words: List<String>) = words.filterNot(::isKnown).sumOf { it.length }

    private companion object {
        /** Of a text's letters: "No,r" for "No," is no gain. */
        const val MIN_GAIN = 2
        const val LONG_WORD = 4
        val STAMMER = Regex("""(?<!\p{L})\p{L}-""")
        const val MIN_KEPT = 0.85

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
