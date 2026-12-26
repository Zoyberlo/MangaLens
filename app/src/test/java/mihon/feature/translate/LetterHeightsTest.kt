package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Letters 20 pixels tall from (150, 90) on a page of 400 by 200. */
class LetterHeightsTest {

    private val letters = DrawnText.letters(150, 90, 6)

    private fun pageOf(ink: List<TextBox>, ground: Int = 255, level: Int = 0) = object : BlockGrounds.Page {
        override val luma = DrawnText.page(ink, ground, level)
        private val pixels =
            Pixels(IntArray(400 * 200) { luma.atIndex(it).let { grey -> 0xFF shl 24 or (grey * 0x010101) } }, 400, 200)

        override fun read(box: TextBox) = pixels.crop(box)
    }

    private fun heightOf(line: TextBox, ink: List<TextBox> = letters, ground: Int = 255, level: Int = 0) =
        LetterHeights.of(TextItem("LETTER", line), pageOf(ink, ground, level))

    @Test
    fun `the letters are as tall as they are, wherever the box ends`() {
        for (top in 84..93) {
            for (bottom in 107..118) {
                withClue("$top to $bottom") { heightOf(TextBox(150, top, 242, bottom)) shouldBe 20f }
            }
        }
    }

    @Test
    fun `light on dark as well, and between two other rows`() {
        val line = TextBox(150, 88, 242, 112)
        heightOf(line, ground = 30, level = 240) shouldBe 20f
        heightOf(line, letters + DrawnText.letters(150, 64, 6) + DrawnText.letters(150, 116, 6)) shouldBe 20f
    }

    @Test
    fun `marks and small letters don't count`() {
        val dots = List(3) { TextBox(250 + it * 6, 106, 254 + it * 6, 110) }
        heightOf(TextBox(150, 88, 268, 112), letters + dots) shouldBe 20f
        // "Then you": two tall ones of six
        val small = letters.mapIndexed { index, it -> if (index % 3 == 0) it else it.copy(top = 97) }
        heightOf(TextBox(150, 88, 242, 112), small) shouldBe 20f
    }

    @Test
    fun `nothing is told where there are no letters`() {
        heightOf(TextBox(150, 88, 242, 112), ink = emptyList()).shouldBeNull()
        heightOf(TextBox(150, 88, 242, 112), ink = listOf(TextBox(100, 0, 104, 200))).shouldBeNull()
        // Run together, between quotation marks that stand in a row
        val marks = listOf(130, 136, 246, 252).map { TextBox(it, 90, it + 4, 98) }
        heightOf(TextBox(128, 88, 258, 112), marks + TextBox(150, 90, 242, 110)).shouldBeNull()
        // Lettered on its side
        heightOf(TextBox(150, 20, 170, 180)).shouldBeNull()
    }

    @Test
    fun `a box round capitals is a little taller, round small letters with tails much`() {
        fun boxOf(text: String) =
            LetterHeights.boxOf(TextItem(text, TextBox(150, 88, 242, 112)), pageOf(letters))!!
        boxOf("LETTER") shouldBe (21.8f plusOrMinus 0.1f)
        boxOf("Letter") shouldBe (24f plusOrMinus 0.1f)
        boxOf("Pretty") shouldBe (28.2f plusOrMinus 0.1f)
    }
}
