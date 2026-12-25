package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class ReadingOrderTest {

    private fun box(left: Int, top: Int, width: Int = 100, height: Int = 60) =
        TextBox(left, top, left + width, top + height)

    @Test
    fun `a manga page goes right to left, row by row`() {
        val boxes = listOf(box(0, 0), box(300, 10), box(0, 400), box(300, 380))
        ReadingOrder.of(boxes, rightToLeft = true) shouldBe listOf(1, 0, 3, 2)
        ReadingOrder.of(boxes, rightToLeft = false) shouldBe listOf(0, 1, 2, 3)
    }

    @Test
    fun `a tall panel is read before the ones beside it`() {
        // On the right one text beside the gap between two on the left
        val boxes = listOf(box(0, 0), box(0, 200), box(300, 50, height = 170))
        ReadingOrder.of(boxes, rightToLeft = true) shouldBe listOf(2, 0, 1)
    }

    @Test
    fun `boxes over each other go from the corner the page begins at`() {
        val boxes = listOf(box(0, 30), box(80, 0))
        ReadingOrder.of(boxes, rightToLeft = true) shouldBe listOf(1, 0)
        ReadingOrder.of(emptyList(), rightToLeft = true) shouldBe emptyList()
    }
}
