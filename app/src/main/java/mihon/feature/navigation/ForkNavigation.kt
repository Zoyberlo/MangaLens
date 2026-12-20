package mihon.feature.navigation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import eu.kanade.presentation.more.settings.screen.SettingsRecognitionScreen
import eu.kanade.presentation.more.settings.screen.SettingsTranslationScreen
import eu.kanade.presentation.more.settings.screen.about.WhatsNewScreen
import kotlinx.serialization.Serializable
import mihon.feature.migratefromapp.MigrateFromAppScreen
import mihon.feature.migratefromapp.MigrateRestoreScreen

/**
 * The fork's own screens. They are registered here rather than in upstream's
 * `AppRoutes`/`appEntries`, so a sync with Mihon touches one call-out line
 * (`forkEntries()` at the end of `appEntries()`) instead of every list.
 */
@Serializable
data object WhatsNewRoute : NavKey

@Serializable
data object MigrateFromAppRoute : NavKey

@Serializable
data class MigrateRestoreRoute(val uri: String) : NavKey

fun EntryProviderScope<NavKey>.forkEntries() {
    entry<WhatsNewRoute> {
        WhatsNewScreen().Content()
    }
    entry<MigrateFromAppRoute> {
        MigrateFromAppScreen().Content()
    }
    entry<MigrateRestoreRoute> { route ->
        MigrateRestoreScreen(route.uri).Content()
    }
    entry<SettingsTranslationScreen> {
        SettingsTranslationScreen.Content()
    }
    entry<SettingsRecognitionScreen> {
        SettingsRecognitionScreen.Content()
    }
}
