package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.image.BufferedImage

/** Letters 22 pixels tall outside bubbles, on a page of 400 by 300. */
class SmoothGroundsTest {

    private val page = TextBox(0, 0, 400, 300)
    private val first = TextBox(120, 90, 280, 112)
    private val second = TextBox(120, 130, 280, 152)

    private val sky: Graphics2D.() -> Unit = {
        paint = GradientPaint(0f, 0f, Color(20, 30, 70), 0f, 300f, Color(60, 40, 110))
        fillRect(0, 0, 400, 300)
    }

    /** [lines] lettered in [ink] over [ground]. */
    private fun pageOf(lines: List<TextBox>, ink: Color, ground: Graphics2D.() -> Unit): Pixels {
        val image = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB)
        with(image.createGraphics()) {
            ground()
            color = ink
            for (line in lines) {
                for (left in line.left..line.right - 14 step 20) {
                    fillRect(left, line.top, 4, 22)
                    fillRect(left, line.top + 9, 12, 4)
                }
            }
        }
        return Pixels(image.getRGB(0, 0, 400, 300, null, 0, 400), 400, 300)
    }

    private fun grounds(
        vararg lines: TextBox,
        ink: Color = Color.WHITE,
        ground: Graphics2D.() -> Unit,
    ): List<GroundPatch?> = SmoothGrounds.of(
        lines.map { SmoothGrounds.Block(listOf(it), lines.toList() - it, lettering = 22, margin = 4) },
        page,
        pageOf(lines.toList(), ink, ground)::crop,
    )

    @Test
    fun `on a night sky only the letters go, and the text is light as they were`() {
        val patch = grounds(first, ground = sky).single().shouldNotBeNull()
        patch.isTextLight shouldBe true
        // What takes their place is as dark as the sky
        patch.pixels.filter { it != 0 && Luma.of(it) > 60 }.shouldBeEmpty()
    }

    @Test
    fun `on art with lines the box stays`() {
        grounds(first) {
            sky()
            color = Color.LIGHT_GRAY
            for (at in -200..400 step 14) drawLine(at, 0, at + 200, 300)
        }.single().shouldBeNull()
    }

    @Test
    fun `and where a panel's edge would go with the letters`() {
        grounds(first, ink = Color.BLACK) {
            color = Color(235, 235, 240)
            fillRect(0, 0, 400, 300)
            color = Color.BLACK
            fillRect(290, 60, 5, 90)
            fillRect(100, 118, 200, 5)
        }.single().shouldBeNull()
    }

    @Test
    fun `the text is of a colour that can be read, or the box stays`() {
        fun on(grey: Int, ink: Color) = grounds(first, ink = ink) {
            color = Color(grey, grey, grey)
            fillRect(0, 0, 400, 300)
        }.single()?.isTextLight
        on(200, Color.BLACK) shouldBe false
        on(140, Color.WHITE) shouldBe true
        // White letters with a rim could be read there, a plain white text could not
        on(200, Color.WHITE) shouldBe false
        on(90, Color.BLACK) shouldBe true
        // Dark at one end and light at the other
        grounds(first, ink = Color.WHITE) {
            paint = GradientPaint(120f, 0f, Color.BLACK, 280f, 0f, Color(240, 240, 240))
            fillRect(0, 0, 400, 300)
        }.single().shouldBeNull()
    }

    @Test
    fun `two texts on one ground go the same way`() {
        grounds(first, second, ground = sky) shouldNotContain null
        // Something drawn beside the second one: then neither goes
        val besideIt: Graphics2D.() -> Unit = {
            sky()
            color = Color.LIGHT_GRAY
            for (at in 100..300 step 9) fillRect(at, 153, 4, 40)
        }
        grounds(first, second, ground = besideIt) shouldBe listOf(null, null)
        grounds(first, ground = besideIt).single().shouldNotBeNull()
    }

    @Test
    fun `the text may go as far as the ground is smooth and lets it be read`() {
        val pixels = pageOf(listOf(first), Color.WHITE) {
            sky()
            color = Color.LIGHT_GRAY
            fillRect(300, 0, 2, 300)
            // As even as the sky, but too light for a light text
            fillRect(0, 140, 400, 160)
        }
        val block = SmoothGrounds.Block(listOf(first), emptyList(), lettering = 22, margin = 4)
        val patch = SmoothGrounds.of(listOf(block), page, pixels::crop).single().shouldNotBeNull()
        val area = TextBox(80, 50, 340, 180)
        val room = PixelMask(area, SmoothGrounds.roomOf(block, patch, area, pixels::crop))
        // Where the letters were, and past the box
        room.at(125, 100) shouldBe true
        room.at(100, 70) shouldBe true
        // Not on the line, nor on the light ground below
        room.at(300, 70) shouldBe false
        room.at(200, 170) shouldBe false
    }

    @Test
    fun `a line's own letters go, however large its neighbour is`() {
        val below = TextBox(120, 113, 280, 135)
        val (patch, other) = grounds(first, below, ground = sky)
        for ((line, own) in listOf(first to patch.shouldNotBeNull(), below to other.shouldNotBeNull())) {
            for (y in line.top until line.bottom) {
                val at = (y - own.box.top) * own.box.width + line.left + 1 - own.box.left
                (own.pixels[at] != 0) shouldBe true
            }
        }
    }
}
