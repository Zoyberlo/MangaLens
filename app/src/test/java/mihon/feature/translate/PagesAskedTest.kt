package mihon.feature.translate

import dev.icerock.moko.resources.StringResource
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.i18n.MR

class PagesAskedTest {

    private val told = mutableListOf<StringResource>()
    private val read = RegionTranslateResult.Success(
        PageTranslation(800, 1280, emptyList()),
        OcrEngine.ON_DEVICE_PADDLE,
        OcrEngine.ON_DEVICE_PADDLE,
    )

    private fun ask(vararg results: RegionTranslateResult?) {
        val pages = PagesAsked { told += it }
        results.map { pages.ask() to it }.forEach { (done, result) -> done(result) }
    }

    @Test
    fun `a picture without words beside one with them is nothing to tell`() {
        ask(RegionTranslateResult.NoText, read, RegionTranslateResult.NoText)
        told shouldBe emptyList()
    }

    @Test
    fun `that there is no text is told once, when the last page is done`() {
        val pages = PagesAsked { told += it }
        val (first, second) = pages.ask() to pages.ask()
        first(RegionTranslateResult.NoText)
        told shouldBe emptyList()
        second(RegionTranslateResult.NoText)
        told shouldBe listOf(MR.strings.translate_selection_no_text)
    }

    @Test
    fun `a failure is told whatever the others gave`() {
        ask(read, RegionTranslateResult.Failed, RegionTranslateResult.Failed)
        ask(read, RegionTranslateResult.Unread, RegionTranslateResult.NoText)
        told shouldBe listOf(MR.strings.translate_selection_failed, MR.strings.translate_selection_unread)
    }

    @Test
    fun `a page not on screen yet says nothing`() {
        ask(null)
        ask(null, read)
        told shouldBe emptyList()
    }
}
