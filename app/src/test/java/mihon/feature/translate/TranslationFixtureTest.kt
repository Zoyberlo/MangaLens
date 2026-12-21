package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TranslationTrace
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The regression set: real pages captured in the dev app (geometry and text,
 * no images), each with its blocks written down by hand. Scores the grouping
 * on every page and writes `build/reports/translation-fixtures.txt`, so a
 * change to `OcrLayout` shows its before and after.
 *
 * Only an expected block that fails without a defect id fails the build. How
 * to capture a page, and get its image back: the spec,
 * `.agent/specs/translation-regression-set.md`.
 */
class TranslationFixtureTest {

    private val folder = File("src/test/resources/translation-fixtures")

    private val fixtures by lazy {
        folder.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
            .map {
                it.nameWithoutExtension to FixtureJson.decodeFromString(TranslationTrace.serializer(), it.readText())
            }
    }

    private val words by lazy {
        File("src/main/assets/${EnglishLexicon.ASSET}").bufferedReader().useLines { WordFilter.build(it) }
    }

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
        val pages = fixtures.map { (name, trace) -> FixtureReplay.score(name, trace, words::contains) }
        val report = FixtureReplay.report(pages)
        println(report)
        File("build/reports").apply { mkdirs() }.resolve("translation-fixtures.txt").writeText(report)
        val unexpected = pages.flatMap { page -> page.unexpected.map { "${page.name} block ${it.index + 1}" } }
        withClue("expected blocks failing with no defect id; see build/reports/translation-fixtures.txt") {
            unexpected.shouldBeEmpty()
        }
    }
}
