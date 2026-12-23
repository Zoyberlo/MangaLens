package mihon.feature.translate

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BubblePartsTest {

    private fun shape(vararg outline: Int) = BubbleShape(outline.toList(), TextBox(0, 0, 1, 1))

    @Test
    fun `a shape with one text stays whole`() {
        val whole = shape(0, 0, 100, 0, 100, 50, 0, 50)
        BubbleParts.split(whole, listOf(TextBox(20, 20, 80, 30))) shouldBe listOf(whole)
    }

    @Test
    fun `two texts side by side get a half each`() {
        val (left, right) = BubbleParts.split(
            shape(0, 0, 200, 0, 200, 60, 0, 60),
            listOf(TextBox(20, 20, 80, 40), TextBox(120, 20, 180, 40)),
        )
        left.shouldNotBeNull().box.let { listOf(it.left, it.top, it.bottom) } shouldBe listOf(0, 0, 60)
        right.shouldNotBeNull().box.let { listOf(it.right, it.top, it.bottom) } shouldBe listOf(200, 0, 60)
        // A little over the middle each: no slit between them
        (left.box.right in 101..103) shouldBe true
        (right.box.left in 97..99) shouldBe true
        left.inner.width shouldBe left.box.width + 1
    }

    @Test
    fun `a corner cut off from its text goes to nobody`() {
        // A U: the right arm's foot is nearer to the left text than the arm's own, but not joined to it there
        val parts = BubbleParts.split(
            shape(0, 0, 40, 0, 40, 100, 60, 100, 60, 0, 100, 0, 100, 120, 0, 120),
            listOf(TextBox(5, 10, 35, 30), TextBox(65, 10, 95, 30)),
        )
        parts.map { it.shouldNotBeNull().box.width <= 52 } shouldBe listOf(true, true)
    }
}

class BubbleGroundTest {

    private val shape = BubbleShape(listOf(0, 0, 100, 0, 100, 60, 0, 60), TextBox(0, 0, 100, 60))
    private val line = TextBox(20, 20, 80, 40)
    private val pink = 0xFFF0C0D0.toInt()

    private fun ground(colour: Int) = BubbleGround.of(shape, listOf(line)) { x, y ->
        if (x in 20 until 80 && y in 20 until 40) 0xFF000000.toInt() else colour
    }

    @Test
    fun `is the colour round the letters`() {
        ground(pink) shouldBe pink
        ground(0xFF101010.toInt()) shouldBe 0xFF101010.toInt()
    }

    @Test
    fun `white is nothing special`() {
        ground(0xFFFFFFFF.toInt()) shouldBe null
        ground(0xFFFDFDFC.toInt()) shouldBe null
    }
}
