package mihon.feature.translate.saved

import io.kotest.matchers.shouldBe
import mihon.feature.translate.TextBox
import mihon.feature.translate.debug.TraceRecorder
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class SavedPageNamesTest {

    private val manga = Manga.create().copy(id = 3, source = 42, url = "/manga/one")
    private val chapter = Chapter.create().copy(id = 12, mangaId = 3, url = "/manga/one/12")
    private val page = SavedPageNames.page(manga, chapter, 7)

    @Test
    fun `a page is the same one in another installation's database`() {
        SavedPageNames.page(manga.copy(id = 90), chapter.copy(id = 1234, mangaId = 90), 7) shouldBe page
    }

    @Test
    fun `other pages, chapters, series and sources are others`() {
        listOf(
            page,
            SavedPageNames.page(manga, chapter, 8),
            SavedPageNames.page(manga, chapter.copy(url = "/manga/one/13"), 7),
            SavedPageNames.page(manga.copy(url = "/manga/two"), chapter, 7),
            SavedPageNames.page(manga.copy(source = 43), chapter, 7),
            SavedPageNames.page(manga, chapter, 7, PageHalf.LEFT),
            SavedPageNames.page(manga, chapter, 7, PageHalf.RIGHT),
        ).toSet().size shouldBe 7
    }

    @Test
    fun `a half is named by its side, whichever way the pages turn`() {
        PageHalf.of(isSecond = false, isLeftToRight = true, isInverted = false) shouldBe PageHalf.LEFT
        PageHalf.of(isSecond = true, isLeftToRight = false, isInverted = false) shouldBe PageHalf.LEFT
        PageHalf.of(isSecond = true, isLeftToRight = true, isInverted = false) shouldBe PageHalf.RIGHT
        PageHalf.of(isSecond = true, isLeftToRight = true, isInverted = true) shouldBe PageHalf.LEFT
    }

    @Test
    fun `the names tell the saved pages and their lines`() {
        val half = SavedPageNames.page(manga, chapter, 0, PageHalf.LEFT)
        val empty = SavedPageNames.page(manga, chapter, 1)
        val names = listOf(
            ".nomedia",
            SavedPageNames.image(page, "jpg"),
            SavedPageNames.trace(page, 1, lines = 26),
            SavedPageNames.trace(page, 2, lines = 3),
            SavedPageNames.frames(page, 2),
            SavedPageNames.frames(half, 1),
            // Nothing was read there, and it is saved all the same
            SavedPageNames.trace(empty, 1, lines = 0),
            // Its .json is not written yet, or already gone
            SavedPageNames.image(SavedPageNames.page(manga, chapter, 2), "webp"),
            "notes.txt",
        )
        SavedPageNames.linesByPage(names) shouldBe mapOf(page to 31, half to 1, empty to 0)
    }

    @Test
    fun `a page's files are its own`() {
        SavedPageNames.isOf(page, SavedPageNames.image(page, "png")) shouldBe true
        SavedPageNames.isOf(page, SavedPageNames.frames(page, 1)) shouldBe true
        SavedPageNames.isOf(page, SavedPageNames.frames(SavedPageNames.page(manga, chapter, 71), 1)) shouldBe false
        val half = SavedPageNames.page(manga, chapter, 7, PageHalf.RIGHT)
        SavedPageNames.isOf(page, SavedPageNames.frames(half, 1)) shouldBe false
        SavedPageNames.isFrames(SavedPageNames.frames(half, 1)) shouldBe true
        SavedPageNames.isFrames(SavedPageNames.trace(page, 1, 1)) shouldBe false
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
