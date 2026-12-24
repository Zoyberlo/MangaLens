package mihon.feature.translate

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import eu.kanade.tachiyomi.R
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * The typeface each translation is written in: the comic font in the block's
 * [LetterStyle], or the phone's own when that is chosen or the comic one lacks
 * the text's letters ([ComicLetters]). Marks it lacks, like "№", come from the
 * phone's fonts by themselves. Used from several threads.
 */
internal class TranslationFonts(private val context: Context) {

    private val loaded = ConcurrentHashMap<LetterStyle, Typeface>()

    fun of(font: TranslationFont, style: LetterStyle, text: String): Typeface =
        if (font == TranslationFont.COMIC && ComicLetters.has(text)) comic(style) else Typeface.DEFAULT

    private fun comic(style: LetterStyle): Typeface = loaded.getOrPut(style) {
        val file = when (style) {
            LetterStyle.REGULAR -> R.font.balsamiq_sans_regular
            LetterStyle.BOLD -> R.font.balsamiq_sans_bold
            LetterStyle.ITALIC -> R.font.balsamiq_sans_italic
            LetterStyle.BOLD_ITALIC -> R.font.balsamiq_sans_bold_italic
        }
        try {
            ResourcesCompat.getFont(context, file)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "The comic font could not be loaded" }
            null
        } ?: Typeface.DEFAULT
    }
}
