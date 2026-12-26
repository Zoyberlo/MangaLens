package mihon.feature.translate

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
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
import java.util.concurrent.ConcurrentHashMap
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

    /** The models found for a key, best first, so that they are looked for once. */
    @Volatile
    private var found: Pair<String, List<String>>? = null

    /** Until when a key is not asked at all ([whole]), and until when each of its models. */
    private class Rests(val key: String) {
        @Volatile
        var whole = 0L
        val models = ConcurrentHashMap<String, Long>()
    }

    @Volatile
    private var resting = Rests("")

    /** Models that take no word about how much to think. */
    private val plain = ConcurrentHashMap.newKeySet<String>()

    /** Whether there is a key, and no reason not to ask. */
    val isReady: Boolean
        get() {
            val key = key().trim()
            if (key.isEmpty()) return false
            val rests = resting.takeIf { it.key == key } ?: return true
            if (now() < rests.whole) return false
            val models = chosen()?.let(::listOf) ?: found?.takeIf { it.first == key }?.second ?: return true
            return models.any { isAwake(rests, it) }
        }

    private fun isAwake(rests: Rests, model: String) = now() >= (rests.models[model] ?: 0L)

    private fun chosen() = chosenModel().trim().takeIf { it.isNotEmpty() }

    /** What came of asking one model: an answer, or whether another one may have it. */
    private class Outcome(val answer: GeminiPage.Answer?, val mayAnotherHave: Boolean = false)

    /**
     * [texts], a page's in reading order, into [language] (its English name): null when there is no answer to be had.
     * [series]: whose names and last pages go with them, null for none; [title]: what it is called.
     *
     * The best model is asked, and the next one when it refuses, or has said nothing for [SLOW_MS]: whichever answers
     * first is heard.
     */
    suspend fun translate(
        texts: List<GeminiPage.Text>,
        language: String,
        series: String?,
        rightToLeft: Boolean = false,
        title: String? = null,
    ): List<String?>? {
        if (texts.isEmpty() || !isReady) return null
        val key = key().trim()
        val known = series?.let { memory.of(it, texts.map(GeminiPage.Text::text)) }
            ?: SeriesMemory.Known(emptyMap(), emptyList())
        val answer = askInTurn(key) { model ->
            ask(key, model, texts, language) { thinking ->
                GeminiPage.request(model, thinking, texts, language, known, rightToLeft, title)
            }
        } ?: return null
        if (series != null) {
            memory.add(
                series,
                answer.names,
                texts.zip(answer.texts).mapNotNull { (text, it) -> it?.let { text.text to it } },
            )
        }
        return answer.texts
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun askInTurn(key: String, ask: suspend (model: String) -> GeminiPage.Answer?) = coroutineScope {
        val outcomes = Channel<Outcome>(Channel.UNLIMITED)
        val asked = mutableSetOf<String>()

        /** Whether there was one left to ask. */
        suspend fun askNext(): Boolean {
            val model = attempt(key, null) {
                val rests = resting.takeIf { it.key == key }
                modelsFor(key).firstOrNull { it !in asked && (rests == null || isAwake(rests, it)) }
            } ?: return false
            asked += model
            launch { outcomes.send(outcomeOf(key, model) { ask(model) }) }
            return true
        }

        var waiting = if (askNext()) 1 else 0
        var isAnyLeft = true
        var answer: GeminiPage.Answer? = null
        while (answer == null && waiting > 0) {
            val outcome = select {
                outcomes.onReceive { it }
                if (isAnyLeft) onTimeout(SLOW_MS) { null }
            }
            if (outcome != null) waiting--
            answer = outcome?.answer
            if (answer == null && isAnyLeft) {
                isAnyLeft = (outcome == null || outcome.mayAnotherHave) && askNext()
                if (isAnyLeft) waiting++
            }
        }
        coroutineContext.cancelChildren()
        answer
    }

    private suspend fun outcomeOf(key: String, model: String, ask: suspend () -> GeminiPage.Answer?): Outcome {
        var refused: Refused? = null
        val answer = attempt(key, model, { refused = it }, ask)
        // A page refused for what is in it, and a key that is no good, are the same to every model
        val isFinal = refused?.let { it.code in GeminiModels.BLOCKED || resting.whole > now() } == true
        return Outcome(answer, mayAnotherHave = !isFinal)
    }

    /** What [ask] gives, null when that fails; after a refusal [model] rests, or the [key] with all of them. */
    private suspend fun <T> attempt(
        key: String,
        model: String?,
        onRefused: (Refused) -> Unit = {},
        ask: suspend () -> T?,
    ): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Refused) {
        // Retired, or closed to new users, and still on the list
        val rest = if (e.status == 404 && model != null) A_DAY_MS else GeminiModels.restAfter(e.status, e.code, now())
        if (rest > 0) {
            val until = if (rest == Long.MAX_VALUE) rest else now() + rest
            val rests = resting.takeIf { it.key == key } ?: Rests(key).also { resting = it }
            if (model == null || rest == Long.MAX_VALUE) rests.whole = until else rests.models[model] = until
        }
        log(
            "${model ?: "Gemini"} refused: HTTP ${e.status} ${e.code.orEmpty()}, ${e.message}; resting ${describe(
                rest,
            )}",
        )
        onRefused(e)
        null
    } catch (e: Exception) {
        log("${model ?: "Gemini"} failed: ${e.javaClass.simpleName}")
        null
    }

    /** Looks for the models, so that the first page need not wait for them. Safe to call repeatedly. */
    suspend fun prepare() {
        if (!isReady) return
        val key = key().trim()
        val _ = attempt(key, null) { modelsFor(key) }
    }

    /** Tries the key on one word: the model that answered, or why none did. */
    suspend fun check(): Result<String> {
        val key = key().trim()
        resting = Rests(key)
        val word = listOf(GeminiPage.Text("Hello!"))
        val known = SeriesMemory.Known(emptyMap(), emptyList())
        var why: Exception? = null
        try {
            for (model in modelsFor(key)) {
                try {
                    val answer = ask(key, model, word, "Ukrainian") { thinking ->
                        GeminiPage.request(model, thinking, word, "Ukrainian", known)
                    }
                    if (answer != null) return Result.success(model)
                } catch (e: Refused) {
                    why = why ?: e
                    // The key itself is no good
                    if (GeminiModels.restAfter(e.status, e.code, now()) == Long.MAX_VALUE) break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            why = why ?: e
        }
        return Result.failure(why ?: IOException("No usable answer"))
    }

    /** The answer of [model] to [page]; null when it is not one for each text. [requestOf]: by how much it is to think. */
    private suspend fun ask(
        key: String,
        model: String,
        page: List<GeminiPage.Text>,
        language: String,
        requestOf: (thinking: String?) -> JsonObject,
    ): GeminiPage.Answer? {
        val body = try {
            post(key, requestOf(leastThinking(model)))
        } catch (e: Refused) {
            when {
                // Google retires models: the list says what there is now
                e.status == 404 && chosen() == null -> {
                    found = null
                    throw e
                }
                e.status == 400 && e.code !in GeminiModels.BLOCKED && leastThinking(model) != null ->
                    post(key, requestOf(null)).also { plain += model }
                else -> throw e
            }
        }
        val answer = GeminiPage.read(json, body, page.map { it.text }, language)
        log(if (answer == null) "$model's answer to ${page.size} texts is not one for each" else "$model answered")
        return answer
    }

    private fun leastThinking(model: String) = GeminiModels.leastThinking(model).takeIf { model !in plain }

    private suspend fun post(key: String, request: JsonObject): String = send(
        Request.Builder().url("$host/v1beta/interactions")
            .header("x-goog-api-key", key)
            .header("Api-Revision", REVISION)
            .post(request.toString().toRequestBody(JSON_TYPE))
            .build(),
    )

    private suspend fun modelsFor(key: String): List<String> {
        chosen()?.let { return listOf(it) }
        found?.let { (of, models) -> if (of == key) return models }
        return finding.withLock {
            found?.let { (of, models) -> if (of == key) return@withLock models }
            val body = send(
                Request.Builder().url("$host/v1beta/models?pageSize=1000").header("x-goog-api-key", key).build(),
            )
            val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty()
                .mapNotNull {
                    ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
                }
            val usable = GeminiModels.forTranslation(models)
            if (usable.isEmpty()) throw IOException("This key may call no usable model")
            log("Gemini translates with $usable")
            found = key to usable
            usable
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
        /** A page takes 1.3 s in the middle, and one of four longer than this. */
        const val SLOW_MS = 1800L
        const val A_DAY_MS = 24 * 60 * 60 * 1000L

        /** The form of the Interactions API this was written for. */
        const val REVISION = "2026-05-20"
        val JSON_TYPE = "application/json".toMediaType()
    }
}
