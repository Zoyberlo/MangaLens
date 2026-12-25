package mihon.feature.translate

import java.io.File
import java.io.IOException

/**
 * What was found out about this phone's graphics chip, model by model, kept in [file] until the [phone] changes:
 * the app's version or the phone's system. It lies beside the programs the chip's driver made, so that
 * both go together. Android-free, covered by `ChipVerdictsTest`.
 *
 * One [failed] trial is no refusal yet: the phone may have been hot, its screen off or its memory full. Three in a
 * row are. A driver may also take the whole app down, and no `catch` helps then. So it is written down that a
 * model is about to be tried ([begin]), and if nothing came of that twice in a row, it is left alone for some
 * days. No longer, for it may have been the user who closed the app both times while the first, slow load ran.
 */
internal class ChipVerdicts(
    private val file: File,
    private val phone: String,
    private val today: () -> Long = { System.currentTimeMillis() / DAY_MS },
) {

    /** [failures] and [begun] in a row; [lastBegun]: which day it was last; [why] the last one failed. */
    private data class Verdict(
        val hasPassed: Boolean = false,
        val failures: Int = 0,
        val begun: Int = 0,
        val lastBegun: Long = 0,
        val why: String = "",
    )

    private val verdicts: MutableMap<String, Verdict> = try {
        val lines = file.takeIf(File::exists)?.readLines().orEmpty()
        if (lines.firstOrNull() == phone) lines.drop(1).mapNotNull(::parsed).toMap(mutableMapOf()) else mutableMapOf()
    } catch (e: IOException) {
        mutableMapOf()
    }

    /** Why [model] is not used here, or null. */
    @Synchronized
    fun refusal(model: String): String? {
        val verdict = verdicts[model] ?: return null
        return when {
            verdict.begun >= MOST_ENDS && today() - verdict.lastBegun < DAYS_ALONE -> "the app ended while it was tried"
            verdict.failures >= MOST_FAILURES -> verdict.why
            else -> null
        }
    }

    /** Whether [model] was as good as the processor's the last time, and quicker once. */
    @Synchronized
    fun hasPassed(model: String): Boolean = verdicts[model]?.hasPassed == true

    /** [model] is about to be loaded: known on the disk before anything can go wrong. */
    @Synchronized
    fun begin(model: String) = change(model) { it.copy(begun = it.begun + 1, lastBegun = today()) }

    @Synchronized
    fun passed(model: String) = change(model) { Verdict(hasPassed = true) }

    @Synchronized
    fun failed(model: String, why: String) =
        change(model) { Verdict(failures = it.failures + 1, why = why.replace(Regex("\\s+"), " ")) }

    private fun change(model: String, by: (Verdict) -> Verdict) {
        verdicts[model] = by(verdicts[model] ?: Verdict())
        try {
            file.parentFile?.mkdirs()
            val lines = verdicts.map { (name, now) ->
                "$name ${now.hasPassed} ${now.failures} ${now.begun} ${now.lastBegun} ${now.why}"
            }
            file.writeText((listOf(phone) + lines).joinToString("\n"))
        } catch (e: IOException) {
            // No room on the disk: it is tried anew at the next start
        }
    }

    private fun parsed(line: String): Pair<String, Verdict>? {
        val words = line.split(' ', limit = 6)
        if (words.size < 6) return null
        val (model, hasPassed, failures, begun, lastBegun) = words
        return model to Verdict(
            hasPassed.toBoolean(),
            failures.toIntOrNull() ?: 0,
            begun.toIntOrNull() ?: 0,
            lastBegun.toLongOrNull() ?: 0,
            why = words[5],
        )
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val MOST_ENDS = 2
        const val DAYS_ALONE = 3
        const val MOST_FAILURES = 3
    }
}
