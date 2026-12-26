package mihon.feature.translate

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * A translation fills its bubble and no word is cut without a hyphen: "назива /
 * ється", "елегантн / о" and "обережн / і!!" stood on one page. Letters here are
 * half their size wide, and a dp is one cell.
 */
@Execution(ExecutionMode.CONCURRENT)
class TextFitterTest {

    private val fitter = TextFitter(unit = 1f) { it.length * 0.5f }

    private fun area(width: Int, height: Int, free: (x: Int, y: Int) -> Boolean = { _, _ -> true }) =
        FitArea(width, height, BooleanArray(width * height) { free(it % width, it / width) })

    private fun oval(width: Int, height: Int) = area(width, height) { x, y ->
        val dx = (x + 0.5f) / width * 2 - 1
        val dy = (y + 0.5f) / height * 2 - 1
        dx * dx + dy * dy <= 1
    }

    private fun FittedText.texts() = lines.map { it.text }

    @Nested
    inner class Breaks {

        @Test
        fun `a line may end after a space and after a hyphen`() {
            LineBreaks.of("Ти зробив темно-синій") shouldContainExactly listOf(3, 10, 16, 21)
        }

        @Test
        fun `not after dots, an apostrophe or inside an address`() {
            LineBreaks.of("...ТАК?") shouldContainExactly listOf(7)
            LineBreaks.of("сором’язливим") shouldContainExactly listOf(13)
            LineBreaks.of("site.com") shouldContainExactly listOf(8)
        }

        @Test
        fun `not before a dash that stands alone`() {
            LineBreaks.of("Так - ні") shouldContainExactly listOf(6, 8)
            LineBreaks.of("Так -ні") shouldContainExactly listOf(4, 5, 7)
        }

        @Test
        fun `between ideographs, which have no spaces`() {
            LineBreaks.of("日本語") shouldContainExactly listOf(1, 2, 3)
        }
    }

    @Nested
    inner class Syllables {

        private fun broken(word: String) = Hyphenation.breaks(word).map { word.take(it) + "-" + word.drop(it) }

        @Test
        fun `before a consonant and its vowel`() {
            broken("називається") shouldContainExactly listOf("на-зивається", "нази-вається")
        }

        @Test
        fun `never before a soft sign or short и, and short words stay whole`() {
            broken("батько").none { it.substringAfter('-').first() in "ьй" } shouldBe true
            broken("твої") shouldBe emptyList()
        }

        @Test
        fun `two letters after it only where there is no other place`() {
            broken("Дідько...") shouldContainExactly listOf("Дідь-ко...")
            broken("Стривай") shouldContainExactly listOf("Стри-вай")
        }

        @Test
        fun `punctuation stays with its end, a word with an apostrophe whole`() {
            broken("«обережні!!»") shouldContain "«обе-режні!!»"
            broken("сором’язливим") shouldBe emptyList()
        }
    }

    @Nested
    inner class Fit {

        @Test
        fun `lines are as wide as an oval is there`() {
            val fitted = fitter.inBubble("Це ідеальний день для магії, чи не так", oval(200, 200), lettering = 60f)!!
            val widths = fitted.lines.map { it.width }
            widths.first() shouldBeLessThanOrEqual widths[widths.size / 2]
            fitted.lines.joinToString(" ") { it.text } shouldBe "Це ідеальний день для магії, чи не так"
        }

        @Test
        fun `a short text grows to 1,8 of the original and no further`() {
            fitter.inBubble("Так", area(400, 400), lettering = 20f)!!.size shouldBe (36f plusOrMinus 0.2f)
        }

        @Test
        fun `readable text is never broken`() {
            // A size of 12 fits the word whole
            val fitted = fitter.inBubble("називається", area(70, 200), lettering = 20f)!!
            fitted.broken shouldBe 0
            fitted.size shouldBeGreaterThan 11f
        }

        @Test
        fun `narrower letters where a long word would make the text small`() {
            // 9.7 as the font has them
            val fitted = fitter.inBubble("Скейтборд", area(48, 90), lettering = 12f)!!
            fitted.narrow shouldBe 0.85f
            fitted.broken shouldBe 0
            fitted.size shouldBeGreaterThan 11f
            fitted.lines.single().width shouldBe (9 * 0.5f * 0.85f * fitted.size plusOrMinus 0.01f)
            fitter.inBubble("Так", area(100, 100), lettering = 12f)!!.narrow shouldBe 1f
        }

        @Test
        fun `whole words in narrower letters rather than larger ones with a break`() {
            // 12.9 with a word broken, 10.4 without; easy to read is 10
            val fitted = fitter.inBubble("Ти досить обізнаний", area(45, 120), lettering = 20f)!!
            fitted.broken shouldBe 0
            fitted.narrow shouldBe 0.85f
        }

        @Test
        fun `but not where they leave the text much smaller than its place allows`() {
            // 10.4 whole, which is easy to read, and 14.4 with the word broken
            val fitted = fitter.inBubble("попереджували", area(62, 200), lettering = 9f)!!
            fitted.broken shouldBe 1
            fitted.size shouldBeGreaterThan 14f
        }

        @Test
        fun `not at an edge to get past the corner of the next frame`() {
            // Two frames joined: the other one's text has the lower right corner
            val place = area(110, 74) { x, y -> x + y < 112 }
            val fitted = fitter.inBubble("Можливо, воно завжди було там з її дитинства,", place, lettering = 11f)!!
            for (line in fitted.lines) line.centre shouldBe (place.centreX plusOrMinus 0.35f * fitted.size)
        }

        @Test
        fun `lines stand on one axis though a row beside has more room`() {
            // Another text takes the first rows but for their end, where "О! Та" stood by itself
            val place = area(120, 80) { x, y -> y >= 18 || x >= 55 }
            val fitted = fitter.inBubble("О! Та невже? Якщо це ви, то звісно можна!", place, lettering = 11f)!!
            val centres = fitted.lines.map { it.centre }
            (centres.max() - centres.min()) shouldBeLessThanOrEqual 0.35f * fitted.size
        }

        @Test
        fun `small text is broken once between syllables, when that helps`() {
            val fitted = fitter.inBubble("називається", area(40, 100), lettering = 20f)!!
            fitted.broken shouldBe 1
            fitted.lines.size shouldBe 2
            fitted.lines[0].text.last() shouldBe '-'
            fitted.lines[0].end shouldBe fitted.lines[1].start
            fitted.texts().joinToString("").replace("-", "") shouldBe "називається"
        }

        @Test
        fun `no word is broken that has a line to itself`() {
            val fitted = fitter.inBubble("Ти досить обізнаний", area(40, 120), lettering = 20f)!!
            fitted.broken shouldBe 1
            fitted.texts().take(2) shouldContainExactly listOf("Ти", "досить")
        }

        @Test
        fun `with a word broken the text may be as large as that allows`() {
            // Whole it would be 7,6; easy to read is 10
            val fitted = fitter.inBubble("Дякую, що дочекалися.", area(45, 200), lettering = 20f)!!
            fitted.broken shouldBe 1
            fitted.size shouldBeGreaterThan 11.5f
        }

        @Test
        fun `a text moved for its size stays as near the middle as it can`() {
            // A waist at the middle: two rooms, one above and one below
            val waist = area(100, 200) { x, y -> y !in 100 until 110 || x in 40 until 60 }
            val fitted = fitter.inBubble("Так", waist, lettering = 20f)!!
            fitted.size shouldBe (36f plusOrMinus 0.2f)
            val bottom = fitted.lines.single().top + fitted.lineHeight
            bottom shouldBeLessThanOrEqual 100f
            bottom shouldBeGreaterThan 94f
        }

        @Test
        fun `a text goes round the place it is given, while it can be read there`() {
            fun rowOf(centre: Pair<Float, Float>): Pair<Float, Float> {
                val area = FitArea(200, 200, BooleanArray(200 * 200) { true }, centre)
                val fitted = fitter.inBubble("Так", area, lettering = 20f)!!
                return fitted.lines.single().let { it.centre to it.top + fitted.lineHeight / 2 }
            }
            rowOf(60f to 50f) shouldBe (60f to 50f)
            rowOf(60f to 5f).second shouldBeGreaterThan 15f
        }

        @Test
        fun `a line ends at a word's own hyphen without another`() {
            val fitted = fitter.inBox("темно-синій", area(60, 60), lettering = 20f)!!
            fitted.texts() shouldContainExactly listOf("темно-", "синій")
            fitted.broken shouldBe 0
        }

        @Test
        fun `offsets are the text's own, over a line break too`() {
            val text = "Це\nсправді так"
            val fitted = fitter.inBox(text, area(60, 80), lettering = 20f)!!
            fitted.lines.forEach { text.substring(it.start, it.end).replace('\n', ' ') shouldBe it.text }
        }

        @Test
        fun `the text keeps out of what covers a part of its place`() {
            val fitted = fitter.inBubble("Просто слова", area(100, 100) { x, _ -> x >= 40 }, lettering = 20f)!!
            fitted.lines.forEach { it.centre - it.width / 2 shouldBeGreaterThan 40f }
        }

        @Test
        fun `no place, no text`() {
            fitter.inBubble("Так", area(1, 1), lettering = 20f) shouldBe null
            fitter.inBubble("Так", area(30, 30), lettering = 20f) shouldNotBe null
        }
    }

    @Nested
    inner class Span {

        @Test
        fun `the widest stretch free in every row between`() {
            // A U: two arms 0..30 and 70..110 joined from row 60 on
            val u = area(110, 100) { x, y -> y >= 60 || x < 30 || x >= 70 }
            u.span(10f, 40f) shouldBe 70f..110f
            u.span(70f, 90f) shouldBe 0f..110f
            u.span(50f, 70f) shouldBe 70f..110f
            u.span(90f, 120f) shouldBe null
        }
    }
}
