package com.grove.music

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** pages that open on top of the five tabs */
sealed interface Screen {
    data object Home : Screen
    data object Playing : Screen
    data object Settings : Screen
    data object Stats : Screen
    data object Duplicates : Screen
    data object NoInfo : Screen
    data class Artist(val name: String) : Screen
    data class PlaylistView(val id: String) : Screen
    data object Search : Screen
    data class VideoInfo(val id: Long) : Screen
    data class Show(val name: String) : Screen
    data class PersonView(val id: String) : Screen
    data class EditTags(val songId: Long) : Screen
    data class Detail(val title: String, val sub: String, val songs: List<Song>) : Screen
}

/** Remembers tabs and sub-tabs for as long as Mosaic is running (until it's force-closed). */
object UiMemory {
    val page = mutableStateOf("home")
    val tabs = HashMap<String, String>()
}

/** lets other places (shortcuts, widgets, Canopy, notifications) open a page here */
object HomeNav {
    val goto = mutableStateOf<String?>(null)
    val action = mutableStateOf<String?>(null)
    val videoSub = mutableStateOf<String?>(null)
    val screen = mutableStateOf<Screen?>(null)
    val stream = mutableStateOf(false)
}

/** a tab choice that survives leaving and reopening the app */
@Composable
fun rememberTab(key: String, default: String): MutableState<String> {
    val st = remember { mutableStateOf(UiMemory.tabs[key] ?: default) }
    LaunchedEffect(st.value) { UiMemory.tabs[key] = st.value }
    return st
}

val LocalVm = staticCompositionLocalOf<MusicViewModel?> { null }
val LocalOpen = staticCompositionLocalOf<(Screen) -> Unit> { {} }
/** songs waiting for you to pick a playlist */
object AddTo { val target = mutableStateOf<List<Long>?>(null) }

private class TabDef(val id: String, val label: String, val on: ImageVector, val off: ImageVector)
private val TABS = listOf(
    TabDef("home", "Home", Icons.Rounded.Home, Icons.Outlined.Home),
    TabDef("music", "Music", Icons.Rounded.MusicNote, Icons.Outlined.MusicNote),
    TabDef("videos", "Videos", Icons.Rounded.Movie, Icons.Outlined.Movie),
    TabDef("photos", "Photos", Icons.Rounded.Photo, Icons.Outlined.Photo),
    TabDef("read", "Read", Icons.AutoMirrored.Rounded.MenuBook, Icons.AutoMirrored.Outlined.MenuBook),
)

/** status bar icons that can be read on the page's background */
@Composable
fun SystemBars(light: Boolean) {
    val view = LocalView.current
    SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        }
    }
}

@Composable
fun GroveApp(vm: MusicViewModel, conn: PlayerConnection, prefs: Prefs) {
    val ctx = LocalContext.current
    val perms = remember {
        buildList {
            add(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.READ_MEDIA_IMAGES)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.load() }
    LaunchedEffect(Unit) { permLauncher.launch(perms) }

    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Home)) }
    // keeps each page's tab, scroll position etc. while you're on another page
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val open: (Screen) -> Unit = { if (stack.last() != it) stack = stack + it }
    val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    // back on the first page puts Mosaic in the background, so it reopens where you left it
    BackHandler(stack.size <= 1) { (ctx as? android.app.Activity)?.let { miniToPip(it); it.moveTaskToBack(true) } }
    BackHandler(stack.size > 1) { back() }

    var addTarget by AddTo.target
    vm.playRadio = { list ->
        val playingThis = conn.current.value?.mediaId == list.firstOrNull()?.id?.toString()
        if (playingThis) conn.startRadio(list) else conn.playSongs(list, 0, radio = true)
        open(Screen.Playing)
    }
    Peek.hide = { vm.hideVideo(it) }
    vm.editTags = { id -> open(Screen.EditTags(id)) }

    // opened from a shortcut, a notification, a widget or Canopy
    val wanted = HomeNav.screen.value
    LaunchedEffect(wanted) { if (wanted != null) { HomeNav.screen.value = null; open(wanted) } }
    var page by UiMemory.page
    val goto = HomeNav.goto.value
    LaunchedEffect(goto) {
        val g = goto ?: return@LaunchedEffect
        HomeNav.goto.value = null
        when (g) {
            "stats" -> { open(Screen.Stats); return@LaunchedEffect }
            "book" -> { page = "read"; BookBridge.comicsSub.value = "book" }
            "comics" -> { page = "read"; if (BookBridge.comicsSub.value == null) BookBridge.comicsSub.value = "library" }
            else -> if (TABS.any { it.id == g }) page = g
        }
        stack = listOf(Screen.Home)
    }
    val act = HomeNav.action.value
    LaunchedEffect(act, vm.songs.value.isNotEmpty(), vm.videos.value.isNotEmpty()) {
        when (act) {
            "shuffle" -> if (vm.songs.value.isNotEmpty()) { conn.playSongs(vm.songs.value, 0, shuffled = true); HomeNav.action.value = null; open(Screen.Playing) }
            "search" -> { HomeNav.action.value = null; open(Screen.Search) }
            "continue" -> if (vm.videos.value.isEmpty()) vm.loadVideos() else {
                HomeNav.action.value = null
                val last = ctx.getSharedPreferences("video_last", Context.MODE_PRIVATE).all
                    .mapNotNull { (k, v) -> (v as? Long)?.let { k.toLongOrNull()?.to(it) } }.sortedByDescending { it.second }
                val v = last.firstNotNullOfOrNull { (id, _) -> vm.videos.value.firstOrNull { it.id == id } }
                if (v != null) VideoActivity.open(ctx, v, VideoQueue.label(v)) else toast(ctx, "Nothing to continue yet")
            }
        }
    }
    var crash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { crash = withContext(Dispatchers.IO) { CrashReport.pending(ctx) } }

    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    LaunchedEffect(dark) { BW.follow(dark) }
    SystemBars(BW.light)
    MaterialTheme(colorScheme = BW.scheme()) {
        CompositionLocalProvider(LocalVm provides vm, LocalOpen provides open, LocalBack provides back) {
            Box(Modifier.fillMaxSize().background(BW.bg)) {
                val top = stack.last()
                // a comic or book page fills the screen on its own
                val deep = top == Screen.Home && page == "read" && BookBridge.deep.values.any { it }
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    AnimatedContent(top, Modifier.weight(1f).fillMaxWidth(), transitionSpec = {
                        val up = tween<androidx.compose.ui.unit.IntOffset>(260)
                        when {
                            targetState == Screen.Playing -> slideInVertically(up) { it } togetherWith fadeOut(tween(260))
                            initialState == Screen.Playing -> fadeIn(tween(120)) togetherWith slideOutVertically(up) { it }
                            else -> fadeIn(tween(160)) togetherWith fadeOut(tween(90))
                        }
                    }, label = "nav") { s ->
                        saved.SaveableStateProvider(if (s == Screen.Home) "home" else "${s::class.simpleName}:${s.hashCode()}") {
                            when (s) {
                                Screen.Home -> MainTabs(page, vm, conn, open) { permLauncher.launch(perms) }
                                Screen.Playing -> NowPlayingScreen(vm, conn, prefs, open)
                                Screen.Settings -> SettingsScreen(vm, prefs, open)
                                Screen.Stats -> StatsPage(vm)
                                is Screen.Artist -> ArtistScreen(s.name, vm, conn, open)
                                is Screen.Detail -> DetailScreen(s, conn, open)
                                Screen.Search -> SearchScreen(vm, conn, open)
                                is Screen.VideoInfo -> VideoInfoScreen(s.id, vm, open, back)
                                is Screen.Show -> ShowScreen(s.name, vm, open)
                                is Screen.PersonView -> PersonScreen(s.id, vm, open)
                                is Screen.EditTags -> EditTagsScreen(s.songId, vm, back)
                                Screen.Duplicates -> DuplicatesScreen(vm)
                                Screen.NoInfo -> NoInfoScreen(vm)
                                is Screen.PlaylistView -> PlaylistScreen(s.id, vm, conn, open, back)
                            }
                        }
                    }
                    if (!deep && top != Screen.Playing) {
                        UndoBar(vm)
                        if (VideoNow.audio.value) VideoAudioBar() else MiniPlayer(conn) { open(Screen.Playing) }
                    }
                    if (!deep && top == Screen.Home) Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                        TABS.forEach { t ->
                            val on = t.id == page
                            Box(Modifier.weight(1f).fillMaxHeight().tap { page = t.id }, contentAlignment = Alignment.Center) {
                                Icon(if (on) t.on else t.off, t.label, tint = if (on) BW.fg else BW.dim, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
                Sheet(addTarget != null, { addTarget = null }) { AddToPlaylist(vm, addTarget ?: emptyList()) { addTarget = null } }
                PeekOverlay()
                MenuHost()
                // the small video window (after swiping the video player down)
                VideoMiniOverlay(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 140.dp).navigationBarsPadding())
                DeleteHost(vm)
                if (HomeNav.stream.value) Ask("Open network stream", null, "Close", null, { HomeNav.stream.value = false }, { HomeNav.stream.value = false }) { StreamBox() }
                crash?.let { c ->
                    Ask("Mosaic closed unexpectedly", null, "Share", "Close", { crash = null }, {
                        ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, c), "Share crash report"))
                    }) { LazyColumn(Modifier.heightIn(max = 360.dp)) { item { T(c, size = 11, max = Int.MAX_VALUE) } } }
                }
            }
        }
    }
}

@Composable
private fun MainTabs(page: String, vm: MusicViewModel, conn: PlayerConnection, open: (Screen) -> Unit, askPerms: () -> Unit) {
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    saved.SaveableStateProvider(page) {
        when (page) {
            "music" -> MusicPage(vm, conn, open, askPerms)
            "videos" -> VideosPage(vm, open)
            "photos" -> PhotosPage()
            "read" -> ReadPage()
            else -> HomePage(vm, conn, open)
        }
    }
}

/** comics and books: your library, books, new chapters; the rest behind the ⋯ button */
@Composable
fun ReadPage() {
    val ctx = LocalContext.current
    var sub by rememberTab("comics", "library")
    LaunchedEffect(BookBridge.comicsSub.value) { BookBridge.comicsSub.value?.let { sub = it; BookBridge.comicsSub.value = null } }
    LaunchedEffect(BookBridge.openManga.value) { if (BookBridge.openManga.value != null) sub = "library" }
    var updates by remember { mutableIntStateOf(0) }
    // how many new chapters are waiting (refreshed while this tab is open, e.g. after an update check)
    LaunchedEffect(sub) { while (true) { updates = withContext(Dispatchers.IO) { Books.newChapters(ctx) }; delay(20_000) } }
    val deep = BookBridge.deep.values.any { it }
    val more = mapOf("history" to "History", "browse" to "Browse", "more" to "More")
    BackHandler(sub in more && !deep) { sub = "library" }
    Column(Modifier.fillMaxSize()) {
        if (!deep) {
            if (sub in more) PageHeader(more.getValue(sub), { sub = "library" })
            else {
                PageHeader("Read") {
                    // what the open page can do: search, filter, sort, check for new chapters…
                    val own = BookBridge.menu[if (sub == "book") "books" else sub].orEmpty()
                    own.firstOrNull { it.first.contains("search", true) }?.let { (_, f) -> IconBtn(Icons.Rounded.Search, "Search", onClick = f) }
                    IconBtn(Icons.Rounded.MoreHoriz, "More") {
                        Menu.show(null, own.map { (l, f) -> Triple(Menu.icon(l), cap(l), f) } + listOf(
                            Triple(Icons.Rounded.History, "Reading history") { sub = "history" },
                            Triple(Icons.Rounded.Explore, "Browse sources and extensions") { sub = "browse" },
                            Triple(Icons.Rounded.Settings, "Downloads, comic settings and more") { sub = "more" }))
                    }
                }
                TextTabs(listOf("library" to "Comics", "book" to "Books", "updates" to "New"), sub, { if (it == "updates") updates else 0 }) { sub = it }
            }
        }
        val pages = listOf("library", "book", "updates")
        if (sub in more) key(sub) { BookBridge.embed?.invoke(sub, Modifier.weight(1f).fillMaxWidth()) }
        else SwipeTabs(pages, sub, { sub = it }, Modifier.weight(1f), swipe = !deep) { s ->
            key(if (s == "book") BookBridge.tick.intValue else 0) { BookBridge.embed?.invoke(s, Modifier.fillMaxSize()) }
        }
    }
}

/** the ⋯ list of any page; shown once, over everything */
object Menu {
    class Data(val title: String?, val items: List<Triple<ImageVector, String, () -> Unit>>)
    val shown = mutableStateOf<Data?>(null)
    fun show(title: String?, items: List<Triple<ImageVector, String, () -> Unit>>) { shown.value = Data(title, items) }

    /** a fitting icon for an action, from its words */
    fun icon(l: String): ImageVector { val t = l.lowercase(); return when {
        t == "like" -> Icons.Rounded.FavoriteBorder
        t == "unlike" -> Icons.Rounded.Favorite
        t.startsWith("go to ") -> Icons.Rounded.Person
        "delete" in t || "remove" in t -> Icons.Rounded.Delete
        "unhide" in t -> Icons.Rounded.Visibility
        "hide" in t -> Icons.Rounded.VisibilityOff
        "search" in t -> Icons.Rounded.Search
        "filter" in t || "sort" in t -> Icons.Rounded.FilterList
        "playlist" in t -> Icons.Rounded.Add
        "radio" in t -> Icons.Rounded.Radio
        "pin" in t -> Icons.Rounded.PushPin
        "shuffle" in t || "random" in t -> Icons.Rounded.Shuffle
        "play" in t || "resume" in t || "continue" in t || "open" in t -> Icons.Rounded.PlayArrow
        "rename" in t || "edit" in t -> Icons.Rounded.Edit
        "update" in t || "refresh" in t || "check" in t || "rescan" in t -> Icons.Rounded.Refresh
        "folder" in t || "move" in t || "categor" in t -> Icons.Rounded.Folder
        "add" in t -> Icons.Rounded.Add
        "select" in t -> Icons.Rounded.CheckCircle
        "sync" in t -> Icons.Rounded.Sync
        "detail" in t || "info" in t -> Icons.Rounded.Info
        else -> Icons.Rounded.MoreHoriz } }
}

@Composable
fun MenuHost() {
    val d = Menu.shown.value
    var last by remember { mutableStateOf(d) }
    if (d != null) last = d
    MenuSheet(d != null, { Menu.shown.value = null }, last?.items.orEmpty())
}

@Composable
private fun UndoBar(vm: MusicViewModel) {
    val undo = vm.lastHidden.value ?: return
    LaunchedEffect(undo) { delay(5000); if (vm.lastHidden.value == undo) vm.lastHidden.value = null }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.fg).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        T("Moved to hidden", Modifier.weight(1f), color = BW.bg)
        Box(Modifier.height(44.dp).tap { vm.hideVideo(undo, false); vm.lastHidden.value = null }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { T("Undo", color = BW.bg, bold = true) }
    }
}

/** what's playing, above the bottom icons: tap for the full player */
@Composable
fun MiniPlayer(conn: PlayerConnection, onOpen: () -> Unit) {
    val md = conn.current.value?.mediaMetadata ?: return
    val prog = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { while (true) { val d = conn.duration(); prog.floatValue = if (d > 0) conn.position().toFloat() / d else 0f; delay(500) } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).background(BW.bg).border(1.dp, BW.line, R12)) {
        Row(Modifier.fillMaxWidth().tap(onOpen).padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pic(md.artworkUri, Modifier.size(42.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { T(md.title?.toString().orEmpty(), bold = true); Sub(md.artist?.toString().orEmpty(), size = 12) }
            IconBtn(if (conn.isPlaying.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause", size = 28) { conn.playPause() }
            IconBtn(Icons.Rounded.SkipNext, "Next", size = 28) { conn.next() }
        }
        ProgressStrip { prog.floatValue }
    }
}

/** progress drawn without recomposing the bar around it */
@Composable
fun ProgressStrip(frac: () -> Float) {
    val a = BW.line; val b = BW.fg
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(2.dp)) { drawRect(a); drawRect(b, size = size.copy(width = size.width * frac().coerceIn(0f, 1f))) }
}

/** a video playing as sound only: tap to see the video again */
@Composable
fun VideoAudioBar() {
    val ctx = LocalContext.current
    val id = VideoNow.id.longValue
    val v = remember(id) { VideoQueue.all.firstOrNull { it.id == id } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(R12).border(1.dp, BW.line, R12).tap {
        // back to the same player (it keeps its place); if it was closed meanwhile, open the video again
        if (VideoActivity.current != null) ctx.startActivity(android.content.Intent(ctx, VideoActivity::class.java).putExtra("resume", true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        else { VideoNow.audio.value = false; v?.let { VideoActivity.open(ctx, it, VideoQueue.label(it)) } }
    }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(72.dp).aspectRatio(16f / 9f).clip(R8).background(BW.fill)) { if (v != null) VideoThumb(v, Modifier.matchParentSize()) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) { T(VideoNow.title.value, bold = true); Sub("Video, sound only", size = 12) }
        IconBtn(if (VideoNow.playing.value) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause") { VideoNow.send(ctx, VideoService.ACT_TOGGLE) }
        IconBtn(Icons.Rounded.SkipNext, "Next") { VideoNow.send(ctx, VideoActivity.ACT_NEXT) }
        IconBtn(Icons.Rounded.Close, "Stop") { VideoNow.send(ctx, VideoActivity.ACT_STOP) }
    }
}
