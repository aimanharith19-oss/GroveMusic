package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.grove.music.BW
import com.grove.music.Edge
import com.grove.music.Empty
import com.grove.music.Item
import com.grove.music.R8
import com.grove.music.Sub
import com.grove.music.T
import com.grove.music.Tag
import com.grove.music.tap
import kotlin.math.max

/** A book in the grid. [cover] is anything the image loader understands; null = flat title tile. */
data class RackBook(
    val key: Any,
    val title: String,
    val cover: Any?,
    val badge: String? = null,
    val selected: Boolean = false,
    val onClick: () -> Unit,
    val onLongClick: () -> Unit = {},
)

/** A folder of books. */
data class RackShelf(
    val key: Any,
    val label: String,
    val books: List<RackBook>,
)

/** The comics or books library: each folder is a heading (tap to fold it away) with its covers in a grid. */
@Composable
fun GroveRack(
    shelves: List<RackShelf>,
    topPadding: Dp,
    bottomPadding: Dp,
    emptyText: String,
    header: LazyListScope.() -> Unit = {},
    footer: LazyListScope.() -> Unit = {},
    storeKey: String = "rack",
) {
    val context = LocalContext.current
    // folded folders, remembered between launches
    val prefs = remember { context.getSharedPreferences("grove_rack", android.content.Context.MODE_PRIVATE) }
    val folded = remember { mutableStateListOf<String>().apply { addAll(prefs.getStringSet("collapsed_$storeKey", emptySet()).orEmpty()) } }
    fun toggle(key: String) {
        if (key in folded) folded.remove(key) else folded.add(key)
        prefs.edit().putStringSet("collapsed_$storeKey", folded.toSet()).apply()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = max(3, ((maxWidth - 32.dp) / 116.dp).toInt())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding + 24.dp)) {
            header()
            if (shelves.isEmpty()) item(key = "rack-empty") { Empty(emptyText) }
            shelves.forEach { shelf ->
                val key = shelf.key.toString()
                val hidden = key in folded
                item(key = "head-$key") {
                    Item(shelf.label, "${shelf.books.size}", Modifier.padding(horizontal = Edge), bold = true, tail = {
                        Icon(if (hidden) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess, if (hidden) "Show" else "Fold away", tint = BW.dim)
                    }) { toggle(key) }
                }
                if (hidden) return@forEach
                if (shelf.books.isEmpty()) item(key = "empty-$key") { Sub("Nothing here yet", Modifier.padding(horizontal = Edge, vertical = 6.dp)) }
                val rows = shelf.books.chunked(columns)
                items(rows.size, key = { "row-$key-$it" }) { r ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = Edge).padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        rows[r].forEach { BookTile(it, Modifier.weight(1f)) }
                        repeat(columns - rows[r].size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            footer()
        }
    }
}

@Composable
private fun BookTile(book: RackBook, modifier: Modifier) {
    Column(modifier.tap(book.onLongClick, book.onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(R8).background(BW.fill)) {
            if (book.cover != null) {
                eu.kanade.presentation.manga.components.MangaCover.Book(data = book.cover, modifier = Modifier.fillMaxSize(), shape = R8)
            } else {
                DrawnCover(book.title)
            }
            if (book.badge != null) Tag(book.badge)
            if (book.selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).border(3.dp, Color.White, R8))
        }
        T(book.title, Modifier.padding(top = 6.dp), 13, max = 2)
    }
}

/** the title on a plain box, for books without cover art */
@Composable
fun DrawnCover(title: String) {
    Box(Modifier.fillMaxSize().background(BW.fill).padding(10.dp), contentAlignment = Alignment.Center) { T(title, size = 13, bold = true, max = 6) }
}
