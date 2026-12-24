package com.grove.music

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.launch

/** Settings: a short list; every line opens its own page */
@Composable
fun SettingsScreen(vm: MusicViewModel, conn: PlayerConnection, prefs: Prefs, open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(page != null) { page = null }
    val back = LocalBack.current
    Column(Modifier.fillMaxSize()) {
        PageHeader(when (page) { "look" -> "Black or white"; "music" -> "Music"; "folders" -> "Music folders"; "lyrics" -> "Lyrics"; "videos" -> "Videos"; "read" -> "Comics and books"; "files" -> "Files and clean up"; "backup" -> "Backup"; "about" -> "About"; else -> "Settings" },
            { if (page != null) page = null else back() })
        if (page == "folders") Box(Modifier.weight(1f)) { MusicFolders(vm) { l, i -> conn.playSongs(l, i); open(Screen.Playing) } }
        else key(page) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Edge).padding(bottom = 24.dp)) {
                when (page) {
                    "look" -> LookPage(prefs)
                    "music" -> MusicSettings(vm, prefs)
                    "lyrics" -> LyricsSettings(prefs)
                    "videos" -> VideoSettings(vm, prefs)
                    "files" -> FilesPage(vm, open)
                    "backup" -> BackupPage()
                    "about" -> AboutPage()
                    else -> {
                        MenuRow(Icons.Rounded.BarChart, "My stats") { open(Screen.Stats) }
                        MenuRow(Icons.Rounded.Contrast, "Black or white", "Background and app icon") { page = "look" }
                        MenuRow(Icons.Rounded.MusicNote, "Music", "Sound, crossfade, song info") { page = "music" }
                        MenuRow(Icons.Rounded.LibraryMusic, "Music folders", "Play songs folder by folder") { page = "folders" }
                        MenuRow(Icons.Rounded.Lyrics, "Lyrics", "Online lyrics, folder, car") { page = "lyrics" }
                        MenuRow(Icons.Rounded.Movie, "Videos", "Player, folders, movie info") { page = "videos" }
                        MenuRow(Icons.AutoMirrored.Rounded.MenuBook, "Comics and books", "Reader, downloads, sources") { UiMemory.tabs["comics"] = "more"; BookBridge.comicsSub.value = "more"; HomeNav.goto.value = "comics" }
                        MenuRow(Icons.Rounded.Folder, "Files and clean up", "Organise, duplicates, delete") { page = "files" }
                        MenuRow(Icons.Rounded.Backup, "Backup") { page = "backup" }
                        MenuRow(Icons.Rounded.Refresh, "Rescan library", "Look for new music, videos, books and chapters", arrow = false) { vm.rescanAll(ctx) }
                        MenuRow(Icons.Rounded.Info, "About") { page = "about" }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pick(items: List<Pair<String, String>>, sel: String, onSel: (String) -> Unit) = Chips(items, sel, Modifier.padding(vertical = 8.dp), 0.dp, onSel)

@Composable
private fun LookPage(prefs: Prefs) {
    val ctx = LocalContext.current
    Section("Background")
    Pick(listOf("black" to "Black", "white" to "White", "system" to "Same as phone"), BW.mode.value) { BW.set(ctx, it) }
    Section("App icon")
    var style by remember { mutableStateOf(prefs.iconStyle) }
    Pick(IconSwitcher.styles.map { it to cap(it) }, style) { style = it; prefs.iconStyle = it; IconSwitcher.apply(ctx, prefs.accent) }
    Sub("Your launcher may take a moment to show the new icon", max = 2)
}

/** a switch that remembers itself */
@Composable
private fun Sw(title: String, sub: String, init: Boolean, set: (Boolean) -> Unit) { var v by remember { mutableStateOf(init) }; SwitchRow(title, sub, v) { v = it; set(it) } }

@Composable
private fun MusicSettings(vm: MusicViewModel, prefs: Prefs) {
    val ctx = LocalContext.current
    Section("Playing")
    var cross by remember { mutableFloatStateOf(prefs.crossfade.toFloat()) }
    T("Crossfade", size = 16); Sub(if (cross < 1f) "Off, songs change straight away" else "Songs blend into each other over ${cross.toInt()} seconds")
    Slider(cross, { cross = it }, valueRange = 0f..12f, steps = 11, onValueChangeFinished = { prefs.crossfade = cross.toInt() },
        colors = SliderDefaults.colors(thumbColor = BW.fg, activeTrackColor = BW.fg, inactiveTrackColor = BW.line, activeTickColor = BW.bg, inactiveTickColor = BW.dim))
    Sw("Gapless albums", "Songs from the same album play straight into each other, without a fade", prefs.gaplessAlbums) { prefs.gaplessAlbums = it }
    Sw("Pause when muted", "Volume all the way down pauses; turning it up plays again", prefs.pauseOnMute) { prefs.pauseOnMute = it }
    Sw("Swipe down to close the player", "Shrinks Now playing to the small bar", prefs.swipeMini) { prefs.swipeMini = it }
    SwitchRow("Hide duplicate songs", "Same song in several files: only the best quality one shows", vm.preferFlac.value) { vm.setPreferFlac(it) }
    Section("Sound quality")
    Sw("Hi-res audio", "Keeps 24-bit and high sample rates for USB DACs and lossless earbuds. Starts after you reopen Mosaic", prefs.hiRes) { prefs.hiRes = it }
    Sw("Bit-perfect USB DAC", "Sends music untouched to a USB DAC (Android 14 and up). Volume is then set on the DAC, and crossfade pauses", prefs.bitPerfect) { prefs.bitPerfect = it }
    var dsd by remember { mutableStateOf(Dsd.folders(ctx)) }
    val pickDsd = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { Dsd.addFolder(ctx, u); dsd = Dsd.folders(ctx); vm.load() } }
    Item("DSD folders", "Add a folder with .dsf or .dff files", tail = { Btn("Add", main = false) { pickDsd.launch(null) } })
    dsd.forEach { u -> Item(Uri.decode(u.lastPathSegment ?: "").substringAfterLast(':'), null, tail = { IconBtn(Icons.Rounded.Close, "Remove") { Dsd.removeFolder(ctx, u); dsd = Dsd.folders(ctx); vm.load() } }) }
    Section("Song info")
    Sw("Fill in missing info", "Artist, album, year, genre and cover come from the internet, once for each song", prefs.autoTags) { prefs.autoTags = it }
    Sw("Rename files to match", "Files become “Artist - Title” when the name doesn't match the song", prefs.autoRename) { prefs.autoRename = it }
    val scope = rememberCoroutineScope(); val fixAll = rememberFixAll(vm); val fix = vm.fixJob.value
    MenuRow(Icons.Rounded.AutoFixHigh, "Fix songs with missing info", fix?.let { "Fixing ${it.first} of ${it.second}…" } ?: vm.fixResult.value?.let(::cap) ?: "Finds title, artist, album and cover online", arrow = false) {
        if (fix == null) scope.launch { val l = vm.findMissing(); if (l.isEmpty()) toast(ctx, "Every song has its info and cover") else fixAll(l) }
    }
    val sync = vm.artistSync.value; val names = remember(vm.songs.value) { vm.artistNames() }
    val have = remember(names, vm.artistTick.intValue) { ArtistRepository.cachedCount(ctx, names) }
    MenuRow(Icons.Rounded.Download, "Download all artist info", if (sync != null) "Downloading ${sync.first} of ${sync.second}…" else "$have of ${names.size} artists saved for offline", arrow = false) { vm.syncArtists() }
    var acou by remember { mutableStateOf(prefs.acoustidKey) }
    Field(acou, { acou = it; prefs.acoustidKey = it.trim() }, "Paste key", Modifier.padding(top = 10.dp), "Recognise songs by sound: free AcoustID key")
    Sub("From acoustid.org, “Register your application”. Even badly named files then get the right info", Modifier.padding(top = 4.dp), max = 3)
    Section("Music folders")
    Sub("Untick a folder to hide its songs", max = 2)
    val hidden = vm.hidden.value
    vm.folders.value.forEach { (f, n) -> FolderTick(f, "$n songs", f !in hidden) { vm.setHidden(f, it.not()) } }
    if (vm.folders.value.isEmpty()) Sub("No music folders found")
}

@Composable
private fun FolderTick(f: String, sub: String, on: Boolean, set: (Boolean) -> Unit) =
    Item(f.substringAfterLast('/').ifEmpty { f }, "$sub · ${f.removePrefix("/storage/emulated/0")}", lead = { Tick(on) }) { set(!on) }

@Composable
private fun LyricsSettings(prefs: Prefs) {
    val ctx = LocalContext.current
    var folder by remember { mutableStateOf(prefs.lyricsFolder) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure { toast(ctx, "Android didn't allow that folder") }
        prefs.lyricsFolder = uri.toString(); folder = uri.toString(); LyricsRepository.invalidateFolder() } }
    Sw("Online lyrics", "Downloads lyrics that follow the song", prefs.onlineLyrics) { prefs.onlineLyrics = it }
    MenuRow(Icons.Rounded.Folder, "Lyrics folder", folder?.let { DocumentFile.fromTreeUri(ctx, Uri.parse(it))?.name } ?: "Choose a folder with .lrc files") { pick.launch(null) }
    var car by remember { mutableStateOf(prefs.carLyrics) }
    SwitchRow("Lyrics in Android Auto", "The line being sung shows as the title; the song's name moves to the artist line", car) { car = it; prefs.carLyrics = it }
    Sw("Lyrics as the title everywhere", "Also on Bluetooth car stereos, the lock screen and the notification", prefs.lyricsEverywhere) { prefs.lyricsEverywhere = it; if (it) { prefs.carLyrics = true; car = true } }
}

@Composable
private fun VideoSettings(vm: MusicViewModel, prefs: Prefs) {
    val ctx = LocalContext.current
    Section("Player")
    var eng by remember { mutableStateOf(prefs.videoEngine) }
    Pick(listOf("auto" to "Automatic", "vlc" to "VLC", "exo" to "Hardware"), eng) { eng = it; prefs.videoEngine = it }
    Sub("Automatic uses the phone's hardware for 4K and 8K, and VLC for everything else", max = 3)
    val all = remember { android.os.Environment.isExternalStorageManager() }
    MenuRow(Icons.Rounded.VideoFile, "Find every video", if (all) "On. Formats Android doesn't list are found too" else "Allow all-files access so rmvb, vob, iso and other formats show up") {
        runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
            .onFailure { toast(ctx, "Couldn't open Android's settings") } }
    MenuRow(Icons.Rounded.Language, "Open network stream", "Play a video link") { HomeNav.stream.value = true }
    Section("Movie info")
    var tmdb by remember { mutableStateOf(prefs.tmdbKey) }
    Field(tmdb, { tmdb = it; prefs.tmdbKey = it.trim() }, "Paste key", label = "Free TMDB key, for movie posters and cast")
    Sub("From themoviedb.org, Settings, API. TV shows work without it", Modifier.padding(top = 4.dp), max = 2)
    val hiddenV = vm.hiddenItems.value
    if (hiddenV.isNotEmpty()) { Section("Hidden"); MenuRow(Icons.Rounded.Visibility, "Show all ${hiddenV.size} hidden videos again", arrow = false) { hiddenV.forEach { vm.hideVideo(it, false) } } }
    Section("Video folders")
    Sub("Untick a folder to hide its videos")
    LaunchedEffect(Unit) { if (vm.videoFolders.value.isEmpty()) vm.loadVideos() }
    val hv = vm.hiddenVideo.value
    vm.videoFolders.value.forEach { (f, n) -> FolderTick(f, "$n videos", f !in hv) { vm.setVideoFolder(f, it) } }
}

@Composable
private fun FilesPage(vm: MusicViewModel, open: (Screen) -> Unit) {
    Section("Organise")
    OrganizeVideos(vm)
    MenuRow(Icons.Rounded.DriveFileMove, "Songs with no info", "Fix or edit them one by one") { open(Screen.NoInfo) }
    Section("Make space")
    MenuRow(Icons.Rounded.ContentCopy, "Duplicate songs", "Keep the best copy, delete the rest") { open(Screen.Duplicates) }
    MenuRow(Icons.Rounded.PhotoLibrary, "Clean up photos", "Duplicates and old screenshots") { UiMemory.tabs["photos"] = "clean up"; HomeNav.goto.value = "photos" }
    MenuRow(Icons.Rounded.Delete, "Delete songs", "Pick many at once, asks first") { Deleter.bulk.value = "songs" }
    MenuRow(Icons.Rounded.Delete, "Delete videos", "Pick many at once, asks first") { Deleter.bulk.value = "videos" }
}

/** Back up and restore: comics and books (library, history, sources and their settings, app settings). */
@Composable
private fun BackupPage() {
    val ctx = LocalContext.current
    val stamp = remember { java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date()) }
    val out = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u ->
        if (u != null) { BookBridge.backup?.invoke(ctx, u); toast(ctx, "Backing up. You'll get a notification when it's done", true) } }
    val inn = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { BookBridge.restore?.invoke(ctx, u); toast(ctx, "Restoring. Watch the notification", true) } }
    MenuRow(Icons.Rounded.CloudUpload, "Back up comics and books", "Library, history, sources and their settings") { out.launch("Mosaic_comics_$stamp.gmbk") }
    MenuRow(Icons.Rounded.CloudDownload, "Restore a backup", "From a .gmbk file, or an older .tachibk") { inn.launch(arrayOf("*/*")) }
}

@Composable
private fun AboutPage() {
    val ctx = LocalContext.current
    val ver = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
    T("Mosaic", size = 22, bold = true); Sub("Version $ver"); Sub("Made by Harith, built with Claude by Anthropic", Modifier.padding(bottom = 6.dp))
    Section("What's in the app")
    CHANGES.forEach { (t, d) -> Item(cap(t), cap(d), subMax = 5) }
}

private val CHANGES = listOf(
    "black and white" to "one simple look on every page: black, white, or the same as your phone",
    "five tabs" to "home, music, videos, photos and read (comics and books together)",
    "videos" to "VLC player, picture-in-picture, audio-only, pinch zoom-to-fill, immersive full screen",
    "video info" to "posters, cast and episodes from TMDB / TVmaze, rename files",
    "open with" to "set Mosaic as default player for music and video files",
    "music" to "songs · artists · albums · playlists, album covers on every song",
    "lyrics" to "synced lyrics from LRCLIB, NetEase, Kugou and QQ Music, plus .lrc files and lyrics tags in any song file — the line being sung glows",
    "radio & mixes" to "endless radio from any song, daily mixes, rediscover",
    "crossfade" to "smooth crossfade between songs; skipping does a quick fade with no jump",
    "tag editor" to "edit song info and artwork, even on damaged tags",
    "android auto" to "browse playlists, mixes and songs in the car",
    "backup" to "back up and restore your comics library, sources and settings",
    "sound" to "bit-perfect USB DAC output, hi-res 24-bit path for USB DACs and lossless earbuds, gapless albums",
    "DSD" to "plays .dsf / .dff (DSD64–DSD512) as 24-bit PCM, from your music or picked folders",
    "A-B loop" to "repeat any part of a song from the now playing screen",
    "widgets" to "pill, wide and square home screen widgets plus a quick settings play tile",
    "rescan" to "rescan library now covers music, videos, books and new comic chapters",
    "picture-in-picture" to "play / pause button in the floating video updates right away",
    "4K / 8K video" to "4K / 8K videos use the phone's hardware decoder inside the same Mosaic player — all controls stay",
    "every format" to "plays everything VLC plays (mkv, avi, rmvb, vob, iso, ts, webm, wmv…); optional all-files access finds unlisted videos",
    "car lyrics" to "Android Auto shows the line being sung big, with the next line under it",
    "stays put" to "reopening Mosaic keeps your tab and sub-tab, until the app is force-closed",
    "watch progress" to "videos show a progress line of how far you've watched",
    "stability" to "fixed random crashes — comics data is now read through the comics own connection",
)
