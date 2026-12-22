package mihon.feature.translate

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Translates every block of the regression set through a provider, today's
 * layout and repair, and stores the answers ([StoredTranslations], outside
 * git) for the score to replay. On demand only: the system property
 * `translation.live` names the provider, and only the init script
 * `app/src/test/translation-live.init.gradle.kts` sets it, so neither the gate
 * nor CI reaches the network. How to run it: `.agent/processes/verify.md`.
 */
@EnabledIfSystemProperty(named = "translation.live", matches = ".+")
class LiveTranslationRun {

    @Test
    fun `translate the set through the provider and store the answers`() {
        val provider = System.getProperty("translation.live")
        val stored = mutableListOf<StoredTranslation>()
        // -PtranslationMissing: leave the answers already stored as they are
        val known = StoredTranslations.load(RegressionSet.storedTranslations)
            .takeIf { System.getProperty("translation.missing") == "true" }
        val today = LocalDate.now().toString()
        RegressionSet.fixtures.forEach { (name, trace) ->
            val from = TranslationSourceLanguage.valueOf(trace.language).langCode
            val translator = when (provider) {
                "google" -> GoogleLive(from, RegressionSet.TARGET)
                else -> error("No live translator for '$provider': google only so far")
            }
            val texts = FixtureReplay.replay(trace, RegressionSet.words::contains)
                .filter { it.dropped == null || it.dropped !in FixtureReplay.LAYOUT_SKIPS }
                .map { OcrText.normalizeForTranslation(it.text) }
                .filter { it.isNotEmpty() }
                .distinct()
                .minus(known?.of(provider, from, RegressionSet.TARGET)?.keys.orEmpty())
            if (texts.isEmpty()) return@forEach
            val answers = translator.translatePage(texts)
            texts.zip(answers).forEach { (text, answer) ->
                if (answer !=
                    null
                ) {
                    stored += StoredTranslation(provider, from, RegressionSet.TARGET, text, answer, today)
                }
            }
            println("$name: ${answers.count { it != null }} of ${texts.size} texts translated")
            Thread.sleep(PAUSE_MS)
        }
        StoredTranslations.load(RegressionSet.storedTranslations).with(stored).save(RegressionSet.storedTranslations)
        println("Stored ${stored.size} $provider translations in ${RegressionSet.storedTranslations.path}")
    }

    /**
     * Google's keyless endpoint as `TextTranslator` asks it: a page's texts in
     * one request ([GoogleBatch]), one by one when the answer does not split,
     * through [GoogleClients] on HTTP 429.
     */
    private class GoogleLive(private val from: String, private val to: String) {

        private class RateLimited : Exception("HTTP 429")

        private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        private val clients = GoogleClients(
            now = System::currentTimeMillis,
            onCooldown = { println("Google client=$it answered HTTP 429: resting it") },
        )

        fun translatePage(texts: List<String>): List<String?> {
            val answers = arrayOfNulls<String>(texts.size)
            GoogleBatch.chunks(texts).forEach { chunk ->
                val parts = if (chunk.size == 1) {
                    null
                } else {
                    request(GoogleBatch.join(chunk.map(texts::get)))?.let { GoogleBatch.split(it, chunk.size) }
                }
                if (parts != null) {
                    chunk.forEachIndexed { position, index -> answers[index] = parts[position] }
                } else {
                    chunk.forEach { index ->
                        answers[index] = request(texts[index])?.trim()?.takeIf { it.isNotEmpty() }
                    }
                }
            }
            return answers.toList()
        }

        private fun request(query: String): String? = runBlocking {
            clients.call({ it is RateLimited }) { client -> get(client, query) }?.value
        }

        private fun get(client: String, query: String): String {
            val url = "https://translate.googleapis.com/translate_a/single".toHttpUrl().newBuilder()
                .addQueryParameter("client", client)
                .addQueryParameter("sl", from)
                .addQueryParameter("tl", to)
                .addQueryParameter("dt", "t")
                .addQueryParameter("q", query)
                .build()
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code == 429) throw RateLimited()
                check(response.isSuccessful) { "HTTP ${response.code}" }
                // As TextTranslator.requestGoogle: the segments' translations joined
                return Json.parseToJsonElement(response.body.string()).jsonArray[0].jsonArray
                    .joinToString("") { segment ->
                        (segment.jsonArray.getOrNull(0) as? JsonPrimitive)?.takeUnless {
                            it is JsonNull
                        }?.content.orEmpty()
                    }
            }
        }
    }

    private companion object {
        const val PAUSE_MS = 400L
    }
}
