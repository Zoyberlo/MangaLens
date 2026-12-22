package mihon.feature.translate

import kotlin.math.exp

/** What a line recognizer read, and how sure it was: the mean probability of the characters it kept. */
data class LineReading(val text: String, val confidence: Float)

/**
 * Greedy CTC decoding, shared by both line recognizers. Android-free, covered
 * by `CtcDecoderTest`.
 */
object CtcDecoder {

    /**
     * Bump when a recognizer, what it is fed (the line crop, the resize) or
     * this decoding changes. The regression fixtures store both recognizers'
     * readings under this number and the replay refuses another; read the page
     * images again in the same commit (`processes/verify.md`).
     */
    const val READINGS_VERSION = 1

    /**
     * The best class of each of [steps], without blanks and repeats. Only
     * [classes] are looked at, which is how a model with 19,685 characters is
     * held to English ones; the first is the blank. [value] is the model's
     * number for a step and a class: a probability, or with [logits] a raw
     * score that a softmax over [classes] turns into one.
     */
    inline fun decode(
        steps: Int,
        classes: IntArray,
        logits: Boolean,
        value: (step: Int, classIndex: Int) -> Float,
        label: (position: Int) -> Char?,
    ): LineReading {
        val text = StringBuilder()
        var sum = 0.0
        var kept = 0
        var previous = 0
        for (step in 0 until steps) {
            var best = 0
            var bestValue = value(step, classes[0])
            for (position in 1 until classes.size) {
                val candidate = value(step, classes[position])
                if (candidate > bestValue) {
                    best = position
                    bestValue = candidate
                }
            }
            if (best != 0 && best != previous) {
                sum += if (logits) {
                    // softmax(best) = 1 / sum of e^(x - best)
                    var total = 0.0
                    for (index in classes) total += exp((value(step, index) - bestValue).toDouble())
                    1 / total
                } else {
                    bestValue.toDouble()
                }
                kept++
                label(best)?.let(text::append)
            }
            previous = best
        }
        return LineReading(text.toString().trim(), if (kept == 0) 0f else (sum / kept).toFloat())
    }
}
