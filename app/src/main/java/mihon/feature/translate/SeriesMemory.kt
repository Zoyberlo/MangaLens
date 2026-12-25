package mihon.feature.translate

/**
 * What Gemini translated last in a series, and the names it met there, so that a
 * name is the same on every page and two people keep addressing each other the
 * same way. In memory only. Android-free; covered by `SeriesMemoryTest`.
 */
class SeriesMemory {

    class Known(val names: Map<String, String>, val before: List<Pair<String, String>>)

    private class Series {
        val names = LinkedHashMap<String, String>()
        val before = LinkedHashMap<String, String>()
    }

    private val series = object : LinkedHashMap<String, Series>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Series>) = size > MAX_SERIES
    }

    /** What is known of [key], but for the [texts] to be translated now. */
    @Synchronized
    fun of(key: String, texts: Collection<String> = emptyList()): Known {
        val known = series[key] ?: return Known(emptyMap(), emptyList())
        return Known(known.names.toMap(), known.before.entries.filter { it.key !in texts }.map { it.key to it.value })
    }

    /** The first translation of a name stays; of a text the last. */
    @Synchronized
    fun add(key: String, names: Map<String, String>, pairs: List<Pair<String, String>>) {
        val known = series.getOrPut(key) { Series() }
        names.forEach { (name, translation) -> known.names.putIfAbsent(name, translation) }
        known.names.dropFirstPast(MAX_NAMES)
        pairs.forEach { (text, translation) ->
            known.before.remove(text)
            known.before[text] = translation
        }
        known.before.dropFirstPast(MAX_PAIRS)
    }

    private fun LinkedHashMap<String, String>.dropFirstPast(most: Int) {
        val keys = keys.iterator()
        while (size > most) {
            keys.next()
            keys.remove()
        }
    }

    private companion object {
        const val MAX_SERIES = 8
        const val MAX_NAMES = 40

        /** About three pages. */
        const val MAX_PAIRS = 20
    }
}
