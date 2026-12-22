package mihon.feature.translate.saved

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import mihon.feature.translate.translationGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Error
import mihon.icons.materialsymbols.roundedfilled.Error
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * What the save button works on: the [page] in front, by its [SavedPageNames.page],
 * and what a tap and a long press do.
 */
class SavePageActions(val page: String?, val onClick: () -> Unit, val onLongClick: () -> Unit)

/** Keeps the page in front as a misread one, or lets it go: filled when it is kept, with the number of kept pages. */
@Composable
fun SavePageButton(actions: SavePageActions) {
    val context = LocalContext.current
    val saved by remember { context.translationGraph.savedPages.linesByPage }.collectAsState()
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            // Not clipped to a circle, as an IconButton is: that would cut the badge
            .combinedClickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 20.dp),
                onClick = actions.onClick,
                onLongClick = actions.onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        BadgedBox(badge = { if (saved.isNotEmpty()) Badge { Text(saved.size.toString()) } }) {
            Icon(
                imageVector = if (actions.page in saved) {
                    MaterialSymbols.RoundedFilled.Error
                } else {
                    MaterialSymbols.Rounded.Error
                },
                contentDescription = stringResource(
                    if (actions.page in saved) MR.strings.action_remove_saved_page else MR.strings.action_save_page,
                ),
            )
        }
    }
}
