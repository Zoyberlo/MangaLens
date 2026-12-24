package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.Font
import java.io.File

class ComicLettersTest {

    private val fonts = listOf("regular", "bold", "italic", "bold_italic").associateWith {
        Font.createFont(Font.TRUETYPE_FONT, File("src/main/res/font/balsamiq_sans_$it.ttf"))
    }

    @Test
    fun `every letter it says yes to is in each of the font's files`() {
        val yes = (Char.MIN_VALUE..Char.MAX_VALUE).filter { it.isLetter() && ComicLetters.has(it.toString()) }
        for ((name, font) in fonts) {
            withClue(name) { yes.filterNot(font::canDisplay).shouldBeEmpty() }
        }
    }

    @Test
    fun `a text in most languages is lettered in it`() {
        ComicLetters.has("Ґанок, їжак і єнот: «Ні!» № 5 за 100 ₴…") shouldBe true
        ComicLetters.has("Größe, façade, ¿qué?, żółć, İğne, ação") shouldBe true
        // An accent of its own, and a picture that no text font has
        ComicLetters.has("за\u0301мок \uD83D\uDE00") shouldBe true
    }

    @Test
    fun `a text with letters it lacks is not`() {
        ComicLetters.has("Không được") shouldBe false
        ComicLetters.has("ไม่ได้") shouldBe false
        ComicLetters.has("だめ") shouldBe false
        ComicLetters.has("Ось 愛") shouldBe false
    }
}
