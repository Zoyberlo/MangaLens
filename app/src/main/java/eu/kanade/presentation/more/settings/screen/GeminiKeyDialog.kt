package eu.kanade.presentation.more.settings.screen

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import mihon.feature.translate.translationGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Where the reader puts the Gemini key that better translations need: a line on what it is, the way to
 * one, and the field. The key is kept and tried at once; an empty one goes back to Google.
 */
@Composable
fun GeminiKeyDialog(onDismissRequest: () -> Unit) {
    val graph = remember { Injekt.get<Context>().translationGraph }
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var key by rememberSaveable { mutableStateOf(graph.translationPreferences.geminiApiKey.get()) }
    var isChecking by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<Result<String>?>(null) }

    fun save() {
        graph.translationPreferences.geminiApiKey.set(key.trim())
        if (key.isBlank()) return onDismissRequest()
        isChecking = true
        outcome = null
        scope.launch {
            outcome = graph.textTranslator.checkGemini()
            isChecking = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.pref_gemini_api_key)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.gemini_key_note),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { uriHandler.openUri(ApiKeyGuide.GEMINI.url) }) {
                    Text(text = stringResource(MR.strings.gemini_open_ai_studio))
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = {
                        key = it
                        outcome = null
                    },
                    label = { Text(text = stringResource(MR.strings.pref_gemini_api_key)) },
                    singleLine = true,
                    isError = outcome?.isFailure == true,
                    supportingText = {
                        val said = outcome
                        when {
                            isChecking -> Text(text = stringResource(MR.strings.gemini_key_checking))
                            said == null -> Unit
                            said.isSuccess ->
                                Text(text = stringResource(MR.strings.gemini_key_works, said.getOrThrow()))
                            else -> Text(
                                text = stringResource(
                                    MR.strings.gemini_key_failed,
                                    said.exceptionOrNull()?.message.orEmpty(),
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = ::save, enabled = !isChecking) {
                Text(text = stringResource(MR.strings.gemini_key_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_close))
            }
        },
    )
}
