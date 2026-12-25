package mihon.feature.translate

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Two asked at the same time for the same [texts], by their index: [better], which answers all at once, some of them or
 * none, and the [others], one text after the other. Each text goes to [onEach] once, in the
 * better's words where it has any. The others are heard only once the better has answered, and are given up when
 * nothing of theirs is wanted. Covered by `AskBesideTest`.
 */
internal suspend fun askBeside(
    texts: List<Int>,
    better: suspend () -> Map<Int, String>,
    others: suspend (onEach: suspend (Int, String?) -> Unit) -> Unit,
    onEach: suspend (Int, String?) -> Unit,
) = coroutineScope {
    val answers = async { better() }
    val rest = launch {
        others { index, translation -> if (index !in answers.await()) onEach(index, translation) }
    }
    val found = answers.await()
    if (texts.all { it in found }) rest.cancel()
    found.forEach { (index, translation) -> onEach(index, translation) }
}
