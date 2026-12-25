package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Six letters 20 pixels tall and 12 wide from (150, 90) on a page of 400 by 200. */
class CutLettersTest {

    private val letters = DrawnText.letters(150, 90, 6)

    private fun takeIn(line: TextBox, ink: List<TextBox> = letters, colour: Int = WHITE, ground: Int = PINK): TextBox {
        val drawn = DrawnText.page(ink)
        val pixels = IntArray(400 * 200) { if (drawn.atIndex(it) == 0) colour else ground }
        return CutLetters.takeIn(listOf(line), 20, TextBox(0, 0, 400, 200), Pixels(pixels, 400, 200)::crop)
    }

    @Test
    fun `a box takes in the whole of the letters its ends cut`() {
        takeIn(TextBox(157, 90, 238, 110)) shouldBe TextBox(150, 90, 242, 110)
        takeIn(TextBox(157, 90, 238, 110), colour = BLACK, ground = WHITE) shouldBe TextBox(150, 90, 242, 110)
        takeIn(TextBox(150, 90, 242, 110)) shouldBe TextBox(150, 90, 242, 110)
    }

    @Test
    fun `and a letter right beside its end`() {
        // The first letter ends where the box begins
        takeIn(TextBox(163, 90, 242, 110)) shouldBe TextBox(150, 90, 242, 110)
    }

    @Test
    fun `however little of it the end cuts`() {
        val wide = listOf(TextBox(130, 90, 152, 110)) + letters.drop(1)
        for (left in 146..153) {
            withClue(left) { takeIn(TextBox(left, 90, 242, 110), wide) shouldBe TextBox(130, 90, 242, 110) }
        }
    }

    @Test
    fun `not a letter further off, nor a drawing it cuts`() {
        takeIn(TextBox(180, 90, 242, 110), letters.drop(2) + letters.first()) shouldBe
            TextBox(182, 90, 242, 110).copy(left = 180)
        val drawing = TextBox(100, 60, 152, 150)
        takeIn(TextBox(148, 90, 242, 110), letters + drawing) shouldBe TextBox(148, 90, 242, 110)
    }

    private companion object {
        const val WHITE = -1
        const val BLACK = 0xFF shl 24
        const val PINK = (0xFF shl 24) or 0xFF3C82
    }
}
