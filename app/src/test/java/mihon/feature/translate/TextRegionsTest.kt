package mihon.feature.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** On maps drawn here; `RegionPagesTest` holds the model with this to the Python on real pages. */
@Execution(ExecutionMode.CONCURRENT)
class TextRegionsTest {

    private val width = 100
    private val height = 60

    /** A map with [probability] wherever [isText] says so. */
    private fun map(probability: Float, isText: (x: Int, y: Int) -> Boolean) =
        FloatArray(width * height) { if (isText(it % width, it / width)) probability else 0.05f }

    private fun decode(map: FloatArray, scale: Float = 1f) = TextRegions.decode(map, width, height, scale, scale)

    @Test
    fun `a line's core grows to the line, on a picture larger than the map`() {
        val region = decode(map(0.9f) { x, y -> x in 20..59 && y in 10..17 }, scale = 2f).single()
        region.score shouldBe (0.9f plusOrMinus 0.001f)
        // 39 by 7 grows by 1.4 * 39 * 7 / (2 * 46) = 4.15 on every side
        region.box shouldBe TextBox(32, 12, 126, 42)
        region.textBox shouldBe TextBox(36, 16, 122, 38)
        // Clockwise from where the text starts
        region.corners.map { it.toInt() } shouldBe listOf(31, 11, 126, 11, 126, 42, 31, 42)
    }

    @Test
    fun `a leaning line keeps its lean`() {
        val lean = Math.toRadians(20.0)
        val region = decode(
            map(0.9f) { x, y ->
                val along = (x - 50) * cos(lean) + (y - 30) * sin(lean)
                val across = (y - 30) * cos(lean) - (x - 50) * sin(lean)
                abs(along) <= 25 && abs(across) <= 4
            },
        ).single()
        val (left, top, right, bottom) = region.corners
        Math.toDegrees(atan2(bottom - top, right - left).toDouble()).toFloat() shouldBe (20f plusOrMinus 2f)
    }

    @Test
    fun `what is faint or tiny is no line, and two apart are two`() {
        decode(map(0.4f) { x, y -> x in 20..59 && y in 10..17 }).shouldBeEmpty()
        decode(map(0.9f) { x, y -> x in 20..21 && y in 10..17 }).shouldBeEmpty()
        decode(map(0.9f) { x, y -> x in 20..59 && (y in 10..17 || y in 30..37) }) shouldHaveSize 2
        decode(map(0.9f) { _, _ -> false }).shouldBeEmpty()
    }

    @Test
    fun `of two on one place the larger is kept`() {
        fun region(left: Float, right: Float) =
            TextRegion(listOf(left, 10f, right, 10f, right, 30f, left, 30f), score = 0.9f)
        val whole = region(0f, 100f)
        val inside = region(70f, 110f)
        val beside = region(90f, 150f)
        TextRegions.withoutDoubles(listOf(inside, beside, whole)) shouldBe listOf(whole, beside)
    }

    @Test
    fun `a box is cut to the page`() {
        TextBox(-5, 10, 120, 70).within(100, 60) shouldBe TextBox(0, 10, 100, 60)
        TextBox(-20, 10, -5, 30).within(100, 60) shouldBe null
    }
}
