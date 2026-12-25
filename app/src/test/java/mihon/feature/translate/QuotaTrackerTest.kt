package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class QuotaTrackerTest {

    private val store = InMemoryPreferenceStore()
    private val used = store.getInt("used", 0)

    private fun tracker(limit: Int, period: String = currentQuotaPeriod()) = QuotaTracker(
        QuotaKind.DEEPL,
        store.getInt("limit", limit),
        used,
        store.getString("period", period),
        QuotaNotifier(),
    )

    @Test
    fun `answers that come at once are all counted`() {
        val tracker = tracker(limit = 0)
        SideBySide.map(List(SideBySide.THREADS) { it }) { repeat(5_000) { tracker.record(1) } }
        tracker.used() shouldBe SideBySide.THREADS * 5_000
    }

    @Test
    fun `nothing is spent past the limit, and a new month begins at nothing`() {
        val tracker = tracker(limit = 10)
        tracker.record(8)
        tracker.canSpend(2) shouldBe true
        tracker.canSpend(3) shouldBe false
        val later = tracker(limit = 10, period = "2020-01")
        later.used() shouldBe 0
        later.canSpend(10) shouldBe true
    }
}
