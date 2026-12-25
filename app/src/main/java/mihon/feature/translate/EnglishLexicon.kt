package mihon.feature.translate

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * "Is this an English word?", answered offline.
 *
 * The recognizer's mistakes on comic lettering are *systematic* — this font
 * turns L into V and R into Z — so both recognition passes make the same
 * mistake and agree with each other. Nothing about the shape of "VEARN" says it
 * is wrong; only knowing that no such word exists does.
 *
 * All this class does is feed the asset to [WordFilter]; the logic worth
 * testing lives there, where a test can reach it without a device.
 */
@Inject
@SingleIn(AppScope::class)
class EnglishLexicon(private val context: Context) {

    private val filter by lazy { load(ASSET) }
    private val common by lazy { load(COMMON_ASSET, ::commonWords) }
    private val frequent by lazy { load(COMMON_ASSET, ::frequentWords) }

    /** What a word costs a line's reading, by both lists. */
    val costs = WordCosts(
        common = ::isCommon,
        listed = ::contains,
        frequent = { frequent?.contains(it) == true },
        startsCommon = ::startsCommonWord,
        sounds = SoundWords(::soundWords),
    )

    private fun soundWords(): Set<String> = try {
        context.assets.open(SoundWords.ASSET).bufferedReader().useLines { it.toSet() }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Word list ${SoundWords.ASSET} unavailable; sounds are translated" }
        emptySet()
    }

    /** A sound's Ukrainian name, by [SoundWords.UKRAINIAN_ASSET]. */
    private val ukrainianSounds by lazy {
        try {
            context.assets.open(SoundWords.UKRAINIAN_ASSET).bufferedReader().useLines { lines ->
                lines.map { it.split('\t') }.filter { it.size == 2 }.associate { (word, name) -> word to name }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Word list ${SoundWords.UKRAINIAN_ASSET} unavailable; sounds are asked for" }
            emptyMap()
        }
    }

    /** [text], when it is nothing but sounds, with their names in the language [to]; null when they are not known. */
    fun soundsIn(to: String, text: String): String? =
        if (to == "uk") costs.sounds.named(text, ukrainianSounds) else null

    private val starts = ConcurrentHashMap<String, Boolean>()

    /** Reads the list through, once for each [part]: a filter can't tell, and few rows of a page ask. */
    private fun startsCommonWord(part: String): Boolean = starts.getOrPut(part) { isStartOfCommonWord(part) }

    private fun isStartOfCommonWord(part: String): Boolean = try {
        context.assets.open(COMMON_ASSET).bufferedReader().useLines { startsWord(it, part) }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Word list $COMMON_ASSET unavailable" }
        false
    }

    /** True when [word] is (probably) an English word; false is certain. */
    fun contains(word: String): Boolean = filter?.contains(word) == true

    /** [contains], or null without the list: then no word at all would be English. */
    val check: ((String) -> Boolean)? get() = filter?.let { it::contains }

    /** True when [word], in lower case, is an everyday one: no name, and no garble. */
    fun isCommon(word: String): Boolean = common?.contains(word) == true

    /** Builds the filter off the critical path; safe to call repeatedly. */
    fun preload() {
        filter
        common
        frequent
    }

    private fun load(asset: String, words: (Sequence<String>) -> Sequence<String> = { it }): WordFilter? = try {
        context.assets.open(asset).bufferedReader().useLines { WordFilter.build(words(it)) }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Word list $asset unavailable; word checks disabled" }
        null
    }

    companion object {
        /**
         * Plain text on purpose. A `.gz` asset is silently unpacked at build
         * time — the APK ends up holding `english_words.txt` while the code
         * asks for `english_words.txt.gz`, and the lexicon fails to open with
         * no symptom beyond word checks quietly answering "no" to everything.
         * The APK compresses it anyway: 4.2 MB down to 1.4 MB.
         */
        const val ASSET = "english_words.txt"

        /**
         * The everyday words of English (SCOWL up to size 60, with contractions
         * and a few spoken words): [ASSET] holds "andi" and "zo", so it cannot
         * tell a likely word from a garble. A "+" after a word marks the more
         * frequent ones (up to size 35).
         */
        const val COMMON_ASSET = "common_words.txt"

        internal fun commonWords(lines: Sequence<String>) = lines.map { it.removeSuffix("+") }

        internal fun frequentWords(lines: Sequence<String>) =
            lines.filter { it.endsWith('+') }.map { it.removeSuffix("+") }

        internal fun startsWord(lines: Sequence<String>, part: String) =
            commonWords(lines).any { it.length >= part.length + 2 && it.startsWith(part) }
    }
}
