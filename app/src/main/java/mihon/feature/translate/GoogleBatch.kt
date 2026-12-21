package mihon.feature.translate

/**
 * How a page's texts travel to Google in as few requests as possible: joined
 * with a newline, which Google keeps, and split back by it. Android-free;
 * covered by `GoogleBatchTest`.
 *
 * One request per block cost a page of ten blocks three seconds, four at a
 * time and ~0.6 s a wave; the whole page in one request takes ~0.3 s. Checked
 * against `translate_a/single?client=gtx` on 2026-12-21: ten blocks came back
 * as ten lines with the same translations as one by one, a sentence cut
 * across two blocks included.
 */
object GoogleBatch {

    /** What the texts are joined with. No text holds one: normalizing collapses them. */
    const val SEPARATOR = "\n"

    /**
     * Source characters per request: the size others send to the same
     * endpoint.
     */
    const val MAX_CHARS = 1500

    /**
     * The query's length once URL-encoded, per request. The endpoint took a
     * 14 KB request and answered HTTP 400 to one of 19 KB; Japanese encodes
     * to nine bytes a character, so 1500 of its characters would not fit.
     */
    const val MAX_ENCODED_BYTES = 8000

    /**
     * The texts in requests: each a run of indices into [texts], in order,
     * within [maxChars] and [maxEncodedBytes] counting the separators. A text
     * too long for a request on its own goes alone.
     */
    fun chunks(
        texts: List<String>,
        maxChars: Int = MAX_CHARS,
        maxEncodedBytes: Int = MAX_ENCODED_BYTES,
    ): List<List<Int>> {
        val chunks = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var chars = 0
        var bytes = 0
        texts.forEachIndexed { index, text ->
            // A text after the first also brings its separator
            val joint = if (current.isEmpty()) 0 else 1
            val addChars = text.length + joint * SEPARATOR.length
            val addBytes = encodedLength(text) + joint * encodedLength(SEPARATOR)
            if (current.isNotEmpty() && (chars + addChars > maxChars || bytes + addBytes > maxEncodedBytes)) {
                chunks += current
                current = mutableListOf(index)
                chars = text.length
                bytes = encodedLength(text)
            } else {
                current += index
                chars += addChars
                bytes += addBytes
            }
        }
        if (current.isNotEmpty()) chunks += current
        return chunks
    }

    /** The texts as one query. */
    fun join(texts: List<String>): String = texts.joinToString(SEPARATOR)

    /**
     * The answer split back into one translation per text, or null when the
     * number of lines does not match [count]: then nothing says which line is
     * whose, and the texts go one by one instead. A blank line is null: no
     * translation for that text.
     */
    fun split(answer: String, count: Int): List<String?>? {
        val parts = answer.split(SEPARATOR)
        if (parts.size != count) return null
        return parts.map { part -> part.trim().takeIf { it.isNotEmpty() } }
    }

    /**
     * The length of [text] in a URL query, at its longest: an unreserved ASCII
     * character is one byte, any other byte of its UTF-8 three ("%E3").
     */
    fun encodedLength(text: String): Int = text.toByteArray(Charsets.UTF_8).sumOf { byte ->
        val char = (byte.toInt() and 0xFF).toChar()
        if (char.isUnreservedAscii()) 1 else 3
    }

    private fun Char.isUnreservedAscii(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this in "-._~"
}
