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
}
