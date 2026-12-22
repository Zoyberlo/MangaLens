package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import mihon.feature.translate.debug.FixtureJson
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.io.File

/**
 * Text sizes on the bubbles and boxes of 179 pages, with Google's translations
 * and the phone's font, a page 1080 px wide at density 2.75. The shapes and
 * texts are in `translation-pages/fit/`, outside git; skipped without them.
 */
class TextFitPagesTest {

    /** [poly] and [h], the height of the original's lines, in the pixels of a page [W] wide. */
    @Suppress("PropertyName")
    @Serializable
    private class Case(val page: String, val W: Int, val poly: List<Float>, val h: Float, val uk: String)

    private val folder = File(RegressionSet.pageFolder, "fit")
    private val font by lazy {
        Font.createFont(Font.TRUETYPE_FONT, File(folder, "Roboto-Regular.ttf"))
            .deriveFont(200f)
            // As Android's Paint measures a text
            .deriveFont(mapOf(TextAttribute.KERNING to TextAttribute.KERNING_ON))
    }
    private val context = FontRenderContext(null, true, true)
    private val fitter = TextFitter(DENSITY) { (font.getStringBounds(it, context).width / 200).toFloat() }

    private class Score(sizes: List<Double>, ratios: List<Double>, broken: Int) {
        val under7 = sizes.count { it < 7 } * 100.0 / sizes.size
        val under9 = sizes.count { it < 9 } * 100.0 / sizes.size
        val smaller = ratios.count { it < 1 } * 100.0 / sizes.size
        val broken = broken * 100.0 / sizes.size
        val median = sizes.sorted()[sizes.size / 2]
        override fun toString() =
            "median %.1f sp, under 7 sp %.1f%%, under 9 sp %.1f%%, smaller than the original %.1f%%, broken words %.1f%%"
                .format(median, under7, under9, smaller, broken)
    }

    private fun score(file: String, fit: (Case, FitArea, Float) -> FittedText?): Score {
        val cases = FixtureJson.decodeFromString(ListSerializer(Case.serializer()), File(folder, file).readText())
        val fitted = cases.map { case ->
            val scale = SCREEN / case.W
            val left = case.poly.filterIndexed { index, _ -> index % 2 == 0 }.min()
            val top = case.poly.filterIndexed { index, _ -> index % 2 == 1 }.min()
            val shape = FloatArray(case.poly.size) { (case.poly[it] - if (it % 2 == 0) left else top) * scale }
            fit(case, areaOf(shape), case.h * scale)
        }
        return Score(
            sizes = fitted.map { (it?.size ?: 0f) / DENSITY.toDouble() },
            ratios = fitted.zip(cases) { fit, case -> (fit?.size ?: 0f) / (case.h * SCREEN / case.W).toDouble() },
            broken = fitted.count { it != null && it.broken > 0 },
        )
    }

    private fun areaOf(polygon: FloatArray): FitArea {
        val width = polygon.filterIndexed { index, _ -> index % 2 == 0 }.max()
        val height = polygon.filterIndexed { index, _ -> index % 2 == 1 }.max()
        return PlannedBlock(BlockFrame(width / 2, height / 2, width, height, outline = polygon), true, emptyList()).area
    }

    @Test
    fun `text sizes in bubbles and boxes`() {
        assumeTrue(folder.exists(), "no cases in ${folder.path}")
        val started = System.nanoTime()
        val bubbles = score("text-size-cases.json") { case, area, size -> fitter.inBubble(case.uk, area, size) }
        val boxes = score("outside-bubbles-cases.json") { case, area, size -> fitter.inBox(case.uk, area, size) }
        println("Bubbles: $bubbles\nBoxes: $boxes\n${(System.nanoTime() - started) / 1_000_000} ms")
        withClue("bubbles, under 7 sp") { bubbles.under7 shouldBeLessThanOrEqual 3.6 }
        withClue("bubbles, under 9 sp") { bubbles.under9 shouldBeLessThanOrEqual 19.0 }
        withClue("bubbles, broken words") { bubbles.broken shouldBeLessThanOrEqual 10.0 }
    }

    private companion object {
        const val SCREEN = 1080f
        const val DENSITY = 2.75f
    }
}
