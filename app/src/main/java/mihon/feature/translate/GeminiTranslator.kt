package mihon.feature.translate

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * A page's texts through Gemini, on the user's own [key] (the API's own terms and free allowance apply). Whoever asks
 * has Google's answer ready: whatever goes wrong here is null, and after a refusal Gemini is
 * not asked again for a while ([GeminiModels.restAfter]).
 */
class GeminiTranslator(
    private val client: () -> OkHttpClient,
    private val json: Json,
    private val key: () -> String,
    /** The model the user wants; empty: the best for it that the key may call. */
    private val chosenModel: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    private val host: String = "https://generativelanguage.googleapis.com",
    private val log: (String) -> Unit = {},
) {

    /** [status]: of the HTTP answer; [code]: the API's own word for what is wrong. */
    class Refused(val status: Int, val code: String?, message: String) : IOException(message)

    private val memory = SeriesMemory()
    private val finding = Mutex()

    /** The model found for a key, so that it is looked for once. */
    @Volatile
    private var found: Pair<String, String>? = null

    /** The key that was refused, and until when. */
    @Volatile
    private var resting: Pair<String, Long>? = null

    /** Models that take no word about how much to think. */
    private val plain = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Whether there is a key, and no reason not to ask. */
    val isReady: Boolean
        get() {
            val key = key().trim()
            return key.isNotEmpty() && resting?.let { (refused, until) -> refused != key || now() >= until } != false
        }

    /**
     * [texts], a page's in reading order, into [language] (its English name): null when there is no answer to be had.
     * [series]: whose names and last pages go with them, null for none.
     */
    suspend fun translate(
        texts: List<GeminiPage.Text>,
        language: String,
        series: String?,
        rightToLeft: Boolean = false,
    ): List<String?>? {
        if (texts.isEmpty() || !isReady) return null
        val key = key().trim()
        return try {
            ask(key, texts, language, series, rightToLeft)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            val rest = GeminiModels.restAfter(e.status, e.code, now())
            if (rest > 0) resting = key to (if (rest == Long.MAX_VALUE) rest else now() + rest)
            log("Gemini refused: HTTP ${e.status} ${e.code.orEmpty()}, ${e.message}; resting ${describe(rest)}")
            null
        } catch (e: Exception) {
            log("Gemini failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Looks for the model, so that the first page need not wait for it. Safe to call repeatedly. */
    suspend fun prepare() {
        if (!isReady) return
        try {
            modelFor(key().trim())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Gemini's models are not to be had: ${e.message}")
        }
    }

    /** Tries the key on one word: the model that answered, or why none did. */
    suspend fun check(): Result<String> {
        val key = key().trim()
        resting = null
        return try {
            ask(key, listOf(GeminiPage.Text("Hello!")), "Ukrainian", series = null, rightToLeft = false)
                ?: throw IOException("No usable answer")
            Result.success(modelFor(key))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun ask(
        key: String,
        page: List<GeminiPage.Text>,
        language: String,
        series: String?,
        rightToLeft: Boolean,
    ): List<String?>? {
        val texts = page.map { it.text }
        val known = series?.let { memory.of(it, texts) } ?: SeriesMemory.Known(emptyMap(), emptyList())
        fun requestOf(model: String, thinking: String?) =
            GeminiPage.request(model, thinking, page, language, known, rightToLeft)
        val model = modelFor(key)
        val body = try {
            post(key, requestOf(model, leastThinking(model)))
        } catch (e: Refused) {
            when {
                // Google retires models: the list says what there is now
                e.status == 404 && chosenModel().isBlank() -> {
                    found = null
                    val other = modelFor(key).takeIf { it != model } ?: throw e
                    post(key, requestOf(other, leastThinking(other)))
                }
                e.status == 400 && e.code !in GeminiModels.BLOCKED && leastThinking(model) != null ->
                    post(key, requestOf(model, thinking = null)).also { plain += model }
                else -> throw e
            }
        }
        val answer = GeminiPage.read(json, body, texts)
        if (answer == null) {
            log("Gemini's answer to ${texts.size} texts is not one for each")
            return null
        }
        if (series != null) {
            memory.add(
                series,
                answer.names,
                texts.zip(answer.texts).mapNotNull { (text, it) ->
                    it?.let { text to it }
                },
            )
        }
        return answer.texts
    }

    private fun leastThinking(model: String) = GeminiModels.leastThinking(model).takeIf { model !in plain }

    private suspend fun post(key: String, request: JsonObject): String = send(
        Request.Builder().url("$host/v1beta/interactions")
            .header("x-goog-api-key", key)
            .header("Api-Revision", REVISION)
            .post(request.toString().toRequestBody(JSON_TYPE))
            .build(),
    )

    private suspend fun modelFor(key: String): String {
        chosenModel().trim().takeIf { it.isNotEmpty() }?.let { return it }
        found?.let { (of, model) -> if (of == key) return model }
        return finding.withLock {
            found?.let { (of, model) -> if (of == key) return@withLock model }
            val body = send(
                Request.Builder().url("$host/v1beta/models?pageSize=1000").header("x-goog-api-key", key).build(),
            )
            val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty()
                .mapNotNull {
                    ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
                }
            val model = GeminiModels.forTranslation(models) ?: throw IOException("This key may call no usable model")
            log("Gemini translates with $model")
            found = key to model
            model
        }
    }

    /** The answer's body; [Refused] with the API's own explanation when it is an error. */
    private suspend fun send(request: Request): String {
        val (status, body) = client().newCall(request).await().use { it.code to it.body.string() }
        if (status in 200..299) return body
        val error = try {
            json.parseToJsonElement(body).jsonObject["error"] as? JsonObject
        } catch (_: Exception) {
            null
        }
        fun said(what: String) = (error?.get(what) as? JsonPrimitive)?.contentOrNull
        throw Refused(status, said("code"), said("message") ?: "HTTP $status")
    }

    private fun describe(rest: Long) = when (rest) {
        0L -> "not at all"
        Long.MAX_VALUE -> "until the key is changed"
        else -> "${rest / 1000} s"
    }

    private companion object {
        /** The form of the Interactions API this was written for. */
        const val REVISION = "2026-05-20"
        val JSON_TYPE = "application/json".toMediaType()
    }
}
