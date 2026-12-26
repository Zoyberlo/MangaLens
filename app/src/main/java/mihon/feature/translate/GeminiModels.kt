package mihon.feature.translate

/**
 * Which Gemini model translates, and how long to leave the API alone after a
 * refusal. Android-free; covered by `GeminiModelsTest`.
 */
object GeminiModels {

    /**
     * Of [models], those the key may call, the ones to translate with, best first: the newest Flash-Lite, then
     * the older ones, for the newest is at times too busy to answer and each has an allowance of its own; else the
     * newest Flash. A reader waits for it, and Pro has hardly a free allowance.
     * Not the order for reading a picture ([CloudTextRecognizer.preferredGeminiModel]).
     */
    fun forTranslation(models: List<String>): List<String> = models
        .filter { "flash" in it && generationOf(it) > 0f && OTHER_KINDS.none { kind -> kind in it } }
        .sortedWith(
            compareBy<String>(
                { if ("flash-lite" in it) 1 else 0 },
                { if (UNFINISHED.any { hint -> hint in it }) 0 else 1 },
                { generationOf(it) },
                { -it.length },
            ).reversed(),
        )
        .take(MOST_MODELS)

    /**
     * The least [model] can think; null when nothing need be said. A page of texts needs little of it, and each
     * second of it is waited for.
     */
    fun leastThinking(model: String): String? = when {
        generationOf(model) < 3f -> null
        "flash-lite" in model -> "minimal"
        else -> "low"
    }

    private fun generationOf(model: String): Float =
        model.removePrefix("gemini-").takeWhile { it.isDigit() || it == '.' }.toFloatOrNull() ?: 0f

    /**
     * How long no request is worth sending after HTTP [status] with the API's error [code], in ms from [now]; 0:
     * the next page may try again.
     */
    fun restAfter(status: Int, code: String?, now: Long): Long = when {
        code == "quota_exceeded" -> untilNextDay(now)
        status == 429 -> A_MINUTE
        // This page's texts are not to its taste; the next page's may be
        code in BLOCKED -> 0
        // A wrong key, or a country without the free tier: until the key changes or the app starts again
        status == 400 || status == 401 || status == 403 -> Long.MAX_VALUE
        status >= 500 -> A_MINUTE / 2
        else -> 0
    }

    /** The daily allowance is counted anew at midnight, Pacific time. */
    private fun untilNextDay(now: Long): Long {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - now
    }

    /** What the API calls a request it refuses for what is in it; HTTP 400 as well. */
    val BLOCKED = setOf("safety", "jailbreak", "prohibited_content", "blocklist")

    private const val MOST_MODELS = 3
    private const val A_MINUTE = 60_000L
    private val OTHER_KINDS = listOf("image", "tts", "audio", "live", "embedding", "robotics", "computer-use")
    private val UNFINISHED = listOf("preview", "-exp", "experimental")
}
