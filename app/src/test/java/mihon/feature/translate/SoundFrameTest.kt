package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Polygon
import java.awt.image.BufferedImage

class SoundFrameTest {

    /** The box of the letters, 120 by 40, on a page 600 by 400. */
    private val text = TextBox(240, 180, 360, 220)

    /** Whether they stand in a shape of their own on [art], what [draw] draws under them. */
    private fun isRound(
        art: Int = 150,
        read: TextBox = TextBox(0, 0, 600, 400),
        draw: Graphics2D.() -> Unit,
    ): Boolean {
        val image = BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB)
        with(image.createGraphics()) {
            color = Color(art, art, art)
            fillRect(0, 0, 600, 400)
            stroke = BasicStroke(4f)
            draw()
            // Four letters, two strokes each
            color = Color.BLACK
            for (left in 246..336 step 30) {
                fillRect(left, 186, 5, 28)
                fillRect(left, 197, 16, 5)
            }
        }
        val pixels = Pixels(image.getRGB(0, 0, 600, 400, null, 0, 600), 600, 400)
        val luma = Luma.fromRows(read.left, read.top, read.width, read.height) { y, row ->
            pixels.pixels.copyInto(row, 0, (read.top + y) * 600 + read.left, (read.top + y) * 600 + read.right)
        }
        return SoundFrame.isRound(text, luma)
    }

    private fun Graphics2D.bubble(ground: Color, left: Int, top: Int, width: Int, height: Int) {
        color = ground
        fillOval(left, top, width, height)
        color = Color.BLACK
        drawOval(left, top, width, height)
    }

    @Test
    fun `a small bubble hardly larger than its letters is one`() {
        isRound { bubble(Color.WHITE, 215, 160, 170, 80) } shouldBe true
        // On white paper too, where only its outline is between
        isRound(art = 255) { bubble(Color.WHITE, 215, 160, 170, 80) } shouldBe true
    }

    @Test
    fun `letters on the art or on open ground have none`() {
        isRound { } shouldBe false
        isRound(art = 255) { } shouldBe false
        // Through a gap in its outline it is one with the paper
        isRound(art = 255) {
            bubble(Color.WHITE, 215, 160, 170, 80)
            color = Color.WHITE
            fillRect(290, 230, 20, 20)
        } shouldBe false
        // Nobody knows where it ends when no more of the page was read
        isRound(art = 255, read = TextBox(220, 165, 380, 235)) { } shouldBe false
    }

    @Test
    fun `a rim round the letters is none, nor is a mesh of the fence behind them`() {
        isRound {
            color = Color.WHITE
            for (left in 246..336 step 30) fillRect(left - 3, 183, 22, 34)
        } shouldBe false
        isRound(art = 255) {
            color = Color.BLACK
            for (at in 0..600 step 25) {
                drawLine(at, 0, at, 400)
                drawLine(0, at + 5, 600, at + 5)
            }
        } shouldBe false
    }

    @Test
    fun `a shape round a sound is a bubble when it bulges and was found at once`() {
        fun shape(vararg outline: Int, second: Boolean = false) =
            BubbleShape(outline.toList(), TextBox(0, 0, 1, 1), second)
        fun isBubble(shape: BubbleShape) = SoundFrame.isBubble(shape, isSaid = false)
        isBubble(shape(0, 0, 200, 0, 200, 90, 0, 90)) shouldBe true
        val second = shape(0, 0, 200, 0, 200, 90, 0, 90, second = true)
        isBubble(second) shouldBe false
        SoundFrame.isBubble(second, isSaid = true) shouldBe true
        // A scream's points, and a panel's ground round a head
        isBubble(
            shape(0, 0, 50, 10, 100, 0, 150, 10, 200, 0, 190, 45, 200, 90, 150, 80, 100, 90, 50, 80, 0, 90, 10, 45),
        ) shouldBe true
        isBubble(shape(0, 0, 200, 0, 200, 90, 150, 90, 150, 30, 50, 30, 50, 90, 0, 90)) shouldBe false
    }

    @Test
    fun `nor is a panel, a grey patch, or what the art leaves white`() {
        isRound {
            color = Color.WHITE
            fillRect(150, 110, 300, 180)
        } shouldBe false
        isRound { bubble(Color(210, 210, 210), 215, 160, 170, 80) } shouldBe false
        isRound {
            color = Color.WHITE
            fillPolygon(
                Polygon(
                    intArrayOf(215, 385, 385, 373, 373, 227, 227, 215),
                    intArrayOf(172, 172, 288, 288, 228, 228, 288, 288),
                    8,
                ),
            )
        } shouldBe false
    }
}
