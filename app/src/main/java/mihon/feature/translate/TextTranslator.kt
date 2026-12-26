package mihon.feature.translate

import android.content.Context
import android.util.LruCache
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import logcat.LogPriority
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * Text translation through the configured provider, behind an in-memory LRU and
 * a disk cache. AUTO tries Google, then Lingva, then MyMemory, and takes the
 * first real translation; DeepL needs the user's key. A page's texts go to
 * Google together ([translateAll]), and on alone only where Google failed them.
 */
@Inject
@SingleIn(AppScope::class)
class TextTranslator(
    private val context: Context,
    private val networkHelper: NetworkHelper,
    private val json: Json,
    private val translationPreferences: TranslationPreferences,
    private val lexicon: EnglishLexicon,
    quotaNotifier: QuotaNotifier,
) {

    // DeepL bills characters rather than requests, so this is the one tracker
    // whose cost is the length of the text
    private val deeplQuota = QuotaTracker(
        QuotaKind.DEEPL,
        translationPreferences.deeplMonthlyCharLimit,
        translationPreferences.deeplUsageChars,
        translationPreferences.deeplUsagePeriod,
        quotaNotifier,
    )

    /** Characters already spent on DeepL this month. */
    fun deeplUsedThisMonth(): Int = deeplQuota.used()

    // Short call timeout: the shared client allows two minutes. Google and
    // DeepL keep 8 s; Google answers a whole page in one request
    private val client by lazy {
        networkHelper.client.newBuilder()
            .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    // Lingva and MyMemory are asked one block at a time, only after Google
    // failed it, while the page waits on them: a dead instance costs 2.5 s,
    // not 8. No parallel or hedged requests: MyMemory's daily quota is small
    private val fallbackClient by lazy {
        networkHelper.client.newBuilder()
            .callTimeout(FALLBACK_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
    }

    private val cache = LruCache<String, String>(1000)

    // Persistent cache so re-reading a chapter works instantly and offline
    private val diskCache by lazy {
        try {
            com.jakewharton.disklrucache.DiskLruCache.open(
                java.io.File(context.cacheDir, "translations"),
                DISK_CACHE_VERSION,
                1,
                DISK_CACHE_SIZE_BYTES,
            )
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to open translation disk cache" }
            null
        }
    }

    private fun diskKey(key: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun diskGet(key: String): String? = try {
        diskCache?.get(diskKey(key))?.use { it.getString(0) }
    } catch (e: Exception) {
        null
    }

    private fun diskPut(key: String, value: String) {
        try {
            diskCache?.edit(diskKey(key))?.apply {
                set(0, value)
                commit()
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to write translation disk cache" }
        }
    }

    /**
     * The backend that served the most recent AUTO-mode translation;
     * surfaced in settings as "Auto (Google)".
     */
    val lastAutoProvider = kotlinx.coroutines.flow.MutableStateFlow<TranslationProvider?>(null)

    // Instances that recently failed are skipped for a cooldown period
    private val instanceBackoffUntil = mutableMapOf<String, Long>()

    // Google's keyless clients, each resting 10 minutes after an HTTP 429
    private val googleClients = GoogleClients(
        now = System::currentTimeMillis,
        onCooldown = { googleClient ->
            logcat(LogPriority.INFO) { "Google client=$googleClient answered HTTP 429: resting it for 10 min" }
        },
    )

    private val gemini by lazy {
        GeminiTranslator(
            client = { client },
            json = json,
            key = { translationPreferences.geminiApiKey.get() },
            chosenModel = { translationPreferences.geminiTranslationModel.get() },
            log = { message -> logcat(LogPriority.INFO) { message } },
        )
    }

    /** [text] as every provider gets it, and as the caches know it. */
    private fun asSent(text: String) = OcrText.normalizeForTranslation(text, lexicon::isCommon)

    /**
     * [context] is optional surrounding text (the other bubbles of the page);
     * only DeepL consumes it, but callers may always pass it. It is not part
     * of the cache key.
     */
    suspend fun translate(text: String, from: String, to: String, context: String? = null): String? {
        val trimmed = asSent(text)
        if (trimmed.isEmpty() || from == to) return null
        soundsOf(trimmed, from, to)?.let { return it }
        cached(cacheKey(trimmed, from, to), trimmed, to)?.let { return it }
        val provider = providerFor(trimmed)
        val answer = translateWith(provider, trimmed, from, to, context)
        return worded(trimmed, provider, from, to, answer).also { keep(trimmed, from, to, answer) }
    }

    /** What the list of sounds has for [text], when that is nothing else: "Pant..." came back from Google as trousers. */
    private fun soundsOf(text: String, from: String, to: String): String? =
        if (from == TranslationSourceLanguage.ENGLISH.langCode) lexicon.soundsIn(to, text) else null

    /**
     * Translates a page's [texts], calling [onEach] with each one's index and
     * translation (null: none) the moment it is final, so a slow text holds up
     * no other. Cached texts come first, at once.
     *
     * With Auto or Google, the rest go to Google together: one request per
     * [GoogleBatch.chunks], split back by line. A text Google does not settle
     * there (no answer, no letters, or a sentence handed back) goes on alone
     * down the chain, as [translate] would take it; so does every text when the
     * answer has the wrong number of lines, and every text of the other
     * providers. Those run at most [MAX_PARALLEL_TEXTS] at a time.
     *
     * With Auto and a Gemini key all this is done beside a request to Gemini, which
     * gets the page as a whole ([place]) and [GEMINI_WAIT_MS]: a text it answers in
     * that time is shown in its words, any other as above.
     *
     * [onEach] may run on several threads at once, and once per index.
     */
    suspend fun translateAll(
        texts: List<String>,
        from: String,
        to: String,
        context: String? = null,
        place: PagePlace? = null,
        onEach: suspend (index: Int, translation: String?) -> Unit,
    ) {
        val isGeminiWanted = translationPreferences.translationProvider.get() == TranslationProvider.AUTO &&
            translationPreferences.geminiApiKey.get().isNotBlank() && from != to
        if (!isGeminiWanted) return translateByProvider(texts, from, to, context, onEach)
        val sent = texts.map(::asSent)
        val known = sent.map { text ->
            if (text.isEmpty()) return@map null
            soundsOf(text, from, to) ?: cached(geminiKey(text, from, to), text, to)
        }
        val missing = (place?.order ?: texts.indices).filter { known[it] == null && sent[it].isNotEmpty() }
        coroutineScope {
            launch {
                sent.forEachIndexed { index, text ->
                    if (text.isEmpty() || known[index] != null) onEach(index, known[index])
                }
            }
            if (missing.isEmpty()) return@coroutineScope
            askBeside(
                missing,
                better = { viaGemini(missing, sent, from, to, place) },
                others = { onEach ->
                    translateByProvider(missing.map(texts::get), from, to, context) { position, translation ->
                        onEach(missing[position], translation)
                    }
                },
                onEach,
            )
        }
    }

    /**
     * Where a page's texts stand: in which [boxes] on a page of [width] × [height], and of which [series], which
     * is only a name for it in memory.
     */
    class PagePlace(
        val series: String?,
        val boxes: List<TextBox>,
        private val width: Int,
        private val height: Int,
        val rightToLeft: Boolean,
        /** What the series is called, for a translator that may know it. */
        val title: String? = null,
    ) {
        /** Their indices as they are read. */
        val order: List<Int> = ReadingOrder.of(boxes, rightToLeft)

        /** [text], the one in box [index], with its place in percent. */
        fun placed(index: Int, text: String): GeminiPage.Text {
            val box = boxes[index]
            return GeminiPage.Text(text, 50 * (box.left + box.right) / width, 50 * (box.top + box.bottom) / height)
        }
    }

    /** What Gemini answers in time to the [missing] of [sent], by their index. */
    private suspend fun viaGemini(
        missing: List<Int>,
        sent: List<String>,
        from: String,
        to: String,
        place: PagePlace?,
    ): Map<Int, String> {
        if (missing.isEmpty() || !gemini.isReady) return emptyMap()
        val started = System.nanoTime()
        val language = Locale.forLanguageTag(to).getDisplayLanguage(Locale.ENGLISH)
        val answers = withTimeoutOrNull(GEMINI_WAIT_MS) {
            gemini.translate(
                missing.map { place?.placed(it, sent[it]) ?: GeminiPage.Text(sent[it]) },
                language,
                place?.series?.let { "$it:$from:$to" },
                place?.rightToLeft == true,
                place?.title,
            )
        }
        logcat(LogPriority.DEBUG) {
            val answered = answers?.count { it != null } ?: 0
            "Gemini translated $answered of ${missing.size} texts in ${(System.nanoTime() - started) / 1_000_000} ms"
        }
        return missing.indices.mapNotNull { position ->
            val answer = answers?.get(position) ?: return@mapNotNull null
            val text = sent[missing[position]]
            logcat(LogPriority.DEBUG) { "Translated via Gemini: '$text' -> '$answer'" }
            val key = geminiKey(text, from, to)
            cache.put(key, answer)
            diskPut(key, answer)
            missing[position] to answer
        }.toMap()
    }

    /** Looks for the Gemini model to ask, so that the first page need not wait for it. */
    suspend fun prepare() = gemini.prepare()

    /**
     * Opens the way to Google while the page is still being read: the first request
     * of a while has to look up the address and agree on a key first. Doesn't wait.
     */
    fun connect() {
        val provider = translationPreferences.translationProvider.get()
        if (provider != TranslationProvider.AUTO && provider != TranslationProvider.GOOGLE) return
        val now = System.currentTimeMillis()
        if (now - connectedAt < CONNECTION_KEPT_MS) return
        connectedAt = now
        client.newCall(GET(GOOGLE_NOTHING)).enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            },
        )
    }

    @Volatile
    private var connectedAt = 0L

    /** Tries the Gemini key: the model that answered, or why none did. */
    suspend fun checkGemini(): Result<String> = gemini.check()

    /** [translateAll] by the chosen provider alone. */
    private suspend fun translateByProvider(
        texts: List<String>,
        from: String,
        to: String,
        context: String?,
        onEach: suspend (index: Int, translation: String?) -> Unit,
    ) = coroutineScope {
        val started = System.nanoTime()
        val trimmed = texts.map(::asSent)
        val written = System.nanoTime()
        val waiting = mutableListOf<Int>()
        val known = mutableListOf<Pair<Int, String?>>()
        trimmed.forEachIndexed { index, text ->
            val hit = if (text.isEmpty() || from == to) {
                null
            } else {
                soundsOf(text, from, to) ?: cached(cacheKey(text, from, to), text, to)
            }
            if (hit != null || text.isEmpty() || from == to) known += index to hit else waiting += index
        }
        logcat(LogPriority.DEBUG) {
            "${waiting.size} of ${texts.size} texts to ask for: written in ${(written - started) / 1_000_000} ms, " +
                "looked for in the cache in ${(System.nanoTime() - written) / 1_000_000} ms"
        }
        // Beside the requests: the caller may not be ready for these yet
        launch { known.forEach { (index, translation) -> onEach(index, translation) } }
        val providers = waiting.associateWith { providerFor(trimmed[it]) }
        val viaGoogle = waiting.filter {
            providers.getValue(it) == TranslationProvider.AUTO || providers.getValue(it) == TranslationProvider.GOOGLE
        }
        val semaphore = Semaphore(MAX_PARALLEL_TEXTS)

        // One text on its own; [google] is Google's answer when the batch
        // already brought it
        fun launchAlone(index: Int, google: (suspend () -> String?)? = null) {
            launch {
                val text = trimmed[index]
                val provider = providers.getValue(index)
                val askGoogle = google ?: { translateViaGoogle(text, from, to) }
                val result: Said? = try {
                    semaphore.withPermit { translateWith(provider, text, from, to, context, askGoogle) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Translation failed for '$text'" }
                    null
                }
                onEach(index, worded(text, provider, from, to, result))
                // Only now: nobody need wait for the disk
                keep(text, from, to, result)
            }
        }

        val batched = viaGoogle.toSet()
        waiting.filterNot { it in batched }.forEach { launchAlone(it) }
        GoogleBatch.chunks(viaGoogle.map { trimmed[it] }).forEach { chunk ->
            val indices = chunk.map { viaGoogle[it] }
            launch {
                val answers = translateViaGoogleBatch(indices.map { trimmed[it] }, from, to)
                if (answers == null) {
                    indices.forEach { launchAlone(it) }
                } else {
                    indices.forEachIndexed { position, index -> launchAlone(index) { answers[position] } }
                }
            }
        }
    }

    /**
     * Case counts: "He's FAST!!" comes back as "Він ШВИДКИЙ!!", and in lower
     * case the key gave that answer to "He's fast!!" too.
     */
    private fun cacheKey(text: String, from: String, to: String) = "$from:$to:$text"

    /** Gemini's are kept beside the others': with a key, a text only Google has translated is asked again. */
    private fun geminiKey(text: String, from: String, to: String) = "gemini:" + cacheKey(text, from, to)

    /**
     * The cached translation of [text], from memory or disk. Logged because a
     * cached answer survives fixes to the providers: a bubble re-tested after
     * a change can still show the old result.
     */
    private fun cached(key: String, text: String, to: String): String? {
        cache.get(key)?.let {
            if (!isStale(text, it)) {
                logcat(LogPriority.DEBUG) { "Translated (cached): '$text' -> '$it'" }
                return AnswerText.tidy(text, it, to)
            }
        }
        diskGet(key)?.let {
            if (!isStale(text, it)) {
                logcat(LogPriority.DEBUG) { "Translated (disk cache): '$text' -> '$it'" }
                cache.put(key, it)
                return AnswerText.tidy(text, it, to)
            }
        }
        return null
    }

    /**
     * The provider that translates [text]: the chosen one, except that a DeepL
     * selection that cannot run (no key, or the monthly character budget is
     * spent) falls back to the automatic chain.
     */
    private fun providerFor(text: String): TranslationProvider {
        val chosen = translationPreferences.translationProvider.get()
        // Asked only for DeepL itself: a spent limit says so in a toast
        if (chosen != TranslationProvider.DEEPL) return chosen
        val isUsable = translationPreferences.deeplApiKey.get().isNotBlank() && deeplQuota.canSpend(text.length)
        return if (isUsable) chosen else TranslationProvider.AUTO
    }

    /** What a provider answered, and which one it was. */
    private class Said(val text: String, val by: TranslationProvider)

    /**
     * [text] through [provider], uncached. [google] is how Google's answer is
     * had: a request of its own, unless a batch already brought it.
     */
    private suspend fun translateWith(
        provider: TranslationProvider,
        text: String,
        from: String,
        to: String,
        context: String?,
        google: suspend () -> String? = { translateViaGoogle(text, from, to) },
    ): Said? = when (provider) {
        TranslationProvider.AUTO -> translateAutomatically(text, from, to, google)
        TranslationProvider.GOOGLE -> google()?.let { Said(it, provider) }
        TranslationProvider.DEEPL -> translateViaDeepL(text, from, to, context)?.let { Said(it, provider) }
        TranslationProvider.LINGVA -> translateViaLingva(text, from, to)?.let { Said(it, provider) }
        TranslationProvider.MYMEMORY -> translateViaMyMemory(text, from, to)?.let { Said(it, provider) }
    }?.takeUnless { said ->
        val answer = said.text
        // The Auto chain already skips these; a provider the user chose
        // has no one to fall back to, so its dot is simply no translation
        OcrText.isLetterlessAnswer(text, answer).also { letterless ->
            if (letterless) {
                logcat(LogPriority.WARN) {
                    "${provider.displayName} answered '$answer' for '$text', no letters: ignored"
                }
            }
        }
    }

    /** The [said] answer to [text] as it is shown, and which provider gave it to the log; null when there is none. */
    private fun worded(text: String, provider: TranslationProvider, from: String, to: String, said: Said?): String? {
        if (said == null) {
            logcat(LogPriority.WARN) { "No translation for '$text' ($from to $to, ${provider.displayName})" }
            return null
        }
        // Which provider said what: a wrong word in a bubble cannot be
        // traced to Google or MyMemory after the fact otherwise
        val shown = AnswerText.tidy(text, said.text, to)
        val note = if (OcrText.isUntranslated(text, said.text)) ", untranslated" else ""
        logcat(LogPriority.DEBUG) { "Translated via ${said.by.displayName}$note: '$text' -> '$shown'" }
        return shown
    }

    /**
     * Keeps what was [said] to [text] for the next time: not a sentence handed back as it was, or the bubble stays
     * English long after the provider works again, and what stood in for Google only until the app is closed.
     */
    private fun keep(text: String, from: String, to: String, said: Said?) {
        if (said == null || isEcho(text, said.text)) return
        val key = cacheKey(text, from, to)
        cache.put(key, said.text)
        val isStandIn = translationPreferences.translationProvider.get() == TranslationProvider.AUTO &&
            said.by != TranslationProvider.GOOGLE
        if (!isStandIn) diskPut(key, said.text)
    }

    /** One word may be a name or a sound, and is its own translation. */
    private fun isEcho(text: String, answer: String) =
        OcrText.isUntranslated(text, answer) && !OcrText.isSingleWord(text)

    /**
     * Word/phrase lookup with alternatives: the main translation first, then
     * dictionary variants from Google's keyless endpoint (dt=bd), through the
     * same clients as a translation. Falls back to just the main translation
     * when the dictionary section is unavailable.
     */
    suspend fun lookupVariants(text: String, from: String, to: String): List<String> = coroutineScope {
        // Beside each other: the panel waits for both
        val main = async { translate(text, from, to) }
        val others = dictionaryOf(text, from, to)
        (listOfNotNull(main.await()) + others).distinctBy { it.lowercase() }.take(MAX_VARIANTS)
    }

    private suspend fun dictionaryOf(text: String, from: String, to: String): List<String> {
        val variants = mutableListOf<String>()
        try {
            val body = googleGet(asSent(text), from, to, "bd")
            if (body == null) {
                logcat(LogPriority.WARN) { "Variant lookup failed: HTTP 429, every Google client resting" }
            } else {
                val root = json.parseToJsonElement(body).jsonArray
                (root.getOrNull(1) as? kotlinx.serialization.json.JsonArray)?.forEach { entry ->
                    (entry.jsonArray.getOrNull(1) as? kotlinx.serialization.json.JsonArray)?.forEach { term ->
                        term.jsonPrimitive.content.takeIf { it.isNotBlank() }?.let { variants += it }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Variant lookup failed" }
        }
        return variants
    }

    /**
     * A cached answer that would not be kept today and counts as a miss: one with no letters for a source with
     * letters, the "." that MyMemory gave for `THE'`, or a sentence handed back. Users' caches still hold both.
     */
    private fun isStale(source: String, cached: String): Boolean =
        (OcrText.isLetterlessAnswer(source, cached) || isEcho(source, cached)).also { stale ->
            if (stale) logcat(LogPriority.DEBUG) { "Ignored cached '$cached' for '$source'" }
        }

    /**
     * The free providers in order, first real answer wins.
     *
     * "Real" matters: a provider can answer HTTP 200 with the source handed
     * back untranslated, and the chain used to stop there — so whenever Google
     * stumbled, Lingva's echo filled the bubble with English and MyMemory,
     * which worked, was never asked. A sentence handed back therefore walks on
     * down the chain, and its echo only stands if every provider returns one.
     *
     * One word handed back by Google is taken at once: it is a name or a sound
     * effect, and walking on cost a whole page 10 s of Lingva timeouts to end
     * in MyMemory's "." for `THE'`. An answer with no letters is no answer at
     * all, and the chain goes on past it.
     */
    private suspend fun translateAutomatically(
        text: String,
        from: String,
        to: String,
        google: suspend () -> String?,
    ): Said? {
        val chain = listOf<Pair<TranslationProvider, suspend () -> String?>>(
            TranslationProvider.GOOGLE to google,
            TranslationProvider.LINGVA to { translateViaLingva(text, from, to) },
            TranslationProvider.MYMEMORY to { translateViaMyMemory(text, from, to) },
        )
        var echo: Said? = null
        for ((provider, attempt) in chain) {
            val result = attempt() ?: continue
            if (OcrText.isLetterlessAnswer(text, result)) {
                logcat(LogPriority.WARN) { "${provider.displayName} answered '$result', no letters: skipped" }
                continue
            }
            if (OcrText.isUntranslated(text, result)) {
                if (provider == TranslationProvider.GOOGLE && OcrText.isSingleWord(text)) {
                    logcat(LogPriority.DEBUG) { "Google returned one word untranslated: taken as a name or a sound" }
                    return Said(result, provider)
                }
                logcat(LogPriority.WARN) { "${provider.displayName} returned the source untranslated" }
                if (echo == null) echo = Said(result, provider)
                continue
            }
            lastAutoProvider.value = provider
            return Said(result, provider)
        }
        return echo
    }

    /**
     * Unofficial keyless Google Translate endpoint (the same one browser
     * extensions use). Fast and reliable, but not an official API.
     */
    private suspend fun translateViaGoogle(text: String, from: String, to: String): String? =
        requestGoogle(text, from, to)?.takeIf { it.isNotBlank() }

    /**
     * Several texts in one Google request ([GoogleBatch]): one answer per text,
     * null where Google gave none. Every one is null when the request failed,
     * as each would have alone. The whole is null when the answer has a
     * different number of lines: then nothing says which line is whose.
     */
    private suspend fun translateViaGoogleBatch(texts: List<String>, from: String, to: String): List<String?>? {
        if (texts.size == 1) return listOf(translateViaGoogle(texts.single(), from, to))
        val answer = requestGoogle(GoogleBatch.join(texts), from, to) ?: return List(texts.size) { null }
        val parts = GoogleBatch.split(answer, texts.size)
        if (parts == null) {
            logcat(LogPriority.WARN) {
                "Google answered ${answer.lines().size} lines for ${texts.size} texts: asking one by one"
            }
        } else {
            logcat(LogPriority.DEBUG) { "Google translated ${texts.size} texts in one request" }
        }
        return parts
    }

    /** Google's translation of [query], its segments joined; null when the request failed. */
    private suspend fun requestGoogle(query: String, from: String, to: String): String? {
        return try {
            val body = googleGet(query, from, to, "t") ?: run {
                logcat(LogPriority.WARN) { "Google translation failed: HTTP 429, every client resting" }
                return null
            }
            json.parseToJsonElement(body)
                .jsonArray[0]
                .jsonArray
                .joinToString("") { segment ->
                    (segment.jsonArray.getOrNull(0) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Reports say this endpoint has answered 429 to many users since
            // about 2026-09; the kind tells a refusal from a slow network
            logcat(LogPriority.WARN, e) { "Google translation failed: ${failureKind(e)}" }
            null
        }
    }

    /**
     * The body of a `translate_a/single` request for [dt] ("t" a translation,
     * "bd" dictionary variants), through the first Google client not resting
     * after an HTTP 429 ([GoogleClients]). Null when every client is resting.
     * A failure other than 429 is thrown, as from a single request.
     */
    private suspend fun googleGet(query: String, from: String, to: String, dt: String): String? {
        val answer = googleClients.call(::isRateLimit) { googleClient ->
            val url = "https://translate.googleapis.com/translate_a/single".toHttpUrl().newBuilder()
                .addQueryParameter("client", googleClient)
                .addQueryParameter("sl", from)
                .addQueryParameter("tl", to)
                .addQueryParameter("dt", dt)
                .addQueryParameter("q", query)
                .build()
            client.newCall(GET(url)).awaitSuccess().body.string()
        } ?: return null
        if (answer.client != GoogleClients.CLIENTS.first()) {
            logcat(LogPriority.INFO) { "Google answered through client=${answer.client}" }
        }
        return answer.value
    }

    private fun isRateLimit(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(MAX_CAUSES).any { (it as? HttpException)?.code == 429 }

    /** "HTTP 429", "timeout" or the exception's name: what a failed request ran into. */
    private fun failureKind(e: Throwable): String {
        val causes = generateSequence(e) { it.cause }.take(MAX_CAUSES).toList()
        causes.firstNotNullOfOrNull { it as? HttpException }?.let { return "HTTP ${it.code}" }
        if (causes.any { it is java.io.InterruptedIOException }) return "timeout"
        return e::class.simpleName ?: "error"
    }

    /**
     * Official DeepL API; needs a user-supplied key (reader settings).
     * Free-tier keys end in ":fx" and use the api-free host.
     */
    private suspend fun translateViaDeepL(text: String, from: String, to: String, context: String? = null): String? {
        val apiKey = translationPreferences.deeplApiKey.get().trim()
        if (apiKey.isEmpty()) {
            logcat(LogPriority.WARN) { "DeepL selected but no API key is set" }
            return null
        }
        if (!deeplQuota.canSpend(text.length)) return null
        return try {
            val host = if (apiKey.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
            val body = FormBody.Builder()
                .add("text", text)
                .add("source_lang", from.uppercase())
                .add("target_lang", to.uppercase())
                .apply { if (!context.isNullOrBlank()) add("context", context) }
                .build()
            val request = POST("https://$host/v2/translate", body = body)
                .newBuilder()
                .header("Authorization", "DeepL-Auth-Key $apiKey")
                .build()
            val response = client.newCall(request).awaitSuccess()
            with(json) { response.parseAs<DeepLResponse>() }
                .translations
                ?.firstOrNull()
                ?.text
                ?.takeIf { it.isNotBlank() }
                ?.also { deeplQuota.record(text.length) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "DeepL translation failed" }
            null
        }
    }

    private suspend fun translateViaLingva(text: String, from: String, to: String): String? {
        for (instance in LINGVA_INSTANCES) {
            val backoffUntil = synchronized(instanceBackoffUntil) { instanceBackoffUntil[instance] ?: 0L }
            if (System.currentTimeMillis() < backoffUntil) continue
            try {
                val url = instance.toHttpUrl().newBuilder()
                    .addPathSegment("api")
                    .addPathSegment("v1")
                    .addPathSegment(from)
                    .addPathSegment(to)
                    .addPathSegment(text)
                    .build()
                val response = fallbackClient.newCall(GET(url)).awaitSuccess()
                val translation = with(json) { response.parseAs<LingvaResponse>() }.translation
                if (!translation.isNullOrBlank()) {
                    return translation
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Lingva translation failed on $instance: ${failureKind(e)}" }
                synchronized(instanceBackoffUntil) {
                    instanceBackoffUntil[instance] = System.currentTimeMillis() + INSTANCE_BACKOFF_MS
                }
            }
        }
        return null
    }

    private suspend fun translateViaMyMemory(text: String, from: String, to: String): String? {
        return try {
            val url = "https://api.mymemory.translated.net/get".toHttpUrl().newBuilder()
                .addQueryParameter("q", text)
                .addQueryParameter("langpair", "$from|$to")
                .build()
            val response = fallbackClient.newCall(GET(url)).awaitSuccess()
            val parsed = with(json) { response.parseAs<MyMemoryResponse>() }
            // An exhausted daily quota still arrives as HTTP 200, with the
            // warning text in the translation field — shown as-is, it would put
            // "MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS" in
            // the bubble
            if (parsed.quotaFinished == true || (parsed.responseStatus ?: 200) != 200) {
                logcat(LogPriority.WARN) {
                    "MyMemory refused: status ${parsed.responseStatus}, quota finished ${parsed.quotaFinished}"
                }
                return null
            }
            parsed.responseData
                ?.translatedText
                ?.takeIf { it.isNotBlank() && !it.startsWith("MYMEMORY WARNING", ignoreCase = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "MyMemory translation failed: ${failureKind(e)}" }
            null
        }
    }

    @Serializable
    private data class DeepLResponse(
        val translations: List<Translation>? = null,
    ) {
        @Serializable
        data class Translation(
            val text: String? = null,
        )
    }

    @Serializable
    private data class LingvaResponse(
        val translation: String? = null,
    )

    @Serializable
    private data class MyMemoryResponse(
        val responseData: ResponseData? = null,
        val quotaFinished: Boolean? = null,
        // Sent as a number on success and as a string on some errors
        @Serializable(with = LenientIntSerializer::class)
        val responseStatus: Int? = null,
    ) {
        @Serializable
        data class ResponseData(
            val translatedText: String? = null,
        )
    }

    companion object {
        private const val INSTANCE_BACKOFF_MS = 5 * 60 * 1000L
        private const val DISK_CACHE_VERSION = 1
        private const val DISK_CACHE_SIZE_BYTES = 4L * 1024 * 1024
        private const val MAX_VARIANTS = 8
        private const val FALLBACK_TIMEOUT_MS = 2500L
        private const val MAX_PARALLEL_TEXTS = 4

        /** An address of Google's that answers with nothing, on the host the translations come from. */
        private const val GOOGLE_NOTHING = "https://translate.googleapis.com/generate_204"

        /** A little less than OkHttp keeps a connection nobody uses. */
        private const val CONNECTION_KEPT_MS = 4 * 60 * 1000L

        /** Google's answer waits that long for Gemini's: a page is to take two seconds, and Google itself takes one. */
        private const val GEMINI_WAIT_MS = 3500L
        private const val MAX_CAUSES = 8

        private val LINGVA_INSTANCES = listOf(
            "https://lingva.ml",
            "https://translate.plausibility.cloud",
        )
    }
}

/**
 * MyMemory sends `responseStatus` as a number on success and as a quoted
 * string on some errors ("403"); a strict Int field would turn its error
 * replies into parse failures and hide the reason.
 */
private object LenientIntSerializer : kotlinx.serialization.KSerializer<Int?> {
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor(
        "LenientInt",
        kotlinx.serialization.descriptors.PrimitiveKind.STRING,
    )

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Int? {
        val element = (decoder as? kotlinx.serialization.json.JsonDecoder)?.decodeJsonElement() ?: return null
        return (element as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
    }

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Int?) {
        encoder.encodeString(value?.toString().orEmpty())
    }
}
