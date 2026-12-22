package mihon.feature.translate

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

/**
 * A button the reader's bottom bar can be told to show or hide.
 *
 * The settings gear is deliberately absent: it is the way back to this very
 * list, so hiding it would strand the user with a bar they cannot change.
 *
 * [id] is what gets stored, so **never rename one** — a changed id reads as an
 * unknown action and the button silently disappears for everyone who had it on.
 */
enum class ReaderBarAction(val id: String, val label: StringResource) {
    READING_MODE("reading_mode", MR.strings.viewer),
    ORIENTATION("orientation", MR.strings.rotation_type),
    CROP_BORDERS("crop_borders", MR.strings.pref_crop_borders),
    TRANSLATE("translate", MR.strings.action_translate_selection),
    MANUAL_TRANSLATE("manual_translate", MR.strings.action_manual_translate),
    SAVE_PAGE("save_page", MR.strings.action_save_page),
    ;

    companion object {
        /** Everything on, which is what the bar looked like before it was configurable. */
        val DEFAULT: Set<String> = entries.map { it.id }.toSet()

        /** The buttons there were while nothing was noted of which ones a user chose from. Never add to it. */
        val FIRST: Set<String> =
            setOf(READING_MODE, ORIENTATION, CROP_BORDERS, TRANSLATE, MANUAL_TRANSLATE).map { it.id }.toSet()

        /**
         * The buttons to show to somebody who chose the ids [chosen] out of
         * [known]: a button that came later shows until they hide it.
         */
        fun shown(chosen: Set<String>, known: Set<String>): Set<String> = chosen + (DEFAULT - known)
    }
}
