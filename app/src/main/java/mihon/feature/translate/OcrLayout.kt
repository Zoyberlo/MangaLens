package mihon.feature.translate

/**
 * Axis-aligned box in image pixels — the Android-free half of a
 * [RecognizedBlock]. The recognizer hands back boxes and strings; everything
 * this app then decides about them is plain arithmetic, so it lives here where
 * a test can reach it without a device or an image.
 */
data class TextBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {

    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun union(other: TextBox) = TextBox(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )

    /** Whether the two share any area, as `android.graphics.Rect.intersects` decides it. */
    fun intersects(other: TextBox): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/** A recognized string and where it sat on the page. */
data class TextItem(val text: String, val box: TextBox)

/**
 * A block [OcrLayout.cluster] built: [members] are the indices of the items it
 * was joined from, in the order they are read.
 */
data class Cluster(val members: List<Int>, val text: String, val box: TextBox)

/**
 * What [OcrLayout.layOut] made of a selection's lines: the lines
 * [OcrLayout.dedupeIndices] kept, and every block, its members indexing the
 * lines given, with [skipped] saying why a block is not translated (null when
 * it is).
 */
data class SelectionLayout(val deduped: List<Int>, val blocks: List<Cluster>, val skipped: List<String?>) {
    /** Indices into [blocks] of the ones translated, in order. */
    val kept: List<Int> get() = blocks.indices.filter { skipped[it] == null }
}

/**
 * Turns the boxes a recognizer returns into the blocks the reader shows.
 *
 * ML Kit reports a speech bubble as one box per line, which would be
 * translated a line at a time — badly, since each line is a sentence fragment.
 * These rules put the bubble back together.
 */
object OcrLayout {

    /**
     * Repeatedly unions the first pair of boxes close enough to belong to the
     * same bubble, until nothing else can be joined. Each pass removes one
     * item, so at most `size - 1` merges happen and the loop always ends.
     */
    fun merge(items: List<TextItem>, language: TranslationSourceLanguage): List<TextItem> =
        cluster(items, language).map { TextItem(it.text, it.box) }

    /**
     * [merge], keeping which of [items] went into each block: the regression
     * fixtures and the debug view need to say which lines a bubble was built
     * from, and in what order they were read.
     */
    fun cluster(items: List<TextItem>, language: TranslationSourceLanguage): List<Cluster> {
        // Japanese and Chinese do not put spaces between the lines of a bubble
        val separator = when (language) {
            TranslationSourceLanguage.JAPANESE, TranslationSourceLanguage.CHINESE -> ""
            else -> " "
        }
        val list = items.mapIndexed { index, item -> Cluster(listOf(index), item.text, item.box) }.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in list.indices) {
                for (j in i + 1 until list.size) {
                    if (!shouldMerge(list[i].box, list[j].box)) continue
                    val a = TextItem(list[i].text, list[i].box)
                    val b = TextItem(list[j].text, list[j].box)
                    val aFirst = orderForReading(a, b, language).first() === a
                    val (first, second) = if (aFirst) list[i] to list[j] else list[j] to list[i]
                    list[i] = Cluster(
                        members = first.members + second.members,
                        text = first.text + separator + second.text,
                        box = list[i].box.union(list[j].box),
                    )
                    list.removeAt(j)
                    changed = true
                    break@outer
                }
            }
        }
        return list
    }

    /**
     * Whether two boxes are close enough to be lines of one bubble. Distance is
     * measured in units of the smaller box's height, so the rule holds at any
     * zoom and for any lettering size. A negative gap means they overlap.
     */
    fun shouldMerge(a: TextBox, b: TextBox): Boolean {
        val lineSize = minOf(a.height, b.height).coerceAtLeast(1)
        val verticalGap = maxOf(a.top, b.top) - minOf(a.bottom, b.bottom)
        val horizontalGap = maxOf(a.left, b.left) - minOf(a.right, b.right)
        return verticalGap < lineSize * VERTICAL_GAP_RATIO && horizontalGap < lineSize * HORIZONTAL_GAP_RATIO
    }

    /**
     * Reading order for two boxes about to be joined. Boxes on the same row are
     * ordered horizontally — right to left for Japanese, whose vertical columns
     * run that way — and otherwise top to bottom.
     */
    fun orderForReading(
        a: TextItem,
        b: TextItem,
        language: TranslationSourceLanguage,
    ): List<TextItem> {
        val lineSize = minOf(a.box.height, b.box.height).coerceAtLeast(1)
        val sameRow = kotlin.math.abs(a.box.top - b.box.top) < lineSize / 2
        return when {
            !sameRow -> listOf(a, b).sortedBy { it.box.top }
            language == TranslationSourceLanguage.JAPANESE -> listOf(a, b).sortedByDescending { it.box.left }
            else -> listOf(a, b).sortedBy { it.box.left }
        }
    }

    /**
     * Splits a tall region into horizontal bands no taller than [maxHeight],
     * overlapping by [overlap] so no line of text falls on a seam.
     *
     * Without this a generous selection is downsampled to fit the recognizer's
     * input limit, which shrinks the lettering and loses the smaller lines
     * outright — selecting *more* of a bubble made it read *worse*, which is
     * the opposite of what anyone expects.
     */
    fun splitIntoBands(region: TextBox, maxHeight: Int, overlap: Int): List<TextBox> {
        if (region.height <= maxHeight || maxHeight <= 0) return listOf(region)
        val step = (maxHeight - overlap).coerceAtLeast(1)
        val bands = mutableListOf<TextBox>()
        var top = region.top
        while (top < region.bottom) {
            val bottom = (top + maxHeight).coerceAtMost(region.bottom)
            bands += TextBox(region.left, top, region.right, bottom)
            if (bottom >= region.bottom) break
            top += step
        }
        return bands
    }

    /**
     * Drops repeats of the same text produced by the overlap between bands.
     * Without it a line caught by two bands is merged into "TEXT TEXT".
     */
    fun dedupeOverlapping(items: List<TextItem>): List<TextItem> = dedupeIndices(items).map(items::get)

    /** [dedupeOverlapping], as the indices of the items it keeps, in order. */
    fun dedupeIndices(items: List<TextItem>): List<Int> {
        val kept = mutableListOf<Int>()
        items.forEachIndexed { index, item ->
            val duplicate = kept.any { other ->
                items[other].text.equals(item.text, ignoreCase = true) &&
                    overlapRatio(items[other].box, item.box) > DUPLICATE_OVERLAP
            }
            if (!duplicate) kept += index
        }
        return kept
    }

    /**
     * Why a merged block is not worth translating, or null when it is: it lies
     * outside the selection (the padded area around it only helps rebuild
     * bubbles the selection cuts), or it is shorter than two characters or has
     * no letters. Merge first, filter second: see `PageTranslator`.
     */
    fun skipReason(item: TextItem, selection: TextBox): String? = when {
        !item.box.intersects(selection) -> "outside the selection"
        item.text.length < 2 || item.text.none { it.isLetter() } -> "no letters"
        else -> null
    }

    /** Blocks translated per selection at most; the rest are dropped as "over the block limit". */
    const val MAX_BLOCKS_PER_SELECTION = 24

    /**
     * The whole pure step between recognition and translation: drop band
     * repeats, merge the lines into blocks, then skip the blocks outside
     * [selection] or without letters, and those past the cap. `PageTranslator`
     * runs this, and the regression fixtures replay it.
     *
     * Merge first, filter second. The other way round drops a bubble's first
     * line whenever the selection starts just below it — the line is discarded
     * before merging can rejoin it, and the padded area that was supposed to
     * make selections forgiving never gets a say. That is why "I KNEW IT" kept
     * vanishing off the top of its own bubble.
     */
    fun layOut(lines: List<TextItem>, language: TranslationSourceLanguage, selection: TextBox): SelectionLayout {
        val deduped = dedupeIndices(lines)
        val blocks = cluster(deduped.map(lines::get), language)
            .map { it.copy(members = it.members.map(deduped::get)) }
        var translated = 0
        val skipped = blocks.map { block ->
            skipReason(TextItem(block.text, block.box), selection)
                ?: "over the block limit".takeIf { ++translated > MAX_BLOCKS_PER_SELECTION }
        }
        return SelectionLayout(deduped, blocks, skipped)
    }

    /**
     * True when [old] is being re-translated by [new] and must yield.
     *
     * Selections accumulate on a page on purpose — bubble A's overlay must
     * survive translating bubble B. But a *repeat* of the same bubble arrives
     * as a slightly different box with slightly different text, so equality
     * never catches it and every retry stacked another copy on the page, the
     * previous attempts ghosting through behind the newest one.
     */
    fun replacedBy(old: TextBox, new: TextBox): Boolean = overlapRatio(old, new) > REPLACED_OVERLAP

    /** Shared area over the smaller box, so a sliver never counts as a repeat. */
    private fun overlapRatio(a: TextBox, b: TextBox): Float {
        val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (width <= 0 || height <= 0) return 0f
        val smaller = minOf(a.width * a.height, b.width * b.height)
        if (smaller <= 0) return 0f
        return width.toFloat() * height / smaller
    }

    private const val DUPLICATE_OVERLAP = 0.5f

    // Half of the smaller box: a repeat selection never lands pixel-perfect,
    // but the same bubble's text region overlaps far more than half
    private const val REPLACED_OVERLAP = 0.5f
    private const val VERTICAL_GAP_RATIO = 0.9f
    private const val HORIZONTAL_GAP_RATIO = 1.5f
}
