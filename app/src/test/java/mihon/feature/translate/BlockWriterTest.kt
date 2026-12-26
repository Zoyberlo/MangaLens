package mihon.feature.translate

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** Letters here are half their size wide, a dp is one cell, and the plan is as large as the page. */
@Execution(ExecutionMode.CONCURRENT)
class BlockWriterTest {

    private val writer = BlockWriter(unit = 1f, scale = 1f, TextFitter(unit = 1f) { it.length * 0.5f })

    private fun mask(box: TextBox, on: (x: Int, y: Int) -> Boolean) = PixelMask(
        box,
        BooleanArray(box.width * box.height) { on(box.left + it % box.width, box.top + it / box.width) },
    )

    private fun boxAt(left: Int, top: Int, right: Int, bottom: Int, turned: TurnedBox? = null) =
        OverlayPlan.of(listOf(BlockPlace(TextBox(left, top, right, bottom), 0, turned = turned)), 1f).blocks.single()

    private fun bubble(drawings: PixelMask?, art: PixelMask? = null) = OverlayPlan.of(
        listOf(
            BlockPlace(TextBox(40, 40, 160, 60), 0, listOf(0, 0, 200, 0, 200, 100, 0, 100), null, drawings, art = art),
        ),
        scale = 1f,
    ).blocks.single()

    /** The page's points at the corners of each written line. */
    private fun WrittenText.corners() = fitted.shouldNotBeNull().lines.flatMap { line ->
        listOf(line.top, line.top + fitted.lineHeight).flatMap { y ->
            listOf(line.centre - line.width / 2, line.centre + line.width / 2).map { frame.toPage(it, y) }
        }
    }

    /** Ground free where [free] says, 400 by 300. */
    private fun ground(free: (x: Int, y: Int) -> Boolean) =
        PlainGround(-1, mask(TextBox(0, 0, 1, 1)) { _, _ -> true }, mask(TextBox(0, 0, 400, 300), free))

    @Test
    fun `the text in a bubble keeps two dp off a drawing`() {
        val drawing = mask(TextBox(170, 0, 200, 100)) { _, _ -> true }
        val written = writer.write("ОДИН ДВА ТРИ", bubble(drawing), lettering = 14)
        written.overDrawings.shouldBeFalse()
        written.corners().forEach { (x, _) -> x shouldBeLessThan 168.5f }
        // With none it goes round the bubble's middle
        val alone = writer.write("ОДИН ДВА ТРИ", bubble(null), lettering = 14)
        alone.fitted.shouldNotBeNull().lines.first().centre shouldBe (100f plusOrMinus 1f)
    }

    @Test
    fun `art that shows is gone round where the text stays as large`() {
        val fist = mask(TextBox(0, 60, 200, 100)) { _, _ -> true }
        val alone = writer.write("ОДИН ДВА", bubble(null), lettering = 14)
        val written = writer.write("ОДИН ДВА", bubble(null, art = fist), lettering = 14)
        alone.corners().maxOf { (_, y) -> y } shouldBeGreaterThan 60f
        written.corners().forEach { (_, y) -> y shouldBeLessThan 58.5f }
        // Nor does it go far from where the original was
        val most = mask(TextBox(0, 20, 200, 100)) { _, _ -> true }
        writer.write("ТАК", bubble(null, art = most), lettering = 10).corners()
            .maxOf { (_, y) -> y } shouldBeGreaterThan 40f
        // Art everywhere costs too much: the text stays as it was
        val grid = mask(TextBox(0, 0, 200, 100)) { x, y -> x % 40 == 0 || y % 40 == 0 }
        val over = writer.write("ОДИН ДВА", bubble(null, art = grid), lettering = 14)
        over.fitted.shouldNotBeNull().size shouldBe alone.fitted.shouldNotBeNull().size
        over.overDrawings.shouldBeFalse()
    }

    @Test
    fun `a leaning text at the page's edge stays on the page`() {
        val turned = TurnedBox(350f, 100f, width = 120f, height = 20f, angle = 10f, ends = 10f, sides = 5f)
        fun written(page: TextBox?) = OverlayPlan.of(
            listOf(BlockPlace(TextBox(290, 80, 410, 120), 0, turned = turned)),
            scale = 1f,
            page = page,
        ).blocks.single().let { writer.write("ЖОРСТОКІ ЛЮДИ, ЩО Й КАЗАТИ!", it, lettering = 14) }
        written(page = null).corners().maxOf { (x, _) -> x } shouldBeGreaterThan 400f
        written(TextBox(0, 0, 400, 300)).corners().forEach { (x, _) -> x shouldBeLessThan 401f }
    }

    @Test
    fun `without room beside a drawing the text goes where the original's letters were, no further`() {
        // A grid seen through the bubble
        val grid = mask(TextBox(0, 0, 200, 100)) { x, y -> x % 40 == 0 || y % 40 == 0 }
        val written = writer.write("ОДИН ДВА ТРИ", bubble(grid), lettering = 14)
        written.overDrawings.shouldBeTrue()
        written.corners().forEach { (x, y) ->
            x shouldBeGreaterThan 39f
            x shouldBeLessThan 161f
            y shouldBeGreaterThan 39f
            y shouldBeLessThan 61f
        }
        // Without the grid it takes more of the bubble
        writer.write("ОДИН ДВА ТРИ", bubble(null), lettering = 14).fitted.shouldNotBeNull().size shouldBeGreaterThan
            written.fitted.shouldNotBeNull().size
    }

    @Test
    fun `on plain ground the text grows past its box, up to the original's size`() {
        val place = boxAt(150, 140, 250, 160)
        val boxed = writer.write("НАБАГАТО ДОВШЕ РЕЧЕННЯ", place, lettering = 20)
        val free = writer.write("НАБАГАТО ДОВШЕ РЕЧЕННЯ", place, lettering = 20, ground { _, _ -> true })
        free.onGround.shouldBeTrue()
        free.fitted.shouldNotBeNull().size shouldBeGreaterThan boxed.fitted.shouldNotBeNull().size
        writer.write("ТАК", place, lettering = 20, ground { _, _ -> true })
            .fitted.shouldNotBeNull().size shouldBe (28.4f plusOrMinus 0.1f)
        // Round the block's middle
        val (left, top, right, bottom) = free.border.let { floatArrayOf(it[0], it[1], it[4], it[5]) }
        (left + right) / 2 shouldBe (200f plusOrMinus 0.5f)
        (top + bottom) / 2 shouldBe (150f plusOrMinus 0.5f)
    }

    @Test
    fun `its lines stay under each other, moved aside only for a clear gain`() {
        val place = boxAt(150, 140, 250, 160)
        val text = "НАБАГАТО ДОВШЕ РЕЧЕННЯ ТУТ"
        // A wall close by on the left: mirrored it is one on the right too, and a step aside frees much
        val aside = writer.write(text, place, lettering = 20, ground { x, _ -> x > 158 })
        val centre = aside.border.let { (it[0] + it[2]) / 2 }
        centre shouldBeGreaterThan 210f
        aside.corners().forEach { (x, _) -> x shouldBeGreaterThan 160f }
        val centres = aside.fitted.shouldNotBeNull().lines.map { it.centre }
        centres.max() - centres.min() shouldBeLessThan 1f
        // Far off it is in nobody's way
        val far = writer.write(text, place, lettering = 20, ground { x, _ -> x > 112 })
        far.border.let { (it[0] + it[2]) / 2 } shouldBe (200f plusOrMinus 0.5f)
    }

    @Test
    fun `without a box either way it leaves its place only to be larger`() {
        val place = boxAt(100, 100, 200, 130)
        fun on(free: (x: Int, y: Int) -> Boolean) =
            writer.write("Повертайся швидше", place, lettering = 20, room = ground(free).free)
        on { _, _ -> true }.onGround shouldBe true
        // On plain ground that would do without its box
        on { x, y -> x in 104..196 && y in 103..127 }.onGround shouldBe false
    }

    @Test
    fun `keeps the box when the ground has no room for the text`() {
        val place = boxAt(150, 140, 250, 160)
        // Free only behind the middle of the letters
        val narrow = ground { x, y -> x in 185..215 && y in 140..160 }
        writer.write("НАБАГАТО ДОВШЕ", place, lettering = 20, narrow).onGround.shouldBeFalse()
        writer.write("НАБАГАТО ДОВШЕ", place, lettering = 20, ground { _, _ -> false }).onGround.shouldBeFalse()
    }

    @Test
    fun `tiny lettering in a bubble grows to ten sp`() {
        writer.write("ТАК", bubble(null), lettering = 3).fitted.shouldNotBeNull().size shouldBe (10f plusOrMinus 0.1f)
        writer.write("ТАК", bubble(null), lettering = 20).fitted.shouldNotBeNull().size shouldBe (36f plusOrMinus 0.1f)
    }

    @Test
    fun `a block is written however little room there is`() {
        // One low line
        writer.write("НАПИС", boxAt(150, 148, 250, 152), lettering = 6).fitted.shouldNotBeNull()
        // Of two boxes the smaller is on top, and leaves the other a rim of two pixels
        val written = OverlayPlan.of(
            listOf(BlockPlace(TextBox(100, 100, 160, 120), 0), BlockPlace(TextBox(98, 98, 162, 121), 0)),
            1f,
        ).blocks.map { writer.write("НАПИС", it, lettering = 14) }
        written.forEach { it.fitted.shouldNotBeNull() }
        written.map { it.isHidden } shouldBe listOf(false, true)
    }

    @Test
    fun `text on plain ground that meets another block goes back to its box`() {
        val places = listOf(boxAt(100, 100, 200, 110), boxAt(100, 116, 200, 126))
        val written = places.map {
            writer.write("НАБАГАТО ДОВШЕ РЕЧЕННЯ ТУТ", it, lettering = 10, ground { _, _ -> true })
        }
        written.forEach { it.onGround.shouldBeTrue() }
        writer.needingBoxes(written, places) shouldContainExactly setOf(0, 1)
        writer.needingBoxes(written.take(1), places.take(1)).shouldBeEmpty()
    }
}
