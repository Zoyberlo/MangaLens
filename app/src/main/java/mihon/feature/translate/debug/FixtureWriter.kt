package mihon.feature.translate.debug

import android.content.Context
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes a [TranslationTrace] as a regression fixture, with the page image it
 * was read from beside it, under `files/translation-fixtures/` (dev builds,
 * Settings → Translation → Developer). Pull both with `run-as`.
 *
 * The image never goes into git: the repo is public and the pages are other
 * people's work. Only the `.json` is copied into the test resources; the image
 * goes to the gitignored `app/src/test/translation-pages/`. Spec:
 * `.agent/specs/translation-regression-set.md`.
 */
object FixtureWriter {

    const val FOLDER = "translation-fixtures"

    /** Logs the file name at INFO, or the failure at WARN. */
    fun write(context: Context, trace: TranslationTrace, page: ByteArray) {
        try {
            val folder = File(context.filesDir, FOLDER).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val name = "${trace.page.replace(':', '-')}-$stamp"
            File(folder, "$name.${imageExtension(page)}").writeBytes(page)
            File(folder, "$name.json").writeText(trace.toFixtureJson())
            logcat(LogPriority.INFO) { "Saved translation fixture $name.json: ${trace.title}" }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not save the translation fixture" }
        }
    }

    /** The image format from its first bytes, so the pulled file opens as what it is. */
    internal fun imageExtension(bytes: ByteArray): String {
        fun at(index: Int) = bytes.getOrNull(index)?.toInt()?.and(0xFF) ?: -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 -> "jpg"
            at(0) == 0x89 && at(1) == 'P'.code -> "png"
            at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code -> "webp"
            at(0) == 'G'.code && at(1) == 'I'.code -> "gif"
            else -> "img"
        }
    }
}
