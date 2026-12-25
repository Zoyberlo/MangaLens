package mihon.feature.translate

import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class AskBesideTest {

    private class Outcome(val shown: List<Pair<Int, String?>>, val tookMs: Long)

    /** Three texts; the others need [othersMs] for each. */
    private fun ask(better: Map<Int, String>, betterMs: Long, othersMs: Long): Outcome {
        val shown = mutableListOf<Pair<Int, String?>>()
        val began = System.nanoTime()
        runBlocking {
            askBeside(
                texts = listOf(0, 1, 2),
                better = {
                    delay(betterMs)
                    better
                },
                others = { onEach ->
                    for (index in 0..2) {
                        delay(othersMs)
                        onEach(index, "google $index".takeIf { index != 2 })
                    }
                },
            ) { index, translation -> shown += index to translation }
        }
        return Outcome(shown.sortedBy { it.first }, (System.nanoTime() - began) / 1_000_000)
    }

    @Test
    fun `one that answers all is taken, and the others are not waited for`() {
        val all = mapOf(0 to "a", 1 to "b", 2 to "c")
        val outcome = ask(all, betterMs = 50, othersMs = 5000)
        outcome.shown shouldBe listOf(0 to "a", 1 to "b", 2 to "c")
        outcome.tookMs shouldBeLessThan 3000
    }

    @Test
    fun `one that answers nothing leaves it to the others`() {
        ask(emptyMap(), betterMs = 100, othersMs = 5).shown shouldBe listOf(0 to "google 0", 1 to "google 1", 2 to null)
    }

    @Test
    fun `each text is shown once, whoever is first`() {
        val expected = listOf(0 to "google 0", 1 to "b", 2 to null)
        ask(mapOf(1 to "b"), betterMs = 100, othersMs = 5).shown shouldBe expected
        ask(mapOf(1 to "b"), betterMs = 0, othersMs = 50).shown shouldBe expected
    }
}
