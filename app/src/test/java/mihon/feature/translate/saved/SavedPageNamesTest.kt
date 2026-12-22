package mihon.feature.translate.saved

import io.kotest.matchers.shouldBe
import mihon.feature.translate.TextBox
import mihon.feature.translate.debug.TraceRecorder
import org.junit.jupiter.api.Test

class SavedPageNamesTest {

    @Test
    fun `the names tell the saved pages and their lines`() {
        val names = listOf(
            ".nomedia",
            SavedPageNames.image("12:7", "jpg"),
            SavedPageNames.trace("12:7", 1, lines = 26),
            SavedPageNames.trace("12:7", 2, lines = 3),
            SavedPageNames.frames("12:7", 2),
            SavedPageNames.frames("5:0", 1),
            // Nothing was read there, and it is saved all the same
            SavedPageNames.trace("5:1", 1, lines = 0),
            // Its .json is not written yet, or already gone
            SavedPageNames.image("5:2", "webp"),
            "notes.txt",
        )
        SavedPageNames.linesByPage(names) shouldBe mapOf("12:7" to 31, "5:0" to 1, "5:1" to 0)
    }

    @Test
    fun `a page's files are its own`() {
        SavedPageNames.isOf("2:7", SavedPageNames.image("2:7", "png")) shouldBe true
        SavedPageNames.isOf("2:7", SavedPageNames.frames("2:7", 1)) shouldBe true
        SavedPageNames.isOf("2:7", SavedPageNames.frames("2:71", 1)) shouldBe false
        SavedPageNames.isOf("2:7", SavedPageNames.frames("12:7", 1)) shouldBe false
        SavedPageNames.isFrames(SavedPageNames.frames("2:7", 1)) shouldBe true
        SavedPageNames.isFrames(SavedPageNames.trace("2:7", 1, 1)) shouldBe false
    }

    @Test
    fun `a newer translation takes the place of those it covers`() {
        fun trace(box: TextBox, lines: Int) = TraceRecorder("2:7", "").apply {
            selection = box
            deduped = List(lines) { it }
        }.build()!!
        val left = trace(TextBox(0, 0, 100, 100), lines = 3)
        val right = trace(TextBox(200, 0, 300, 100), lines = 2)
        val page = trace(TextBox(0, 0, 300, 400), lines = 9)
        SavedPages.withNewer(listOf(left), right) shouldBe listOf(left, right)
        SavedPages.withNewer(listOf(left, right), page) shouldBe listOf(page)
        // Its lines are among the page's already
        SavedPages.withNewer(listOf(page), right) shouldBe listOf(page)
        // The page's translation had found nothing
        val empty = trace(TextBox(0, 0, 300, 400), lines = 0)
        SavedPages.withNewer(listOf(empty), right) shouldBe listOf(empty, right)
    }
}
