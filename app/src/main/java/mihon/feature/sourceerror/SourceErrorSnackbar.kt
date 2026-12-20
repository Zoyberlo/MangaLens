package mihon.feature.sourceerror

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.channels.Channel
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR

/**
 * The manga screen's snackbar for a failed refresh from the source. A
 * Cloudflare challenge the app could not pass gets an "Open in WebView"
 * action, since passing the check there once is the way out and few users
 * know it; every other error stays plain text.
 *
 * `MangaViewModel` owns one and calls [show]; the screen, which navigates,
 * calls [OpenWebViewOnRequest]. Returning from WebView does not refresh: the
 * user pulls to refresh, as before.
 */
class SourceErrorSnackbar {

    private val webViewRequests = Channel<Unit>(Channel.CONFLATED)

    suspend fun show(host: SnackbarHostState, context: Context, error: Throwable, message: String) {
        val bypassMessage = context.stringResource(MR.strings.information_cloudflare_bypass_failure)
        if (!error.isCloudflareBypassFailure(bypassMessage)) {
            host.showSnackbar(message = message)
            return
        }
        val result = host.showSnackbar(
            message = message,
            actionLabel = context.stringResource(MR.strings.action_open_in_web_view),
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) webViewRequests.trySend(Unit)
    }

    /** Calls [open] each time the WebView action is tapped. */
    @Composable
    fun OpenWebViewOnRequest(open: () -> Unit) {
        val currentOpen by rememberUpdatedState(open)
        LaunchedEffect(this) {
            for (request in webViewRequests) currentOpen()
        }
    }
}
