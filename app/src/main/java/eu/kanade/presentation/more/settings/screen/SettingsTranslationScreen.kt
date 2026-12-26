package eu.kanade.presentation.more.settings.screen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.feature.translate.PageTranslator
import mihon.feature.translate.ScaledIntPreference
import mihon.feature.translate.TARGET_LANGUAGES
import mihon.feature.translate.TextTranslator
import mihon.feature.translate.TranslateResultDisplay
import mihon.feature.translate.TranslationFont
import mihon.feature.translate.TranslationPreferences
import mihon.feature.translate.TranslationProvider
import mihon.feature.translate.TranslationSourceLanguage
import mihon.feature.translate.labelWithAutoHint
import mihon.feature.translate.translationGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Everything about turning text on a page into text the reader understands.
 *
 * Its own top-level entry rather than a group inside Reader: reading settings
 * are about how pages are displayed, this is about languages, services and
 * accounts, and mixing the two made both harder to find. The reader's own
 * Translation dialog tab stays — that one is for changing a language pair
 * mid-chapter without leaving the page.
 */
@Serializable
data object SettingsTranslationScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_translation

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<Context>().translationGraph.translationPreferences }
        return listOfNotNull(
            getLanguageGroup(translationPreferences),
            getGeminiGroup(translationPreferences),
            getDisplayGroup(translationPreferences),
            getProviderGroup(translationPreferences),
            if (BuildConfig.DEBUG) getDeveloperGroup(translationPreferences) else null,
        )
    }

    @Composable
    private fun getLanguageGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_translation_languages),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.autoTranslateSourceLanguage,
                    entries = TranslationSourceLanguage.entries
                        .associateWith { LocaleHelper.getDisplayName(it.langCode) },
                    title = stringResource(MR.strings.pref_auto_translate_source),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.autoTranslateTargetLanguage,
                    entries = TARGET_LANGUAGES.associateWith { LocaleHelper.getDisplayName(it) },
                    title = stringResource(MR.strings.pref_auto_translate_target),
                ),
            ),
        )
    }

    /** The one thing that makes translations better than they come: everything else is under "Advanced". */
    @Composable
    private fun getGeminiGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        val key by translationPreferences.geminiApiKey.collectAsState()
        var isOpen by remember { mutableStateOf(false) }
        if (isOpen) GeminiKeyDialog(onDismissRequest = { isOpen = false })
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_better_translation),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(
                        if (key.isBlank()) MR.strings.pref_gemini_add_key else MR.strings.pref_gemini_api_key,
                    ),
                    subtitle = stringResource(
                        if (key.isBlank()) MR.strings.pref_gemini_add_key_summary else MR.strings.pref_gemini_in_use,
                    ),
                    onClick = { isOpen = true },
                ),
            ),
        )
    }

    @Composable
    private fun getProviderGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        val pageTranslator = remember { Injekt.get<Context>().translationGraph.pageTranslator }
        val lastAutoProvider by pageTranslator.lastAutoProvider.collectAsState()
        val deeplApiKey by translationPreferences.deeplApiKey.collectAsState()
        val deeplLimit by translationPreferences.deeplMonthlyCharLimit.collectAsState()
        val textTranslator = remember { Injekt.get<Context>().translationGraph.textTranslator }
        val deeplUsed = remember(deeplApiKey, deeplLimit) { textTranslator.deeplUsedThisMonth() }
        val retryEngine by translationPreferences.ocrRetryEngine.collectAsState()
        val navigator = LocalNavigator.current
        var guide by remember { mutableStateOf<ApiKeyGuide?>(null) }
        guide?.let { ApiKeyGuideDialog(guide = it, onDismissRequest = { guide = null }) }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_advanced),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationProvider,
                    // DeepL has no keyless tier, so it is only offered once a key is set
                    entries = TranslationProvider.entries
                        .filter { it != TranslationProvider.DEEPL || deeplApiKey.isNotBlank() }
                        .associateWith { it.labelWithAutoHint(lastAutoProvider) },
                    title = stringResource(MR.strings.pref_translation_provider),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.deeplApiKey,
                    title = stringResource(MR.strings.pref_deepl_api_key),
                    subtitle = stringResource(MR.strings.pref_deepl_api_key_summary),
                    onHelpClick = { guide = ApiKeyGuide.DEEPL },
                ),
                Preference.PreferenceItem.SliderPreference(
                    // Stepped in thousands: character budgets are large numbers
                    preference = ScaledIntPreference(translationPreferences.deeplMonthlyCharLimit, 1000),
                    valueRange = 0..1000,
                    steps = 39,
                    title = stringResource(MR.strings.pref_deepl_monthly_limit),
                    subtitle = if (deeplApiKey.isBlank()) {
                        stringResource(MR.strings.pref_deepl_monthly_limit_summary)
                    } else {
                        stringResource(MR.strings.pref_deepl_usage, deeplUsed, deeplLimit)
                    },
                    valueText = { thousands ->
                        if (thousands == 0) stringResource(MR.strings.pref_vision_no_limit) else "${thousands}k"
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_category_recognition),
                    subtitle = stringResource(MR.strings.pref_recognition_summary, retryEngine.displayName),
                    onClick = { navigator.push(SettingsRecognitionScreen) },
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        val resultDisplay by translationPreferences.translateResultDisplay.collectAsState()
        val context = LocalContext.current
        val webGpuReader by remember { context.appGraph.basePreferences.highQualityRenderer }.collectAsState()
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOfNotNull(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translateResultDisplay,
                    entries = TranslateResultDisplay.entries.associateWith {
                        stringResource(
                            when (it) {
                                TranslateResultDisplay.OVERLAY -> MR.strings.translate_display_overlay
                                TranslateResultDisplay.PANEL -> MR.strings.translate_display_panel
                            },
                        )
                    },
                    title = stringResource(MR.strings.pref_translate_result_display),
                ),
                // The WebGPU reader has no page views to put boxes on, so it
                // shows the panel whatever is set above. Remove this when it
                // gets the overlay (specs/webgpu-translation.md, Part 2)
                Preference.PreferenceItem.InfoPreference(
                    stringResource(
                        MR.strings.translate_webgpu_panel_only,
                        stringResource(MR.strings.pref_high_quality_renderer),
                    ),
                ).takeIf { webGpuReader },
                // The panel is written in the app's own font
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationFont,
                    entries = TranslationFont.entries.associateWith { stringResource(it.label) },
                    title = stringResource(MR.strings.pref_translation_font),
                ).takeIf { resultDisplay == TranslateResultDisplay.OVERLAY },
                // Only overlay mode can show an untranslated block, so the
                // option is meaningless in panel mode
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.translateShowOriginalFirst,
                    title = stringResource(MR.strings.pref_translate_original_first),
                    subtitle = stringResource(MR.strings.pref_translate_original_first_summary),
                ).takeIf { resultDisplay == TranslateResultDisplay.OVERLAY },
            ),
        )
    }

    /**
     * Dev builds only: the translation regression fixtures and the recognition
     * debug view (`.agent/specs/translation-regression-set.md`).
     */
    @Composable
    private fun getDeveloperGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_translation_developer),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.saveTranslationFixtures,
                    title = stringResource(MR.strings.pref_translate_debug_fixtures),
                    subtitle = stringResource(MR.strings.pref_translate_debug_fixtures_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.showRecognitionDebugView,
                    title = stringResource(MR.strings.pref_translate_debug_view),
                    subtitle = stringResource(MR.strings.pref_translate_debug_view_summary),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.geminiTranslationModel,
                    title = stringResource(MR.strings.pref_gemini_translation_model),
                    subtitle = stringResource(MR.strings.pref_gemini_translation_model_summary),
                ),
            ),
        )
    }
}
