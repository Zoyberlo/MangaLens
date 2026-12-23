package mihon.feature.translate

import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Six letters 20 pixels tall from (150, 90) on a page of 400 by 200. */
class BoxGroundTest {

    private val line = TextBox(150, 90, 242, 110)
    private val letters = DrawnText.letters(150, 90, 6)

    /** The box's colour with the letters in [ink] on [ground]. */
    private fun colour(ink: Int, ground: (x: Int, y: Int) -> Int): Int? {
        val drawn = DrawnText.page(letters)
        val pixels = IntArray(400 * 200) { if (drawn.atIndex(it) == 0) ink else ground(it % 400, it / 400) }
        val page = Pixels(pixels, 400, 200)
        return BoxGround.of(listOf(line), emptyList(), lettering = 20, TextBox(0, 0, 400, 200), page::crop)
    }

    @Test
    fun `light letters on a dark ground get a box of its colour`() {
        colour(WHITE) { _, _ -> NIGHT } shouldBe NIGHT
        // The dark strip they stand on may be narrow, and the page beside it white
        colour(WHITE) { _, y -> if (y in 80..120) NIGHT else WHITE } shouldBe NIGHT
        // A ground not quite dark enough for white text is dimmed
        val dimmed = colour(WHITE) { x, _ -> if (x % 2 == 0) 0xFF646464.toInt() else 0xFF6E6E6E.toInt() }
        Luma.of(dimmed.shouldNotBeNull()) shouldBeLessThanOrEqualTo 90
    }

    @Test
    fun `dark letters keep the white box, on whatever they stand`() {
        colour(BLACK) { _, _ -> WHITE }.shouldBeNull()
        colour(BLACK) { _, _ -> 0xFF969696.toInt() }.shouldBeNull()
        // A white rim round each, on a dark ground
        val rims = letters.map { TextBox(it.left - 2, it.top - 2, it.right + 2, it.bottom + 2) }
        colour(BLACK) { x, y ->
            if (rims.any { x in it.left until it.right && y in it.top until it.bottom }) WHITE else NIGHT
        }.shouldBeNull()
    }

    private companion object {
        const val WHITE = -1
        const val BLACK = 0xFF shl 24
        const val NIGHT = (0xFF shl 24) or 0x14182C
    }
}
