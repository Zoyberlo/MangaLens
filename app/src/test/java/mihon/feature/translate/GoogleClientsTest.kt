package mihon.feature.translate

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * Google's keyless endpoint answers HTTP 429 to many users: the client that
 * gets one rests, and the same request goes through the next.
 */
@Execution(ExecutionMode.CONCURRENT)
class GoogleClientsTest {

    private class RateLimited : Exception("HTTP 429")
    private class TimedOut : java.io.InterruptedIOException("timeout")

    private var clock = 0L
    private val rested = mutableListOf<String>()
    private val clients = GoogleClients(now = { clock }, cooldownMs = 1000, onCooldown = { rested += it })
    private val isRateLimit: (Throwable) -> Boolean = { it is RateLimited }

    /** The clients asked, in order, until one answers; [refusing] answer 429. */
    private fun ask(vararg refusing: String): Pair<GoogleClients.Answer<String>?, List<String>> {
        val asked = mutableListOf<String>()
        val answer = runBlocking {
            clients.call(isRateLimit) { client ->
                asked += client
                if (client in refusing) throw RateLimited()
                "answer from $client"
            }
        }
        return answer to asked
    }

    @Test
    fun `gtx answers when it can`() {
        val (answer, asked) = ask()
        answer shouldBe GoogleClients.Answer("gtx", "answer from gtx")
        asked shouldBe listOf("gtx")
        rested shouldBe emptyList()
    }

    @Test
    fun `a 429 rests that client and the same request goes to the next`() {
        val (answer, asked) = ask("gtx")
        answer?.client shouldBe "at"
        asked shouldBe listOf("gtx", "at")
        rested shouldBe listOf("gtx")
    }

    @Test
    fun `a resting client is not asked again`() {
        ask("gtx").second shouldBe listOf("gtx", "at")
        val (answer, asked) = ask()
        answer?.client shouldBe "at"
        asked shouldBe listOf("at")
    }

    @Test
    fun `a rest expires`() {
        ask("gtx").second shouldBe listOf("gtx", "at")
        clock = 999
        ask().second shouldBe listOf("at")
        clock = 1000
        ask().second shouldBe listOf("gtx")
    }

    @Test
    fun `the third client is the last one asked`() {
        val (answer, asked) = ask("gtx", "at")
        answer?.client shouldBe "dict-chrome-ex"
        asked shouldBe listOf("gtx", "at", "dict-chrome-ex")
    }

    @Test
    fun `with all three resting Google counts as failed, and nothing is asked`() {
        ask("gtx", "at", "dict-chrome-ex").first shouldBe null
        rested shouldBe listOf("gtx", "at", "dict-chrome-ex")
        val (answer, asked) = ask()
        answer shouldBe null
        asked shouldBe emptyList()
    }

    @Test
    fun `a timeout is not a 429, no rest and no other client`() {
        val asked = mutableListOf<String>()
        shouldThrow<TimedOut> {
            runBlocking {
                clients.call(isRateLimit) { client ->
                    asked += client
                    throw TimedOut()
                }
            }
        }
        asked shouldBe listOf("gtx")
        rested shouldBe emptyList()
        clients.isResting("gtx") shouldBe false
    }
}
