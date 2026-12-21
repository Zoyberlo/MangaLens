package mihon.feature.translate

import mihon.feature.translate.debug.TranslationTrace
import java.util.Locale

/**
 * The regression set's translation score: chrF++ of the Ukrainian a reader
 * sees against references written per expected block, kept outside git.
 * Spec: `.agent/specs/translation-regression-set.md`, "Addition: the
 * translation score".
 *
 * Per page, the translations shown are joined in reading order and the
 * references in expected order, so a wrong grouping (DEF-15) costs only what
 * it costs the reader. Per block, only the expected blocks the source grouped
 * exactly. Both sides lowercased: the app sends caps lettering in sentence case.
 */
object TranslationScore {

    /** An expected block's reference; [uk] is empty when nothing should be shown. */
    data class Reference(val index: Int, val english: String, val uk: String)

    /** A block as a reader sees it: its lines, the text sent, and the translation shown (null: nothing). */
    data class Shown(val lines: List<Int>, val source: String, val translation: String?)

    /** Where a page's translations come from, and how many blocks had none to give. */
    data class Source(
        val name: String,
        val describe: String,
        val shown: (String, TranslationTrace) -> Pair<List<Shown>, Int>,
    )

    data class BlockScore(
        val page: String,
        val index: Int,
        val english: String,
        val ours: String?,
        val reference: String,
        val chrf: Double,
    )

    data class PageScore(
        val name: String,
        val chrf: Double,
        val blocks: List<BlockScore>,
        /** Expected blocks with no current reference: none in the file, or its English changed since. */
        val unreferenced: List<Int>,
        /** Blocks sent for translation that the source has no translation for. */
        val missing: Int,
    )

    data class SourceScore(val source: Source, val pages: Map<String, PageScore>) {
        val total get() = pages.values.map { it.chrf }.average().takeUnless { it.isNaN() } ?: 0.0
        val blocks get() = pages.values.flatMap { it.blocks }
    }

    private val metric = ChrF(lowercase = true)

    /**
     * The references file: a `[fixture]` line per page, then per block an
     * `#n en: <English>` line and a `uk: <reference>` line. `#` lines with no
     * number are comments.
     */
    fun parseReferences(text: String): Map<String, List<Reference>> {
        val pages = linkedMapOf<String, MutableList<Reference>>()
        var page: MutableList<Reference>? = null
        var english: Pair<Int, String>? = null
        for ((number, raw) in text.lines().withIndex()) {
            val line = raw.trimEnd()
            fun fail(why: String): Nothing = error("${RegressionSet.references.name} line ${number + 1}: $why")
            val entry = ENGLISH.matchEntire(line)
            val uk = UKRAINIAN.matchEntire(line)
            val header = PAGE.matchEntire(line)
            when {
                line.isBlank() -> Unit
                entry != null -> {
                    if (page == null) fail("a block before any [page] line")
                    if (english != null) fail("#${english.first} has no uk: line")
                    english = entry.groupValues[1].toInt() to entry.groupValues[2].trim()
                }
                uk != null -> {
                    if (page == null || english == null) fail("a uk: line with no #n en: line before it")
                    page += Reference(english.first - 1, english.second, uk.groupValues[1].trim())
                    english = null
                }
                line.startsWith("#") -> Unit
                header != null -> {
                    if (english != null) fail("#${english.first} has no uk: line")
                    page = pages.getOrPut(header.groupValues[1]) { mutableListOf() }
                }
                else -> fail("not a [page], #n en: or uk: line")
            }
        }
        if (english != null) error("${RegressionSet.references.name}: #${english.first} has no uk: line")
        return pages
    }

    /** The device's own result: the fixture's clusters and the translations captured with them. */
    val captured = Source("captured", "the device's grouping and translations at capture") { _, trace ->
        trace.clusters.map {
            Shown(it.lines, it.repaired ?: it.text, it.translation.takeIf { _ -> it.dropped == null })
        } to
            0
    }

    /** [provider]'s stored translations, over today's layout and repair. */
    fun stored(provider: String, store: StoredTranslations, isWord: (String) -> Boolean) = Source(
        provider,
        "stored translations over today's layout and repair",
    ) { _, trace ->
        val from = TranslationSourceLanguage.valueOf(trace.language).langCode
        val translations = store.of(provider, from, RegressionSet.TARGET)
        val translationOf = { text: String ->
            translations[OcrText.normalizeForTranslation(text)]?.takeUnless { OcrText.isLetterlessAnswer(text, it) }
        }
        var missing = 0
        val shown = FixtureReplay.replay(trace, isWord, translationOf).map { block ->
            val sent = block.dropped == null || block.dropped !in FixtureReplay.LAYOUT_SKIPS
            val translation = if (sent) translationOf(block.text) else null
            if (sent && translation == null && OcrText.normalizeForTranslation(block.text).isNotEmpty()) missing++
            Shown(block.lines, block.text, translation.takeIf { block.dropped == null })
        }
        shown to missing
    }

    fun score(name: String, trace: TranslationTrace, references: List<Reference>, source: Source): PageScore {
        val (shown, missing) = source.shown(name, trace)
        val current = references.filter {
            it.index in trace.expected.indices &&
                trace.expected[it.index].text == it.english
        }
        val unreferenced = trace.expected.indices.filterNot { index -> current.any { it.index == index } }
        val hypothesis = shown.mapNotNull { it.translation }.joinToString("\n")
        val reference = current.sortedBy { it.index }.map { it.uk }.filter { it.isNotEmpty() }.joinToString("\n")
        val chrf = if (hypothesis.isEmpty() && reference.isEmpty()) 100.0 else metric.sentence(hypothesis, reference)
        val blocks = current.filter { it.uk.isNotEmpty() }.mapNotNull { ref ->
            val expected = trace.expected[ref.index]
            val match = shown.firstOrNull { it.lines == expected.lines } ?: return@mapNotNull null
            BlockScore(
                name,
                ref.index,
                expected.text,
                match.translation,
                ref.uk,
                metric.sentence(match.translation.orEmpty(), ref.uk),
            )
        }
        return PageScore(name, chrf, blocks, unreferenced, missing)
    }

    /**
     * The translation section of the report: per page the grouping, the text
     * and each source's chrF++ side by side, then each source's worst blocks.
     */
    fun report(
        grouping: List<FixtureReplay.PageScore>,
        sources: List<SourceScore>,
        worst: Int = WORST,
    ): String = buildString {
        appendLine("Translation: chrF++ against ${RegressionSet.references.name} (case ignored)")
        sources.forEach { appendLine("  ${it.source.name}: ${it.source.describe}") }
        appendLine()
        val width = grouping.maxOfOrNull { it.name.length } ?: 0
        append("page".padEnd(width)).append("  grouped  text")
        sources.forEach { append("  ").append(it.source.name.padStart(COLUMN)) }
        appendLine()
        grouping.forEach { page ->
            append(page.name.padEnd(width))
            append("  ").append("${page.grouped}/${page.blocks.size}".padStart(7))
            append("  ").append("${(page.textMatch * 100).toInt()}%".padStart(4))
            sources.forEach { source ->
                append("  ").append((source.pages[page.name]?.let { number(it.chrf) } ?: "-").padStart(COLUMN))
            }
            appendLine()
        }
        val blocks = grouping.flatMap { it.blocks }
        append("Total (mean of pages)".padEnd(width))
        append("  ").append("${blocks.count { it.grouped }}/${blocks.size}".padStart(7))
        append("  ").append("${(blocks.map { it.textMatch }.average() * 100).toInt()}%".padStart(4))
        sources.forEach { append("  ").append(number(it.total).padStart(COLUMN)) }
        appendLine()
        sources.forEach { source ->
            val scored = source.blocks
            val unreferenced = source.pages.values.sumOf { it.unreferenced.size }
            val missing = source.pages.values.sumOf { it.missing }
            appendLine()
            append("${source.source.name}: ${source.pages.size} pages, mean ${number(source.total)}; ")
            append("${scored.size} blocks grouped and scored, mean ${number(scored.map { it.chrf }.average())}")
            if (missing > 0) append("; $missing blocks with no translation stored")
            if (unreferenced > 0) append("; $unreferenced expected blocks with no current reference")
            appendLine()
            appendLine("  Worst ${minOf(worst, scored.size)} blocks:")
            scored.sortedWith(compareBy({ it.chrf }, { it.page }, { it.index })).take(worst).forEach { block ->
                appendLine("  ${number(block.chrf).padStart(5)}  ${block.page} #${block.index + 1}")
                appendLine("         en:   ${block.english}")
                appendLine("         ours: ${block.ours ?: "(nothing shown)"}")
                appendLine("         ref:  ${block.reference}")
            }
        }
    }

    private fun number(value: Double) = if (value.isNaN()) "-" else String.format(Locale.ROOT, "%.1f", value)

    private val PAGE = Regex("""\[([^\]]+)].*""")
    private val ENGLISH = Regex("""#(\d+) en:(.*)""")
    private val UKRAINIAN = Regex("""\s+uk:(.*)""")
    private const val COLUMN = 8
    const val WORST = 15
}
