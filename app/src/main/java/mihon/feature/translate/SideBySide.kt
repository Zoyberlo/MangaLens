package mihon.feature.translate

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Work on a page done several pieces at once, one thread to each: the lines
 * PaddleOCR reads (four on a thread each take half the time of four threads on
 * one after the other, `decisions.md`), the search for bubbles, the looks for
 * missed ink, what each block stands on. Android-free; covered by `SideBySideTest`.
 */
internal object SideBySide {

    /** As many as a phone has fast cores. */
    const val THREADS = 4

    private val pool = ThreadPoolExecutor(THREADS, THREADS, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread(work, "translate-page").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    /**
     * [work] done on each of [items], the results in their order. Not to be
     * called from within [work]: the threads would wait for themselves.
     */
    fun <T, R> map(items: List<T>, work: (T) -> R): List<R> {
        if (items.size <= 1) return items.map(work)
        return pool.invokeAll(items.map { Callable { work(it) } }).map(::wait)
    }

    /** Begins [work] on one of the threads, to be waited for with [wait]. */
    fun <R> start(work: () -> R): Future<R> = pool.submit(Callable { work() })

    /**
     * Begins [work] on a thread of its own, to be waited for with [wait]: for what is itself
     * shared out with [map] while others wait for this one's end.
     */
    fun <R> startApart(work: () -> R): Future<R> =
        FutureTask { work() }.also { Thread(it, "translate-apart").apply { isDaemon = true }.start() }

    fun <R> wait(result: Future<R>): R = try {
        result.get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}
