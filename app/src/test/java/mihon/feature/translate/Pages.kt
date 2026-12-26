package mihon.feature.translate

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Gradle gives the tests 512 MB, and a page image with its pixels takes up to 40. */
private const val PAGES_AT_ONCE = 5

/**
 * [work] on each page, several at once, its answers in the pages' order: for the tests that read page images, which
 * took four of the gate's five minutes one page after another. [atOnce]: fewer where long strips are among them.
 * [work] must not set [BubbleDetector.debug], which all threads share.
 */
internal fun <A, B> Collection<A>.mapPages(atOnce: Int = PAGES_AT_ONCE, work: (A) -> B): List<B> {
    val pool = Executors.newFixedThreadPool(atOnce)
    return try {
        map { page -> pool.submit(Callable { work(page) }) }.map { it.get() }
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } finally {
        pool.shutdownNow()
    }
}
