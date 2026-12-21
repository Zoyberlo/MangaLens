package mihon.feature.translate

import kotlin.coroutines.cancellation.CancellationException

/**
 * Which `client=` of Google's keyless `translate_a/single` endpoint a request
 * goes through, and which are resting after an HTTP 429. Android-free, with an
 * injected clock; covered by `GoogleClientsTest`.
 *
 * `gtx` first, then `at`, then `dict-chrome-ex`: the same parameters and the
 * same JSON from each (checked against the real endpoint on 2026-12-21). A
 * client that answers 429 rests for [cooldownMs] and is not asked again until
 * then; the same request goes on to the next. Any other failure (a timeout, a
 * 500, a parse error) is thrown as it was: no rest, no other client. A patch,
 * not a fix: Google can refuse all three. Why: `decisions.md`.
 */
class GoogleClients(
    private val now: () -> Long,
    private val cooldownMs: Long = COOLDOWN_MS,
    /** Hears each client that starts a rest, for the log. */
    private val onCooldown: (client: String) -> Unit = {},
) {

    /** What [call] got back, and from which client. */
    data class Answer<T>(val client: String, val value: T)

    private val restingUntil = mutableMapOf<String, Long>()

    /**
     * Runs [attempt] through the first client not resting, and on to the next
     * after each 429 ([isRateLimit]). Null when every client is resting: then
     * Google counts as failed, and no request is made.
     */
    suspend fun <T> call(isRateLimit: (Throwable) -> Boolean, attempt: suspend (client: String) -> T): Answer<T>? {
        for (client in CLIENTS) {
            // Checked as each comes up: another request may have rested it meanwhile
            if (isResting(client)) continue
            try {
                return Answer(client, attempt(client))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isRateLimit(e)) throw e
                rest(client)
            }
        }
        return null
    }

    /** Whether [client] is resting after a 429. */
    fun isResting(client: String): Boolean = synchronized(restingUntil) {
        val until = restingUntil[client] ?: return false
        if (now() < until) return true
        restingUntil.remove(client)
        false
    }

    private fun rest(client: String) {
        synchronized(restingUntil) { restingUntil[client] = now() + cooldownMs }
        onCooldown(client)
    }

    companion object {
        val CLIENTS = listOf("gtx", "at", "dict-chrome-ex")

        /** Ten minutes: long enough not to hammer a refusing client, short enough to come back. */
        const val COOLDOWN_MS = 10 * 60 * 1000L
    }
}
