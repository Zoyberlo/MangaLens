package mihon.feature.devlog

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.BuildConfig
import mihon.core.metro.metroGraph
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Whether this install keeps the persistent log.
 *
 * On by default in debug builds, which always kept one. Off by default in
 * release: other people install it, and an app must not start writing a
 * diary of what they read onto their phone unless they ask for it.
 *
 * An app-state key, so it never travels in a backup: restoring the owner's
 * backup on another phone must not switch the log on there unasked.
 */
@Inject
@SingleIn(AppScope::class)
class DevLogPreferences(preferenceStore: PreferenceStore) {
    val keepLog: Preference<Boolean> =
        preferenceStore.getBoolean(Preference.appStateKey("devlog_keep"), BuildConfig.DEBUG)
}

@ContributesTo(AppScope::class)
interface DevLogGraph {
    val devLogPreferences: DevLogPreferences
}

internal val Context.devLogPreferences: DevLogPreferences
    get() = metroGraph<DevLogGraph>().devLogPreferences
