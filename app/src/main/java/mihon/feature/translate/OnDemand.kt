package mihon.feature.translate

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Something large, a model's session, that is [make]d when it is first wanted and closed when nobody wanted it for
 * [idleMs]: on a phone whose graphics chip reads, the processor's sessions are wanted now and then, and were 100 MB
 * that stayed. Pure; covered by `OnDemandTest`.
 */
internal class OnDemand<T : AutoCloseable>(private val idleMs: () -> Long = { IDLE_MS }, private val make: () -> T) {

    private var made: T? = null
    private var users = 0
    private var lastUse = 0L
    private var isWatched = false

    /** Whether it could not be made the last time. */
    @Volatile
    var hasFailed = false
        private set

    val isMade: Boolean get() = synchronized(this) { made != null }

    /** [block] with it. Several may use it at once; it is not closed meanwhile. */
    inline fun <R> use(block: (T) -> R): R {
        val own = take()
        try {
            return block(own)
        } finally {
            giveBack()
        }
    }

    private fun take(): T = synchronized(this) {
        val own = made ?: try {
            make().also { made = it }
        } catch (e: Throwable) {
            hasFailed = true
            throw e
        }
        hasFailed = false
        users++
        own
    }

    private fun giveBack() = synchronized(this) {
        users--
        lastUse = System.nanoTime()
        if (!isWatched) watch(idleMs())
    }

    /** Makes it ahead of its use. */
    fun prepare() = use { }

    private fun watch(afterMs: Long) {
        isWatched = true
        // Not later than that: by then the chip may be there
        watcher.schedule(::closeIdle, afterMs.coerceIn(SOON_MS, SPARE_MS), TimeUnit.MILLISECONDS)
    }

    private fun closeIdle() = synchronized(this) {
        isWatched = false
        val left = idleMs() - (System.nanoTime() - lastUse) / 1_000_000
        if (users > 0 || left > 0) {
            watch(left)
        } else {
            made?.close()
            made = null
        }
    }

    companion object {
        /** As long as the graphics chip keeps a model nobody asks ([ChipModels]). */
        const val IDLE_MS = 5 * 60_000L

        /** Where the chip does the work, and this is wanted for what it can't. */
        const val SPARE_MS = 60_000L

        private const val SOON_MS = 1_000L

        private val watcher = Executors.newSingleThreadScheduledExecutor {
            Thread(it, "translate-idle").apply { isDaemon = true }
        }
    }
}
