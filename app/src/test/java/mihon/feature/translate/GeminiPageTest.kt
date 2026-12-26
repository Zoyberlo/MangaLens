package mihon.feature.translate

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class GeminiPageTest {

    private val texts = listOf("Rose! Wait...", "I'm going home.")
    private val page = listOf(GeminiPage.Text(texts[0], 80, 10), GeminiPage.Text(texts[1], 20, 15))

    private fun body(said: String, status: String = "completed") =
        """{"id":"x","status":"$status","steps":[{"type":"thought"},{"type":"model_output","content":[{"type":"text","text":${JsonPrimitive(
            said,
        )}}]}]}"""

    private fun read(said: String, status: String = "completed") = GeminiPage.read(
        Json,
        body(said, status),
        texts,
        "Ukrainian",
    )

    @Test
    fun `the request has the page, what is known and nothing to be kept`() {
        val known = SeriesMemory.Known(mapOf("Rose" to "Роуз"), listOf("Hi" to "Привіт"))
        val request = GeminiPage.request("gemini-3.5-flash-lite", "minimal", page, "Ukrainian", known, true)
        request["store"].toString() shouldBe "false"
        request["generation_config"]!!.jsonObject["thinking_level"]!!.jsonPrimitive.content shouldBe "minimal"
        val input = Json.parseToJsonElement(request["input"]!!.jsonPrimitive.content).jsonObject
        input["names"]!!.jsonObject["Rose"]!!.jsonPrimitive.content shouldBe "Роуз"
        input["texts"]!!.jsonArray.map { it.jsonObject["t"]!!.jsonPrimitive.content } shouldBe texts
        input["texts"]!!.jsonArray[0].jsonObject["x"].toString() shouldBe "80"
        request["system_instruction"]!!.jsonPrimitive.content shouldContain "right to left"
        ("title" in input) shouldBe false
        val plain = GeminiPage.request("m", null, page, "Ukrainian", known, title = "Rose and I")
        plain["generation_config"]!!.jsonObject.keys shouldBe setOf("temperature")
        plain["input"]!!.jsonPrimitive.content shouldContain "\"title\":\"Rose and I\""
    }

    @Test
    fun `each number gets its text, whatever their order`() {
        val answer = read(
            """{"texts":[{"i":2,"t":"Я йду додому."},{"i":1,"t":"Роуз! Зачекай..."}],"names":[{"name":"Rose","t":"Роуз"},{"name":"Bob","t":"Боб"}]}""",
        )!!
        answer.texts shouldBe listOf("Роуз! Зачекай...", "Я йду додому.")
        // Bob is not on the page
        answer.names shouldBe mapOf("Rose" to "Роуз")
    }

    @Test
    fun `one left out or handed back is none, the others stand`() {
        read("""{"texts":[{"i":1,"t":"Роуз! Зачекай..."}],"names":[]}""")!!.texts shouldBe
            listOf("Роуз! Зачекай...", null)
        read("""{"texts":[{"i":1,"t":"..."},{"i":2,"t":"I'm going home"}],"names":[]}""")!!.texts shouldBe
            listOf(null, null)
    }

    @Test
    fun `a word in letters of two alphabets, with one Ukrainian has not, or in two forms, is none`() {
        read(
            """{"texts":[{"i":1,"t":"Роуз! Зачeкaй, Чim..."},{"i":2,"t":"В добу катастрофы."}],"names":[]}""",
        )!!.texts shouldBe
            listOf(null, null)
        read("""{"texts":[{"i":1,"t":"Ха... آہ..."},{"i":2,"t":"Я не впевнений(-а)."}],"names":[]}""")!!.texts shouldBe
            listOf(null, null)
        // A Latin word by itself is a name or a mark
        read(
            """{"texts":[{"i":1,"t":"Роуз! Дивись Twitter-ом..."},{"i":2,"t":"Я йду додому."}],"names":[]}""",
        )!!.texts shouldBe
            listOf("Роуз! Дивись Twitter-ом...", "Я йду додому.")
    }

    @Test
    fun `numbers nobody asked for, or twice the same, make it no answer`() {
        read("""{"texts":[{"i":1,"t":"а"},{"i":2,"t":"б"},{"i":3,"t":"в"}],"names":[]}""") shouldBe null
        read("""{"texts":[{"i":1,"t":"а"},{"i":1,"t":"б"}],"names":[]}""") shouldBe null
    }

    @Test
    fun `an answer cut short is none`() {
        read("""{"texts":[{"i":1,"t":"а"}],"names":[]}""", status = "incomplete") shouldBe null
    }
}
