package eu.kanade.presentation.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

/** True for comics and books pages shown inside Mosaic's Read tab: the page's name and its ⋯ button are drawn there. */
val LocalInPivot = staticCompositionLocalOf { false }

/** Puts this page's own actions (search, filter, update…) behind the ⋯ button while it is on screen. */
@Composable
fun RegisterPivotMenu(key: String, items: List<Pair<String, () -> Unit>>) {
    val latest by rememberUpdatedState(items)
    DisposableEffect(key, items.map { it.first }) {
        com.grove.music.BookBridge.menu[key] = latest.map { (label, _) ->
            label to { latest.firstOrNull { it.first == label }?.second?.invoke(); Unit }
        }
        onDispose { com.grove.music.BookBridge.menu.remove(key) }
    }
}
