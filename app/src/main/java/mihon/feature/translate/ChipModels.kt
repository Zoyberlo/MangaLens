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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    enum class Model(val asset: String) {
        PAGE("regions_page.tflite"),
        LINES("lines.tflite"),
        SECOND_LINES("second_lines.tflite"),
        SPREAD("regions_spread.tflite"),
        STRIP("regions_strip.tflite"),
    }

    /** What a model is tried on: the same work [onChip], which gives [expected], and [onProcessor], for the time. */
    class Trial(val expected: String, val onChip: (ChipRun) -> String?, val onProcessor: () -> Unit)

    private class Size(val inputs: List<TensorBuffer>, val outputs: List<TensorBuffer>)

    private class Loaded(private val model: CompiledModel) : AutoCloseable {
        private val sizes = HashMap<String, Size>()

        /** When it was asked last, as [System.nanoTime]. */
        var lastRun = System.nanoTime()
            private set

        fun run(size: String, input: FloatArray): FloatArray {
            val buffers = sizes.getOrPut(size) {
                Size(model.createInputBuffers(size), model.createOutputBuffers(size))
            }
            lastRun = System.nanoTime()
            buffers.inputs[0].writeFloat(input)
            model.run(buffers.inputs, buffers.outputs, size)
            return buffers.outputs[0].readFloat()
        }

        override fun close() {
            sizes.values.forEach { size -> (size.inputs + size.outputs).forEach(TensorBuffer::close) }
            model.close()
        }
    }

    // Loading takes seconds the first time and must not hold up a page
    private val loader = Executors.newSingleThreadScheduledExecutor {
        // Of the usual priority: the driver's own threads are made here and take it over. With a low one they
        // were late with every third answer, by 30 ms
        Thread(it, "chip-models").apply { isDaemon = true }
    }

    // The chip does one thing at a time
    private val lock = Any()
    private val loaded = HashMap<Model, Loaded>()
    private val trials = HashMap<Model, Trial>()
    private val asked = HashSet<Model>()

    // Both only on the loader's thread
    private var environment: Environment? = null
    private var isWatched = false

    private val folder = File(context.cacheDir, "chip")

    /** Changed whenever a page was read on the chip. */
    private val used = File(folder, "used")
    private val verdicts by lazy {
        // What an earlier version left: the second reader's program alone is 100 MB
        folder.listFiles { file ->
            file.extension == "bin" && "-${MODELS_VERSION}_" !in file.name
        }?.forEach(File::delete)
        ChipVerdicts(File(folder, "known.txt"), "${BuildConfig.VERSION_CODE} $MODELS_VERSION ${Build.FINGERPRINT}")
    }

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
                    if (isScarce) loader.execute { release() }
                }

                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = loader.execute { release() }
            },
        )
    }

    /** What [model] will be tried on when it is needed; without it, it is never loaded. */
    fun offer(model: Model, trial: Trial) = synchronized(asked) { trials[model] = trial }

    /**
     * Loads what an ordinary page needs, in the background, where it is of use; safe to call repeatedly. Called as
     * a page's reading starts.
     */
    fun prepare() = ORDINARY.forEach(::prepare)

    /**
     * The same when the reader opens, but only for someone who translated a page lately: the three take a quarter
     * of a gigabyte that one who only reads should not pay.
     */
    fun warmUp() {
        loader.execute { if (System.currentTimeMillis() - used.lastModified() < LATELY_MS) prepare() }
    }

    private fun prepare(model: Model) {
        if (refusal != null) return
        synchronized(asked) { if (model !in trials || !asked.add(model)) return }
        loader.execute { load(model) }
    }

    /** Whether [model] is loaded and found good. */
    fun isReady(model: Model): Boolean = synchronized(lock) { model in loaded }

    /** What [input] makes through the [size] of [model]; null when the processor has to do it. */
    fun run(model: Model, size: String, input: () -> FloatArray): FloatArray? {
        prepare(model)
        if (!isReady(model)) return null
        return try {
            val values = input()
            synchronized(lock) { loaded[model]?.run(size, values) }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Graphics chip: ${model.asset} failed" }
            val why = "${e.javaClass.simpleName}: ${e.message}"
            refusal = why
            loader.execute {
                verdicts.failed(model.name, why)
                release()
            }
            null
        }
    }

    /** For the settings: why the processor reads here; null when the chip does, or will at the next page. */
    fun whyNot(): String? = refusal
        ?: "too little memory".takeIf { !hasMemory() }
        ?: ORDINARY.firstNotNullOfOrNull { model -> verdicts.refusal(model.name)?.let { "${model.asset}: $it" } }

    private fun load(model: Model) {
        val trial = synchronized(asked) { trials.getValue(model) }
        if (refusal != null || !hasMemory() || verdicts.refusal(model.name) != null) return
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
            val compiled = Loaded(CompiledModel.create(context.assets, model.asset, options, own))
            val ready = System.nanoTime()
            faultOf(model, trial, compiled).also { fault ->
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
            verdicts.passed(model.name)
            used.writeText("")
        } else {
            verdicts.failed(model.name, wrong)
        }
        if (!isWatched) {
            isWatched = true
            loader.schedule(::releaseIdle, IDLE_MINUTES, TimeUnit.MINUTES)
        }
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

    /** Those that nothing was asked of for some minutes: a strip's finder in a book of pages, all of them after the last. */
    private fun releaseIdle() {
        val now = System.nanoTime()
        fun isIdle(one: Loaded) =
            TimeUnit.NANOSECONDS.toSeconds(now - one.lastRun) >= TimeUnit.MINUTES.toSeconds(IDLE_MINUTES)
        release(::isIdle)
        isWatched = synchronized(lock) { loaded.isNotEmpty() }
        if (isWatched) loader.schedule(::releaseIdle, 1, TimeUnit.MINUTES)
    }

    private fun release(isUnneeded: (Loaded) -> Boolean = { true }) {
        val gone = synchronized(lock) {
            loaded.filterValues(isUnneeded).onEach { (model, one) ->
                one.close()
                loaded -= model
            }.keys
        }
        synchronized(asked) { asked -= gone }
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
        val ORDINARY = listOf(Model.PAGE, Model.LINES, Model.SECOND_LINES)
        val LATELY_MS = TimeUnit.DAYS.toMillis(14)

        /** Bump when one of the models changes: the chip's programs and the verdicts are kept under it. */
        const val MODELS_VERSION = 1

        /** What a phone sold with 4 GB says it has. */
        const val MIN_MEMORY = 3_500_000_000L

        const val TIMES = 2
        const val IDLE_MINUTES = 5L
    }
}
