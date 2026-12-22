package mihon.feature.translate.saved

import android.content.Context
import android.util.LruCache
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import logcat.LogPriority
import mihon.feature.translate.TextBox
import mihon.feature.translate.TextRegions.area
import mihon.feature.translate.TextRegions.overlapWith
import mihon.feature.translate.debug.FixtureJson
import mihon.feature.translate.debug.FixtureWriter
import mihon.feature.translate.debug.TranslationTrace
import mihon.feature.translate.debug.toFixtureJson
import mihon.feature.translate.debug.toTextBox
import mihon.feature.translate.debug.toTrace
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StoragePreferences

/**
 * The pages the reader's save button has kept because they were misread: each
 * one's image, what every translation of it saw, and the frames drawn round text
 * that was not found. They lie in the app's storage folder and go nowhere from
 * there. Spec: `.agent/specs/save-misread-pages.md`.
 *
 * A page is what [SavedPageNames.page] calls it. Call the suspend functions off the main thread.
 */
@Inject
@SingleIn(AppScope::class)
class SavedPages(
    private val context: Context,
    private val storagePreferences: StoragePreferences,
) {

    private val traces = LruCache<String, List<TranslationTrace>>(MAX_TRACED_PAGES)
    private val files = Mutex()
    private val lines = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** The saved pages, each with the number of its lines. */
    val linesByPage: StateFlow<Map<String, Int>> = lines.asStateFlow()

    /** Keeps what a translation of [page] saw for as long as the app runs, in case the page gets saved. */
    fun remember(page: String, trace: TranslationTrace) {
        synchronized(traces) { traces.put(page, withNewer(traces.get(page).orEmpty(), trace.copy(page = page))) }
    }

    fun isTranslated(page: String): Boolean = synchronized(traces) { traces.get(page) != null }

    /** Reads again what the folder holds. */
    suspend fun refresh() = files.withLock { count(folder(isCreated = false)) }

    /** Saves [page] with what its translations saw. False when the folder cannot be written. */
    suspend fun save(page: String, image: ByteArray): Boolean = change { folder -> folder.writePage(page, image) }

    /** Adds a frame, in full-image pixels, to [page], which is saved with it if it was not. */
    suspend fun addFrame(frames: SavedFrames, image: ByteArray): Boolean = change { folder ->
        val page = frames.page
        if (page !in lines.value) folder.writePage(page, image)
        val old = folder.names().filter { SavedPageNames.isOf(page, it) && SavedPageNames.isFrames(it) }
        val all = old.flatMap { name ->
            FixtureJson.decodeFromString(SavedFrames.serializer(), folder.read(name)).frames
        } + frames.frames
        val text = FixtureJson.encodeToString(SavedFrames.serializer(), frames.copy(frames = all))
        folder.write(SavedPageNames.frames(page, all.size), text.toByteArray())
        old.forEach { folder.findFile(it)?.delete() }
    }

    /** Removes everything saved of [page]. */
    suspend fun remove(page: String): Boolean = change { folder ->
        val own = folder.names().filter { SavedPageNames.isOf(page, it) }
        // The image last: without a .json it is no saved page
        own.sortedByDescending { it.endsWith(".json") }.forEach { name ->
            check(folder.findFile(name)?.delete() != false) { "Could not delete $name" }
        }
    }

    private fun UniFile.writePage(page: String, image: ByteArray) {
        write(SavedPageNames.image(page, FixtureWriter.imageExtension(image)), image)
        synchronized(traces) { traces.get(page) }.orEmpty().forEachIndexed { index, trace ->
            write(
                SavedPageNames.trace(page, index + 1, trace.deduped.size),
                trace.toFixtureJson().toByteArray(),
            )
        }
    }

    private suspend fun change(block: (UniFile) -> Unit): Boolean = files.withLock {
        val folder = folder(isCreated = true)
        val isDone = try {
            block(checkNotNull(folder) { "No storage folder" })
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not change the saved pages" }
            false
        }
        count(folder)
        isDone
    }

    private fun count(folder: UniFile?) {
        lines.value = SavedPageNames.linesByPage(folder?.names().orEmpty())
    }

    /** Null when the storage folder is gone or not chosen, or nothing was ever saved and it is not [isCreated] now. */
    private fun folder(isCreated: Boolean): UniFile? = try {
        val storage = UniFile.fromUri(context, storagePreferences.baseStorageDirectory.get().toUri())
            ?.takeIf { it.exists() }
        if (isCreated) {
            storage?.createDirectory(FOLDER)?.also { DiskUtil.createNoMediaFile(it, context) }
        } else {
            storage?.findFile(FOLDER)
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Could not open the folder of the saved pages" }
        null
    }

    private fun UniFile.names(): List<String> = listFiles().orEmpty().mapNotNull { it.name }

    private fun UniFile.read(name: String): String =
        checkNotNull(findFile(name)) { "No $name" }.openInputStream().use { it.readBytes().decodeToString() }

    private fun UniFile.write(name: String, bytes: ByteArray) {
        checkNotNull(createFile(name)) { "Could not create $name" }.openOutputStream().use { it.write(bytes) }
    }

    companion object {
        /** A first target for fine-tuning the recognizer, not a limit. */
        const val TARGET_LINES = 1000

        private const val FOLDER = "translation-errors"

        /** As many as `PageTranslator` keeps overlays of, or a page could look translated and not be savable. */
        private const val MAX_TRACED_PAGES = 30

        /**
         * [older] translations of a page with a [newer] one. One that lies in the
         * other's area goes, or its lines would count twice; the older one stays
         * when it read as many.
         */
        internal fun withNewer(older: List<TranslationTrace>, newer: TranslationTrace): List<TranslationTrace> {
            if (older.any { newer.isWithin(it) && it.deduped.size >= newer.deduped.size }) return older
            return older.filterNot { it.isWithin(newer) } + newer
        }

        private fun TranslationTrace.isWithin(other: TranslationTrace): Boolean {
            val own = selection.toTextBox()
            return own.overlapWith(other.selection.toTextBox()) >= COVERED * own.area
        }

        private const val COVERED = 0.9
    }
}

/** Where on a page there is text that was not found: [frames] as left, top, right, bottom in full-image pixels. */
@Serializable
data class SavedFrames(
    val page: String,
    val title: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val frames: List<List<Int>>,
) {
    companion object {
        fun of(page: String, title: String, imageWidth: Int, imageHeight: Int, frame: TextBox) =
            SavedFrames(page, title, imageWidth, imageHeight, listOf(frame.toTrace()))
    }
}
