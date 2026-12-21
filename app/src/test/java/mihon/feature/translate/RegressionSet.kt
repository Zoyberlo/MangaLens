package mihon.feature.translate

import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.TranslationTrace
import java.io.File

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

    /** The language every reference is in. */
    const val TARGET = "uk"

    val fixtures: List<Pair<String, TranslationTrace>> by lazy {
        fixtureFolder.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
            .map {
                it.nameWithoutExtension to FixtureJson.decodeFromString(TranslationTrace.serializer(), it.readText())
            }
    }

    val words: WordFilter by lazy {
        File("src/main/assets/${EnglishLexicon.ASSET}").bufferedReader().useLines { WordFilter.build(it) }
    }
}
