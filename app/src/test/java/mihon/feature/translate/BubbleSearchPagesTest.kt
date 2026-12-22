package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import kotlinx.serialization.Serializable
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Bubbles and grouping on 179 pages of 62 titles nothing here was tuned on, in
 * `translation-pages/bubbles/` (outside git, other people's work; skipped
 * without them): lines, the shapes and blocks a tested Python version of the
 * rules gave, and which lines sit in a bubble the flood fill alone misses.
 * Writes `build/reports/translation-bubbles-new.txt`.
 */
class BubbleSearchPagesTest {

    @Serializable
    private class Page(
        val lines: List<Line>,
        val missedToday: List<Int>? = null,
        val secondShapes: List<Shape> = emptyList(),
        val blocks: List<Block>,
    )

    @Serializable
    private class Line(val box: List<Int>, val text: String)

    @Serializable
    private class Shape(val lines: List<Int>)

    @Serializable
    private class Block(val lines: List<Int>, val bubble: String? = null, val text: String)

    @Test
    fun `bubbles and blocks on the new pages`() {
        val folder = File(RegressionSet.pageFolder, "bubbles")
        val files = folder.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
        assumeTrue(files.isNotEmpty(), "no pages in ${folder.path}")
        var missed = 0
        var missedFound = 0
        var third = 0
        var thirdFound = 0
        var blocks = 0
        var alike = 0
        var time = 0L
        var slowest = 0L to ""
        val report = StringBuilder()
        for (file in files) {
            val name = file.nameWithoutExtension
            val page = FixtureJson.decodeFromString(Page.serializer(), file.readText())
            val image = listOf("png", "jpg", "jpeg", "webp").map { File(folder, "$name.$it") }.first { it.exists() }
                .let(ImageIO::read)
            val luma = Luma.of(
                Pixels(image.getRGB(0, 0, image.width, image.height, null, 0, image.width), image.width, image.height),
            )
            // As the reader hands them on: with the letters their boxes cut off
            val given = page.lines.map { it.box.toTextBox() }
            val widened = MissedInk(luma).find(given).widened
            val boxes = given.mapIndexed { index, box ->
                widened[index]?.takeIf {
                    maxOf(box.left - it.left, it.right - box.right) <= OcrLayout.CROP_SIDE_PADDING * box.height
                } ?: box
            }
            val notes = mutableListOf<String>()
            BubbleDetector.debug = { notes += it }
            val started = System.nanoTime()
            val ink = BubbleDetector.detect(luma, boxes)
            val ms = (System.nanoTime() - started) / 1_000_000
            BubbleDetector.debug = null
            time += ms
            if (ms > slowest.first) slowest = ms to name
            fun inShape(block: Block) = block.lines.count { ink.bubble(it) != null } * 2 > block.lines.size

            for (block in page.blocks) {
                if (page.missedToday != null && block.lines.any { it in page.missedToday }) {
                    missed++
                    if (inShape(
                            block,
                        )
                    ) {
                        missedFound++
                    } else {
                        report.appendLine("$name missed: ${block.lines} '${block.text}'")
                    }
                }
                if (page.missedToday == null) {
                    third++
                    if (inShape(block)) thirdFound++
                }
            }
            val mine = ink.bubbleOf.withIndex()
                .filter { (_, bubble) -> bubble != null && ink.bubbles[bubble].second }
                .groupBy({ it.value }, { it.index }).values.toSet()
            val python = page.secondShapes.map { it.lines.sorted() }.toSet()
            (python - mine).forEach { lines ->
                report.appendLine("$name only in Python: $lines ${lines.map { page.lines[it].text }}")
                notes.filter { note -> lines.any { "search $it:" in note } }.forEach(report::appendLine)
            }
            (mine - python).forEach {
                report.appendLine("$name only here: $it ${it.map { line -> page.lines[line].text }}")
            }

            val laidOut = OcrLayout.layOut(
                page.lines.mapIndexed { index, line -> TextItem(line.text, boxes[index]) },
                TranslationSourceLanguage.ENGLISH,
                TextBox(0, 0, image.width, image.height),
                ink,
            ).blocks.map { it.members.sorted() }.toSet()
            for (block in page.blocks) {
                blocks++
                if (block.lines.sorted() in laidOut) {
                    alike++
                } else {
                    report.appendLine(
                        "$name block ${block.lines} '${block.text}' here " +
                            "${laidOut.filter { mine -> mine.any { it in block.lines } }}",
                    )
                }
            }
        }
        val summary = """
            Blocks in a bubble the flood fill misses: $missedFound of $missed found
            Third sample: $thirdFound of $third blocks in a shape
            Blocks as in Python: $alike of $blocks
            Time: $time ms on ${files.size} pages, the slowest ${slowest.second} ${slowest.first} ms
        """.trimIndent()
        println(summary)
        File("build/reports/translation-bubbles-new.txt").writeText("$summary\n\n$report")
        withClue("blocks in a bubble the flood fill misses") { missedFound shouldBeGreaterThanOrEqual MIN_MISSED_FOUND }
        withClue("third sample, blocks in a shape") { thirdFound shouldBeGreaterThanOrEqual MIN_THIRD_FOUND }
    }

    private companion object {
        // Python misses 12 of these blocks too; accepted with four more
        const val MIN_MISSED_FOUND = 69
        const val MIN_THIRD_FOUND = 315
    }
}
