package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.time.Instant

@Execution(ExecutionMode.CONCURRENT)
class GeminiModelsTest {

    @Test
    fun `the newest finished Flash-Lite translates, and the older ones after it`() {
        GeminiModels.forTranslation(
            listOf(
                "gemini-3.8-flash",
                "gemini-2.5-flash-lite",
                "gemini-3.1-flash-lite",
                "gemini-3.5-flash-lite",
                "gemini-4-flash-lite-preview",
                "gemini-3.1-flash-lite-image",
                "gemini-2.5-pro",
                "text-embedding-004",
                "gemma-4-27b-it",
            ),
        ) shouldBe listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite")
        GeminiModels.forTranslation(listOf("gemini-3.6-flash", "gemini-3.8-flash")) shouldBe
            listOf("gemini-3.8-flash", "gemini-3.6-flash")
        GeminiModels.forTranslation(listOf("gemini-2.5-pro", "gemini-flash-latest")) shouldBe emptyList()
    }

    @Test
    fun `it thinks as little as it can`() {
        GeminiModels.leastThinking("gemini-3.5-flash-lite") shouldBe "minimal"
        GeminiModels.leastThinking("gemini-3.8-flash") shouldBe "low"
        GeminiModels.leastThinking("gemini-2.5-flash-lite") shouldBe null
    }

    @Test
    fun `a used up day rests until midnight on the Pacific, a busy minute a minute`() {
        // 22:30 the evening before, in winter
        val now = Instant.parse("2026-12-25T06:30:00Z").toEpochMilli()
        GeminiModels.restAfter(429, "quota_exceeded", now) shouldBe 90 * 60_000L
        GeminiModels.restAfter(429, "rate_limit_exceeded", now) shouldBe 60_000L
        GeminiModels.restAfter(403, "permission_denied", now) shouldBe Long.MAX_VALUE
        GeminiModels.restAfter(503, null, now) shouldBe 30_000L
        GeminiModels.restAfter(404, "model_not_found", now) shouldBe 0L
    }
}
