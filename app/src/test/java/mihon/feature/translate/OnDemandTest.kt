package mihon.feature.translate

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OnDemandTest {

    private class Large(private val closed: CountDownLatch) : AutoCloseable {
        var isOpen = true

        override fun close() {
            isOpen = false
            closed.countDown()
        }
    }

    private val made = AtomicInteger()
    private val closed = CountDownLatch(1)

    private fun large(idleMs: Long) = OnDemand({ idleMs }) {
        made.incrementAndGet()
        Large(closed)
    }

    @Test
    fun `it is made when first wanted, and once`() {
        val large = large(idleMs = 60_000)
        large.isMade shouldBe false
        large.prepare()
        large.use { it.isOpen } shouldBe true
        SideBySide.map(List(8) { it }) { large.use { own -> own.isOpen } }.all { it } shouldBe true
        made.get() shouldBe 1
    }

    @Test
    fun `it is closed when nobody wants it, and made anew`() {
        val large = large(idleMs = 1)
        large.use { }
        closed.await(10, TimeUnit.SECONDS) shouldBe true
        large.use { it.isOpen } shouldBe true
        made.get() shouldBe 2
    }

    @Test
    fun `it is not closed under those who use it`() {
        val large = large(idleMs = 1)
        large.use { own ->
            // From now on it is looked at whether anybody wants it
            large.use { }
            closed.await(1500, TimeUnit.MILLISECONDS) shouldBe false
            own.isOpen shouldBe true
        }
        closed.await(10, TimeUnit.SECONDS) shouldBe true
    }

    @Test
    fun `one that could not be made is known, and tried again`() {
        var isThere = false
        val large = OnDemand { if (isThere) AutoCloseable { } else error("no memory") }
        shouldThrow<IllegalStateException> { large.prepare() }
        large.hasFailed shouldBe true
        isThere = true
        large.prepare()
        large.hasFailed shouldBe false
    }
}
