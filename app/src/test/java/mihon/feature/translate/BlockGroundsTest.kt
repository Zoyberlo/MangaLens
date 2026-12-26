package mihon.feature.translate

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BlockGroundsTest {

    private val upper = TextItem("DANGER-", TextBox(20, 20, 100, 40))
    private val lower = TextItem("OUS.", TextBox(40, 45, 80, 65))

    /** What [upper] and [lower] get, in a shape round the upper one; [bubbleOf]: which of them it holds. */
    private fun blocks(vararg bubbleOf: Int?): List<BlockGrounds.Block> {
        val shape = BubbleShape(listOf(0, 0, 120, 0, 120, 70, 0, 70), TextBox(0, 0, 120, 70))
        val ink = PageInk(listOf(shape), bubbleOf.toList(), emptySet())
        val lines = listOf(upper, lower)
        val layout = OcrLayout.layOut(lines, TranslationSourceLanguage.ENGLISH, TextBox(0, 0, 200, 200), ink)
        return BlockGrounds.of(lines, layout, ink, page = null)
    }

    @Test
    fun `a sentence that goes on past its bubble stands on the page`() {
        blocks(0, 0).single().bubble.shouldNotBeNull()
        val block = blocks(0, null).single()
        block.bubble.shouldBeNull()
        block.box shouldBe upper.box.union(lower.box)
    }

    @Test
    fun `in a see-through bubble only the letters are painted out, and what shows is no drawing`() {
        val letters = DrawnText.letters(150, 90, 6)
        // A dark panel shows through its right half, and nothing else is there
        val pixels = IntArray(400 * 200) { index ->
            val (x, y) = index % 400 to index / 400
            val isLetter = letters.any { x in it.left until it.right && y in it.top until it.bottom }
            val grey = if (isLetter) {
                0
            } else if (x < 260) {
                255
            } else {
                160
            }
            0xFF shl 24 or (grey * 0x010101)
        }
        val page = object : BlockGrounds.Page {
            private val whole = Pixels(pixels, 400, 200)
            override val luma = Luma.of(whole)
            override fun read(box: TextBox) = whole.crop(box)
        }
        val line = TextItem("LETTER", TextBox(150, 88, 242, 112))
        fun blockIn(isSeeThrough: Boolean): BlockGrounds.Block {
            val room = TextBox(60, 20, 340, 180)
            val shape = BubbleShape(listOf(60, 20, 340, 20, 340, 180, 60, 180), room, isSeeThrough = isSeeThrough)
            val ink = PageInk(listOf(shape), listOf(0), emptySet())
            val layout =
                OcrLayout.layOut(listOf(line), TranslationSourceLanguage.ENGLISH, TextBox(0, 0, 400, 200), ink)
            return BlockGrounds.of(listOf(line), layout, ink, page).single()
        }
        blockIn(isSeeThrough = false).bubble!!.drawings.shouldNotBeNull()
        val block = blockIn(isSeeThrough = true)
        block.bubble!!.drawings.shouldBeNull()
        block.patch.shouldNotBeNull()
    }
}
