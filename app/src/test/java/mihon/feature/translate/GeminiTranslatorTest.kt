package mihon.feature.translate

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/** Against a server of its own: what Gemini may answer, and what becomes of it. */
class GeminiTranslatorTest {

    private var key = "key"
    private var clock = 0L
    private var models = listOf("gemini-3.5-flash-lite")
    private val asked = mutableListOf<String>()

    /** What the next requests for a translation are answered with: the status and the body. */
    private val answers = ArrayDeque<Pair<Int, String>>()
    private var delay = 0L

    /** The one that keeps everybody waiting, whatever the others do. */
    private var slowModel: String? = null

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1beta/models") { exchange ->
            val list = models.joinToString(",") { """{"name":"models/$it"}""" }
            val body = """{"models":[$list]}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        createContext("/v1beta/interactions") { exchange ->
            val request = exchange.requestBody.readBytes().decodeToString()
            asked += request
            Thread.sleep(delay)
            if (slowModel?.let { "\"$it\"" in request } == true) Thread.sleep(4000)
            val (status, body) = answers.removeFirst()
            exchange.sendResponseHeaders(status, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        // One answering slowly must not hold up the next
        executor = Executors.newCachedThreadPool()
        start()
    }

    private val http = OkHttpClient()
    private val gemini = GeminiTranslator(
        client = { http },
        json = Json,
        key = { key },
        chosenModel = { "" },
        now = { clock },
        host = "http://127.0.0.1:${server.address.port}",
    )

    @AfterEach
    fun stop() = server.stop(0)

    private fun good(vararg texts: String, names: String = "") {
        val items = texts.withIndex().joinToString(",") { (i, t) -> """{"i":${i + 1},"t":${JsonPrimitive(t)}}""" }
        val said = JsonPrimitive("""{"texts":[$items],"names":[$names]}""")
        answers +=
            200 to
            """{"status":"completed","steps":[{"type":"model_output","content":[{"type":"text","text":$said}]}]}"""
    }

    private fun refused(status: Int, code: String) {
        answers += status to """{"error":{"code":"$code","message":"no"}}"""
    }

    private fun ask(vararg texts: String, series: String? = "a") =
        runBlocking { gemini.translate(texts.map { GeminiPage.Text(it) }, "Ukrainian", series) }

    @Test
    fun `a page is translated, and the next one knows it`() {
        good("Роуз, зачекай!", names = """{"name":"Rose","t":"Роуз"}""")
        ask("Rose, wait!") shouldBe listOf("Роуз, зачекай!")
        good("Ні.")
        ask("No.") shouldBe listOf("Ні.")
        asked[1] shouldContain "Роуз, зачекай!"
        good("Ні.")
        ask("No.", series = "b")
        asked[2] shouldNotContain "Роуз"
    }

    @Test
    fun `without a key nothing is asked`() {
        key = " "
        gemini.isReady shouldBe false
        ask("No.") shouldBe null
        asked shouldBe emptyList()
    }

    @Test
    fun `a used up day, and it is asked again on the next`() {
        refused(429, "quota_exceeded")
        ask("No.") shouldBe null
        gemini.isReady shouldBe false
        clock += 25 * 60 * 60 * 1000L
        gemini.isReady shouldBe true
    }

    @Test
    fun `a refused key rests until there is another`() {
        refused(403, "permission_denied")
        ask("No.") shouldBe null
        clock += 1_000_000_000L
        gemini.isReady shouldBe false
        key = "other"
        gemini.isReady shouldBe true
    }

    @Test
    fun `a model that takes no word about thinking is asked without`() {
        refused(400, "parameter_unknown")
        good("Ні.")
        ask("No.") shouldBe listOf("Ні.")
        asked[0] shouldContain "thinking_level"
        asked[1] shouldNotContain "thinking_level"
        good("Так.")
        ask("Yes.")
        asked[2] shouldNotContain "thinking_level"
    }

    @Test
    fun `a page it will not translate does not stop the next one`() {
        refused(400, "prohibited_content")
        ask("No.") shouldBe null
        asked.size shouldBe 1
        gemini.isReady shouldBe true
    }

    @Test
    fun `a retired model makes room for the one there is now`() {
        good("Ні.")
        ask("No.")
        models = listOf("gemini-4-flash-lite")
        refused(404, "model_not_found")
        good("Так.")
        ask("Yes.") shouldBe listOf("Так.")
        asked.last() shouldContain "gemini-4-flash-lite"
    }

    @Test
    fun `a model on the list that is closed to this key is not asked again`() {
        models = listOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite")
        refused(404, "not_found")
        good("Ні.")
        ask("No.") shouldBe listOf("Ні.")
        good("Так.")
        ask("Yes.") shouldBe listOf("Так.")
        asked.size shouldBe 3
        asked.last() shouldContain "gemini-2.5-flash-lite"
    }

    @Test
    fun `nonsense, and a server in trouble, are no answer`() {
        answers += 200 to "<html>"
        ask("No.") shouldBe null
        gemini.isReady shouldBe true
        refused(503, "service_unavailable")
        ask("No.") shouldBe null
        gemini.isReady shouldBe false
        clock += 60_000
        gemini.isReady shouldBe true
    }

    @Test
    fun `where the newest model is too busy, the one before it answers`() {
        models = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        refused(503, "service_unavailable")
        good("Ні.")
        ask("No.") shouldBe listOf("Ні.")
        asked.last() shouldContain "gemini-3.1-flash-lite"
        // It rests, and the other one goes on by itself
        good("Так.")
        ask("Yes.") shouldBe listOf("Так.")
        asked.size shouldBe 3
        asked.last() shouldContain "gemini-3.1-flash-lite"
        clock += 60_000
        good("Так.")
        ask("Yes.")
        asked.last() shouldContain "gemini-3.5-flash-lite"
    }

    @Test
    fun `a day used up on every model is used up`() {
        models = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        refused(429, "quota_exceeded")
        refused(429, "quota_exceeded")
        ask("No.") shouldBe null
        gemini.isReady shouldBe false
    }

    @Test
    fun `a model that says nothing for long is not waited for`() {
        models = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        slowModel = "gemini-3.5-flash-lite"
        good("Ні.")
        val began = System.nanoTime()
        ask("No.") shouldBe listOf("Ні.")
        ((System.nanoTime() - began) / 1_000_000 < 3500) shouldBe true
        asked.size shouldBe 2
        gemini.isReady shouldBe true
    }

    @Test
    fun `a refused key is not tried on the other models`() {
        models = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        refused(403, "permission_denied")
        ask("No.") shouldBe null
        asked.size shouldBe 1
    }

    @Test
    fun `whoever has waited long enough goes on`() {
        delay = 1500
        good("Ні.")
        val began = System.nanoTime()
        runBlocking {
            withTimeoutOrNull(300) { gemini.translate(listOf(GeminiPage.Text("No.")), "Ukrainian", null) }
        } shouldBe
            null
        ((System.nanoTime() - began) / 1_000_000 < 1400) shouldBe true
        gemini.isReady shouldBe true
    }

    @Test
    fun `the key is checked on a word`() {
        good("Привіт!")
        runBlocking { gemini.check() }.getOrNull() shouldBe "gemini-3.5-flash-lite"
        refused(403, "permission_denied")
        runBlocking { gemini.check() }.exceptionOrNull()?.message shouldBe "no"
    }
}
