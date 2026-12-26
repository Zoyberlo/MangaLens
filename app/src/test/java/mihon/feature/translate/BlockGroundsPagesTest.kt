package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * [PlainGrounds] and [Drawings] on the blocks of the 179 pages in
 * `translation-pages/bubbles/` their rules were measured on (outside git;
 * skipped without them), with Google's translations and the phone's font, a page
 * 1080 px wide at density 2.75. The Python version took the box off 59 blocks and
 * kept something in 67 shapes, 18 of them only slivers of the outline that lie
 * past the painted shape here. Writes pictures, original and result side by side,
 * to `build/reports/grounds/`.
 */
class BlockGroundsPagesTest {

    @Serializable
    private class Page(val lines: List<Line>)

    @Serializable
    private class Line(val box: List<Int>)

    /** [poly] and [h], the height of the original's lines, in the pixels of a page [W] wide. */
    @Suppress("PropertyName")
    @Serializable
    private class Case(
        val page: String,
        val W: Int,
        val poly: List<Float>,
        val h: Float,
        val uk: String,
        val box: List<Float>,
    )

    private val folder = File(RegressionSet.pageFolder, "bubbles")
    private val fit = File(RegressionSet.pageFolder, "fit")
    private val out = File("build/reports/grounds")
    private val font by lazy {
        Font.createFont(Font.TRUETYPE_FONT, File(fit, "Roboto-Regular.ttf"))
            .deriveFont(200f)
            // As Android's Paint measures a text
            .deriveFont(mapOf(TextAttribute.KERNING to TextAttribute.KERNING_ON))
    }
    private val context = FontRenderContext(null, true, true)
    private val fitter = TextFitter(DENSITY) { (font.getStringBounds(it, context).width / 200).toFloat() }

    private fun cases(file: String) =
        FixtureJson.decodeFromString(ListSerializer(Case.serializer()), File(fit, file).readText())

    private fun image(page: String): BufferedImage =
        listOf("png", "jpg", "jpeg", "webp").map {
            File(folder, "$page.$it")
        }.first { it.exists() }.let(RegressionSet::read)

    private fun pixelsOf(image: BufferedImage) =
        Pixels(image.getRGB(0, 0, image.width, image.height, null, 0, image.width), image.width, image.height)

    private fun linesOf(page: String) =
        FixtureJson.decodeFromString(Page.serializer(), File(folder, "$page.json").readText())
            .lines.map { it.box.toTextBox() }

    private fun List<Float>.toBox() = TextBox(this[0].toInt(), this[1].toInt(), this[2].toInt(), this[3].toInt())

    private fun placeOf(case: Case, scale: Float, drawings: PixelMask? = null, inBubble: Boolean): PlannedBlock =
        OverlayPlan.of(
            listOf(BlockPlace(case.box.toBox(), 0, case.poly.map { it.toInt() }.takeIf { inBubble }, null, drawings)),
            scale,
        ).blocks.single()

    @Test
    fun `text outside bubbles on a plain ground`() {
        assumeTrue(fit.exists() && folder.exists(), "no pages in ${folder.path}")
        val shapes = cases("text-size-cases.json").groupBy { it.page }
        class Found {
            val boxed = mutableListOf<Double>()
            val freed = mutableListOf<Double>()
            val sheet = Sheet("plain")
            var plain = 0
        }
        val pages = cases("outside-bubbles-cases.json").groupBy { it.page }.toList().mapPages { (name, blocks) ->
            val found = Found()
            val image = image(name)
            val page = pixelsOf(image)
            val lines = linesOf(name)
            val scale = SCREEN / image.width
            val grounds = PlainGrounds.of(
                blocks = blocks.map { case ->
                    val box = case.box.toBox()
                    val own = lines.indices.filter { index ->
                        val line = lines[index]
                        (line.left + line.right) / 2 in box.left - 2..box.right + 2 &&
                            (line.top + line.bottom) / 2 in box.top - 2..box.bottom + 2
                    }
                    PlainGrounds.Block(box, own, case.h.toInt())
                },
                lines = lines,
                shapes = shapes[name].orEmpty().map { case -> case.poly.map { it.toInt() } }.distinct(),
                region = TextBox(0, 0, image.width, image.height),
                read = page::crop,
            )
            for ((case, ground) in blocks.zip(grounds)) {
                if (ground == null) continue
                found.plain++
                val place = placeOf(case, scale, inBubble = false)
                val writer = BlockWriter(DENSITY, scale, fitter)
                val box = writer.write(case.uk, place, case.h.toInt())
                val free = writer.write(case.uk, place, case.h.toInt(), ground)
                if (!free.onGround) continue
                found.boxed += (box.fitted?.size ?: 0f) / DENSITY.toDouble()
                found.freed += (free.fitted?.size ?: 0f) / DENSITY.toDouble()
                found.sheet.add(image, case.box.toBox(), case.h.toInt(), scale) { x, y ->
                    ground.colour.takeIf { ground.letters.at(x, y) }
                }.write(free, scale, if (ground.isDark) Color.WHITE else Color.BLACK)
            }
            found
        }
        val plain = pages.sumOf { it.plain }
        val boxed = pages.flatMap { it.boxed }
        val freed = pages.flatMap { it.freed }
        Sheet("plain").apply { pages.forEach { take(it.sheet) } }.save()
        fun List<Double>.said() = "median %.1f sp, under 7 sp %.0f%%, under 9 sp %.0f%%".format(
            sorted()[size / 2],
            count { it < 7 } * 100.0 / size,
            count { it < 9 } * 100.0 / size,
        )
        println(
            "$plain on plain ground, ${freed.size} written without a box\nboxed: ${boxed.said()}\nfree: ${freed.said()}",
        )
        withClue("blocks that lose the box") { freed.size shouldBeInRange 57..63 }
    }

    @Test
    fun `drawings in bubbles`() {
        assumeTrue(fit.exists() && folder.exists(), "no pages in ${folder.path}")
        class Found {
            var shapes = 0
            var drawn = 0
            val shares = mutableListOf<Pair<Double, String>>()
            val sheet = Sheet("drawings")
        }
        val pages = cases("whole-shapes-cases.json").groupBy { it.page }.toList().mapPages { (name, onPage) ->
            val found = Found()
            val image = image(name)
            val luma = Luma.of(pixelsOf(image))
            val lines = linesOf(name)
            val scale = SCREEN / image.width
            for ((poly, held) in onPage.groupBy { it.poly }) {
                found.shapes++
                val outline = poly.map { it.toInt() }
                val lettering = held.map { it.h.toInt() }.sorted()[held.size / 2]
                val drawings = Drawings.of(luma, outline, lines, held.map { it.box.toBox() }, lettering) ?: continue
                found.drawn++
                val inside = BubbleShape(outline, TextBox(0, 0, 0, 0)).box
                val mask =
                    PixelMask(inside, Masks.ofPolygon(outline, inside.left, inside.top, inside.width, inside.height))
                val cell = found.sheet.add(image, inside, 4, scale) { x, y ->
                    0xFFE1EBFF.toInt().takeIf { mask.at(x, y) && !drawings.at(x, y) }
                }
                val case = held.singleOrNull() ?: continue
                val writer = BlockWriter(DENSITY, scale, fitter)
                val alone = writer.write(case.uk, placeOf(case, scale, inBubble = true), lettering)
                val beside = writer.write(case.uk, placeOf(case, scale, drawings, inBubble = true), lettering)
                val share = (beside.fitted?.size ?: 0f) / (alone.fitted?.size ?: 1f).toDouble()
                found.shares +=
                    share to
                    "$name ${"%.2f".format(
                        share,
                    )} ${"%.1f".format(
                        (beside.fitted?.size ?: 0f) / DENSITY,
                    )}sp${if (beside.overDrawings) " across" else ""}"
                cell.write(beside, scale, Color.BLACK)
            }
            found
        }
        val shapes = pages.sumOf { it.shapes }
        val drawn = pages.sumOf { it.drawn }
        val shares = pages.flatMap { it.shares }
        Sheet("drawings").apply { pages.forEach { take(it.sheet) } }.save()
        println("$drawn of $shapes shapes hold a drawing; of ${shares.size} with one block:")
        println(
            "text at 95% and up ${shares.count {
                it.first >= 0.95
            }}, across ${shares.count { "across" in it.second }}",
        )
        println(shares.sortedBy { it.first }.joinToString { it.second })
        withClue("shapes with a drawing") { drawn shouldBeInRange 45..55 }
        // Smaller only for the drawing's sake: over one the text stays where the original's letters were, and is no
        // smaller than they, for alone it is up to 1.8 times as large
        withClue("the smallest text") { shares.minOf { it.first } shouldBeGreaterThanOrEqual 0.56 }
        // Against a text with a word broken, which grows further where nothing is in its way
        withClue("texts under 0.85") { shares.count { it.first < 0.85 } shouldBeLessThanOrEqual 5 }
    }

    /** Pictures of single blocks, as they were and as they are drawn. */
    private inner class Sheet(private val name: String) {
        private val cells = mutableListOf<BufferedImage>()

        inner class Cell(private val picture: BufferedImage, private val left: Float, private val top: Float) {
            /** Writes [text] into the picture, on a page [scale] times larger than the plan. */
            fun write(text: WrittenText, scale: Float, colour: Color) {
                val g = picture.createGraphics()
                g.setRenderingHint(
                    java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
                )
                g.translate(picture.width / 2.0 - left * scale, -top.toDouble() * scale)
                g.transform(
                    AffineTransform.getRotateInstance(
                        Math.toRadians(text.frame.angle.toDouble()),
                        text.frame.centreX.toDouble(),
                        text.frame.centreY.toDouble(),
                    ),
                )
                g.translate(
                    text.frame.centreX - text.frame.width / 2.0,
                    text.frame.centreY - text.frame.height / 2.0,
                )
                g.color = colour
                val fitted = text.fitted ?: return
                g.font = font.deriveFont(fitted.size)
                for (line in fitted.lines) {
                    g.drawString(line.text, line.centre - line.width / 2, line.top + fitted.lineHeight * 0.8f)
                }
                g.dispose()
            }
        }

        /** [painted]: the colour a pixel of the page is painted, null for as it was. */
        fun add(image: BufferedImage, box: TextBox, size: Int, scale: Float, painted: (Int, Int) -> Int?): Cell {
            val area = TextBox(
                maxOf(0, box.left - 3 * size),
                maxOf(0, box.top - 2 * size),
                minOf(image.width, box.right + 3 * size),
                minOf(image.height, box.bottom + 2 * size),
            )
            val before = image.getSubimage(area.left, area.top, area.width, area.height)
            val after = BufferedImage(area.width, area.height, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until area.height) {
                for (x in 0 until area.width) {
                    after.setRGB(x, y, painted(area.left + x, area.top + y) ?: before.getRGB(x, y))
                }
            }
            val wide = (area.width * scale).toInt()
            val tall = (area.height * scale).toInt()
            val cell = BufferedImage(2 * wide, tall, BufferedImage.TYPE_INT_RGB)
            val g = cell.createGraphics()
            g.drawImage(before, 0, 0, wide, tall, null)
            g.drawImage(after, wide, 0, wide, tall, null)
            g.dispose()
            cells += cell
            return Cell(cell, area.left.toFloat(), area.top.toFloat())
        }

        fun take(other: Sheet) {
            cells += other.cells
        }

        fun save() {
            out.mkdirs()
            out.listFiles { file -> file.name.startsWith(name) }?.forEach { it.delete() }
            val rows = mutableListOf<MutableList<BufferedImage>>()
            for (cell in cells.sortedBy { it.height }) {
                val row = rows.lastOrNull()?.takeIf { row -> row.sumOf { it.width + GAP } + cell.width <= SHEET_PX }
                if (row == null) rows += mutableListOf(cell) else row += cell
            }
            rows.fold(mutableListOf(mutableListOf<MutableList<BufferedImage>>())) { sheets, row ->
                if (sheets.last().sumOf { held -> held.maxOf { it.height } + GAP } >
                    SHEET_PX
                ) {
                    sheets += mutableListOf<MutableList<BufferedImage>>()
                }
                sheets.also { it.last() += row }
            }.forEachIndexed { index, sheet ->
                val picture = BufferedImage(
                    sheet.maxOf { row -> row.sumOf { it.width + GAP } },
                    sheet.sumOf { row -> row.maxOf { it.height } + GAP },
                    BufferedImage.TYPE_INT_RGB,
                )
                val g = picture.createGraphics()
                g.color = Color(200, 215, 240)
                g.fillRect(0, 0, picture.width, picture.height)
                var y = 0
                for (row in sheet) {
                    var x = 0
                    for (cell in row) {
                        g.drawImage(cell, x, y, null)
                        x += cell.width + GAP
                    }
                    y += row.maxOf { it.height } + GAP
                }
                g.dispose()
                ImageIO.write(picture, "png", File(out, "$name-$index.png"))
            }
        }
    }

    private companion object {
        const val SCREEN = 1080f
        const val DENSITY = 2.75f
        const val SHEET_PX = 2400
        const val GAP = 8
    }
}
