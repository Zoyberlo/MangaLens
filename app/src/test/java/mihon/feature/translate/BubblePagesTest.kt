package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toFixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Polygon
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * [BubbleDetector] on the regression set's page images, which only exist
 * locally (`RegressionSet.pageFolder`, gitignored): skipped without them, so
 * CI never runs it. Writes `build/reports/translation-bubbles.txt` (each
 * expected block: in one detected bubble, or why not, against the hand-written
 * `bubble` marker) and a picture per page under `build/reports/bubbles/`
 * (lines green in a bubble, red outside; bubbles blue with their inner
 * rectangle magenta; expected blocks numbered in orange).
 *
 * With `-PtranslationRefresh` (the init script `translation-live.init.gradle.kts`)
 * it also rewrites each fixture's bubble data from its image: run it after a
 * change to the detector, so the replay in CI groups by what the detector now
 * finds. Spec: `.agent/specs/speech-bubbles.md`.
 */
class BubblePagesTest {

    private val pages by lazy {
        RegressionSet.storedFixtures.mapPages { (name, trace) ->
            RegressionSet.pageImage(name)?.let { Triple(name, trace, RegressionSet.read(it)) }
        }.filterNotNull()
    }

    @Test
    fun `detect the bubbles on the local page images`() {
        assumeTrue(pages.isNotEmpty(), "no page images in ${RegressionSet.pageFolder.path}")
        val out = File("build/reports/bubbles").apply { mkdirs() }
        var foundWhole = 0
        var falseBubbles = 0
        val pictures = mutableListOf<() -> Unit>()
        val report = buildString {
            var expectedTotal = 0
            var inBubble = 0
            var labelled = 0
            var trueBubble = 0
            var found = 0
            val misses = mutableListOf<String>()
            val wrong = mutableListOf<String>()
            var totalMs = 0L
            pages.forEach { (name, trace, image) ->
                val luma = RegressionSet.lumaOf(trace, image)
                val boxes = trace.lines.map { it.area.toTextBox() }
                val notes = mutableListOf<String>()
                BubbleDetector.debug = { notes += it }
                val started = System.nanoTime()
                val analysis = BubbleDetector.analyze(luma, boxes)
                BubbleDetector.debug = null
                val ms = (System.nanoTime() - started) / 1_000_000
                totalMs += ms
                val ink = analysis.ink
                appendLine(
                    "$name: ${ink.bubbles.size} bubbles, ${ink.bubbleOf.count {
                        it != null
                    }}/${boxes.size} lines in one, " +
                        "${ink.inkBetween.size} ink pairs, $ms ms (${luma.width}x${luma.height})",
                )
                notes.forEach(::appendLine)
                ink.bubbles.forEachIndexed { index, bubble ->
                    val held = boxes.indices.filter { ink.bubble(it) == index }
                    val text = held.map(boxes::get).reduce(TextBox::union)
                    val box = bubble.box
                    val dx =
                        ((text.left + text.right) / 2.0 - (box.left + box.right) / 2.0) / box.width.coerceAtLeast(1)
                    val dy =
                        ((text.top + text.bottom) / 2.0 - (box.top + box.bottom) / 2.0) / box.height.coerceAtLeast(1)
                    appendLine(
                        "    b$index $held: centre off %.2f, %.2f; text %dx%d in inner %dx%d; %d points".format(
                            dx,
                            dy,
                            text.width,
                            text.height,
                            bubble.inner.width,
                            bubble.inner.height,
                            bubble.outline.size / 2,
                        ),
                    )
                }
                // Lines ML Kit missed are not among the expected ones
                val laidOut = OcrLayout.cluster(
                    trace.lines.map { TextItem(it.text, it.area.toTextBox(), it.corners) },
                    TranslationSourceLanguage.valueOf(trace.language),
                    ink,
                ).map { block -> block.members.filter { trace.lines[it].mlKit != null }.toSet() }
                trace.expected.forEachIndexed { index, expected ->
                    expectedTotal++
                    val bubbles = expected.lines.map { ink.bubble(it) }.toSet()
                    // In one shape, and told apart from the others in it
                    val whole = bubbles.singleOrNull() != null && expected.lines.toSet() in laidOut
                    if (whole) inBubble++
                    val why = expected.lines.joinToString(" ") { line ->
                        val fill = analysis.fills[line]
                        "$line:" + when {
                            ink.bubble(line) != null -> "b${ink.bubble(line)}"
                            fill == null -> "dark(%.2f)".format(analysis.lightShare[line] ?: -1.0)
                            else -> "leak(${fill.area / fill.textArea.coerceAtLeast(
                                1,
                            )}x text${if (fill.edge) ", edge" else ""})"
                        }
                    }
                    val label = when (expected.bubble) {
                        true -> "bubble"
                        false -> "free"
                        null -> "?"
                    }
                    val example = "$name #${index + 1} [$why] ${expected.text.take(40)}"
                    if (expected.bubble != null) labelled++
                    if (expected.bubble == true) {
                        trueBubble++
                        if (whole) found++ else misses += example
                    } else if (expected.bubble == false && bubbles.any { it != null }) {
                        wrong += example
                    }
                    appendLine(
                        "    #${index + 1} $label ${if (whole) "in a bubble" else "NOT"}  [$why]  ${expected.text.take(
                            50,
                        )}",
                    )
                }
                pictures += { render(image, trace, boxes, ink, File(out, "$name.png")) }
            }
            appendLine()
            appendLine("Expected blocks in one shape and grouped right: $inBubble of $expectedTotal")
            appendLine(
                "Labelled $labelled of $expectedTotal. In a bubble by hand: $trueBubble; " +
                    "found whole: $found; missed: ${misses.size}",
            )
            appendLine("Outside bubbles by hand but put in one: ${wrong.size}")
            appendLine("Detection time, all pages: $totalMs ms")
            appendLine()
            appendLine("Missed (in a bubble by hand, not found whole):")
            misses.forEach { appendLine("    $it") }
            appendLine("Put in a bubble though outside one:")
            wrong.forEach { appendLine("    $it") }
            foundWhole = found
            falseBubbles = wrong.size
        }
        pictures.mapPages { it() }
        println(report)
        File("build/reports/translation-bubbles.txt").writeText(report)
        // A ratchet: a detector change may not lose a real bubble or add a false one
        withClue("bubble blocks found whole; see build/reports/translation-bubbles.txt") {
            foundWhole shouldBeGreaterThanOrEqual MIN_FOUND_WHOLE
        }
        withClue("blocks outside bubbles put in one; see build/reports/translation-bubbles.txt") {
            falseBubbles shouldBe MAX_FALSE_BUBBLES
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "translation.refresh", matches = "true")
    fun `refresh the fixtures' bubble data from the page images`() {
        assumeTrue(pages.isNotEmpty(), "no page images in ${RegressionSet.pageFolder.path}")
        pages.forEach { (name, trace, image) ->
            val file = File(RegressionSet.fixtureFolder, "$name.json")
            val refreshed = trace.withInk(RegressionSet.inkFromImage(trace, image))
            FixtureJson.decodeFromString(TranslationTrace.serializer(), refreshed.toFixtureJson()) shouldBe refreshed
            file.writeText(refreshed.toFixtureJson())
        }
    }

    private companion object {
        /** Hand-marked bubble blocks the detector must find whole (of 112), 2026-12-22. */
        const val MIN_FOUND_WHOLE = 111

        /**
         * Blocks marked as outside bubbles that it puts in a shape: caption
         * boxes, plates and a message window the second search finds, as it should.
         */
        const val MAX_FALSE_BUBBLES = 9
    }

    private fun render(image: BufferedImage, trace: TranslationTrace, boxes: List<TextBox>, ink: PageInk, file: File) {
        val region = BubbleDetector.paddedRegion(trace.selection.toTextBox(), image.width, image.height)
        val crop = BufferedImage(region.width, region.height, BufferedImage.TYPE_INT_RGB)
        val g = crop.createGraphics()
        g.drawImage(image.getSubimage(region.left, region.top, region.width, region.height), 0, 0, null)
        g.translate(-region.left, -region.top)
        g.stroke = BasicStroke(2f)
        ink.bubbles.forEachIndexed { index, bubble ->
            val polygon = Polygon()
            bubble.outline.chunked(2).forEach { (x, y) -> polygon.addPoint(x, y) }
            g.color = Color(0, 90, 255)
            g.drawPolygon(polygon)
            g.color = Color(220, 0, 220)
            g.drawRect(bubble.inner.left, bubble.inner.top, bubble.inner.width, bubble.inner.height)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
            g.drawString("b$index", bubble.inner.left + 2, bubble.inner.bottom - 2)
        }
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
        boxes.forEachIndexed { index, box ->
            g.color = if (ink.bubble(index) != null) Color(0, 170, 0) else Color(230, 0, 0)
            g.drawRect(box.left, box.top, box.width, box.height)
            g.drawString("$index", box.left - 14, box.top + 10)
        }
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 16)
        g.color = Color(255, 120, 0)
        trace.expected.forEachIndexed { index, expected ->
            val box = expected.lines.map { boxes[it] }.reduce(TextBox::union)
            g.drawString("#${index + 1}", box.right + 3, box.top + 14)
        }
        g.dispose()
        ImageIO.write(crop, "png", file)
    }
}
