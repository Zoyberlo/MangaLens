package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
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

    private fun measuring(file: File): TextFitter {
        val font = Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(200f)
            .deriveFont(mapOf(TextAttribute.KERNING to TextAttribute.KERNING_ON))
        return TextFitter(DENSITY) { (font.getStringBounds(it, context).width / 200).toFloat() }
    }

    private fun ratiosOf(
        file: String,
        comic: TextFitter,
        fit: TextFitter.(String, FitArea, Float) -> FittedText?,
    ): List<Double> = fitted(file) { case, area, size -> comic.fit(case.uk, area, size) }
        .zip(fitted(file) { case, area, size -> fitter.fit(case.uk, area, size) })
        .mapNotNull { (now, then) -> then?.let { ((now?.size ?: 0f) / then.size).toDouble() } }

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

    private fun casesOf(file: String) =
        FixtureJson.decodeFromString(ListSerializer(Case.serializer()), File(folder, file).readText())

    private fun fitted(file: String, fit: (Case, FitArea, Float) -> FittedText?): List<FittedText?> =
        casesOf(file).map { case ->
            val scale = SCREEN / case.W
            val left = case.poly.filterIndexed { index, _ -> index % 2 == 0 }.min()
            val top = case.poly.filterIndexed { index, _ -> index % 2 == 1 }.min()
            val shape = FloatArray(case.poly.size) { (case.poly[it] - if (it % 2 == 0) left else top) * scale }
            fit(case, areaOf(shape), case.h * scale)
        }

    private fun score(file: String, fit: (Case, FitArea, Float) -> FittedText?): Score {
        val cases = casesOf(file)
        val fitted = fitted(file, fit)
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
        withClue("bubbles, under 7 sp") { bubbles.under7 shouldBeLessThanOrEqual 3.5 }
        withClue("bubbles, under 9 sp") { bubbles.under9 shouldBeLessThanOrEqual 16.6 }
        withClue("bubbles, broken words") { bubbles.broken shouldBeLessThanOrEqual 9.5 }
    }

    /** The sizes in one of the comic font's files against the phone's font, for each bubble and box. */
    private fun ratiosOf(file: String): List<Double> {
        val comic = measuring(File("src/main/res/font/balsamiq_sans_$file.ttf"))
        return ratiosOf("text-size-cases.json", comic, TextFitter::inBubble) +
            ratiosOf("outside-bubbles-cases.json", comic, TextFitter::inBox)
    }

    /**
     * Ten of the eleven that are a tenth smaller or more have a word whole that had to be
     * broken in the phone's font: at 10 sp a text is easy to read, and nothing is broken for more.
     */
    @Test
    fun `texts in the comic font are as large as in the phone's`() {
        assumeTrue(folder.exists(), "no cases in ${folder.path}")
        val fonts = listOf("regular", "italic", "bold", "bold_italic")
        for ((file, ratios) in fonts.zip(fonts.mapPages { ratiosOf(it).sorted() })) {
            val smaller = ratios.count { it < 0.96 }
            val muchSmaller = ratios.count { it < 0.9 }
            println(
                "$file: median ${ratios[ratios.size / 2]}, under 0.96 $smaller, under 0.9 $muchSmaller of ${ratios.size}",
            )
            withClue("$file, the middle one") { ratios[ratios.size / 2] shouldBeGreaterThanOrEqual 0.99 }
            withClue("$file, over 4% smaller") { smaller * 100.0 / ratios.size shouldBeLessThanOrEqual 4.0 }
            withClue("$file, over 10% smaller") { muchSmaller * 100.0 / ratios.size shouldBeLessThanOrEqual 1.0 }
        }
    }

    private companion object {
        const val SCREEN = 1080f
        const val DENSITY = 2.75f
    }
}
