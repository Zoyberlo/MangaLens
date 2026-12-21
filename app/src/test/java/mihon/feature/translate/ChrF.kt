package mihon.feature.translate

/**
 * chrF and chrF++ (Popović, 2015 and 2017), ported from sacrebleu 2.x
 * (`sacrebleu/metrics/chrf.py`, `helpers.py`). Character n-grams of orders
 * 1..[charOrder] over the text with its whitespace removed, plus word n-grams
 * of orders 1..[wordOrder] over the words with one leading or trailing
 * punctuation mark split off. The score is the F-beta of precision and recall
 * averaged over the orders that both sides have (or, with [epsSmoothing], the
 * mean of each order's F-beta), times 100. chrF++ is [wordOrder] = 2.
 * [lowercase] lowercases both sides first, as sacrebleu's `lowercase=True`.
 *
 * A corpus score sums every segment's counts before computing; a sentence
 * score is one segment. One reference per segment. `ChrFTest` holds the
 * values sacrebleu's own tests expect, and chrF++ values from sacrebleu 2.4.3.
 */
class ChrF(
    private val charOrder: Int = 6,
    private val wordOrder: Int = 2,
    private val beta: Double = 2.0,
    private val whitespace: Boolean = false,
    private val epsSmoothing: Boolean = false,
    private val lowercase: Boolean = false,
) {

    private val order = charOrder + wordOrder

    fun sentence(hypothesis: String, reference: String): Double = score(statistics(hypothesis, reference))

    fun corpus(hypotheses: List<String>, references: List<String>): Double {
        require(hypotheses.size == references.size) { "one reference per hypothesis" }
        val total = LongArray(3 * order)
        hypotheses.zip(references).forEach { (hypothesis, reference) ->
            statistics(hypothesis, reference).forEachIndexed { index, value -> total[index] += value }
        }
        return score(total)
    }

    /** Per order: n-grams in the hypothesis, in the reference, and matched. */
    private fun statistics(hypothesis: String, reference: String): LongArray {
        val hyp = ngrams(if (lowercase) hypothesis.lowercase() else hypothesis)
        val ref = ngrams(if (lowercase) reference.lowercase() else reference)
        val stats = LongArray(3 * order)
        for (i in 0 until order) {
            var hypCount = 0L
            var matched = 0L
            for ((gram, count) in hyp[i]) {
                hypCount += count
                ref[i][gram]?.let { matched += minOf(count, it) }
            }
            // As sacrebleu: no hits counted when the reference has none of this order
            stats[3 * i] = if (ref[i].isEmpty()) 0 else hypCount
            stats[3 * i + 1] = ref[i].values.sum().toLong()
            stats[3 * i + 2] = matched
        }
        return stats
    }

    private fun ngrams(text: String): List<Map<String, Int>> {
        val line = if (whitespace) text else text.filterNot { it.isWhitespace() }
        val points = line.codePoints().toArray()
        val characters = (1..charOrder).map { n ->
            (0..points.size - n).map { String(points, it, n) }.groupingBy { it }.eachCount()
        }
        val words = words(text)
        val wordGrams = (1..wordOrder).map { n ->
            (0..words.size - n).map { words.subList(it, it + n).joinToString(" ") }.groupingBy { it }.eachCount()
        }
        return characters + wordGrams
    }

    /** sacrebleu's `_remove_punctuation`: a word longer than one character loses one punctuation mark, end first. */
    private fun words(text: String): List<String> = text.split(WHITESPACE).filter { it.isNotEmpty() }.flatMap { word ->
        when {
            word.codePointCount(0, word.length) == 1 -> listOf(word)
            word.last() in PUNCTUATION -> listOf(word.dropLast(1), word.takeLast(1))
            word.first() in PUNCTUATION -> listOf(word.take(1), word.drop(1))
            else -> listOf(word)
        }
    }

    private fun score(statistics: LongArray): Double {
        val factor = beta * beta
        var sum = 0.0
        var averagePrecision = 0.0
        var averageRecall = 0.0
        var effectiveOrder = 0
        for (i in 0 until order) {
            val hyp = statistics[3 * i]
            val ref = statistics[3 * i + 1]
            val matched = statistics[3 * i + 2]
            val precision = if (hyp > 0) matched.toDouble() / hyp else EPS
            val recall = if (ref > 0) matched.toDouble() / ref else EPS
            val denominator = factor * precision + recall
            sum += if (denominator > 0) (1 + factor) * precision * recall / denominator else EPS
            if (hyp > 0 && ref > 0) {
                averagePrecision += precision
                averageRecall += recall
                effectiveOrder++
            }
        }
        if (epsSmoothing) return 100 * sum / order
        if (effectiveOrder == 0) return 0.0
        averagePrecision /= effectiveOrder
        averageRecall /= effectiveOrder
        if (averagePrecision + averageRecall == 0.0) return 0.0
        return 100 * (1 + factor) * averagePrecision * averageRecall / (factor * averagePrecision + averageRecall)
    }

    private companion object {
        const val EPS = 1e-16

        // Python's str.split(): any Unicode whitespace
        val WHITESPACE = Regex("""(?U)\s+""")
        const val PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    }
}
