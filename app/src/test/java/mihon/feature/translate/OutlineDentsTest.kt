package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** A bubble from (20, 20) to (220, 120), its line of letters 20 px tall at the left side. */
class OutlineDentsTest {

    private val line = TextBox(22, 60, 120, 80)

    /** The way round the letter from (20, 73) to (20, 67), clockwise with the bubble's. */
    private val letter = listOf(22, 81, 38, 81, 38, 59, 22, 59)

    /** The bubble's outline with [dent] in its left side, between [from] and [to]. */
    private fun outline(dent: List<Int>, from: Int = 73, to: Int = 67, below: List<Int> = emptyList()) =
        listOf(20, 20, 220, 20, 220, 120, 20, 120) + below + listOf(20, from) + dent + listOf(20, to)

    private fun page(ink: List<TextBox>) = Luma(
        0,
        0,
        240,
        140,
        ByteArray(240 * 140) { index ->
            val isInk = ink.any { index % 240 in it.left until it.right && index / 240 in it.top until it.bottom }
            (if (isInk) 0 else 255).toByte()
        },
    )

    /** An "F" that touches the side at its foot. */
    private val letterInk = listOf(TextBox(24, 61, 29, 79), TextBox(24, 61, 36, 65), TextBox(24, 68, 34, 72))

    /** Whether the bubble holds the middle of the letter once its dents are closed. */
    private fun isClosed(outline: List<Int>, ink: List<TextBox> = letterInk, line: TextBox = this.line): Boolean {
        val closed = OutlineDents.closed(outline, listOf(line), page(ink))
        val inside = Masks.ofPolygon(closed, 0, 0, 240, 140)
        // Nothing else of it may change
        inside[100 * 240 + 100] shouldBe true
        inside[100 * 240 + 10] shouldBe false
        if (!inside[70 * 240 + 32]) closed shouldBe outline
        return inside[70 * 240 + 32]
    }

    @Test
    fun `a letter that touches the outline is in the bubble`() {
        isClosed(outline(letter)) shouldBe true
        // The corners stay as they were found
        OutlineDents.closed(outline(letter), listOf(line), page(letterInk)) shouldBe
            listOf(20, 67, 20, 20, 220, 20, 220, 120, 20, 120, 20, 73)
    }

    @Test
    fun `the same at the other end of the line, and whichever way round the outline goes`() {
        val mirrored = outline(letter).chunked(2).flatMap { (x, y) -> listOf(240 - x, y) }
        val ink = letterInk.map { TextBox(240 - it.right, it.top, 240 - it.left, it.bottom) }
        val closed = OutlineDents.closed(mirrored, listOf(TextBox(120, 60, 218, 80)), page(ink))
        Masks.ofPolygon(closed, 0, 0, 240, 140)[70 * 240 + 208] shouldBe true
    }

    @Test
    fun `a whole row that stands on the outline is in the bubble`() {
        // Seven letters on the bubble's lower side, with gaps between them that the outline goes down into
        val row = TextBox(60, 100, 180, 120)
        val ink = (0 until 7).map { TextBox(60 + 18 * it, 102, 72 + 18 * it, 120) }
        val round = ink.reversed().flatMap {
            listOf(it.right + 1, 118, it.right + 1, 101, it.left - 1, 101, it.left - 1, 118)
        }
        val found = listOf(20, 20, 220, 20, 220, 120, 183, 120) + round + listOf(57, 120, 20, 120)
        fun holds(outline: List<Int>) = Masks.ofPolygon(outline, 0, 0, 240, 140)[110 * 240 + 120]
        holds(found) shouldBe false
        holds(OutlineDents.closed(found, listOf(row), page(ink))) shouldBe true
        // The same bay without letters in it is the bubble's own
        OutlineDents.closed(found, listOf(row), page(emptyList())) shouldBe found
    }

    @Test
    fun `letters grown together are closed as one`() {
        isClosed(outline(listOf(62, 80, 62, 60), from = 80, to = 60), ink = listOf(TextBox(24, 61, 60, 79))) shouldBe
            true
    }

    @Test
    fun `a turn of the outline itself stays`() {
        // With nothing drawn in it, taller than the line, and longer than a few letters
        isClosed(outline(letter), ink = emptyList()) shouldBe false
        isClosed(
            outline(listOf(22, 88, 38, 88, 38, 59, 22, 59), from = 86),
            ink = listOf(TextBox(22, 60, 37, 87)),
        ) shouldBe
            false
        isClosed(outline(listOf(110, 80, 110, 60), from = 80, to = 60), ink = listOf(TextBox(24, 61, 108, 79))) shouldBe
            false
    }

    @Test
    fun `a wide piece of the outline let into the text stays`() {
        // From above, over the end of a line right under it
        val top = TextBox(22, 22, 120, 42)
        fun isClosed(width: Int): Boolean {
            val left = 118 - width
            val outline = listOf(20, 20, left, 20, left, 41, 118, 41, 118, 20, 220, 20, 220, 120, 20, 120)
            return OutlineDents.closed(outline, listOf(top), page(listOf(TextBox(left + 1, 20, 117, 40)))) != outline
        }
        isClosed(width = 18) shouldBe true
        isClosed(width = 30) shouldBe false
    }

    @Test
    fun `beside spikes and between a line's ends no letter is looked for`() {
        val spikes = listOf(40, 100, 20, 95, 40, 88, 20, 83)
        isClosed(outline(letter, below = spikes)) shouldBe false
        isClosed(outline(letter), line = TextBox(2, 60, 120, 80)) shouldBe false
    }

    @Test
    fun `a bubble without its line's letters in the outline stays the same list`() {
        val plain = listOf(20, 20, 220, 20, 220, 120, 20, 120)
        OutlineDents.closed(plain, listOf(line), page(letterInk)) shouldBe plain
    }
}
