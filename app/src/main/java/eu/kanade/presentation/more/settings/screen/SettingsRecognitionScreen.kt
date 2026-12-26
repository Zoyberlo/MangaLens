package eu.kanade.presentation.more.settings.screen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import mihon.feature.translate.CloudTextRecognizer
import mihon.feature.translate.OcrEngine
import mihon.feature.translate.PaddleSelfTest
import mihon.feature.translate.PaddleTextRecognizer
import mihon.feature.translate.TranslationPreferences
import mihon.feature.translate.TranslationSourceLanguage
import mihon.feature.translate.ocrOverrideFor
import mihon.feature.translate.translationGraph
import mihon.feature.translate.withOcrOverride
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.core.common.preference.Preference as PreferenceData

/**
 * Which engine reads text off the page, and with whose account. Deliberately
 * a screen of its own: the defaults are what almost everyone should use, and
 * every alternative here spends the user's own money.
 */
@Serializable
data object SettingsRecognitionScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_recognition

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<Context>().translationGraph.translationPreferences }
        var guide by remember { mutableStateOf<ApiKeyGuide?>(null) }
        guide?.let { ApiKeyGuideDialog(guide = it, onDismissRequest = { guide = null }) }
        val showGuide: (ApiKeyGuide) -> Unit = { guide = it }

        val scope = rememberCoroutineScope()
        val recognizer = remember { Injekt.get<Context>().translationGraph.cloudTextRecognizer }
        var report by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var models by remember { mutableStateOf<List<String>?>(null) }

        val testingLabel = stringResource(MR.strings.pref_engine_testing)
        val paddleUnavailable = stringResource(MR.strings.pref_paddle_unavailable)
        val paddleMismatch = stringResource(MR.strings.pref_paddle_mismatch)
        val okLabel = stringResource(MR.strings.pref_engine_test_ok)

        // The on-device test involves no key, so it cannot borrow the cloud
        // engines' "Test key" heading or their "the key is set up correctly"
        val keyTestTitle = stringResource(MR.strings.pref_engine_test)
        val paddleTestTitle = stringResource(MR.strings.pref_paddle_test)
        val paddleOkLabel = stringResource(MR.strings.pref_paddle_test_ok)
        val onChipLabel = stringResource(MR.strings.pref_paddle_test_on_chip)
        val onProcessorLabel = stringResource(MR.strings.pref_paddle_test_on_processor)
        var reportTitle by remember { mutableStateOf(keyTestTitle) }

        report?.let { message ->
            EngineReportDialog(
                message = message,
                title = reportTitle,
                onDismissRequest = { report = null },
            )
        }
        models?.let { list ->
            GeminiModelDialog(
                models = list,
                onPick = {
                    translationPreferences.geminiModel.set(it)
                    models = null
                },
                onDismissRequest = { models = null },
            )
        }

        val testEngine: (OcrEngine) -> Unit = { engine ->
            if (!busy) {
                busy = true
                reportTitle = keyTestTitle
                report = testingLabel
                scope.launch {
                    val error = recognizer.testEngine(engine)
                    report = error ?: okLabel
                    busy = false
                }
            }
        }
        val testPaddle: () -> Unit = {
            if (!busy) {
                busy = true
                reportTitle = paddleTestTitle
                report = testingLabel
                scope.launch {
                    val graph = Injekt.get<Context>().translationGraph
                    val outcome = withContext(Dispatchers.Default) {
                        with(graph) {
                            PaddleSelfTest(paddleTextDetector, paddleTextRecognizer, openOcrTextRecognizer).run()
                        }
                    }
                    val readBy = graph.chipModels.whyNot()?.let(onProcessorLabel::format) ?: onChipLabel
                    report = when {
                        !outcome.engineAvailable -> paddleUnavailable
                        outcome.passed -> "$paddleOkLabel\n\n\"${outcome.actual}\"\n\n$readBy"
                        else -> paddleMismatch.format(outcome.expected, outcome.actual ?: "-")
                    }
                    busy = false
                }
            }
        }
        val fetchModels: () -> Unit = {
            if (!busy) {
                busy = true
                report = testingLabel
                scope.launch {
                    recognizer.listGeminiModels()
                        .onSuccess {
                            report = null
                            models = it
                        }
                        .onFailure { report = it.message ?: okLabel }
                    busy = false
                }
            }
        }

        return listOf(
            Preference.PreferenceItem.InfoPreference(
                stringResource(MR.strings.pref_recognition_info),
            ),
            getEngineGroup(translationPreferences),
            getPerLanguageGroup(
                translationPreferences.ocrEngineOverrides,
                MR.strings.pref_category_recognition_per_language,
                // The automatic pass needs block geometry, which Gemini has none of
                OcrEngine.entries.filter { it.canDetectLayout },
            ),
            getPerLanguageGroup(
                translationPreferences.ocrRetryEngineOverrides,
                MR.strings.pref_category_recognition_retry_per_language,
                OcrEngine.entries,
            ),
            getOnDeviceGroup(testPaddle),
            getVisionGroup(translationPreferences, showGuide, testEngine),
            getAzureGroup(translationPreferences, showGuide, testEngine),
            getGeminiGroup(translationPreferences, showGuide, testEngine, fetchModels),
        )
    }

    @Composable
    private fun getOnDeviceGroup(onTest: () -> Unit): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = OcrEngine.ON_DEVICE_PADDLE.displayName,
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_paddle_test),
                    subtitle = stringResource(MR.strings.pref_paddle_test_summary),
                    onClick = onTest,
                ),
            ),
        )
    }

    /** "Test key" row: runs one real request and reports exactly what came back. */
    @Composable
    private fun testItem(
        engine: OcrEngine,
        onTest: (OcrEngine) -> Unit,
    ): Preference.PreferenceItem.TextPreference {
        val recognizer = remember { Injekt.get<Context>().translationGraph.cloudTextRecognizer }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.pref_engine_test),
            subtitle = recognizer.lastError(engine) ?: stringResource(MR.strings.pref_engine_test_summary),
            onClick = { onTest(engine) },
        )
    }

    @Composable
    private fun getEngineGroup(translationPreferences: TranslationPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_recognition_engines),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrEngine,
                    entries = OcrEngine.entries
                        .filter { it.canDetectLayout }
                        .associateWith { it.displayName },
                    title = stringResource(MR.strings.pref_ocr_engine),
                    subtitleProvider = { value, entries ->
                        "${entries[value]}\n${stringResource(MR.strings.pref_ocr_engine_summary)}"
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrRetryEngine,
                    entries = OcrEngine.entries.associateWith { it.displayName },
                    title = stringResource(MR.strings.pref_ocr_retry_engine),
                    subtitleProvider = { value, entries ->
                        "${entries[value]}\n${stringResource(MR.strings.pref_ocr_retry_engine_summary)}"
                    },
                ),
            ),
        )
    }

    /**
     * One dropdown per source language, backed by the `LANGUAGE=ENGINE` set.
     * Scripts differ enough that the engine that wins for Japanese rarely wins
     * for stylised English lettering.
     */
    @Composable
    private fun getPerLanguageGroup(
        overrides: PreferenceData<Set<String>>,
        titleRes: dev.icerock.moko.resources.StringResource,
        engines: List<OcrEngine>,
    ): Preference.PreferenceGroup {
        val current by overrides.collectAsState()
        val followsGlobal = stringResource(MR.strings.pref_ocr_engine_default)
        val entries = buildMap {
            put("", followsGlobal)
            engines.forEach { put(it.name, it.displayName) }
        }
        return Preference.PreferenceGroup(
            title = stringResource(titleRes),
            preferenceItems = TranslationSourceLanguage.entries.map { language ->
                Preference.PreferenceItem.BasicListPreference(
                    value = current.ocrOverrideFor(language)?.name.orEmpty(),
                    entries = entries,
                    title = LocaleHelper.getDisplayName(language.langCode),
                    onValueChanged = { value ->
                        val engine = OcrEngine.entries.firstOrNull { it.name == value }
                        overrides.set(current.withOcrOverride(language, engine))
                    },
                )
            },
        )
    }

    @Composable
    private fun getVisionGroup(
        translationPreferences: TranslationPreferences,
        showGuide: (ApiKeyGuide) -> Unit,
        onTest: (OcrEngine) -> Unit,
    ): Preference.PreferenceGroup {
        val key by translationPreferences.visionApiKey.collectAsState()
        val limit by translationPreferences.visionMonthlyLimit.collectAsState()
        val used = rememberUsage(OcrEngine.GOOGLE_VISION, key, limit)
        return Preference.PreferenceGroup(
            title = OcrEngine.GOOGLE_VISION.displayName,
            preferenceItems = listOf(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.visionApiKey,
                    title = stringResource(MR.strings.pref_vision_api_key),
                    subtitle = stringResource(MR.strings.pref_vision_api_key_summary),
                    onHelpClick = { showGuide(ApiKeyGuide.GOOGLE_VISION) },
                ),
                Preference.PreferenceItem.SliderPreference(
                    preference = translationPreferences.visionMonthlyLimit,
                    valueRange = 0..2000,
                    steps = 39,
                    title = stringResource(MR.strings.pref_vision_monthly_limit),
                    subtitle = usageSubtitle(key, used, limit, MR.strings.pref_vision_monthly_limit_summary),
                    valueText = { limitLabel(it) },
                ),
                testItem(OcrEngine.GOOGLE_VISION, onTest),
            ),
        )
    }

    @Composable
    private fun getAzureGroup(
        translationPreferences: TranslationPreferences,
        showGuide: (ApiKeyGuide) -> Unit,
        onTest: (OcrEngine) -> Unit,
    ): Preference.PreferenceGroup {
        val key by translationPreferences.azureApiKey.collectAsState()
        val limit by translationPreferences.azureMonthlyLimit.collectAsState()
        val used = rememberUsage(OcrEngine.AZURE_READ, key, limit)
        return Preference.PreferenceGroup(
            title = OcrEngine.AZURE_READ.displayName,
            preferenceItems = listOf(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureEndpoint,
                    title = stringResource(MR.strings.pref_azure_endpoint),
                    subtitle = stringResource(MR.strings.pref_azure_endpoint_summary),
                    onHelpClick = { showGuide(ApiKeyGuide.AZURE) },
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureApiKey,
                    title = stringResource(MR.strings.pref_azure_api_key),
                    subtitle = stringResource(MR.strings.pref_azure_api_key_summary),
                    onHelpClick = { showGuide(ApiKeyGuide.AZURE) },
                ),
                Preference.PreferenceItem.SliderPreference(
                    preference = translationPreferences.azureMonthlyLimit,
                    valueRange = 0..10000,
                    steps = 39,
                    title = stringResource(MR.strings.pref_azure_monthly_limit),
                    subtitle = usageSubtitle(key, used, limit, MR.strings.pref_azure_monthly_limit_summary),
                    valueText = { limitLabel(it) },
                ),
                testItem(OcrEngine.AZURE_READ, onTest),
            ),
        )
    }

    @Composable
    private fun getGeminiGroup(
        translationPreferences: TranslationPreferences,
        showGuide: (ApiKeyGuide) -> Unit,
        onTest: (OcrEngine) -> Unit,
        onFetchModels: () -> Unit,
    ): Preference.PreferenceGroup {
        val key by translationPreferences.geminiApiKey.collectAsState()
        val limit by translationPreferences.geminiMonthlyLimit.collectAsState()
        val model by translationPreferences.geminiModel.collectAsState()
        val used = rememberUsage(OcrEngine.GEMINI, key, limit)
        return Preference.PreferenceGroup(
            title = OcrEngine.GEMINI.displayName,
            preferenceItems = listOf(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.geminiApiKey,
                    title = stringResource(MR.strings.pref_gemini_api_key),
                    subtitle = stringResource(MR.strings.pref_gemini_api_key_summary),
                    onHelpClick = { showGuide(ApiKeyGuide.GEMINI) },
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.geminiModel,
                    title = stringResource(MR.strings.pref_gemini_model),
                    subtitle = if (model.isBlank()) {
                        stringResource(MR.strings.pref_gemini_model_auto)
                    } else {
                        "$model\n${stringResource(MR.strings.pref_gemini_model_summary)}"
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_gemini_fetch_models),
                    subtitle = stringResource(MR.strings.pref_gemini_fetch_models_summary),
                    onClick = onFetchModels,
                ),
                Preference.PreferenceItem.SliderPreference(
                    preference = translationPreferences.geminiMonthlyLimit,
                    valueRange = 0..10000,
                    steps = 39,
                    title = stringResource(MR.strings.pref_gemini_monthly_limit),
                    subtitle = usageSubtitle(key, used, limit, MR.strings.pref_gemini_monthly_limit_summary),
                    valueText = { limitLabel(it) },
                ),
                testItem(OcrEngine.GEMINI, onTest),
            ),
        )
    }

    /** Re-read whenever the key or limit changes, which is when it can matter. */
    @Composable
    private fun rememberUsage(engine: OcrEngine, key: String, limit: Int): Int {
        val recognizer = remember { Injekt.get<Context>().translationGraph.cloudTextRecognizer }
        return remember(engine, key, limit) { recognizer.usedThisMonth(engine) }
    }

    @Composable
    private fun usageSubtitle(
        key: String,
        used: Int,
        limit: Int,
        emptyRes: dev.icerock.moko.resources.StringResource,
    ): String = if (key.isBlank()) {
        stringResource(emptyRes)
    } else {
        stringResource(MR.strings.pref_vision_usage, used, limit)
    }

    @Composable
    private fun limitLabel(limit: Int): String =
        if (limit == 0) stringResource(MR.strings.pref_vision_no_limit) else "$limit"
}
