package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TraceLine
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toFixtureJson
import mihon.feature.translate.debug.toTextBox
import mihon.feature.translate.debug.toTrace
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.io.File
import javax.imageio.ImageIO

/**
 * Reads page images on the JVM with the app's own reader and models. ML Kit's
 * boxes, corners and readings stay as captured: it has no JVM version. On
 * demand only (`-PtranslationReread` with the init script
 * `translation-live.init.gradle.kts`, which also brings the desktop ONNX
 * Runtime); how to run it: `.agent/processes/verify.md`.
 */
@EnabledIfSystemProperty(named = "translation.reread", matches = "true")
class RereadPagesTest {

    private val assets = File("src/main/assets")

    private val reader by lazy {
        val first = PaddleReader(
            File(assets, "paddle_rec_en.onnx").readBytes(),
            File(assets, "paddle_rec_en_dict.txt").readLines(),
        )
        val second = OpenOcrReader(File(assets, "openocr_rec.onnx").readBytes())
        LineReader(RegressionSet.costs, first::read, second::read)
    }

    private fun imageOf(file: File): Pixels {
        val image = ImageIO.read(file)
        return Pixels(
            image.getRGB(0, 0, image.width, image.height, null, 0, image.width),
            image.width,
            image.height,
        )
    }

    /**
     * Of these, the line that was found in [box]: itself, or, when it was half a
     * line or a scrap of one, the whole one, whose box lies over it the most.
     */
    private fun List<ReadLine>.holding(box: TextBox): ReadLine =
        firstOrNull { it.found?.box == box } ?: maxBy { now ->
            val width = minOf(now.box.right, box.right) - maxOf(now.box.left, box.left)
            val height = minOf(now.box.bottom, box.bottom) - maxOf(now.box.top, box.top)
            width.coerceAtLeast(0) * height.coerceAtLeast(0)
        }

    /** Rewrites the regression set's readings from its page images. */
    @Test
    fun `read the page images again and store the readings`() {
        val pages = RegressionSet.storedFixtures.mapNotNull { (name, trace) ->
            RegressionSet.pageImage(name)?.let { Triple(name, trace, it) }
        }
        assumeTrue(pages.isNotEmpty(), "no page images in ${RegressionSet.pageFolder.path}")
        val reread = pages.map { (name, trace, image) ->
            val found = trace.lines.filter { it.mlKit != null }
            val read = reader.read(
                imageOf(image),
                found.map { FoundLine(it.box.toTextBox(), it.corners, it.mlKit.orEmpty()) },
            )

            // A line ML Kit cut in two is one now: every number of a line moves
            fun numberNow(line: Int) = read.lines.indexOf(read.lines.holding(found[line].box.toTextBox()))
            fun List<Int>.renumbered() = filter { trace.lines[it].mlKit != null }
                .map { numberNow(found.indexOf(trace.lines[it])) }.distinct()
            name to trace.copy(
                // Nothing repairs what LineReader read
                repair = false,
                readingsVersion = LineScores.READINGS_VERSION,
                lines = read.lines.map(TraceLine::of),
                clusters = trace.clusters.map { it.copy(lines = it.lines.renumbered()) },
                expected = trace.expected.map { it.copy(lines = it.lines.renumbered()) },
            )
        }
        reread.forEach { (name, trace) ->
            FixtureJson.decodeFromString(TranslationTrace.serializer(), trace.toFixtureJson()) shouldBe trace
            File(RegressionSet.fixtureFolder, "$name.json").writeText(trace.toFixtureJson())
        }
        println(ReadingScore.report(reread, RegressionSet.words::contains))
        withClue("expected blocks read right") {
            ReadingScore.blocks(reread).count { it.isRight } shouldBeGreaterThanOrEqual MIN_BLOCKS_RIGHT
        }
    }

    /**
     * Pages of other titles with every line checked by hand, in
     * `translation-pages/new/` (outside git, other people's work): lines and
     * `truth`, and what the reader made of them when it was measured on a PC.
     */
    @Test
    fun `read the pages nothing was tuned on`() {
        val folder = File(RegressionSet.pageFolder, "new")
        val files = folder.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
        assumeTrue(files.isNotEmpty(), "no pages in ${folder.path}")
        var checked = 0
        var right = 0
        var lineCount = 0
        var alike = 0
        var twice = 0
        val report = buildString {
            for (file in files) {
                val name = file.nameWithoutExtension
                val page = FixtureJson.decodeFromString(CheckedPage.serializer(), file.readText())
                val image = listOf("png", "jpg", "jpeg").map { File(folder, "$name.$it") }.firstOrNull { it.exists() }
                    ?: RegressionSet.pageImage(name) ?: continue
                val found = page.lines.map { FoundLine(it.box.toTextBox(), it.quad, it.mlKit) }
                val result = reader.read(imageOf(image), found)
                twice += result.readTwice
                fun readingOf(line: CheckedLine) =
                    result.lines.holding(line.box.toTextBox()).text
                page.lines.forEachIndexed { index, line ->
                    val read = readingOf(line)
                    lineCount++
                    if (ReadWords.of(read) == ReadWords.of(line.chosen)) {
                        alike++
                    } else {
                        appendLine("$name $index: '$read', on the PC '${line.chosen}'; truth '${line.truth}'")
                    }
                    if (!line.truth.isNullOrEmpty()) {
                        checked++
                        if (ReadWords.of(read) == ReadWords.of(line.truth)) {
                            right++
                        } else {
                            appendLine("$name $index WRONG: '$read', should be '${line.truth}'")
                        }
                    }
                }
                page.lines.forEachIndexed { index, line ->
                    val read = readingOf(line)
                    val repaired = OcrText.repairLetterConfusions(
                        OcrText.repairDigitConfusions(read, RegressionSet.words::contains),
                        RegressionSet.words::contains,
                    )
                    if (repaired != read && line.truth != null) {
                        appendLine("$name $index the repair would make '$read' into '$repaired'; truth '${line.truth}'")
                    }
                }
                val added = result.lines.filter { it.found == null }.map { it.text }
                if (added.sorted() != page.newLines.map { it.text }.sorted()) {
                    appendLine("$name lines added: $added, on the PC ${page.newLines.map { it.text }}")
                }
            }
        }
        println(report)
        println("Checked lines right: $right of $checked; as on the PC: $alike of $lineCount; read twice $twice")
        withClue("checked lines read right") { right shouldBeGreaterThanOrEqual MIN_LINES_RIGHT }
    }

    @Serializable
    private class CheckedPage(val lines: List<CheckedLine>, val newLines: List<NewLine> = emptyList())

    @Serializable
    private class CheckedLine(
        val box: List<Int>,
        val quad: List<Float>? = null,
        val mlKit: String,
        val chosen: String,
        val truth: String? = null,
    )

    @Serializable
    private class NewLine(val text: String)

    private companion object {
        // Of 191 and of 1,373, 2026-12-22: a change to the reading may not fall below
        const val MIN_BLOCKS_RIGHT = 183
        const val MIN_LINES_RIGHT = 1364
    }
}
