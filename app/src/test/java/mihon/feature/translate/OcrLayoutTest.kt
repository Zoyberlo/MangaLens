package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import kotlin.random.Random

/**
 * The recognizer is a black box: bitmap in, boxes and strings out. Everything
 * this app decides afterwards takes those boxes as input, so the boxes can
 * simply be written down — no image, no device, no model.
 *
 * A speech bubble arrives as one box per line. Getting it back together is
 * where mistakes turn into a bubble translated as three sentence fragments,
 * or two unrelated bubbles glued into nonsense.
 */
@Execution(ExecutionMode.CONCURRENT)
class OcrLayoutTest {

    // A 20px-tall line of text starting at (left, top)
    private fun line(left: Int, top: Int, width: Int = 100, height: Int = 20) =
        TextBox(left, top, left + width, top + height)

    private fun item(text: String, left: Int, top: Int, width: Int = 100, height: Int = 20) =
        TextItem(text, line(left, top, width, height))

    @Nested
    inner class Twins {

        private fun at(text: String, left: Int, right: Int) = TextItem(text, TextBox(left, 100, right, 120))

        @Test
        fun `a line read in part in one band and whole in the next is kept whole`() {
            OcrLayout.dedupeIndices(listOf(at("ESE ARROWS WAS", 40, 200), at("THESE ARROWS WAS", 0, 200))) shouldBe
                listOf(1)
            OcrLayout.dedupeIndices(listOf(at("THESE ARROWS WAS", 0, 200), at("ESE ARROWS WAS.", 40, 200))) shouldBe
                listOf(0)
        }

        @Test
        fun `a scrap inside the whole line is that line, however short`() {
            val whole = at("LIKE THIS. STUFF", 0, 200)
            OcrLayout.dedupeIndices(listOf(whole, at("STU", 150, 198))) shouldBe listOf(0)
            OcrLayout.dedupeIndices(listOf(at("STU", 150, 202), whole)) shouldBe listOf(1)
            // Past its end, of other letters, and too few to tell
            OcrLayout.dedupeIndices(listOf(whole, at("STU", 170, 220))) shouldBe listOf(0, 1)
            OcrLayout.dedupeIndices(listOf(whole, at("BAM", 150, 198))) shouldBe listOf(0, 1)
            OcrLayout.dedupeIndices(listOf(whole, at("ST", 150, 198))) shouldBe listOf(0, 1)
        }

        @Test
        fun `lines that only lean over each other are two`() {
            OcrLayout.dedupeIndices(listOf(at("STAGGER", 0, 200), at("SHOWS", 20, 200))) shouldBe listOf(0, 1)
            // Too little of the other to be the same
            OcrLayout.dedupeIndices(listOf(at("HE", 0, 60), at("THERE", 0, 100))) shouldBe listOf(0, 1)
        }
    }

    @Test
    fun `a very large page is read at half its size, a strip is not`() {
        OcrLayout.shrinkOf(4320, 6102) shouldBe 2
        OcrLayout.shrinkOf(2100, 3001) shouldBe 2
        OcrLayout.shrinkOf(2100, 3000) shouldBe 1
        OcrLayout.shrinkOf(3688, 2623) shouldBe 1
        OcrLayout.shrinkOf(1080, 15000) shouldBe 1
    }

    @Test
    fun `a word of low letters is as large as the words round it`() {
        fun row(text: String, top: Int, height: Int) = TextItem(
            text,
            TextBox(
                40 - text.length * 4,
                top,
                40 + text.length * 4,
                top + height,
            ),
        )
        fun texts(middle: TextItem) =
            OcrLayout.merge(
                listOf(row("What", 0, 24), middle, row("idiot...", 68, 24)),
                TranslationSourceLanguage.ENGLISH,
            ).map {
                it.text
            }
        texts(row("an", 40, 13)) shouldBe listOf("What an idiot...")
        // Read in capitals, for they look alike
        texts(row("SO", 40, 13)) shouldBe listOf("What SO idiot...")
        // With a tall letter the box is as it should be: that is small print
        texts(row("at", 40, 13)).size shouldBe 3
    }

    @Test
    fun `on a strip a sound effect only the second finder has stays on the drawing`() {
        val everywhere = TextBox(0, 0, 1000, 1000)
        fun skipped(
            vararg texts: String,
            isStrip: Boolean = true,
            isByRegion: Boolean = true,
            bubble: Int? = null,
        ): String? {
            val lines = texts.mapIndexed { row, text -> item(text, 0, row * 25).copy(isByRegion = isByRegion) }
            val shape = BubbleShape(listOf(0, 0, 200, 0, 200, 90, 0, 90), TextBox(0, 0, 200, 90))
            val ink = PageInk(listOf(shape), lines.map { bubble }, emptySet())
            return OcrLayout.layOut(lines, TranslationSourceLanguage.ENGLISH, everywhere, ink, isStrip).skipped.single()
        }
        skipped("GRIT") shouldBe OcrLayout.SOUND_ON_THE_DRAWING
        skipped("TREMBLE", "Tremble") shouldBe OcrLayout.SOUND_ON_THE_DRAWING
        // Said and not drawn: with a mark, in a bubble, or more than a word
        skipped("HEY!") shouldBe null
        skipped("PHEW", bubble = 0) shouldBe null
        skipped("HOW DO", "YOU FEEL") shouldBe null
        // What ML Kit takes for text, and any on a page
        skipped("GRIT", isByRegion = false) shouldBe null
        skipped("GRIT", isStrip = false) shouldBe null
    }

    @Test
    fun `a long text without English words stays on the drawing, a name or a cry does not`() {
        fun skipped(vararg texts: String, bubble: Int? = null): String? {
            val lines = texts.mapIndexed { row, text -> item(text, 0, row * 25) }
            val shape = BubbleShape(listOf(0, 0, 200, 0, 200, 90, 0, 90), TextBox(0, 0, 200, 90))
            val ink = PageInk(listOf(shape), lines.map { bubble }, emptySet())
            val page = TextBox(0, 0, 1000, 1000)
            val isWord = RegressionSet.words::contains
            return OcrLayout.layOut(lines, TranslationSourceLanguage.ENGLISH, page, ink, isWord = isWord)
                .skipped.single()
        }
        skipped("beg ceguced unoccae", "cgb ugsbecj rgera", "pegduedbeg rabg yjrdb") shouldBe "no English"
        // Whatever a bubble holds is said
        skipped("beg ceguced unoccae", "cgb ugsbecj rgera", "pegduedbeg rabg yjrdb", bubble = 0) shouldBe null
        skipped("PARK SOYOUNG, KAZAOKA KEI!") shouldBe null
        skipped("ZHANG HAO, I, WEI NAN,", "WON'T GIVE UP!") shouldBe null
    }

    @Test
    fun `sounds outside bubbles stay on the drawing, on a page as on a strip`() {
        val shape = BubbleShape(listOf(0, 0, 200, 0, 200, 90, 0, 90), TextBox(0, 0, 200, 90))
        fun layOut(
            vararg texts: String,
            bubble: Int? = null,
            sounds: SoundWords = RegressionSet.costs.sounds,
            isFramed: Boolean = false,
            isSecond: Boolean = false,
        ) = texts.mapIndexed { row, text -> item(text, 0, row * 25) }.let { lines ->
            val ink = PageInk(listOf(shape.copy(second = isSecond)), lines.map { bubble }, emptySet())
            val page = TextBox(0, 0, 1000, 1000)
            OcrLayout.layOut(lines, TranslationSourceLanguage.ENGLISH, page, ink, sounds = sounds) { isFramed }
        }
        val left = layOut("CLICK", "CLICK!")
        left.skipped shouldBe listOf(OcrLayout.SOUND_ON_THE_DRAWING)
        // No text for the blocks round it, but a part of the drawing
        left.drawn shouldBe setOf(0, 1)
        layOut("WAAAH!").skipped shouldBe listOf(OcrLayout.SOUND_ON_THE_DRAWING)
        // In a bubble, said, or with no list to tell
        layOut("WAAAH!", bubble = 0).skipped shouldBe listOf(null)
        layOut("WAAAH!", isFramed = true).skipped shouldBe listOf(null)
        // In what only the second search takes for one: the art's own light ground
        layOut("CLICK", bubble = 0, isSecond = true).skipped shouldBe listOf(OcrLayout.SOUND_ON_THE_DRAWING)
        layOut("HEY!", bubble = 0, isSecond = true).skipped shouldBe listOf(null)
        layOut("HEH- HEH- HEH", bubble = 0, isSecond = true).skipped shouldBe listOf(null)
        layOut("HEY!").skipped shouldBe listOf(null)
        layOut("SFX: DASH").skipped shouldBe listOf(null)
        layOut("CLICK", sounds = SoundWords()).skipped shouldBe listOf(null)
    }

    @Test
    fun `a laugh in one of two bubbles drawn joined is said there`() {
        // One above the other, the upper to the right
        val joined = BubbleShape(
            listOf(100, 0, 200, 0, 200, 100, 120, 100, 120, 200, 0, 200, 0, 100, 100, 100),
            TextBox(100, 0, 200, 100),
        )
        val lines = listOf(
            TextItem("HA HA HA!", TextBox(110, 40, 190, 60)),
            TextItem("SO WEAK!", TextBox(20, 140, 100, 160)),
        )
        val page = TextBox(0, 0, 1000, 1000)
        fun skipped(shape: BubbleShape, bubbleOf: List<Int?>) = OcrLayout.layOut(
            lines,
            TranslationSourceLanguage.ENGLISH,
            page,
            PageInk(listOf(shape), bubbleOf, emptySet()),
            sounds = RegressionSet.costs.sounds,
        ).skipped
        skipped(joined, listOf(0, 0)) shouldBe listOf(null, null)
        // Alone in a shape like that it is on the drawing
        skipped(joined, listOf(0, null)) shouldBe listOf(OcrLayout.SOUND_ON_THE_DRAWING, null)
    }

    @Test
    fun `a note on a sound does not go on with the line above, but may have a next line`() {
        val lines = listOf(
            item("THE PAGE'S TITLE", 0, 0, width = 200),
            item("SFX: DORO, DORO,", 0, 24, width = 200),
            item("DORO", 0, 48),
        )
        OcrLayout.merge(lines, TranslationSourceLanguage.ENGLISH).map { it.text } shouldBe
            listOf("THE PAGE'S TITLE", "SFX: DORO, DORO, DORO")
    }

    @Nested
    inner class SiteAddress {

        private val shape = listOf(0, 0, 200, 0, 200, 60, 0, 60)

        private fun skipped(text: String, second: Boolean?): String? {
            val bubbles = second?.let { listOf(BubbleShape(shape, TextBox(0, 0, 200, 60), it)) }.orEmpty()
            return OcrLayout.layOut(
                listOf(TextItem(text, TextBox(20, 20, 180, 40))),
                TranslationSourceLanguage.ENGLISH,
                TextBox(0, 0, 1000, 1000),
                PageInk(bubbles, listOf(second?.let { 0 }), emptySet()),
            ).skipped.single()
        }

        @Test
        fun `a site's address outside speech is left alone`() {
            skipped("SOMESCANS.COM", second = null) shouldBe "a site's address"
            skipped("support me: some-fan.net/page", second = true) shouldBe "a site's address"
            skipped("READSOMEMANGA.TODAY", second = null) shouldBe "a site's address"
            skipped("http://www.some-zenon.jp/", second = null) shouldBe "a site's address"
        }

        @Test
        fun `so is the name of a group, but not what is said of scans`() {
            skipped("ZERO SCANS", second = null) shouldBe "a group's mark"
            skipped("Somescans", second = true) shouldBe "a group's mark"
            skipped("THE SCANS", second = null) shouldBe null
            skipped("ZERO SCANS", second = false) shouldBe null
            skipped("HE LOOKED AT ALL OF THE SCANS", second = null) shouldBe null
        }

        @Test
        fun `said in a bubble it is translated, and so is a sentence with no space after its stop`() {
            skipped("GO TO SOMESCANS.COM!", second = false) shouldBe null
            skipped("SOMESCANS.BLOGSPOT.COM", second = false) shouldBe "a site's address"
            skipped("HELP.ME", second = null) shouldBe null
            skipped("I WAITED FOR YOU ALL DAY YESTERDAY.TODAY TOO", second = null) shouldBe null
        }
    }

    @Nested
    inner class LineCrop {

        @Test
        fun `a line is cut out with a letter's room at its ends, inside the page`() {
            OcrLayout.lineCrop(line(100, 50), 830, 1300) shouldBe TextBox(89, 47, 211, 73)
            OcrLayout.lineCrop(line(4, 1), 110, 1300) shouldBe TextBox(0, 0, 110, 24)
        }

        @Test
        fun `a line outside the page has no crop`() {
            OcrLayout.lineCrop(line(900, 50), 830, 1300) shouldBe null
        }
    }

    @Nested
    inner class VerticalLettering {

        @Test
        fun `a column of words on its side is vertical`() {
            OcrLayout.isVerticalLettering(listOf(item("A NOTICE FOR THOSE", 5, 514, width = 22, height = 766))) shouldBe
                true
        }

        @Test
        fun `a narrow letter or mark standing alone is not`() {
            OcrLayout.isVerticalLettering(listOf(item("!!", 0, 0, width = 8, height = 30))) shouldBe false
        }

        @Test
        fun `a block with one flat line is not`() {
            OcrLayout.isVerticalLettering(
                listOf(item("A NOTICE FOR THOSE", 5, 514, width = 22, height = 766), item("SERIES", 40, 514)),
            ) shouldBe false
        }

        @Test
        fun `a tall line not three times its width is not`() {
            OcrLayout.isVerticalLettering(listOf(item("WORD", 0, 0, width = 30, height = 80))) shouldBe false
        }
    }

    @Nested
    inner class CanJoin {

        @Test
        fun `joins consecutive lines of one block`() {
            OcrLayout.canJoin(line(0, 0), line(0, 25)) shouldBe true
        }

        @Test
        fun `keeps lines a line apart or more as two blocks`() {
            OcrLayout.canJoin(line(0, 0), line(0, 100)) shouldBe false
            OcrLayout.canJoin(line(0, 0), line(0, 38)) shouldBe false
        }

        @Test
        fun `joins boxes side by side on the same line`() {
            OcrLayout.canJoin(line(0, 0, width = 50), line(60, 0, width = 50)) shouldBe true
        }

        @Test
        fun `keeps boxes apart when the gap on a row passes a line`() {
            OcrLayout.canJoin(line(0, 0, width = 50), line(80, 0, width = 50)) shouldBe false
        }

        @Test
        fun `joins stacked lines centred on one axis`() {
            OcrLayout.canJoin(line(0, 0, width = 200), line(60, 25, width = 80)) shouldBe true
        }

        @Test
        fun `joins stacked lines sharing a left edge`() {
            OcrLayout.canJoin(line(0, 0, width = 200), line(5, 25, width = 60)) shouldBe true
        }

        @Test
        fun `keeps stacked lines sharing no axis apart`() {
            // Close enough for the old rule, but side by side columns: two captions
            OcrLayout.canJoin(line(0, 0, width = 100), line(150, 25, width = 100)) shouldBe false
        }

        @Test
        fun `keeps a heading and its text apart by their heights`() {
            OcrLayout.canJoin(line(0, 0, height = 36), line(0, 40, height = 20)) shouldBe false
        }

        @Test
        fun `measures vertical text a quarter turned`() {
            OcrLayout.canJoin(TextBox(0, 0, 20, 100), TextBox(25, 0, 45, 100)) shouldBe true
            OcrLayout.canJoin(TextBox(0, 0, 20, 100), TextBox(60, 0, 80, 100)) shouldBe false
        }

        @Test
        fun `is symmetric`() {
            val random = Random(20260804)
            repeat(500) {
                val a = TextBox(random.nextInt(0, 500), random.nextInt(0, 500), 0, 0)
                    .let { TextBox(it.left, it.top, it.left + random.nextInt(1, 200), it.top + random.nextInt(1, 60)) }
                val b = TextBox(random.nextInt(0, 500), random.nextInt(0, 500), 0, 0)
                    .let { TextBox(it.left, it.top, it.left + random.nextInt(1, 200), it.top + random.nextInt(1, 60)) }
                OcrLayout.canJoin(a, b) shouldBe OcrLayout.canJoin(b, a)
            }
        }

        @Test
        fun `scales with lettering size rather than absolute pixels`() {
            val small = OcrLayout.canJoin(line(0, 0, 100, 20), line(0, 25, 100, 20))
            val large = OcrLayout.canJoin(line(0, 0, 400, 80), line(0, 100, 400, 80))
            small shouldBe true
            large shouldBe small
        }

        @Test
        fun `survives a zero-height box without dividing by zero`() {
            OcrLayout.canJoin(TextBox(0, 0, 100, 0), line(0, 0))
        }
    }

    @Nested
    inner class Bubbles {

        private fun ink(vararg bubbleOf: Int?, ink: Set<Pair<Int, Int>> = emptySet()) =
            PageInk(emptyList(), bubbleOf.toList(), ink)

        @Test
        fun `lines of one shape join down a column, a line missing between them or not`() {
            fun blocks(vararg items: TextItem) =
                OcrLayout.cluster(items.toList(), TranslationSourceLanguage.ENGLISH, ink(*Array(items.size) { 0 }))
                    .map { it.members }
            blocks(item("ONE", 0, 0), item("OTHER", 0, 25)) shouldBe listOf(listOf(0, 1))
            // On one axis, two lines apart: "It was / a / dream" without its "a"
            blocks(item("IT WAS", 0, 0), item("DREAM", 0, 60)) shouldBe listOf(listOf(0, 1))
            blocks(item("FAR", 0, 0), item("APART", 300, 200)) shouldBe listOf(listOf(0), listOf(1))
        }

        @Test
        fun `two bubbles drawn joined are two utterances`() {
            // Kaze Ch.6 page 8: "HEY, HAIJI-SAN," up right, "IF YOU CONTINUE…" down left
            val lines = listOf(
                TextBox(230, 0, 290, 18),
                TextBox(225, 20, 295, 38),
                TextBox(100, 90, 180, 108),
                TextBox(90, 110, 200, 128),
            ).map { TextItem("WORDS", it) }
            OcrLayout.cluster(lines, TranslationSourceLanguage.ENGLISH, ink(0, 0, 0, 0)).map { it.members } shouldBe
                listOf(listOf(0, 1), listOf(2, 3))
        }

        @Test
        fun `two columns side by side stay apart, a line cut in two on a row does not`() {
            val columns = listOf(0 to 0, 0 to 25, 130 to 0, 130 to 25).map { (x, y) ->
                TextItem(
                    "WORD",
                    TextBox(
                        x,
                        y,
                        x + 100,
                        y + 20,
                    ),
                )
            }
            OcrLayout.cluster(columns, TranslationSourceLanguage.ENGLISH, ink(0, 0, 0, 0)).map { it.members } shouldBe
                listOf(listOf(0, 1), listOf(2, 3))
            val row = columns.take(2) + TextItem("MORE", TextBox(110, 0, 150, 20))
            OcrLayout.cluster(row, TranslationSourceLanguage.ENGLISH, ink(0, 0, 0)).map { it.members } shouldBe
                listOf(listOf(0, 2, 1))
        }

        @Test
        fun `never joins lines of two bubbles, however close`() {
            val items = listOf(item("CLOSE", 0, 0), item("LINES", 0, 25))
            OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH, ink(0, 1)).map { it.members } shouldBe
                listOf(listOf(0), listOf(1))
        }

        @Test
        fun `a word beside a column is no piece of its row`() {
            // "SHE'S CRYING, JUST AS I", and "SEE?" beside its first row
            val column = listOf(item("SHE'S", 50, 0, 60), item("CRYING,", 40, 25, 80), item("JUST AS I", 30, 50, 100))
            val beside = item("SEE?", 130, 0, 60)
            OcrLayout.cluster(column + beside, TranslationSourceLanguage.ENGLISH, ink(0, 0, 0, 0)).map {
                it.text
            } shouldBe
                listOf("SHE'S CRYING, JUST AS I", "SEE?")
            // The rows stand on the axis of both: ML Kit cut one row in two
            val rows = listOf(item("SHE'S", 0, 0, 60), item("CRYING, SO", 10, 25, 130), item("JUST AS I", 25, 50, 100))
            OcrLayout.cluster(rows + item("SEEN", 80, 0, 70), TranslationSourceLanguage.ENGLISH, ink(0, 0, 0, 0))
                .map { it.text } shouldBe listOf("SHE'S SEEN CRYING, SO JUST AS I")
        }

        @Test
        fun `two pieces of one line stay apart however close`() {
            val pieces = listOf(item("OVER", 0, 0, 60), item("MANY", 64, 0, 60))
            fun joined(items: List<TextItem>, vararg bubbleOf: Int?) =
                OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH, ink(*bubbleOf)).size
            val whole = TextBox(0, 0, 124, 20)
            for (bubble in listOf(null, 0)) {
                joined(pieces, bubble, bubble) shouldBe 1
                joined(pieces.map { it.copy(cutFrom = whole) }, bubble, bubble) shouldBe 2
                // Pieces of two lines are not each other's
                joined(
                    listOf(pieces[0].copy(cutFrom = whole), pieces[1].copy(cutFrom = line(0, 90))),
                    bubble,
                    bubble,
                ) shouldBe
                    1
            }
        }

        @Test
        fun `a sentence goes on in the block right under it`() {
            fun texts(items: List<TextItem>, ink: PageInk = PageInk.NONE) =
                OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH, ink).map { it.text }

            // The box of the last row is far too tall for a row of the same text
            fun rows(
                last: String,
            ) = listOf(item("THIS TIME", 0, 0), item(last, 0, 25), item("BEST!!", 0, 50, height = 40))
            texts(rows("IS THE")) shouldBe listOf("THIS TIME IS THE BEST!!")
            texts(rows("IS THE END.")) shouldBe listOf("THIS TIME IS THE END.", "BEST!!")
            // A word a sentence may end with, and lettering twice as large
            texts(rows("GONE")) shouldBe listOf("THIS TIME GONE", "BEST!!")
            // Not to the side, nor two lines further down
            texts(rows("IS THE").dropLast(1) + item("BEST!!", 60, 50, height = 40)) shouldBe
                listOf("THIS TIME IS THE", "BEST!!")
            texts(rows("IS THE").dropLast(1) + item("BEST!!", 0, 85, height = 40)) shouldBe
                listOf("THIS TIME IS THE", "BEST!!")
        }

        @Test
        fun `over a bubble's edge or ink only what cannot be its end goes on`() {
            fun texts(first: String, ink: PageInk) =
                OcrLayout.cluster(
                    listOf(item(first, 0, 0), item("OUS.", 0, 25)),
                    TranslationSourceLanguage.ENGLISH,
                    ink,
                )
                    .map { it.text }
            texts("DANGER-", ink(0, null)) shouldBe listOf("DANGER- OUS.")
            texts("DANGER", ink(0, null)) shouldBe listOf("DANGER", "OUS.")
            texts("DANGER-", ink(null, null, ink = setOf(0 to 1))) shouldBe listOf("DANGER- OUS.")
            texts("DANGER", ink(null, null, ink = setOf(0 to 1))) shouldBe listOf("DANGER", "OUS.")
            // Two bubbles are two texts, whatever the first ends with
            texts("DANGER-", ink(0, 1)) shouldBe listOf("DANGER-", "OUS.")
        }

        @Test
        fun `two lines alone far apart in one shape are two texts`() {
            fun members(below: Int) = OcrLayout.cluster(
                listOf(item("SORRY.", 0, 0), item("I-", 0, below)),
                TranslationSourceLanguage.ENGLISH,
                ink(0, 0),
            ).map { it.members }
            members(below = 60) shouldBe listOf(listOf(0, 1))
            members(below = 90) shouldBe listOf(listOf(0), listOf(1))
        }

        @Test
        fun `never joins a line in a bubble with one outside`() {
            val items = listOf(item("CLOSE", 0, 0), item("LINES", 0, 25))
            OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH, ink(0, null)).map { it.members } shouldBe
                listOf(listOf(0), listOf(1))
        }

        @Test
        fun `keeps lines outside bubbles apart with ink between them`() {
            val items = listOf(item("CLOSE", 0, 0), item("LINES", 0, 25))
            OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH, ink(null, null, ink = setOf(0 to 1)))
                .map { it.members } shouldBe listOf(listOf(0), listOf(1))
        }

        @Test
        fun `does not chain through a grown box`() {
            // A joined to B and B to C, box to box; D is near the union of A and B only
            val items = listOf(item("A", 0, 0), item("B", 0, 25), item("D", 120, 50))
            OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH).map { it.members } shouldBe
                listOf(listOf(0, 1), listOf(2))
        }

        @Test
        fun `layOut maps the bubbles past the dedupe`() {
            val items = listOf(item("SAME", 0, 0), item("SAME", 2, 2), item("OTHER", 0, 25))
            val layout = OcrLayout.layOut(
                items,
                TranslationSourceLanguage.ENGLISH,
                TextBox(0, 0, 10_000, 10_000),
                ink(0, 0, 1),
            )
            layout.blocks.map { it.members } shouldBe listOf(listOf(0), listOf(2))
        }
    }

    @Nested
    inner class Merge {

        private fun merge(
            items: List<TextItem>,
            language: TranslationSourceLanguage = TranslationSourceLanguage.ENGLISH,
        ) = OcrLayout.merge(items, language)

        @Test
        fun `joins the lines of a bubble into one sentence`() {
            val result = merge(
                listOf(
                    item("YOU COULD'VE JUST", 0, 0),
                    item("LEARNED SWORDSMANSHIP", 0, 25),
                    item("INSTEAD...", 0, 50),
                ),
            )
            result.map { it.text } shouldBe listOf("YOU COULD'VE JUST LEARNED SWORDSMANSHIP INSTEAD...")
        }

        @Test
        fun `joins japanese lines without inserting spaces`() {
            val result = merge(
                listOf(item("剣術を", 0, 0), item("習えば", 0, 25)),
                TranslationSourceLanguage.JAPANESE,
            )
            result.map { it.text } shouldBe listOf("剣術を習えば")
        }

        @Test
        fun `joins korean lines with spaces, unlike japanese and chinese`() {
            val result = merge(
                listOf(item("안녕", 0, 0), item("하세요", 0, 25)),
                TranslationSourceLanguage.KOREAN,
            )
            result.map { it.text } shouldBe listOf("안녕 하세요")
        }

        @Test
        fun `keeps two distant bubbles separate`() {
            val result = merge(listOf(item("FIRST", 0, 0), item("SECOND", 0, 400)))
            result.map { it.text } shouldBe listOf("FIRST", "SECOND")
        }

        @Test
        fun `joins a chain through the middle box even when the ends are far apart`() {
            // A and C are 50px apart — too far on their own — but B bridges them
            val result = merge(listOf(item("A", 0, 0), item("B", 0, 25), item("C", 0, 50)))
            result.map { it.text } shouldBe listOf("A B C")
        }

        @Test
        fun `the merged box covers every box it came from`() {
            val result = merge(listOf(item("A", 0, 0, width = 100), item("B", 10, 25, width = 130)))
            result.single().box shouldBe TextBox(0, 0, 140, 45)
        }

        @Test
        fun `orders lines by position, not by the order they arrived in`() {
            val result = merge(listOf(item("THIRD", 0, 50), item("FIRST", 0, 0), item("SECOND", 0, 25)))
            result.map { it.text } shouldBe listOf("FIRST SECOND THIRD")
        }

        /** 20 tall, 24 below the row before, turned by [angle] round (300, 300). */
        private fun leaning(text: String, left: Float, row: Int, length: Float, angle: Double = -14.0): TextItem {
            val turn = Math.toRadians(angle)
            fun at(x: Float, y: Float) = listOf(
                (300 + x * kotlin.math.cos(turn) - y * kotlin.math.sin(turn)).toFloat(),
                (300 + x * kotlin.math.sin(turn) + y * kotlin.math.cos(turn)).toFloat(),
            )
            val top = row * 24f
            val corners = at(left, top) + at(left + length, top) + at(left + length, top + 20) + at(left, top + 20)
            val (xs, ys) = corners.chunked(2).let { points -> points.map { it[0] } to points.map { it[1] } }
            val box = TextBox(xs.min().toInt(), ys.min().toInt(), xs.max().toInt(), ys.max().toInt())
            return TextItem(text, box, corners)
        }

        private fun texts(vararg lines: TextItem, ink: PageInk = PageInk.NONE) =
            OcrLayout.cluster(lines.toList(), TranslationSourceLanguage.ENGLISH, ink).map { it.text }

        @Test
        fun `a short line goes on from a long one that leans, by their level boxes`() {
            val long = leaning("THAT SURPRISED", 0f, row = 0, length = 260f)
            texts(long, leaning("ME...", 110f, row = 1, length = 40f)) shouldBe listOf("THAT SURPRISED ME...")
            // Its own angle is worth little, but not nothing
            texts(long, leaning("ME...", 110f, row = 1, length = 40f, angle = -7.0)).size shouldBe 1
            texts(long, leaning("ME...", 110f, row = 1, length = 40f, angle = 10.0)).size shouldBe 2
            texts(long, leaning("ME...", 110f, row = 3, length = 40f)).size shouldBe 2
            // Of a small lean a short word hardly shows any, a longer one would
            val little = leaning("THAT SURPRISED", 0f, row = 0, length = 260f, angle = -7.0)
            texts(little, leaning("ME...", 110f, row = 1, length = 40f, angle = -1.0)).size shouldBe 1
            texts(long, leaning("ME...", 110f, row = 1, length = 40f, angle = -1.0)).size shouldBe 2
        }

        @Test
        fun `in a bubble a slanted note and level speech are two, handwriting is one`() {
            val bubble = PageInk(emptyList(), listOf(0, 0), emptySet())
            val speech = TextItem("HE IS LATE", TextBox(300, 340, 480, 360))
            val note = leaning("TOTALLY", 20f, row = 0, length = 100f, angle = 20.0)
            texts(note, speech, ink = bubble).size shouldBe 2
            texts(leaning("TOTALLY", 20f, row = 0, length = 100f, angle = 4.0), speech, ink = bubble).size shouldBe 1
            // Both lean, each its own way
            texts(
                leaning("OH HERE!", 0f, row = 0, length = 120f, angle = 9.0),
                leaning("IT IS", 10f, row = 1, length = 100f, angle = -8.0),
                ink = bubble,
            ).size shouldBe 1
        }

        @Test
        fun `orders leaning lines as if they were level`() {
            // Three lines rising to the right: the second is the longest, so by their boxes it starts on the first
            // one's row, and left of it
            val lines = listOf(
                leaning("ONLY A FRIEND", 40f, row = 0, length = 200f),
                leaning("WHO LIVES IN THE SAME", 0f, row = 1, length = 280f),
                leaning("OLD STREET.", 80f, row = 2, length = 120f),
            )
            merge(lines.shuffled(Random(1)), TranslationSourceLanguage.ENGLISH).map { it.text } shouldBe
                listOf("ONLY A FRIEND WHO LIVES IN THE SAME OLD STREET.")
        }

        @Test
        fun `returns a single item unchanged`() {
            val only = item("ALONE", 10, 10)
            merge(listOf(only)) shouldBe listOf(only)
        }

        @Test
        fun `returns empty input unchanged`() {
            merge(emptyList()) shouldBe emptyList()
        }

        @Test
        fun `terminates on heavily overlapping input`() {
            // Every box touches every other. The loop restarts after each
            // merge, so a rule change that stops shrinking the list would hang
            // the reader rather than fail — this is the guard against that.
            val pile = (0 until 60).map { item("X$it", it, it) }
            merge(pile).size shouldBe 1
        }

        @Test
        fun `does not lose text from any box`() {
            val random = Random(20260804)
            repeat(200) {
                val items = (0 until random.nextInt(1, 8)).map {
                    item("W$it", random.nextInt(0, 300), random.nextInt(0, 300))
                }
                val merged = merge(items)
                val words = merged.flatMap { it.text.split(" ") }.filter { it.isNotEmpty() }
                words.sorted() shouldBe items.map { it.text }.sorted()
            }
        }
    }

    @Nested
    inner class Banding {

        @Test
        fun `leaves a region that already fits as one band`() {
            val region = TextBox(0, 0, 800, 1000)
            OcrLayout.splitIntoBands(region, 2560, 160) shouldBe listOf(region)
        }

        @Test
        fun `splits a tall region and covers all of it`() {
            val region = TextBox(0, 0, 800, 6000)
            val bands = OcrLayout.splitIntoBands(region, 2560, 160)
            (bands.size > 1) shouldBe true
            bands.first().top shouldBe 0
            bands.last().bottom shouldBe 6000
            bands.all { it.height <= 2560 } shouldBe true
        }

        @Test
        fun `leaves no gap between bands, so no line can fall through`() {
            val bands = OcrLayout.splitIntoBands(TextBox(0, 0, 800, 6000), 2560, 160)
            bands.zipWithNext().all { (a, b) -> b.top < a.bottom } shouldBe true
        }

        @Test
        fun `keeps the full width of the region`() {
            val bands = OcrLayout.splitIntoBands(TextBox(40, 0, 900, 9000), 2560, 160)
            bands.all { it.left == 40 && it.right == 900 } shouldBe true
        }

        @Test
        fun `terminates even when the overlap swallows the band height`() {
            // A step of zero would loop forever; this pins the guard
            val bands = OcrLayout.splitIntoBands(TextBox(0, 0, 100, 5000), 200, 500)
            (bands.size in 1..5000) shouldBe true
            bands.last().bottom shouldBe 5000
        }
    }

    @Nested
    inner class Deduplication {

        @Test
        fun `drops the same line caught by two overlapping bands`() {
            val first = item("FOR NO REASON", 0, 2400)
            val nearlySame = TextItem("FOR NO REASON", TextBox(2, 2402, 102, 2422))
            OcrLayout.dedupeOverlapping(listOf(first, nearlySame)) shouldBe listOf(first)
        }

        @Test
        fun `keeps the same words when they sit in different places`() {
            val top = item("HUNTER", 0, 0)
            val far = item("HUNTER", 0, 900)
            OcrLayout.dedupeOverlapping(listOf(top, far)) shouldBe listOf(top, far)
        }

        @Test
        fun `keeps different text in the same place`() {
            val a = item("HUNTER", 0, 0)
            val b = item("NOBLE", 0, 0)
            OcrLayout.dedupeOverlapping(listOf(a, b)) shouldBe listOf(a, b)
        }

        @Test
        fun `ignores case when comparing`() {
            val a = item("HUNTER", 0, 0)
            val b = TextItem("hunter", TextBox(1, 1, 101, 21))
            OcrLayout.dedupeOverlapping(listOf(a, b)) shouldBe listOf(a)
        }
    }

    @Nested
    inner class ScriptFallback {

        @Test
        fun `re-reads with latin when a CJK model returned no CJK characters`() {
            // The "swolos manshe" case: the Japanese model fed English
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.JAPANESE, listOf("swolos manshe")) shouldBe
                TranslationSourceLanguage.ENGLISH
        }

        @Test
        fun `keeps the CJK result when it actually contains CJK`() {
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.JAPANESE, listOf("剣術")) shouldBe null
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.KOREAN, listOf("안녕")) shouldBe null
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.CHINESE, listOf("剑术")) shouldBe null
        }

        @Test
        fun `keeps the CJK result when even one block has CJK`() {
            OcrText.fallbackLanguageFor(
                TranslationSourceLanguage.JAPANESE,
                listOf("SFX", "剣術", "!!"),
            ) shouldBe null
        }

        @Test
        fun `re-reads with japanese when the latin model found nothing at all`() {
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.ENGLISH, emptyList()) shouldBe
                TranslationSourceLanguage.JAPANESE
        }

        @Test
        fun `does not re-read when a CJK model found nothing — there is nothing to judge`() {
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.JAPANESE, emptyList()) shouldBe null
        }

        @Test
        fun `does not re-read a latin result that found something`() {
            OcrText.fallbackLanguageFor(TranslationSourceLanguage.ENGLISH, listOf("HELLO")) shouldBe null
        }

        @Test
        fun `recognises every CJK script, not just han`() {
            OcrText.hasCjk("剣") shouldBe true // han
            OcrText.hasCjk("ひらがな") shouldBe true // hiragana
            OcrText.hasCjk("カタカナ") shouldBe true // katakana
            OcrText.hasCjk("한글") shouldBe true // hangul
            OcrText.hasCjk("HELLO") shouldBe false
            OcrText.hasCjk("!?…") shouldBe false
        }
    }

    @Nested
    inner class ReplacedBy {

        // The bubble at 100..300 x 100..200, and the same bubble re-selected
        // by a slightly different drag
        private val first = TextBox(100, 100, 300, 200)
        private val retry = TextBox(90, 95, 310, 210)

        @Test
        fun `a repeat of the same bubble replaces the previous attempt`() {
            // This is the stacking bug: retrying a translation drew a new
            // block over the old one, the old text ghosting through behind it
            OcrLayout.replacedBy(first, retry) shouldBe true
        }

        @Test
        fun `a different bubble on the same page does not evict the first`() {
            val other = TextBox(400, 500, 600, 600)
            OcrLayout.replacedBy(first, other) shouldBe false
        }

        @Test
        fun `a neighbouring bubble touching the edge is not a repeat`() {
            // Shares a 20px strip — a sliver, not a re-selection
            val neighbour = TextBox(280, 100, 480, 200)
            OcrLayout.replacedBy(first, neighbour) shouldBe false
        }

        @Test
        fun `a small block inside a full-page selection is replaced`() {
            // Long-press translates the whole screen; every earlier
            // per-bubble block is being re-read and must yield
            val page = TextBox(0, 0, 1080, 2400)
            OcrLayout.replacedBy(first, page) shouldBe true
        }
    }

    @Nested
    inner class LayOut {

        private val everywhere = TextBox(0, 0, 10_000, 10_000)

        @Test
        fun `cluster keeps which lines made each block, in reading order`() {
            val items = listOf(item("WORLD", 0, 25), item("ELSEWHERE", 500, 0), item("HELLO", 0, 0))
            val clusters = OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH)
            clusters.map { it.members to it.text } shouldBe listOf(
                listOf(2, 0) to "HELLO WORLD",
                listOf(1) to "ELSEWHERE",
            )
        }

        @Test
        fun `merge is cluster without the members`() {
            val items = listOf(item("A LINE", 0, 0), item("NEXT ONE", 0, 25), item("APART", 0, 300))
            OcrLayout.merge(items, TranslationSourceLanguage.ENGLISH) shouldBe
                OcrLayout.cluster(items, TranslationSourceLanguage.ENGLISH).map { TextItem(it.text, it.box) }
        }

        @Test
        fun `block members index the lines given, past the dedupe`() {
            val items = listOf(item("SAME", 0, 0), item("SAME", 2, 2), item("BELOW", 0, 25))
            val layout = OcrLayout.layOut(items, TranslationSourceLanguage.ENGLISH, everywhere)
            layout.deduped shouldBe listOf(0, 2)
            layout.blocks.map { it.members } shouldBe listOf(listOf(0, 2))
        }

        @Test
        fun `rows evenly spaced are one text however tall their boxes`() {
            // 24 apart, 12 and 20 tall
            fun row(text: String, middle: Int, height: Int, left: Int = 50) = TextItem(
                text,
                TextBox(left, middle - height / 2, left + 100, middle + height / 2),
            )
            val rows = listOf(row("ONE", 100, 20), row("TWO", 124, 12), row("THREE", 148, 12), row("FOUR", 172, 12))
            OcrLayout.cluster(rows, TranslationSourceLanguage.ENGLISH).map { it.text } shouldBe
                listOf("ONE TWO THREE FOUR")
            // Two alone say nothing, nor do three at uneven distances, or on another axis
            OcrLayout.cluster(rows.takeLast(2), TranslationSourceLanguage.ENGLISH) shouldHaveSize 2
            val uneven = listOf(row("ONE", 100, 12), row("TWO", 124, 12), row("THREE", 143 + 11, 12))
            OcrLayout.cluster(uneven, TranslationSourceLanguage.ENGLISH) shouldHaveSize 3
            val askew = listOf(row("ONE", 100, 12), row("TWO", 124, 12), row("THREE", 148, 12, left = 90))
            OcrLayout.cluster(askew, TranslationSourceLanguage.ENGLISH) shouldHaveSize 3
        }

        @Test
        fun `columns close together stay apart, the pieces of a row do not`() {
            val left = listOf(item("A", 0, 0), item("B", 0, 25))
            val right = listOf(item("C", 113, 0), item("D", 113, 25))
            OcrLayout.cluster(left + right, TranslationSourceLanguage.ENGLISH).map { it.text } shouldBe
                listOf("A B", "C D")
            OcrLayout.cluster(left + right.take(1), TranslationSourceLanguage.ENGLISH).map { it.text } shouldBe
                listOf("A C B")
        }

        @Test
        fun `skips blocks outside the selection and without letters, after merging`() {
            val items =
                listOf(item("FIRST LINE", 0, 0), item("SECOND", 0, 25), item("!!", 0, 300), item("FAR", 900, 900))
            val layout = OcrLayout.layOut(items, TranslationSourceLanguage.ENGLISH, TextBox(0, 30, 200, 400))
            layout.blocks.map { it.text } shouldBe listOf("FIRST LINE SECOND", "!!", "FAR")
            layout.skipped shouldBe listOf(null, "no letters", "outside the selection")
            layout.kept shouldBe listOf(0)
        }

        @Test
        fun `skips a block no reader is sure of, unless it is in a bubble or has a better line`() {
            val noise = item("OLDATO", 0, 0).copy(isDoubtful = true)
            fun skipped(items: List<TextItem>, ink: PageInk = PageInk.NONE) =
                OcrLayout.layOut(items, TranslationSourceLanguage.ENGLISH, everywhere, ink).skipped
            skipped(listOf(noise)) shouldBe listOf("ink of the drawing")
            skipped(listOf(noise, item("A LINE", 0, 25))) shouldBe listOf(null)
            skipped(listOf(noise), PageInk(emptyList(), listOf(0), emptySet())) shouldBe listOf(null)
        }

        @Test
        fun `skips the blocks past the cap`() {
            val items = (0 until OcrLayout.MAX_BLOCKS_PER_SELECTION + 2).map { item("BLOCK", 0, it * 100) }
            val layout = OcrLayout.layOut(items, TranslationSourceLanguage.ENGLISH, everywhere)
            layout.kept.size shouldBe OcrLayout.MAX_BLOCKS_PER_SELECTION
            layout.skipped.takeLast(2) shouldBe listOf("over the block limit", "over the block limit")
        }

        @Test
        fun `intersects as Rect does, touching edges apart`() {
            TextBox(0, 0, 10, 10).intersects(TextBox(10, 0, 20, 10)) shouldBe false
            TextBox(0, 0, 10, 10).intersects(TextBox(9, 9, 20, 20)) shouldBe true
        }
    }
}
