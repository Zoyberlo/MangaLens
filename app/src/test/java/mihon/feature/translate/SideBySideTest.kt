package mihon.feature.translate

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SideBySideTest {

    @Test
    fun `works on several at once and keeps their order`() {
        // Each waits for the others: one after the other none would end
        val all = CountDownLatch(SideBySide.THREADS)
        SideBySide.map((1..SideBySide.THREADS).toList()) {
            all.countDown()
            all.await(10, TimeUnit.SECONDS) to it
        } shouldBe (1..SideBySide.THREADS).map { true to it }
        SideBySide.map((1..50).toList()) { it * 2 } shouldBe (1..50).map { it * 2 }
    }

    @Test
    fun `what one of them throws comes out as it is`() {
        shouldThrow<IllegalStateException> {
            SideBySide.map(listOf(1, 2, 3)) { check(it != 2) { "two" } }
        }.message shouldBe "two"
        SideBySide.wait(SideBySide.start { "and it goes on" }) shouldBe "and it goes on"
    }
}
