package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import mihon.feature.translate.debug.TranslationTrace
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The regression set: real pages captured in the dev app (geometry and text,
 * no images), each with its blocks written down by hand. Scores the grouping
 * on every page and writes `build/reports/translation-fixtures.txt`, so a
 * change to `OcrLayout` shows its before and after. With the references
 * present (outside git), the report also scores the translations (chrF++).
 *
 * Only an expected block that fails without a defect id fails the build. How
 * to capture a page, and get its image back: the spec,
 * `.agent/specs/translation-regression-set.md`.
 */
class TranslationFixtureTest {

    private val fixtures get() = RegressionSet.fixtures

    @Test
    fun `every fixture loads and names real lines`() {
        fixtures.forEach { (name, trace) ->
            withClue(name) {
                trace.version shouldBe TranslationTrace.VERSION
                TranslationSourceLanguage.valueOf(trace.language)
                val lines = trace.lines.indices
                trace.expected.flatMap { it.lines }.filterNot { it in lines }.shouldBeEmpty()
                val named = trace.expected.flatMap { it.lines }
                withClue("a line in two expected blocks") { named.size shouldBe named.toSet().size }
            }
        }
    }

    @Test
    fun `the expected blocks are grouped`() {
        val pages = fixtures.map { (name, trace) -> FixtureReplay.score(name, trace, RegressionSet.words::contains) }
        val report = FixtureReplay.report(pages) + "\n" + translationReport(pages)
        println(report)
        File("build/reports").apply { mkdirs() }.resolve("translation-fixtures.txt").writeText(report)
        val unexpected = pages.flatMap { page -> page.unexpected.map { "${page.name} block ${it.index + 1}" } }
        withClue("expected blocks failing with no defect id; see build/reports/translation-fixtures.txt") {
            unexpected.shouldBeEmpty()
        }
    }

    /** The translation score, for the captured translations and each stored provider; informational. */
    private fun translationReport(grouping: List<FixtureReplay.PageScore>): String {
        if (!RegressionSet.references.exists()) {
            return "Translation: not scored, no references (${RegressionSet.references.path}, outside git)\n"
        }
        val references = TranslationScore.parseReferences(RegressionSet.references.readText())
        val store = StoredTranslations.load(RegressionSet.storedTranslations)
        val sources = listOf(TranslationScore.captured) +
            store.providers().map { TranslationScore.stored(it, store, RegressionSet.words::contains) }
        val scores = sources.map { source ->
            TranslationScore.SourceScore(
                source,
                fixtures.filter { (name, _) -> name in references }.associate { (name, trace) ->
                    name to TranslationScore.score(name, trace, references.getValue(name), source)
                },
            )
        }
        return TranslationScore.report(grouping, scores)
    }
}
