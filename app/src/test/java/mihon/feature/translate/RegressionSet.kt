package mihon.feature.translate

import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toTextBox
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.File
import javax.imageio.ImageIO

/**
 * Where the regression set lives, for the tests that score it. Paths are
 * relative to the module, the unit tests' working directory.
 * Spec: `.agent/specs/translation-regression-set.md`.
 */
object RegressionSet {

    /** The fixtures: geometry, text and captured translations, in git. */
    val fixtureFolder = File("src/test/resources/translation-fixtures")

    /** Page images, references and stored translations: gitignored, other people's work. */
    val pageFolder = File("src/test/translation-pages")

    /** The reference Ukrainian translations, one per expected block ([TranslationScore.parseReferences]). */
    val references = File(pageFolder, "references-uk.txt")

    /** Translations from providers, so the score replays without the network ([StoredTranslations]). */
    val storedTranslations = File(pageFolder, "translations.json")

    /**
     * A fixture's page image, as `javax.imageio` can read it: a PNG first, so a
     * WebP page (which ImageIO cannot read) works through a PNG copy beside it.
     * Null when the image is not here, as in CI.
     */
    fun pageImage(name: String): File? =
        listOf("png", "jpg", "jpeg", "gif").map { File(pageFolder, "$name.$it") }.firstOrNull { it.exists() }

    /**
     * A page image with its own levels, as the phone's decoder gives them.
     * `getRGB` of a picture stored in grey does not: Java takes grey for a linear
     * colour space and brightens it on the way.
     */
    fun read(file: File): BufferedImage {
        val image = ImageIO.read(file)
        if (image.raster.numBands != 1 || image.colorModel is IndexColorModel) return image
        val levels = image.raster.getSamples(0, 0, image.width, image.height, 0, null as IntArray?)
        val bits = image.colorModel.getComponentSize(0)
        val own = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        for (index in levels.indices) levels[index] = levels[index] * 255 / ((1 shl bits) - 1) * 0x010101
        own.setRGB(0, 0, image.width, image.height, levels, 0, image.width)
        return own
    }

    /** The language every reference is in. */
    const val TARGET = "uk"

    /** The fixtures as they are in git, bubble data as stored. */
    val storedFixtures: List<Pair<String, TranslationTrace>> by lazy {
        fixtureFolder.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
            .map {
                it.nameWithoutExtension to FixtureJson.decodeFromString(TranslationTrace.serializer(), it.readText())
            }
    }

    /**
     * [BubbleDetector] run again on each page image that is here, by fixture
     * name. The stored bubble data is only a cache of this: CI, with no
     * images, has nothing else.
     */
    val recomputedInk: Map<String, PageInk> by lazy {
        storedFixtures.mapPages { (name, trace) ->
            pageImage(name)?.let { name to inkFromImage(trace, read(it)) }
        }.filterNotNull().toMap()
    }

    /**
     * What every score reads: the stored fixtures, with the bubble data
     * recomputed from the page image wherever it is here, so a number reported
     * from this machine never rests on a stale cache.
     */
    val fixtures: List<Pair<String, TranslationTrace>> by lazy {
        storedFixtures.map { (name, trace) -> name to (recomputedInk[name]?.let(trace::withInk) ?: trace) }
    }

    /** The bubbles on [image] around [trace]'s lines, read from the region the app reads. */
    fun inkFromImage(trace: TranslationTrace, image: BufferedImage): PageInk =
        BubbleDetector.detect(lumaOf(trace, image), trace.lines.map { it.area.toTextBox() })

    /** The grey levels of the region `PageTranslator` decodes around [trace]'s selection. */
    fun lumaOf(trace: TranslationTrace, image: BufferedImage): Luma {
        val region = BubbleDetector.paddedRegion(trace.selection.toTextBox(), image.width, image.height)
        return Luma.fromRows(region.left, region.top, region.width, region.height) { y, row ->
            image.getRGB(region.left, region.top + y, region.width, 1, row, 0, region.width)
        }
    }

    val words: WordFilter by lazy { wordList(EnglishLexicon.ASSET) }

    /** The everyday words: what the text sent to a translator is tidied by. */
    val commonWords: WordFilter by lazy { wordList(EnglishLexicon.COMMON_ASSET, EnglishLexicon::commonWords) }

    /** What a word costs a reading, by the app's own lists. */
    val costs: WordCosts by lazy {
        WordCosts(
            common = commonWords::contains,
            listed = words::contains,
            frequent = wordList(EnglishLexicon.COMMON_ASSET, EnglishLexicon::frequentWords)::contains,
            startsCommon = { part ->
                File("src/main/assets/${EnglishLexicon.COMMON_ASSET}").useLines { EnglishLexicon.startsWord(it, part) }
            },
            sounds = SoundWords { File("src/main/assets/${SoundWords.ASSET}").readLines().toSet() },
        )
    }

    /** [text] as the app sends it to a translator. */
    fun asSent(text: String) = OcrText.normalizeForTranslation(text, commonWords::contains)

    private fun wordList(asset: String, words: (Sequence<String>) -> Sequence<String> = { it }): WordFilter =
        File("src/main/assets/$asset").bufferedReader().useLines { WordFilter.build(words(it)) }
}
