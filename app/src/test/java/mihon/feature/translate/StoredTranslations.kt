package mihon.feature.translate

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Translations a provider gave for the set's blocks, kept outside git
 * ([RegressionSet.storedTranslations]) so the score replays without the
 * network. Filled by [LiveTranslationRun]. [StoredTranslation.source] is the
 * text as sent: [OcrText.normalizeForTranslation] of the repaired block.
 */
@Serializable
data class StoredTranslations(val version: Int = 1, val entries: List<StoredTranslation> = emptyList()) {

    fun providers(): List<String> = entries.map { it.provider }.distinct()

    /** [provider]'s translations from [from] to [to], by the text as sent. */
    fun of(provider: String, from: String, to: String): Map<String, String> =
        entries.filter { it.provider == provider && it.from == from && it.to == to }
            .associate { it.source to it.translation }

    /** These entries in place of any older ones for the same provider, languages and text. */
    fun with(added: List<StoredTranslation>): StoredTranslations {
        val keys = added.map { it.key }.toSet()
        return copy(entries = (entries.filterNot { it.key in keys } + added).sortedWith(ORDER))
    }

    fun save(file: File) {
        file.writeText(json.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }
        private val ORDER = compareBy<StoredTranslation>({ it.provider }, { it.from }, { it.to }, { it.source })

        fun load(file: File): StoredTranslations =
            if (file.exists()) json.decodeFromString(serializer(), file.readText()) else StoredTranslations()
    }
}

@Serializable
data class StoredTranslation(
    val provider: String,
    val from: String,
    val to: String,
    val source: String,
    val translation: String,
    /** The day it was asked, `yyyy-MM-dd`. */
    val date: String,
) {
    val key get() = listOf(provider, from, to, source)
}
