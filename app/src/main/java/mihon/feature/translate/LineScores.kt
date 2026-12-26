package mihon.feature.translate

import kotlin.math.exp
import kotlin.math.ln

/** What a line recognizer read, and how sure it was: the mean probability of the characters it kept. */
data class LineReading(val text: String, val confidence: Float)

/**
 * What a recognizer thinks of a line: for each of its [steps], left to right,
 * the log-probability of every character of [ALPHABET], after the blank at 0.
 * Both recognizers give theirs over this one alphabet, so a text can be asked
 * of either ([logProbability]). Android-free, covered by `LineScoresTest`.
 */
class LineScores(val steps: Int, private val logs: FloatArray) {

    init {
        require(logs.size == steps * CLASSES) { "${logs.size} scores for $steps steps" }
    }

    /** The log-probability of class [index] (0 the blank, then [ALPHABET]) at [step]. */
    operator fun get(step: Int, index: Int): Float = logs[step * CLASSES + index]

    /** A character the best path keeps, and the step it stands at. */
    class Kept(val char: Char, val step: Int)

    /** The best class of each step, without blanks and repeats (greedy CTC decoding). */
    val kept: List<Kept> by lazy {
        buildList {
            var previous = BLANK
            for (step in 0 until steps) {
                val best = bestAt(step)
                if (best != BLANK && best != previous) add(Kept(ALPHABET[best - 1], step))
                previous = best
            }
        }
    }

    /** The best path as text, with the mean probability of the characters kept. */
    val best: LineReading by lazy {
        val sure = kept.sumOf { exp(this[it.step, bestAt(it.step)].toDouble()) }
        LineReading(
            text = kept.joinToString("") { it.char.toString() }.trim(),
            confidence = if (kept.isEmpty()) 0f else (sure / kept.size).toFloat(),
        )
    }

    private fun bestAt(step: Int): Int {
        var best = 0
        for (index in 1 until CLASSES) if (this[step, index] > this[step, best]) best = index
        return best
    }

    /**
     * How likely the line says [text], as a logarithm: the sum over every way
     * its characters and blanks can fall on the steps (the CTC forward
     * algorithm), not only the best one. Characters outside [ALPHABET] are left
     * out. Minus infinity when the text cannot fit the steps.
     */
    fun logProbability(text: String): Double {
        // Blank, character, blank, character … blank
        val characters = text.mapNotNull { char -> indexOf(char).takeIf { it > 0 } }
        val path = IntArray(2 * characters.size + 1) { if (it % 2 == 0) BLANK else characters[it / 2] }
        if (steps == 0) return if (path.size == 1) 0.0 else Double.NEGATIVE_INFINITY

        // In probabilities, scaled back to a sum of 1 at each step: adding
        // logarithms would take an exp and a log for every cell
        var reached = DoubleArray(path.size)
        var next = DoubleArray(path.size)
        var total = 0.0
        for (step in 0 until steps) {
            var sum = 0.0
            for (at in path.indices) {
                val before = if (step == 0) {
                    if (at < 2) 1.0 else 0.0
                } else {
                    var ways = reached[at]
                    if (at > 0) ways += reached[at - 1]
                    // Straight from one character to a different one, no blank between
                    if (at > 1 && path[at] != BLANK && path[at] != path[at - 2]) ways += reached[at - 2]
                    ways
                }
                next[at] = if (before == 0.0) 0.0 else before * exp(this[step, path[at]].toDouble())
                sum += next[at]
            }
            if (sum == 0.0) return Double.NEGATIVE_INFINITY
            for (at in next.indices) next[at] /= sum
            total += ln(sum)
            val swap = reached
            reached = next
            next = swap
        }
        val end = reached.last() + if (path.size > 1) reached[path.size - 2] else 0.0
        return if (end == 0.0) Double.NEGATIVE_INFINITY else total + ln(end)
    }

    companion object {
        const val BLANK = 0

        /** The characters a line may hold: ASCII, and the quotes and dashes lettering uses. */
        val ALPHABET: List<Char> = ('!'..'~') + listOf(' ', '“', '”', '‘', '’', '—', '–')

        /** The blank and [ALPHABET]. */
        val CLASSES = ALPHABET.size + 1

        private val INDEX: Map<Char, Int> = ALPHABET.withIndex().associate { (index, char) -> char to index + 1 }

        /** Where [char] stands among the classes; 0 when it is not in [ALPHABET]. */
        fun indexOf(char: Char): Int = INDEX[char] ?: 0

        /**
         * Bump when a recognizer, what it is fed (the crop, the resize), or how a
         * line's text is chosen changes. The regression fixtures store the
         * readings under this number and the replay refuses another; read the
         * page images again in the same commit (`processes/verify.md`).
         */
        const val READINGS_VERSION = 24

        /** From raw scores of [steps] × [CLASSES] ([value]): a softmax over the alphabet at each step. */
        inline fun fromLogits(steps: Int, value: (step: Int, index: Int) -> Float): LineScores {
            val logs = FloatArray(steps * CLASSES)
            for (step in 0 until steps) {
                var top = Float.NEGATIVE_INFINITY
                for (index in 0 until CLASSES) {
                    val score = value(step, index)
                    logs[step * CLASSES + index] = score
                    if (score > top) top = score
                }
                var sum = 0.0
                for (index in 0 until CLASSES) sum += exp((logs[step * CLASSES + index] - top).toDouble())
                val scale = top + ln(sum).toFloat()
                for (index in 0 until CLASSES) logs[step * CLASSES + index] -= scale
            }
            return LineScores(steps, logs)
        }

        /** From probabilities over a wider alphabet: what [value] gives of ours, made to add up to 1. */
        inline fun fromProbabilities(steps: Int, value: (step: Int, index: Int) -> Float): LineScores {
            val logs = FloatArray(steps * CLASSES)
            for (step in 0 until steps) {
                var sum = 0.0
                for (index in 0 until CLASSES) {
                    val share = value(step, index).coerceAtLeast(LEAST)
                    logs[step * CLASSES + index] = share
                    sum += share
                }
                for (index in 0 until CLASSES) {
                    logs[step * CLASSES + index] = ln(logs[step * CLASSES + index] / sum).toFloat()
                }
            }
            return LineScores(steps, logs)
        }

        @PublishedApi
        internal const val LEAST = 1e-9f
    }
}
