package mihon.feature.translate

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.BuildConfig
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Our three models on the phone's graphics chip (LiteRT, OpenCL, half
 * precision): three to four times as fast as ONNX Runtime on the processor, which
 * is free for the rest meanwhile. The models are made from the ONNX ones and read
 * the same (`decisions.md`, "The models run on the graphics chip").
 *
 * Nothing waits for it: until a model is loaded, and on a phone whose chip can't,
 * reads wrongly or is no quicker, each run is null and the processor does the work.
 */
@Inject
@SingleIn(AppScope::class)
class ChipModels(private val context: Context) {

    /** Which of our models. */
    enum class Model(val asset: String, val idleSeconds: Long, val waitMs: Long, val isFinder: Boolean = true) {
        // The finders take 50 to 190 MB, work once a page and are there again in a tenth of a second. The processor
        // takes 0.6 to 3 s for one picture, and up to 370 MB meanwhile
        PAGE("regions_page.tflite", idleSeconds = 10, waitMs = 1000),
        LINES("lines.tflite", idleSeconds = 120, waitMs = 400, isFinder = false),
        SECOND_LINES("second_lines.tflite", idleSeconds = 120, waitMs = 0, isFinder = false),
        SPREAD("regions_spread.tflite", idleSeconds = 10, waitMs = 3000),
        STRIP("regions_strip.tflite", idleSeconds = 10, waitMs = 1000),
    }

    /** What a model is tried on: the same work [onChip], which gives [expected], and [onProcessor], for the time. */
    class Trial(val expected: String, val onChip: (ChipRun) -> String?, val onProcessor: () -> Unit)

    private class Size(val inputs: List<TensorBuffer>, val outputs: List<TensorBuffer>)

    private class Loaded(val model: Model, private val compiled: CompiledModel) : AutoCloseable {
        private val sizes = HashMap<String, Size>()

        /** When it was asked last, as [System.nanoTime]. */
        private var lastRun = System.nanoTime()

        /** From when on it is not worth its memory. */
        val idleAt get() = lastRun + TimeUnit.SECONDS.toNanos(model.idleSeconds)

        fun touch() {
            lastRun = System.nanoTime()
        }

        fun run(size: String, input: FloatArray): FloatArray {
            val buffers = sizes.getOrPut(size) {
                Size(compiled.createInputBuffers(size), compiled.createOutputBuffers(size))
            }
            lastRun = System.nanoTime()
            buffers.inputs[0].writeFloat(input)
            compiled.run(buffers.inputs, buffers.outputs, size)
            return buffers.outputs[0].readFloat()
        }

        override fun close() {
            sizes.values.forEach { size -> (size.inputs + size.outputs).forEach(TensorBuffer::close) }
            compiled.close()
        }
    }

    // Loading takes seconds the first time and must not hold up a page. One after another: side by side they wait for
    // each other in the library, and all are later
    private val loader = Executors.newSingleThreadScheduledExecutor {
        // Of the usual priority: the driver's own threads are made here and take it over. With a low one they
        // were late with every third answer, by 30 ms
        Thread(it, "chip-models").apply { isDaemon = true }
    }

    // The chip does one thing at a time
    private val lock = Any()
    private val loaded = HashMap<Model, Loaded>()
    private val trials = HashMap<Model, Trial>()
    private val asked = HashMap<Model, Future<*>>()

    /** How many pages are being read now. */
    private val pagesRead = AtomicInteger()

    /** What the last page was searched with, and so the next most likely: the first asked for it, not that of a piece. */
    @Volatile
    private var finder = Model.PAGE

    @Volatile
    private var isFinderKnown = false

    /** Those found good since the app started: loaded again for a page that waits, they need no second trial. */
    private val verified: MutableSet<Model> = ConcurrentHashMap.newKeySet()

    private val folder = File(context.cacheDir, "chip")

    /** Changed whenever a page is read, on the chip or not. */
    private val used = File(folder, "used")
    private val verdicts by lazy {
        // What an earlier version left: the second reader's program alone is 100 MB
        folder.listFiles { file ->
            file.extension == "bin" && "-${MODELS_VERSION}_" !in file.name
        }?.forEach(File::delete)
        ChipVerdicts(File(folder, "known.txt"), "${BuildConfig.VERSION_CODE} $MODELS_VERSION ${Build.FINGERPRINT}")
    }

    // Both only on the loader's thread
    private var environment: Environment? = null
    private var watch: ScheduledFuture<*>? = null

    /** Why the chip is not used any more, until the app starts again. */
    @Volatile
    private var refusal: String? = null

    init {
        context.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    logcat(LogPriority.DEBUG) { "Graphics chip: memory level $level" }
                    @Suppress("DEPRECATION")
                    val isScarce = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                    if (isScarce) releaseAll()
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = releaseAll()
            },
        )
    }

    /** What [model] will be tried on when it is needed; without it, it is never loaded. */
    fun offer(model: Model, trial: Trial) = synchronized(asked) { trials[model] = trial }

    /**
     * Loads what a page like the last one needs, in the background, where it is of use; safe to call repeatedly.
     * Called when somebody is about to ask for a page.
     */
    fun prepare() = (listOf(finder) + READERS).forEach(::prepare)

    /**
     * Around the reading of a page. After the last one the finders are let go of at once: what follows takes much
     * memory itself, and the next page has them again before it needs them.
     */
    internal inline fun <T> readingPage(read: () -> T): T {
        pageBegins()
        try {
            return read()
        } finally {
            pageEnds()
        }
    }

    private fun pageBegins() {
        pagesRead.incrementAndGet()
        isFinderKnown = false
        // Which finder it needs is known when it is asked
        READERS.forEach(::prepare)
        loader.execute {
            try {
                folder.mkdirs()
                used.writeText("")
            } catch (e: IOException) {
                logcat(LogPriority.WARN, e) { "Graphics chip: no room for its files" }
            }
        }
    }

    private fun pageEnds() {
        if (pagesRead.decrementAndGet() > 0) return
        loader.execute { if (pagesRead.get() == 0) release { it.model.isFinder } }
    }

    /** Whether someone translated a page lately, and is likely to again. */
    fun wasUsedLately(): Boolean = System.currentTimeMillis() - used.lastModified() < LATELY_MS

    private fun prepare(model: Model) {
        if (refusal != null) return
        synchronized(asked) {
            if (model !in trials) return
            if (model in asked) {
                // Not to be let go of just before the page that is about to come
                synchronized(lock) { loaded[model]?.touch() }
                return
            }
            asked[model] = loader.submit { load(model) }
        }
    }

    /**
     * Whether the chip will most likely do all of an ordinary page: it did in this version of the app, and there is
     * the memory. The processor's sessions need not be made ahead then.
     */
    fun isTrusted(): Boolean =
        refusal == null && hasMemory() &&
            ORDINARY.all { verdicts.hasPassed(it.name) && verdicts.refusal(it.name) == null }

    /** How long the processor's session for the work of [model] is worth keeping. */
    fun idleMsBeside(model: Model): Long = if (isReady(model)) OnDemand.SPARE_MS else OnDemand.IDLE_MS

    /** Whether [model] is loaded and found good. */
    fun isReady(model: Model): Boolean = synchronized(lock) { model in loaded }

    /** What [input] makes through the [size] of [model]; null when the processor has to do it. */
    fun run(model: Model, size: String, input: () -> FloatArray): FloatArray? {
        if (model.isFinder && !isFinderKnown) {
            finder = model
            isFinderKnown = true
        }
        prepare(model)
        if (!isReady(model) && !comesSoon(model)) return null
        return try {
            val values = input()
            synchronized(lock) { loaded[model]?.run(size, values) }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Graphics chip: ${model.asset} failed" }
            val why = "${e.javaClass.simpleName}: ${e.message}"
            refusal = why
            verdicts.failed(model.name, why)
            releaseAll()
            null
        }
    }

    /**
     * Waits a little for a model that is being loaded and did well before: a finder let go of is there again in a
     * tenth of a second, and the processor would have to load its own first and take several times as long. Not for
     * the second reader, which takes over a second.
     */
    private fun comesSoon(model: Model): Boolean {
        if (model.waitMs == 0L || !verdicts.hasPassed(model.name)) return false
        val loading = synchronized(asked) { asked[model] } ?: return false
        try {
            loading.get(model.waitMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            return false
        } catch (e: ExecutionException) {
            return false
        }
        return isReady(model)
    }

    /** For the settings: why the processor reads here; null when the chip does, or will at the next page. */
    fun whyNot(): String? = refusal
        ?: "too little memory".takeIf { !hasMemory() }
        ?: ORDINARY.firstNotNullOfOrNull { model -> verdicts.refusal(model.name)?.let { "${model.asset}: $it" } }

    private fun load(model: Model) {
        val trial = synchronized(asked) { trials.getValue(model) }
        if (refusal != null || !hasMemory() || verdicts.refusal(model.name) != null) return
        // They take 100 and 190 MB, and a page needs one of them
        if (model in PAGE_OR_SPREAD) release { it.model in PAGE_OR_SPREAD && it.model != model }
        val began = System.nanoTime()
        val wrong = try {
            verdicts.begin(model.name)
            val own = environment ?: Environment.create().also { environment = it }
            folder.mkdirs()
            val options = CompiledModel.Options(Accelerator.GPU).apply {
                gpuOptions = CompiledModel.GpuOptions(
                    serializationDir = folder.path,
                    modelCacheKey = "${model.name.lowercase()}-$MODELS_VERSION",
                    serializeProgramCache = true,
                )
            }
            val compiled = Loaded(model, CompiledModel.create(context.assets, model.asset, options, own))
            val ready = System.nanoTime()
            // Its first run takes longer, so the trial is no loss while no page waits
            val isWaitedFor = model in verified && pagesRead.get() > 0
            (if (isWaitedFor) null else faultOf(model, trial, compiled)).also { fault ->
                if (fault == null) synchronized(lock) { loaded[model] = compiled } else compiled.close()
                logcat(LogPriority.INFO) {
                    "Graphics chip: ${model.asset} loaded in ${(ready - began) / 1_000_000} ms, tried in " +
                        "${(System.nanoTime() - ready) / 1_000_000} ms: ${fault ?: "in use"}"
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Graphics chip: ${model.asset} can't be used" }
            "${e.javaClass.simpleName}: ${e.message}"
        }
        if (wrong == null) {
            verified += model
            verdicts.passed(model.name)
        } else {
            verdicts.failed(model.name, wrong)
            // It did well before, so the memory may have been short for a moment: the next page tries again
            if (model in verified) synchronized(asked) { asked -= model }
        }
        watchIdle()
    }

    /** What is wrong with [own] by the [trial], or null: a chip may answer nonsense without failing, or be slow. */
    private fun faultOf(model: Model, trial: Trial, own: Loaded): String? {
        val chip = ChipRun { size, input ->
            val values = input()
            synchronized(lock) { own.run(size, values) }
        }
        val read = trial.onChip(chip)
        if (read != trial.expected) return "it read \"$read\" for \"${trial.expected}\""
        if (verdicts.hasPassed(model.name)) return null
        // Each has run once by now: the first time takes longer
        trial.onProcessor()
        val times = (1..TIMES).map {
            val began = System.nanoTime()
            trial.onChip(chip)
            System.nanoTime() - began
        }
        val processors = (1..TIMES).map {
            val began = System.nanoTime()
            trial.onProcessor()
            System.nanoTime() - began
        }
        val (ownMs, processorMs) = listOf(times, processors).map { it.min() / 1_000_000 }
        logcat(LogPriority.INFO) { "Graphics chip: ${model.asset} takes $ownMs ms, the processor $processorMs" }
        return "slower than the processor".takeIf { ownMs >= processorMs }
    }

    /** Lets go of those that nothing was asked of for a while. */
    private fun releaseIdle() {
        val now = System.nanoTime()
        release { it.idleAt <= now }
        watchIdle()
    }

    /** Looks again when the first of those loaded may be idle. On the loader's thread. */
    private fun watchIdle() {
        watch?.cancel(false)
        val first = synchronized(lock) { loaded.values.minOfOrNull { it.idleAt } }
        watch = first?.let {
            loader.schedule(
                ::releaseIdle,
                (it - System.nanoTime()).coerceAtLeast(0) + A_LITTLE_NS,
                TimeUnit.NANOSECONDS,
            )
        }
    }

    private fun releaseAll() = loader.execute { release { true } }

    /** On the loader's thread. */
    private fun release(isUnneeded: (Loaded) -> Boolean) {
        // In this order everywhere. Whoever asks for one now has it loaded anew
        val gone = synchronized(asked) {
            synchronized(lock) {
                loaded.filterValues(isUnneeded).onEach { (model, one) ->
                    one.close()
                    loaded -= model
                }.keys
            }.also { asked -= it }
        }
        if (gone.isNotEmpty()) {
            logcat(LogPriority.DEBUG) {
                "Graphics chip: let go of ${gone.joinToString { it.asset }}"
            }
        }
    }

    private fun hasMemory(): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return !manager.isLowRamDevice && memory.totalMem >= MIN_MEMORY
    }

    private companion object {
        val READERS = listOf(Model.LINES, Model.SECOND_LINES)
        val ORDINARY = READERS + Model.PAGE

        /** Only one of these is held: it is let go when the other is asked. */
        val PAGE_OR_SPREAD = setOf(Model.PAGE, Model.SPREAD)
        const val A_LITTLE_NS = 100_000_000L

        val LATELY_MS = TimeUnit.DAYS.toMillis(14)

        /** Bump when one of the models changes: the chip's programs and the verdicts are kept under it. */
        const val MODELS_VERSION = 2

        /** What a phone sold with 4 GB says it has. */
        const val MIN_MEMORY = 3_500_000_000L

        const val TIMES = 2
    }
}

/** [load]s a model of the processor's before it is needed. A failure costs nothing yet: whoever needs it finds out. */
internal fun Any.loadAhead(load: () -> Unit) = try {
    load()
} catch (e: Throwable) {
    // Out of memory too
    logcat(LogPriority.WARN, e) { "A model can't be loaded ahead" }
}
