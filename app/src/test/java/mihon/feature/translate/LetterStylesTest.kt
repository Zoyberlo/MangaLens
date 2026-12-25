package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeBetween
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs

class LetterStylesTest {

    private fun font(name: String) =
        Font.createFont(Font.TRUETYPE_FONT, File("src/main/res/font/balsamiq_sans_$name.ttf"))

    /** [text] as a page has it: capitals [size] pixels tall, with the room a line is cut out with. */
    private fun line(text: String, name: String, size: Int = 18, isLight: Boolean = false): Pixels {
        val font = font(name).deriveFont(size / 0.715f)
        val room = (0.12f * size).toInt()
        val height = size + 2 * room
        val width =
            font.getStringBounds(text, java.awt.font.FontRenderContext(null, true, true)).width.toInt() + 2 * room
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        with(image.createGraphics()) {
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            color = if (isLight) Color.BLACK else Color.WHITE
            fillRect(0, 0, width, height)
            color = if (isLight) Color.WHITE else Color.BLACK
            this.font = font
            drawString(text, room, size + room)
        }
        return Pixels(image.getRGB(0, 0, width, height, null, 0, width), width, height)
    }

    private fun look(name: String, size: Int = 18, isLight: Boolean = false) =
        LetterStyles.lookOf(listOf("LOOK WHAT YOU", "HAVE DONE").map { line(it, name, size, isLight) })!!

    @Test
    fun `bold strokes are thicker and slanted letters lean, at any size and on either ground`() {
        for (size in listOf(12, 18, 30, 60)) {
            for (isLight in listOf(false, true)) {
                withClue("$size pixels, light on dark: $isLight") {
                    val regular = look("regular", size, isLight)
                    val bold = look("bold", size, isLight)
                    val italic = look("italic", size, isLight)
                    // This font's bold is a light one, less than what counts as shouting on a page
                    (bold.weight / regular.weight).shouldBeBetween(1.15f, 1.6f, 0f)
                    (italic.weight / regular.weight).shouldBeBetween(0.85f, 1.15f, 0f)
                    abs(regular.slant).shouldBeBetween(0f, 4f, 0f)
                    abs(bold.slant).shouldBeBetween(0f, 4f, 0f)
                    italic.slant.shouldBeBetween(8f, 20f, 0f)
                }
            }
        }
    }

    @Test
    fun `nothing is measured where there are no letters to speak of`() {
        LetterStyles.lookOf(listOf(line("HA", "regular"))).shouldBeNull()
        LetterStyles.lookOf(listOf(Pixels(IntArray(200 * 30) { -1 }, 200, 30))).shouldBeNull()
        LetterStyles.lookOf(emptyList<Pixels>()).shouldBeNull()
    }

    /** The style of one block on a page of its own: [lines] of [text] in the font [name], the whole leaning by [lean]. */
    private fun styleOf(name: String, text: List<String>, lean: Double = 0.0, read: List<String> = text): LetterStyle {
        val size = 24
        val font = font(name).deriveFont(size / 0.715f)
        val image = BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB)
        val turn = AffineTransform.getRotateInstance(Math.toRadians(lean), 300.0, 200.0)
        val lines = with(image.createGraphics()) {
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            color = Color.WHITE
            fillRect(0, 0, 600, 400)
            color = Color.BLACK
            this.font = font
            transform(turn)
            text.mapIndexed { index, line ->
                val top = 120 + index * 40
                val right = 100 + font.getStringBounds(line, fontRenderContext).width.toInt()
                drawString(line, 100, top + size)
                val corners = floatArrayOf(
                    100f,
                    top.toFloat(),
                    right.toFloat(),
                    top.toFloat(),
                    right.toFloat(),
                    (top + size).toFloat(),
                    100f,
                    (top + size).toFloat(),
                )
                turn.transform(corners, 0, corners, 0, 4)
                TextItem(read[index], TextRegion.boxAround(corners.toList()), corners.toList())
            }
        }
        val pixels = Pixels(image.getRGB(0, 0, 600, 400, null, 0, 600), 600, 400)
        val page = object : BlockGrounds.Page {
            override val luma = Luma.of(pixels)
            override fun read(box: TextBox) = pixels.crop(box)
        }
        val box = TextBox(0, 0, 600, 400)
        val cluster = Cluster(lines.indices.toList(), read.joinToString(" "), box)
        val layout = SelectionLayout(deduped = lines.indices.toList(), blocks = listOf(cluster), skipped = listOf(null))
        val ground = BlockGrounds.Block(0, box, size, bubble = null, turned = null, plain = null)
        return LetterStyles.of(lines, layout, listOf(ground), page).single()
    }

    @Test
    fun `a line that leans is no thought, its letters stand straight on it`() {
        val text = listOf("AND LET US WRITE", "IN YOURS TOO")
        styleOf("regular", text) shouldBe LetterStyle.REGULAR
        styleOf("italic", text).isItalic shouldBe true
        for (lean in listOf(-30.0, -12.0, 12.0, 30.0)) {
            withClue("leaning by $lean") {
                styleOf("regular", text, lean).isItalic shouldBe false
                styleOf("italic", text, lean).isItalic shouldBe true
            }
        }
    }

    @Test
    fun `letters of other scripts are not measured`() {
        val text = listOf("AND LET US WRITE", "IN YOURS TOO")
        styleOf("italic", text, read = listOf("そして書かせてください", "あなたにも")) shouldBe LetterStyle.REGULAR
    }

    private fun block(weight: Float, slant: Float = 0f, letters: Int = 20, isInBubble: Boolean = true) =
        LetterStyles.Block(LetterLook(weight, slant), letters, isInBubble)

    private val speech = List(4) { block(0.15f) }

    private fun styleOf(block: LetterStyles.Block, page: List<LetterStyles.Block> = speech) =
        LetterStyles.of(page + block).last()

    @Test
    fun `shouting is bold, a thought is italic, and both may be`() {
        styleOf(block(0.15f)) shouldBe LetterStyle.REGULAR
        styleOf(block(0.21f)) shouldBe LetterStyle.BOLD
        styleOf(block(0.15f, slant = 12f)) shouldBe LetterStyle.ITALIC
        styleOf(block(0.21f, slant = 16f)) shouldBe LetterStyle.BOLD_ITALIC
        // Not quite
        styleOf(block(0.2f, slant = 8f)) shouldBe LetterStyle.REGULAR
        // Outside bubbles against the same
        styleOf(block(0.21f, isInBubble = false)) shouldBe LetterStyle.BOLD
        LetterStyles.of(listOf(LetterStyles.Block(null, 20, true))) shouldBe listOf(LetterStyle.REGULAR)
    }

    @Test
    fun `a word without upright strokes shows no slant, but its weight`() {
        // "WOW", "YES", "MOM,": the letters lean of themselves
        val look = LetterLook(0.21f, slant = 16f)
        styleOf(LetterStyles.Block(look, letters = 3, isInBubble = true, stems = 1)) shouldBe LetterStyle.BOLD
        styleOf(LetterStyles.Block(look, letters = 3, isInBubble = true, stems = 2)) shouldBe LetterStyle.BOLD_ITALIC
    }

    @Test
    fun `a page lettered in heavy or slanted capitals all through is plain speech`() {
        val slanted = List(4) { block(0.24f, slant = 12f) }
        LetterStyles.of(slanted).distinct() shouldBe listOf(LetterStyle.REGULAR)
        // What leans still more there is a thought all the same
        styleOf(block(0.24f, slant = 20f), slanted) shouldBe LetterStyle.ITALIC
        styleOf(block(0.33f, slant = 12f), slanted) shouldBe LetterStyle.BOLD
    }

    @Test
    fun `short cries, texts outside bubbles and a few blocks don't say what is usual`() {
        val cries = List(5) { block(0.24f, letters = 4) }
        LetterStyles.of(cries).distinct() shouldBe listOf(LetterStyle.BOLD)
        val outside = List(5) { block(0.24f, isInBubble = false) }
        LetterStyles.of(outside).distinct() shouldBe listOf(LetterStyle.BOLD)
        LetterStyles.of(List(3) { block(0.24f) }).distinct() shouldBe listOf(LetterStyle.BOLD)
        LetterStyles.of(List(4) { block(0.24f) }).distinct() shouldBe listOf(LetterStyle.REGULAR)
    }
}
