package mihon.feature.translate

import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import kotlin.math.abs

/** Bubbles that art shows through: only the letters are painted out, in what is round them. */
class UnevenGroundTest {

    private val page = TextBox(0, 0, 400, 300)
    private val line = TextBox(120, 130, 280, 160)
    private val outline = listOf(40, 40, 360, 40, 360, 260, 40, 260)

    private fun drawn(letters: Boolean, ground: Graphics2D.() -> Unit): Pixels {
        val image = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB)
        with(image.createGraphics()) {
            color = Color.WHITE
            fillRect(0, 0, 400, 300)
            ground()
            color = Color.BLACK
            stroke = BasicStroke(4f)
            drawRect(38, 38, 324, 224)
            if (letters) {
                for (left in 124..264 step 20) {
                    fillRect(left, 134, 4, 22)
                    fillRect(left, 143, 12, 4)
                }
            }
        }
        return Pixels(image.getRGB(0, 0, 400, 300, null, 0, 400), 400, 300)
    }

    private fun isUneven(drawings: PixelMask? = null, ground: Graphics2D.() -> Unit) = UnevenGround.isUneven(
        BubbleShape(outline, line, drawings = drawings),
        listOf(line),
        lettering = 22,
        page,
        read = drawn(letters = true, ground)::crop,
    )

    private val gradient: Graphics2D.() -> Unit = {
        paint = GradientPaint(40f, 40f, Color(255, 240, 230), 360f, 260f, Color(120, 160, 220))
        fillRect(40, 40, 320, 220)
    }

    /** How far the patch is, at the most, from the ground without letters; every letter's pixel is in it. */
    private fun farthest(ground: Graphics2D.() -> Unit): Int {
        val lettered = drawn(letters = true, ground)
        val bare = drawn(letters = false, ground)
        val patch = UnevenGround.patchOf(outline, listOf(line), page, read = lettered::crop).shouldNotBeNull()
        var most = 0
        for (y in 0 until 300) {
            for (x in 0 until 400) {
                val own = with(patch.box) {
                    if (x in left until right &&
                        y in top until bottom
                    ) {
                        patch.pixels[(y - top) * width + x - left]
                    } else {
                        0
                    }
                }
                val was = lettered.pixels[y * 400 + x]
                val is0 = bare.pixels[y * 400 + x]
                if (own == 0) {
                    if (x in 60..340 && y in 60..240) was shouldBe is0
                } else {
                    for (shift in listOf(0, 8, 16)) {
                        most = maxOf(most, abs((own shr shift and 0xFF) - (is0 shr shift and 0xFF)))
                    }
                }
            }
        }
        return most
    }

    @Test
    fun `one colour is even, whatever it is, and so is one with a drawing that stays`() {
        isUneven { } shouldBe false
        isUneven {
            color = Color(90, 40, 60)
            fillRect(40, 40, 320, 220)
        } shouldBe false
        val head: Graphics2D.() -> Unit = {
            color = Color.GRAY
            fillRect(60, 190, 60, 60)
        }
        isUneven(ground = head) shouldBe true
        val drawing = PixelMask(TextBox(60, 190, 120, 250), BooleanArray(60 * 60) { true })
        isUneven(drawing, head) shouldBe false
    }

    @Test
    fun `a gradient is not, nor art that shows through`() {
        isUneven(ground = gradient) shouldBe true
        isUneven {
            color = Color(230, 230, 235)
            fillRect(40, 170, 320, 90)
        } shouldBe true
    }

    @Test
    fun `what is small for the bubble but not for its letters counts as well`() {
        fun isUnevenFor(size: Int) = isUneven {
            color = Color.GRAY
            fillRect(60, 190, size, size)
        }
        // A bubble of 320 by 220, letters 22 tall: a face, and a speck
        isUnevenFor(30) shouldBe true
        isUnevenFor(6) shouldBe false
    }

    @Test
    fun `a row nobody read goes with the text it stands under`() {
        fun rows(vararg ink: TextBox) = drawn(letters = true) {
            color = Color.BLACK
            ink.forEach { fillRect(it.left, it.top, it.width, it.height) }
        }.let { page -> UnevenGround.unreadRows(BubbleShape(outline, line), listOf(line), this.page, page::crop) }
        // "?!" under the line's middle
        rows(TextBox(185, 172, 197, 194), TextBox(203, 172, 209, 194)) shouldBe listOf(TextBox(185, 172, 209, 194))
        // Run together, with their dots
        rows(TextBox(180, 172, 212, 187), TextBox(184, 190, 188, 194), TextBox(200, 190, 204, 194)) shouldBe
            listOf(TextBox(180, 172, 212, 194))
        // One stroke of a drawing, a line of it, and what is further off are none
        rows(TextBox(185, 172, 197, 194)) shouldBe emptyList()
        rows(TextBox(120, 176, 280, 180)) shouldBe emptyList()
        // Nor are the dots of a screen
        rows(*Array(9) { TextBox(150 + 10 * it, 178, 154 + 10 * it, 182) }) shouldBe emptyList()
        rows(TextBox(185, 222, 197, 244), TextBox(203, 222, 209, 244)) shouldBe emptyList()
    }

    @Test
    fun `art is what shows in the bubble beside its letters, but for specks`() {
        val drawn = drawn(letters = true) {
            color = Color.DARK_GRAY
            fillRect(300, 80, 12, 30)
            fillRect(80, 200, 3, 3)
        }
        val art = UnevenGround.artIn(outline, listOf(line), page, drawn::crop).shouldNotBeNull()
        art.at(305, 95) shouldBe true
        art.at(81, 201) shouldBe false
        art.at(126, 145) shouldBe false
        UnevenGround.artIn(outline, listOf(line), page, drawn(letters = true) {}::crop).shouldBeNull()
    }

    @Test
    fun `a letter beside the line goes too`() {
        // As "A CONTRACT" is boxed from its C on
        val lettered = drawn(letters = true) {}
        val short = line.copy(left = 142)
        val patch = UnevenGround.patchOf(outline, listOf(short), page, read = lettered::crop).shouldNotBeNull()
        val at = (145 - patch.box.top) * patch.box.width + 126 - patch.box.left
        (patch.pixels[at] and 0xFF) shouldBe 255
    }

    @Test
    fun `the letters go, and the ground under them goes on`() {
        farthest(gradient) shouldBeLessThanOrEqual 8
        // An edge between two tones under the line: no letters' black anywhere
        farthest {
            color = Color(225, 225, 230)
            fillRect(200, 40, 160, 220)
        } shouldBeLessThanOrEqual 32
    }

    @Test
    fun `on a screen of dots the line goes in their mean`() {
        val lettered = drawn(letters = true) {
            color = Color.BLACK
            for (y in 40 until 260 step 4) for (x in 40 until 360 step 4) fillRect(x, y, 2, 2)
        }
        val patch = UnevenGround.patchOf(outline, listOf(line), page, read = lettered::crop).shouldNotBeNull()
        val middle = patch.pixels.filterIndexed { index, _ ->
            index % patch.box.width + patch.box.left in 180..220 && index / patch.box.width + patch.box.top in 140..150
        }
        middle.shouldNotBeEmpty()
        // A quarter of the pixels are black
        middle.forEach { abs((it and 0xFF) - 191) shouldBeLessThanOrEqual 50 }
    }

    @Test
    fun `letters outside the shape go too, but not its outline nor the art`() {
        val lettered = drawn(letters = true) {
            color = Color.BLACK
            fillRect(100, 60, 6, 200)
        }
        // The shape found ends in the middle of the line
        val half = listOf(200, 40, 360, 40, 360, 260, 200, 260)
        val patch = UnevenGround.outsideOf(half, listOf(line), emptyList(), page, lettered::crop).shouldNotBeNull()
        fun at(x: Int, y: Int) = with(patch.box) {
            if (x in left until right && y in top until bottom) patch.pixels[(y - top) * width + x - left] else 0
        }
        at(125, 140) and 0xFF shouldBe 0xFF
        // Inside the shape it is painted anyway
        at(285, 140) shouldBe 0
        at(103, 140) shouldBe 0
        UnevenGround.outsideOf(outline, listOf(line), emptyList(), page, lettered::crop).shouldBeNull()
    }

    @Test
    fun `no letters, no patch`() {
        UnevenGround.patchOf(outline, listOf(line), page, read = drawn(letters = false) { }::crop).shouldBeNull()
        UnevenGround.patchOf(outline, emptyList(), page, read = drawn(letters = true) { }::crop).shouldBeNull()
    }
}
