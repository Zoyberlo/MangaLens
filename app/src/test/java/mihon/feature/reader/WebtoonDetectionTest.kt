package mihon.feature.reader

import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * One tall page used to switch a whole series to webtoon for good, so a long
 * credits page in any chapter turned manga into "manhwa" (DEF-13).
 */
@Execution(ExecutionMode.CONCURRENT)
class WebtoonDetectionTest {

    private fun tall(index: Int) = PageSize(index, 800, 4000)
    private fun page(index: Int) = PageSize(index, 1000, 1500)
    private fun wide(index: Int) = PageSize(index, 2000, 1500)
    private fun unknown(index: Int) = PageSize(index, 0, 0)

    @Test
    fun `two tall voters switch to webtoon`() {
        WebtoonDetection.decide(listOf(tall(1), tall(2), page(3), page(4), page(5))) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `a whole chapter of strips switches`() {
        WebtoonDetection.decide((1..5).map(::tall)) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `one tall voter does not`() {
        WebtoonDetection.decide(listOf(page(1), tall(2), page(3), page(4), page(5))) shouldBe WebtoonVerdict.PAGED
    }

    @Test
    fun `a wide voter vetoes tall ones`() {
        WebtoonDetection.decide(listOf(tall(1), tall(2), tall(3), wide(4), tall(5))) shouldBe WebtoonVerdict.WIDE_PAGE
    }

    @Test
    fun `exactly the ratio is tall, just under it is not`() {
        val atRatio = PageSize(1, 1000, 2500)
        val under = PageSize(2, 1000, 2499)
        WebtoonDetection.decide(listOf(atRatio, PageSize(3, 1000, 2500))) shouldBe WebtoonVerdict.WEBTOON
        WebtoonDetection.decide(listOf(atRatio, under)) shouldBe WebtoonVerdict.PAGED
    }

    @Test
    fun `a square page is neither tall nor a veto`() {
        WebtoonDetection.decide(listOf(tall(1), PageSize(2, 1200, 1200), tall(3))) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `page 0 never votes, tall or wide`() {
        WebtoonDetection.decide(listOf(tall(0), tall(1), page(2))) shouldBe WebtoonVerdict.PAGED
        WebtoonDetection.decide(listOf(wide(0), tall(1), tall(2))) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `pages past the voters are ignored`() {
        WebtoonDetection.decide(listOf(tall(1), tall(6), tall(7))) shouldBe WebtoonVerdict.PAGED
        WebtoonDetection.decide(listOf(tall(1), tall(2), wide(6))) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `failed or undecodable pages are ignored`() {
        WebtoonDetection.decide(listOf(tall(1), unknown(2), tall(3), unknown(4))) shouldBe WebtoonVerdict.WEBTOON
        WebtoonDetection.decide(listOf(tall(1), unknown(2), unknown(3))) shouldBe WebtoonVerdict.PAGED
        WebtoonDetection.decide(listOf(tall(1), tall(2), PageSize(3, -1, -1))) shouldBe WebtoonVerdict.WEBTOON
    }

    @Test
    fun `chapters of one or two pages have no voters and never switch`() {
        WebtoonDetection.voters(1).shouldBeEmpty()
        WebtoonDetection.voters(2).shouldBeEmpty()
        WebtoonDetection.decide(listOf(tall(0))) shouldBe WebtoonVerdict.PAGED
        WebtoonDetection.decide(listOf(tall(0), tall(1))) shouldBe WebtoonVerdict.PAGED
    }

    @Test
    fun `voters are pages 1 to 5, as many as the chapter has`() {
        WebtoonDetection.voters(3) shouldBe listOf(1, 2)
        WebtoonDetection.voters(6) shouldBe listOf(1, 2, 3, 4, 5)
        WebtoonDetection.voters(40) shouldBe listOf(1, 2, 3, 4, 5)
    }

    @Test
    fun `WEBTOON is told by its host`() {
        listOf(
            "https://www.webtoons.com",
            "https://webtoons.com/en/",
            "http://M.WEBTOONS.COM",
            " https://www.webtoons.com ",
        )
            .forEach { withClue(it) { WebtoonDetection.isStripSource(it) shouldBe true } }
        listOf(
            "https://mywebtoons.com",
            "https://webtoons.com.example.org",
            "https://example.org/webtoons.com",
            "https://example.org?from=www.webtoons.com",
            "https://webtoons.org",
            "webtoons.com",
            "https://mangadex.org",
            "not an address",
            "",
            null,
        ).forEach { withClue(it) { WebtoonDetection.isStripSource(it) shouldBe false } }
    }

    @Test
    fun `a series of WEBTOON opens as a strip unless it has a mode of its own`() {
        fun opens(
            own: ReadingMode,
            default: ReadingMode = ReadingMode.RIGHT_TO_LEFT,
            at: String? = "https://www.webtoons.com",
        ) =
            WebtoonDetection.opensAsStrip(at, own.flagValue, default.flagValue)
        opens(ReadingMode.DEFAULT) shouldBe true
        // By hand, also back to pages
        ReadingMode.entries.filter { it != ReadingMode.DEFAULT }.forEach { withClue(it) { opens(it) shouldBe false } }
        // The default is a strip already
        opens(ReadingMode.DEFAULT, default = ReadingMode.CONTINUOUS_VERTICAL) shouldBe false
        // Another source, and a local series, which has no address
        opens(ReadingMode.DEFAULT, at = "https://mangadex.org") shouldBe false
        opens(ReadingMode.DEFAULT, at = null) shouldBe false
    }

    @Test
    fun `the log line of a switch by source names it`() {
        WebtoonDetection.describe("Some Title", "https://www.webtoons.com") shouldBe
            "switched to webtoon; Some Title; source https://www.webtoons.com"
    }

    @Test
    fun `nothing measured stays paged`() {
        WebtoonDetection.decide(emptyList()) shouldBe WebtoonVerdict.PAGED
    }

    @Test
    fun `the log line names the outcome and every voter's size`() {
        val line = WebtoonDetection.describe(
            "Some Title",
            listOf(tall(1), wide(2), unknown(3)),
            WebtoonVerdict.WIDE_PAGE,
        )
        line shouldContain "vetoed by a wide page"
        line shouldContain "Some Title"
        line shouldContain "1: 800x4000 tall"
        line shouldContain "2: 2000x1500 wide"
        line shouldContain "3: unknown"
    }
}
