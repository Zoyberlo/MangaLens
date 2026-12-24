package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.toTextBox
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/**
 * [LetterStyles] on the 1,620 bubbles of 249 pages its rule was found on, against
 * what the Python version measured there: up to four lines of each, cut out of the
 * page, in `translation-pages/letters/` (outside git; skipped without them).
 */
class LetterStylesPagesTest {

    @Serializable
    private class Measured(
        val page: String,
        val letters: Int,
        val weight: Float,
        val slant: Float,
        val lines: List<List<Int>>,
    )

    private val folder = File(RegressionSet.pageFolder, "letters")

    @Test
    fun `strokes and slant are what they were measured to be`() {
        val list = File(folder, "measured.json")
        assumeTrue(list.exists(), "no lines in ${folder.path}")
        val blocks = FixtureJson.decodeFromString(ListSerializer(Measured.serializer()), list.readText())
        var took = 0L
        var pages = 0
        var styles = 0
        val looks = blocks.groupBy { it.page }.flatMap { (page, ofPage) ->
            val image = RegressionSet.read(File(folder, "$page.png"))
            val pixels =
                Pixels(image.getRGB(0, 0, image.width, image.height, null, 0, image.width), image.width, image.height)
            val lines = ofPage.map { block -> block.lines.map { pixels.crop(it.toTextBox()) } }
            val started = System.nanoTime()
            val found = lines.map(LetterStyles::lookOf)
            took += System.nanoTime() - started
            pages++
            fun stylesOf(looks: List<LetterLook?>) =
                LetterStyles.of(looks.zip(ofPage) { look, block -> LetterStyles.Block(look, block.letters, true) })
            styles += stylesOf(found).zip(stylesOf(ofPage.map { LetterLook(it.weight, it.slant) }))
                .count { (now, then) -> now == then }
            found.zip(ofPage)
        }
        val weights = looks.count { (look, then) -> look != null && abs(look.weight / then.weight - 1) <= 0.05f }
        val slants = looks.count { (look, then) -> look != null && abs(look.slant - then.slant) <= 4 }
        println(
            "Of ${looks.size} blocks: weight as measured $weights, slant $slants, the same style $styles, " +
                "none ${looks.count { it.first == null }}; ${took / 1_000_000 / pages} ms a page on one thread",
        )
        withClue("weight within 5%") { weights.toDouble() / looks.size shouldBeGreaterThanOrEqual 0.95 }
        withClue("slant within 4 degrees") { slants.toDouble() / looks.size shouldBeGreaterThanOrEqual 0.97 }
        withClue("the same style") { styles.toDouble() / looks.size shouldBeGreaterThanOrEqual 0.97 }
    }
}
