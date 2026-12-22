package mihon.feature.translate.debug

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mihon.feature.translate.BubbleDetector
import mihon.feature.translate.BubbleShape
import mihon.feature.translate.OcrText
import mihon.feature.translate.PageInk
import mihon.feature.translate.TextBox

/**
 * What one area translation saw and decided, step by step: the regression
 * fixtures are these, and the debug view draws them. Android-free; the JVM
 * replay (`TranslationFixtureTest`) reads the same files the dev app writes.
 * Spec: `.agent/specs/translation-regression-set.md`.
 *
 * Boxes are `[left, top, right, bottom]` in full-image pixels. Line indices
 * point into [lines], the lines in the order recognition returned them.
 */
@Serializable
data class TranslationTrace(
    val version: Int = VERSION,
    /** `chapterId:pageIndex` on the device that captured it. */
    val page: String,
    /** "Manga - Chapter, page n": how to open the page again. */
    val title: String,
    val engine: String,
    /** The language the text was read as (`TranslationSourceLanguage`). */
    val language: String,
    /** Whether the dictionary repair ran. */
    val repair: Boolean,
    val imageWidth: Int,
    val imageHeight: Int,
    val selection: List<Int>,
    val lines: List<TraceLine>,
    /** The lines `OcrLayout.dedupeIndices` kept, in order. */
    val deduped: List<Int>,
    val clusters: List<TraceCluster>,
    /**
     * The `BubbleDetector.VERSION` that produced [bubbles], [bubbleOf] and
     * [inkBetween]; null when no detector ran. They are a cache of the
     * detector, not hand-written truth: the replay refuses a fixture from
     * another version, and they are rewritten from the page images
     * (`-PtranslationRefresh`) whenever the detector changes.
     */
    val bubbleVersion: Int? = null,
    /**
     * What `BubbleDetector` read in the pixels around the lines, so the
     * grouping replays without the image: each bubble's shape, each line's
     * bubble (null for none) and the pairs of lines outside bubbles with ink
     * between them.
     */
    val bubbles: List<TraceBubble> = emptyList(),
    val bubbleOf: List<Int?> = emptyList(),
    val inkBetween: List<List<Int>> = emptyList(),
    /** Written by hand: the blocks a reader would see on the page. */
    val expected: List<ExpectedBlock> = emptyList(),
) {
    /**
     * This trace with [ink] as its bubble data, written by
     * `BubbleDetector.VERSION`: what the device records, and what the tests
     * recompute from a page image.
     */
    fun withInk(ink: PageInk): TranslationTrace = copy(
        bubbleVersion = BubbleDetector.VERSION,
        bubbles = ink.bubbles.map { TraceBubble(it.outline, it.inner.toTrace()) },
        bubbleOf = ink.bubbleOf,
        inkBetween = ink.inkBetween.map { (a, b) -> listOf(a, b) }.sortedWith(compareBy({ it[0] }, { it[1] })),
    )

    /** The [bubbles], [bubbleOf] and [inkBetween] recorded, as the layout takes them. */
    fun ink(): PageInk = PageInk(
        bubbles = bubbles.map { BubbleShape(it.outline, it.inner.toTextBox()) },
        bubbleOf = bubbleOf,
        inkBetween = inkBetween.map { (a, b) -> a to b }.toSet(),
    )

    companion object {
        const val VERSION = 1
    }
}

/** One line as recognition returned it: ML Kit's box and reading, and PaddleOCR's where it read the line. */
@Serializable
data class TraceLine(val box: List<Int>, val mlKit: String, val paddle: String? = null) {
    /**
     * What the pipeline went on with: the same choice the app makes, so a
     * fixture captured before a change to it replays the new rule.
     */
    val text: String get() = paddle
        ?.takeIf { OcrText.prefersPaddleReading(mlKit, it, box[2] - box[0], box[3] - box[1]) }
        ?.let { OcrText.withCapitalsOf(mlKit, it) }
        ?: mlKit
}

/**
 * One merged block: its [lines] in reading order, and what became of it.
 * [repaired] is its text after the dictionary repair, when that changed it;
 * [dropped] is why it was not shown, or null when it was.
 */
@Serializable
data class TraceCluster(
    val lines: List<Int>,
    val box: List<Int>,
    val text: String,
    val repaired: String? = null,
    val confident: Boolean = true,
    val translation: String? = null,
    val dropped: String? = null,
)

/** A bubble `BubbleDetector` found: its outline as x, y pairs, and the rectangle the text goes in. */
@Serializable
data class TraceBubble(val outline: List<Int>, val inner: List<Int>)

/**
 * A block the page should give: its [lines] in reading order and its true
 * [text]. [knownFailure] names the defect that keeps it failing today.
 * [bubble], written by hand: whether the block sits inside a speech bubble
 * or a closed box, so the detector's misses can be counted.
 */
@Serializable
data class ExpectedBlock(
    val lines: List<Int>,
    val text: String,
    val knownFailure: String? = null,
    val bubble: Boolean? = null,
)

fun TextBox.toTrace(): List<Int> = listOf(left, top, right, bottom)

fun List<Int>.toTextBox(): TextBox = TextBox(this[0], this[1], this[2], this[3])

/** Reads fixtures the way they are written; unknown keys are tolerated. */
val FixtureJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * The trace as a fixture file: one key a line, and one line per entry of the
 * long lists, so the expected blocks can be written by hand next to the lines
 * they name.
 */
fun TranslationTrace.toFixtureJson(): String {
    val fields = FixtureJson.encodeToJsonElement(TranslationTrace.serializer(), this).jsonObject
    return fields.entries.joinToString(",\n", prefix = "{\n", postfix = "\n}\n") { (key, value) ->
        val printed = if (value is JsonArray && value.isNotEmpty() && key in ROW_LISTS) {
            value.joinToString(",\n", prefix = "[\n", postfix = "\n  ]") { row ->
                // Expected blocks are written by hand: only the keys that say something
                val shown = if (key == "expected" &&
                    row is JsonObject
                ) {
                    JsonObject(row.filterValues { it != JsonNull })
                } else {
                    row
                }
                "    $shown"
            }
        } else {
            value.toString()
        }
        "  \"$key\": $printed"
    }
}

private val ROW_LISTS = setOf("lines", "clusters", "bubbles", "expected")

/**
 * Collects a [TranslationTrace] while `PageTranslator.translateRegion` runs.
 * The translations arrive on several threads, so cluster updates lock.
 */
class TraceRecorder(private val page: String, private val title: String) {
    var engine: String = ""
    var language: String = ""
    var repair: Boolean = false
    var imageWidth: Int = 0
    var imageHeight: Int = 0
    var selection: TextBox? = null
    var lines: List<TraceLine> = emptyList()
    var deduped: List<Int> = emptyList()

    /** What `BubbleDetector` found; null when it did not run (the WebGPU reader). */
    var ink: PageInk? = null
    private val clusters = mutableListOf<TraceCluster>()

    fun setClusters(all: List<TraceCluster>) = synchronized(this) {
        clusters.clear()
        clusters += all
    }

    fun updateCluster(index: Int, change: (TraceCluster) -> TraceCluster) = synchronized(this) {
        if (index in clusters.indices) clusters[index] = change(clusters[index])
    }

    /** The trace so far; null when the run stopped before it knew the selection. */
    fun build(): TranslationTrace? = synchronized(this) {
        val selection = selection ?: return null
        TranslationTrace(
            page = page,
            title = title,
            engine = engine,
            language = language,
            repair = repair,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            selection = selection.toTrace(),
            lines = lines,
            deduped = deduped,
            clusters = clusters.toList(),
        ).let { trace -> ink?.let(trace::withInk) ?: trace }
    }
}
