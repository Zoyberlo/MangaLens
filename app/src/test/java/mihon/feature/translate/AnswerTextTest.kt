package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AnswerTextTest {

    private fun tidy(source: String, answer: String, to: String = "uk") = AnswerText.tidy(source, answer, to)

    @Test
    fun `an answer starts with a capital where its source does`() {
        tidy("What?", "що?") shouldBe "Що?"
        tidy("\"Maybe...\"", "«можливо...»") shouldBe "«Можливо...»"
        // It goes on from the bubble before
        tidy("...And then", "...а потім") shouldBe "...а потім"
        tidy("wrinkles appear", "з'являються зморшки") shouldBe "з'являються зморшки"
        tidy("15!", "15!") shouldBe "15!"
    }

    @Test
    fun `it ends with the mark of its source, when it has none`() {
        tidy("What's going on?", "що відбувається") shouldBe "Що відбувається?"
        tidy("Woah.", "Вау") shouldBe "Вау."
        tidy("I like you!", "Ти мені подобаєшся.") shouldBe "Ти мені подобаєшся."
        tidy("By any chance,", "Випадково") shouldBe "Випадково"
        tidy("Be careful, it's hot.'", "Будьте обережні, жарко»") shouldBe "Будьте обережні, жарко»"
    }

    @Test
    fun `the first sentence gets its mark back`() {
        tidy("I don't know. We've been friends,", "не знаю Ми дружимо,") shouldBe "Не знаю. Ми дружимо,"
        tidy("What do we do? Miinya can't eat that!", "що ми робимо Міня не може цього їсти!") shouldBe
            "Що ми робимо? Міня не може цього їсти!"
        // The capital may be the name's
        tidy("I saw Mika. She ran.", "я бачив Міку Вона бігла.") shouldBe "Я бачив Міку Вона бігла."
        // It has one
        tidy("What? No!", "що? Ні!") shouldBe "Що? Ні!"
    }

    @Test
    fun `cries that came back as they were are in Ukrainian letters`() {
        tidy("Kyaa!!", "Kyaa!!") shouldBe "Кяа!!"
        tidy("Mom! Uwaah-", "Мамо! Uwaah-") shouldBe "Мамо! Уваа-"
        tidy("WAAH!", "WAAH!") shouldBe "ВАА!"
        tidy("EEEEK!", "EEEEK!") shouldBe "ІІІІК!"
        tidy("Teehee~", "Teehee~") shouldBe "Тіхі~"
        // No cry, no Ukrainian, or an address
        tidy("Art by: Ohyeon", "Художник: Ohyeon") shouldBe "Художник: Ohyeon"
        tidy("Kyaa!!", "Kyaa!!", to = "pl") shouldBe "Kyaa!!"
        // Nobody translated it, and that has to show
        tidy("ha gitei narimashita", "ha gitei narimashita") shouldBe "ha gitei narimashita"
        tidy("See haha.com", "Див. haha.com") shouldBe "Див. haha.com"
    }

    @Test
    fun `a call is no greeting`() {
        tidy("Hey...", "привіт...") shouldBe "Ей..."
        tidy("Hey! I heard a girl cry!", "привіт! Я чув плач дівчини!") shouldBe "Ей! Я чув плач дівчини!"
        tidy("\"Hey!\"", "\"Привіт!\"") shouldBe "\"Ей!\""
        // Here it may be one, and here it is
        tidy("Hey, how are you?", "Привіт, як справи?") shouldBe "Привіт, як справи?"
        tidy("Hi!", "Привіт!") shouldBe "Привіт!"
    }
}
