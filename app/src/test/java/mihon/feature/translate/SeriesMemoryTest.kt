package mihon.feature.translate

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class SeriesMemoryTest {

    private val memory = SeriesMemory()

    @Test
    fun `a name keeps its first translation, a text its last`() {
        memory.add("a", mapOf("Rose" to "Роуз"), listOf("Hi" to "Привіт"))
        memory.add("a", mapOf("Rose" to "Троянда"), listOf("Hi" to "Вітаю"))
        memory.of("a").names shouldBe mapOf("Rose" to "Роуз")
        memory.of("a").before shouldBe listOf("Hi" to "Вітаю")
    }

    @Test
    fun `the texts asked for now are not among those before`() {
        memory.add("a", emptyMap(), listOf("Hi" to "Привіт", "Bye" to "Бувай"))
        memory.of("a", listOf("Hi")).before shouldBe listOf("Bye" to "Бувай")
        memory.of("b").before shouldBe emptyList()
    }

    @Test
    fun `the oldest goes first`() {
        memory.add("a", emptyMap(), List(50) { "text $it" to "$it" })
        memory.of("a").before shouldHaveSize 20
        memory.of("a").before.last() shouldBe ("text 49" to "49")
        repeat(20) { memory.add("series $it", emptyMap(), listOf("x" to "y")) }
        memory.of("a").before shouldBe emptyList()
    }
}
