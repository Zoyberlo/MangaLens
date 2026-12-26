package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import kotlinx.serialization.Serializable
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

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
        val pages = files.mapPages { look(it) }
        val missed = pages.sumOf { it.missed }
        val missedFound = pages.sumOf { it.missedFound }
        val third = pages.sumOf { it.third }
        val thirdFound = pages.sumOf { it.thirdFound }
        val slowest = pages.maxBy { it.ms }
        val report = StringBuilder()
        for (page in pages) {
            report.append(page.report)
            // What the search said of a shape it did not find: once more, with nobody else searching
            page.again?.let { again ->
                val notes = mutableListOf<String>()
                BubbleDetector.debug = { notes += it }
                try {
                    again()
                } finally {
                    BubbleDetector.debug = null
                }
                notes.filter { note -> page.lost.any { "search $it:" in note } }.forEach(report::appendLine)
            }
        }
        val summary = """
            Blocks in a bubble the flood fill misses: $missedFound of $missed found
            Third sample: $thirdFound of $third blocks in a shape
            Blocks as in Python: ${pages.sumOf { it.alike }} of ${pages.sumOf { it.blocks }}
            Time: ${pages.sumOf { it.ms }} ms on ${files.size} pages, the slowest ${slowest.name} ${slowest.ms} ms
        """.trimIndent()
        println(summary)
        File("build/reports/translation-bubbles-new.txt").writeText("$summary\n\n$report")
        withClue("blocks in a bubble the flood fill misses") { missedFound shouldBeGreaterThanOrEqual MIN_MISSED_FOUND }
        withClue("third sample, blocks in a shape") { thirdFound shouldBeGreaterThanOrEqual MIN_THIRD_FOUND }
    }

    /**
     * What one page gave; [lost]: lines of shapes only the Python version has, and then [again]: the search once more,
     * for it holds the page.
     */
    private class Look(val name: String) {
        var missed = 0
        var missedFound = 0
        var third = 0
        var thirdFound = 0
        var blocks = 0
        var alike = 0
        var ms = 0L
        val lost = mutableListOf<Int>()
        var again: (() -> Unit)? = null
        val report = StringBuilder()
    }

    private fun look(file: File): Look {
        val name = file.nameWithoutExtension
        val page = FixtureJson.decodeFromString(Page.serializer(), file.readText())
        val image = listOf("png", "jpg", "jpeg", "webp").map {
            File(file.parentFile, "$name.$it")
        }.first { it.exists() }
            .let(RegressionSet::read)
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
        val look = Look(name)
        val report = look.report
        val started = System.nanoTime()
        val ink = BubbleDetector.detect(luma, boxes)
        look.ms = (System.nanoTime() - started) / 1_000_000
        fun inShape(block: Block) = block.lines.count { ink.bubble(it) != null } * 2 > block.lines.size

        for (block in page.blocks) {
            if (page.missedToday != null && block.lines.any { it in page.missedToday }) {
                look.missed++
                if (inShape(
                        block,
                    )
                ) {
                    look.missedFound++
                } else {
                    report.appendLine("$name missed: ${block.lines} '${block.text}'")
                }
            }
            if (page.missedToday == null) {
                look.third++
                if (inShape(block)) look.thirdFound++
            }
        }
        val mine = ink.bubbleOf.withIndex()
            .filter { (_, bubble) -> bubble != null && ink.bubbles[bubble].second }
            .groupBy({ it.value }, { it.index }).values.toSet()
        val python = page.secondShapes.map { it.lines.sorted() }.toSet()
        (python - mine).forEach { lines ->
            report.appendLine("$name only in Python: $lines ${lines.map { page.lines[it].text }}")
            look.lost += lines
            look.again = { BubbleDetector.detect(luma, boxes) }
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
            look.blocks++
            if (block.lines.sorted() in laidOut) {
                look.alike++
            } else {
                report.appendLine(
                    "$name block ${block.lines} '${block.text}' here " +
                        "${laidOut.filter { mine -> mine.any { it in block.lines } }}",
                )
            }
        }
        return look
    }

    private companion object {
        // Python misses 12 of these blocks too; accepted with four more
        const val MIN_MISSED_FOUND = 69
        const val MIN_THIRD_FOUND = 315
    }
}
