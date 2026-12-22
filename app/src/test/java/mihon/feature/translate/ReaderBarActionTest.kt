package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReaderBarActionTest {

    private val saver = ReaderBarAction.SAVE_PAGE.id
    private val translate = ReaderBarAction.TRANSLATE.id

    @Test
    fun `a button added since the user chose shows, and theirs stay as they were`() {
        ReaderBarAction.shown(setOf(translate), ReaderBarAction.FIRST) shouldBe setOf(translate, saver)
    }

    @Test
    fun `a button hidden once it was known stays hidden`() {
        ReaderBarAction.shown(setOf(translate), ReaderBarAction.DEFAULT) shouldBe setOf(translate)
    }

    @Test
    fun `everything shows for who never chose`() {
        ReaderBarAction.shown(ReaderBarAction.DEFAULT, ReaderBarAction.FIRST) shouldBe ReaderBarAction.DEFAULT
    }
}
