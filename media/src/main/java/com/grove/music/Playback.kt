package com.grove.music

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.collect.ImmutableList
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Background playback (ExoPlayer decodes MP3, AAC, OGG, OPUS, WAV and FLAC incl. 24-bit hi-res).
 * Runs as a MediaLibraryService so Android treats Grove as a real music app: system media controls,
 * lock screen, Bluetooth / headset buttons, playback resumption after reboot, Android Auto and other
 * media browsers can all see and control it.
 */
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var library: List<Song>? = null

    private fun loadSongs(): List<Song> = runCatching { MusicRepository.query(this) }.getOrDefault(emptyList())
        .also { ArtistRepository.learn(it) }
        .let { val p = Prefs(this); visibleSongs(it, p.hiddenFolders, p.preferFlac) }
    // the last good list is kept while a fresh one is read, so the car never sees an empty library
    @Synchronized private fun songs(): List<Song> = library ?: loadSongs().also { if (it.isNotEmpty()) library = it }

    /** car / browser requests are answered off the main thread so Android Auto never times out with an empty list */
    private val bg = com.google.common.util.concurrent.MoreExecutors.listeningDecorator(java.util.concurrent.Executors.newFixedThreadPool(2))

    private var byIdCache: Pair<List<Song>, Map<String, Song>>? = null
    private fun byId(): Map<String, Song> { val l = songs(); byIdCache?.takeIf { it.first === l }?.let { return it.second }
        return l.associateBy { it.id.toString() }.also { byIdCache = l to it } }

    // ── browse tree for Android Auto & other media browsers ────────────────
    // root → playlists / albums / artists / songs
    // playable ids are "<parent>::<songId>" so tapping a song plays its whole list from there

    private fun folder(id: String, title: String, art: Uri? = null, sub: String? = null, grid: Boolean = false) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtworkUri(art)
                .setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .setExtras(Bundle().apply {
                    putInt(STYLE_BROWSABLE, if (grid) 2 else 1); putInt(STYLE_PLAYABLE, 1)
                }).build()
        ).build()

    private fun playable(parent: String, s: Song): MediaItem {
        val base = s.toMediaItem()
        return base.buildUpon().setMediaId("$parent::${s.id}")
            .setMediaMetadata(base.mediaMetadata.buildUpon().setArtworkUri(ArtProvider.album(s.albumId)).build()).build()
    }

    private fun artistKey(s: Song) = ArtistRepository.key(ArtistRepository.primary(s.artist))

    /** songs belonging to a browse folder, in play order */
    private fun songsOf(parent: String): List<Song> {
        val all = songs()
        return when {
            parent == "songs" -> all.sortedBy { it.title.lowercase() }
            parent.startsWith("al:") -> all.filter { it.albumId.toString() == parent.drop(3) }.let { l ->
                AlbumOrder.sort(l, l.firstOrNull()?.let { AlbumOrder.cached(this, it.album, it.artist) })
            }
            parent.startsWith("ar:") -> parent.drop(3).let { k ->
                all.filter { s -> ArtistRepository.split(s.artist).any { ArtistRepository.key(it) == k } }
                    .sortedWith(compareBy({ it.album.lowercase() }, { it.track }))
            }
            parent.startsWith("pl:") -> PlaylistStore.get(this).get(parent.drop(3))?.ids?.let { ids ->
                val m = byId(); ids.mapNotNull { m[it.toString()] }
            } ?: emptyList()
            parent == "search" -> lastSearch
            parent.startsWith("canopy:") -> CanopyData.songList(this, parent.drop(7)) // a list on Canopy's Mosaic page
            parent.startsWith("mix:") -> mixes().getOrNull(parent.drop(4).toIntOrNull() ?: -1)?.second ?: emptyList()
            else -> emptyList()
        }
    }

    private fun children(parent: String): List<MediaItem> = when (parent) {
        ROOT -> listOf(
            folder("playlists", "Playlists"), folder("albums", "Albums", grid = true),
            folder("artists", "Artists", grid = true), folder("songs", "Songs"),
        )
        "playlists" -> mixes().mapIndexed { i, (name, l) ->
            folder("mix:$i", name, sub = "${l.size} songs · radio mix", art = l.firstOrNull()?.let { ArtProvider.album(it.albumId) })
        } + PlaylistStore.get(this).lists.value.map { p ->
            folder("pl:${p.id}", p.name, sub = "${p.ids.size} songs",
                art = p.ids.firstNotNullOfOrNull { byId()[it.toString()] }?.let { ArtProvider.album(it.albumId) })
        }
        "albums" -> songs().groupBy { it.albumId }.values.sortedBy { it[0].album.lowercase() }.map { l ->
            folder("al:${l[0].albumId}", l[0].album, ArtProvider.album(l[0].albumId), l[0].artist, grid = true)
        }
        "artists" -> songs().groupBy { artistKey(it) }.map { (k, l) ->
            val name = l.map { ArtistRepository.primary(it.artist) }.groupingBy { it }.eachCount().maxBy { it.value }.key
            val img = ArtistRepository.cached(this, name)?.image
            folder("ar:$k", name, img?.let { ArtProvider.url(it) } ?: ArtProvider.album(l[0].albumId), "${l.size} songs", grid = true)
        }.sortedBy { it.mediaMetadata.title.toString().lowercase() }
        else -> songsOf(parent).map { playable(parent, it) }
    }

    // ── live lyrics in Android Auto ─────────────────────────────────────────
    // The car can't show custom screens, so while Auto is connected the line being sung
    // replaces the artist line under the song title (restored when the car disconnects).
    private val scope = kotlinx.coroutines.MainScope()
    private var cars = 0
    private var lyricJob: kotlinx.coroutines.Job? = null

    private fun isCar(c: MediaSession.ControllerInfo) =
        c.packageName.contains("gearhead") || c.packageName.contains("projection") || c.packageName.contains("android.car") || c.packageName.contains("automotive")

    /** Android Auto puts the phone in car mode; some cars connect as an unnamed controller, so watch car mode too */
    private fun inCarMode() = (getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType == android.content.res.Configuration.UI_MODE_TYPE_CAR
    private var carWatch: kotlinx.coroutines.Job? = null
    private fun watchCar(player: Player) {
        carWatch?.cancel()
        carWatch = scope.launch {
            while (true) {
                // nothing playing: no checks at all (asking Android about car mode costs a system call; Android stops
                // apps that keep making them in the background)
                if (!player.isPlaying && lyricJob == null) { kotlinx.coroutines.delay(5000); continue }
                // Android Auto, or (setting) everywhere: Bluetooth car stereos, lock screen, notification
                if (cars > 0 || inCarMode() || Prefs(this@PlaybackService).lyricsEverywhere) startCarLyrics(player) else if (lyricJob != null) stopCarLyrics(player)
                kotlinx.coroutines.delay(2000)
            }
        }
    }

    private fun startCarLyrics(player: Player) {
        if (lyricJob?.isActive == true || !Prefs(this).carLyrics) return
        lyricJob = scope.launch {
            var forId: String? = null
            var lyrics: Lyrics? = null
            var shown: String? = null
            var retry = 0
            while (true) {
                val item = player.currentMediaItem
                if (item != null) {
                    // songs started from the car's lists have ids like "album:12::345" — the song id is the last part
                    val sid = item.mediaId.substringAfterLast("::")
                    if (item.mediaId != forId || (lyrics == null && ++retry % 40 == 0)) {
                        if (item.mediaId != forId) retry = 0
                        forId = item.mediaId; shown = null
                        val song = byId()[sid]
                        lyrics = runCatching { LyricsRepository.load(this@PlaybackService, trackKey(item, song, player.duration.coerceAtLeast(0))) }.getOrNull()
                    }
                    // the line being sung becomes the big title, the next line goes under it, the song name moves down small
                    val l = lyrics
                    val song = byId()[sid]
                    val name = song?.title ?: item.mediaMetadata.title?.toString().orEmpty()
                    val artist = song?.artist ?: item.mediaMetadata.artist?.toString().orEmpty()
                    val want = if (l != null && l.synced) {
                        val i = l.lines.indexOfLast { it.time <= player.currentPosition + 200 }
                        val cur = l.lines.getOrNull(i)?.text?.takeIf { it.isNotBlank() } ?: if (i < 0) name else "♪"
                        val next = l.lines.drop(i + 1).firstOrNull { it.text.isNotBlank() }?.text
                        // title = the line being sung, artist line = the song's name (and singer)
                        Triple(cur, "$name · $artist", next?.let { "↓ $it" } ?: song?.album.orEmpty())
                    } else Triple(name, artist, song?.album ?: item.mediaMetadata.albumTitle?.toString().orEmpty())
                    val key = want.toString()
                    if (key != shown) { shown = key; setCarLines(player, want.first, want.second, want.third) }
                }
                kotlinx.coroutines.delay(250)
            }
        }
    }

    private fun stopCarLyrics(player: Player) {
        lyricJob?.cancel(); lyricJob = null
        fwd?.setOverlay(null)
    }

    /**
     * Car lyrics no longer rewrite the song in the queue (that made the phone player show the lyric
     * as the title too, and reloaded the queue every line). Only what the car / notification reads
     * as "now playing" changes; the app's own player keeps the real title.
     */
    private fun setCarLines(player: Player, title: String, artist: String, album: String) {
        val base = player.currentMediaItem?.mediaMetadata ?: return
        fwd?.setOverlay(base.buildUpon().setTitle(title).setDisplayTitle(title).setArtist(artist).setAlbumTitle(album).build())
    }

    private fun setArtistLine(player: Player, text: String) {
        val idx = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        if (item.mediaMetadata.artist?.toString() == text) return
        player.replaceMediaItem(idx, item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setArtist(text).build()).build())
    }

    private var mixCache: Pair<String, List<Pair<String, List<Song>>>>? = null
    @Synchronized private fun mixes(): List<Pair<String, List<Song>>> {
        val p = Prefs(this)
        val key = "${java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)}|${p.mixSalt}|${songs().size}"
        mixCache?.takeIf { it.first == key }?.let { return it.second }
        return Radio.dailyMixes(songs(), PlaylistStore.get(this).liked.ids, p.mixSalt, { Meta.genreOf(this, it) }).also { mixCache = key to it }
    }

    // ── pause when the media volume is turned all the way down; resume when it comes back up ──
    private var muteReceiver: android.content.BroadcastReceiver? = null
    private fun watchMute(player: ExoPlayer, prefs: Prefs) {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        var pausedByMute = false
        muteReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) {
                if (!prefs.pauseOnMute) return
                val v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                if (v == 0 && player.isPlaying) { pausedByMute = true; player.pause() }
                else if (v > 0 && pausedByMute) { pausedByMute = false; player.play() }
            }
        }
        val f = android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(muteReceiver, f, RECEIVER_NOT_EXPORTED) else registerReceiver(muteReceiver, f)
    }

    // ── crossfade ───────────────────────────────────────────────────────────
    // Near the end of a song, a second (session-less) player takes over the outgoing song's tail and fades
    // it out while the main player moves on to the next song and fades in — so the two overlap.
    private var fader: ExoPlayer? = null

    private var blendJob: kotlinx.coroutines.Job? = null
    private lateinit var xPrefs: Prefs

    /** fade the current song out on the side player while [skip] moves the main player on and fades in */
    private fun blend(player: ExoPlayer, skip: () -> Unit) {
        val f = fader
        val ms = xPrefs.crossfade * 1000L
        val item = player.currentMediaItem
        if (f == null || ms <= 0 || perfectNow || !player.isPlaying || item == null) { skip(); return }
        blendJob?.cancel(); f.stop(); player.volume = 1f
        val from = player.currentPosition
        blendJob = scope.launch {
            f.setMediaItem(item, from); f.volume = 1f; f.playWhenReady = false; f.prepare()
            var waited = 0
            while (f.playbackState != Player.STATE_READY && waited < 600) { kotlinx.coroutines.delay(20); waited += 20 }
            if (f.playbackState != Player.STATE_READY) { f.stop(); skip(); return@launch }
            f.seekTo(player.currentPosition); f.play()
            player.volume = 0f
            skip()
            try {
                val steps = (ms / 50).coerceAtLeast(1)
                for (i in 1..steps) {
                    kotlinx.coroutines.delay(50)
                    if (!player.playWhenReady) { f.pause(); while (!player.playWhenReady) kotlinx.coroutines.delay(100); f.play() }
                    val x = i.toFloat() / steps
                    // equal-power curve keeps the loudness steady through the blend
                    // the two volumes always add up to 100%, so loud songs never clip while both play
                    val e = x * x * (3 - 2 * x)
                    f.volume = 1f - e
                    player.volume = e
                }
            } finally { f.stop(); f.clearMediaItems(); player.volume = 1f; warm(player) }
        }
    }

    /**
     * manual change (next / previous / tapping a song): the same crossfade as between songs.
     * The new song starts at once (title and cover follow straight away) and fades in, while the old one
     * carries on from where it was on the side player and fades out.
     */
    private fun dip(player: ExoPlayer, skip: () -> Unit) {
        val f = fader
        val ms = xPrefs.crossfade * 1000L
        val item = player.currentMediaItem
        if (f == null || ms <= 0 || perfectNow || !player.isPlaying || item == null) { blendJob?.cancel(); player.volume = 1f; skip(); return }
        blendJob?.cancel()
        blendJob = scope.launch {
            try {
                // 1. the old song keeps playing on the main player while the side player gets ready at the same spot
                //    (it was loaded in advance, so this is usually instant) — no silence, no stop
                if (f.currentMediaItem?.mediaId != item.mediaId || f.playbackState == Player.STATE_IDLE) {
                    f.setMediaItem(item, player.currentPosition); f.prepare()
                }
                f.volume = 1f
                var waited = 0
                while (f.playbackState != Player.STATE_READY && waited < 1500) { kotlinx.coroutines.delay(10); waited += 10 }
                if (f.playbackState != Player.STATE_READY) { skip(); return@launch }
                // start the side player silently and wait until its sound is really coming out
                // (Android takes a moment to start a second audio stream — handing over before that left a gap)
                f.volume = 0f
                val start = player.currentPosition + 250
                f.seekTo(start); f.play()
                waited = 0
                while (f.currentPosition < start + 120 && waited < 1500) { kotlinx.coroutines.delay(10); waited += 10 }
                // 2. hand over in one step: the side player now carries the old song at full volume
                f.volume = 1f; player.volume = 0f
                skip()
                // 3. wait until the new song is really playing before fading it in (it may still be loading)
                waited = 0
                val t = player.currentPosition
                while ((player.playbackState != Player.STATE_READY || player.currentPosition <= t + 80 && player.currentPosition < 150) && waited < 2500) {
                    kotlinx.coroutines.delay(10); waited += 10
                }
                val steps = (ms / 40).coerceAtLeast(1)
                for (i in 1..steps) {
                    kotlinx.coroutines.delay(40)
                    val x = i.toFloat() / steps
                    // the two volumes always add up to 100%, so loud songs never clip while both play
                    val e = x * x * (3 - 2 * x)
                    f.volume = 1f - e
                    player.volume = e
                }
            } finally { f.pause(); f.volume = 1f; player.volume = 1f; warm(player) }
        }
    }

    /** load the playing song on the side player in advance (paused), so a manual change can hand over at once */
    private fun warm(player: ExoPlayer) {
        val f = fader ?: return
        if (blendJob?.isActive == true || xPrefs.crossfade <= 0) return
        val item = player.currentMediaItem ?: return
        if (f.currentMediaItem?.mediaId == item.mediaId && f.playbackState != Player.STATE_IDLE) return
        f.playWhenReady = false; f.setMediaItem(item, player.currentPosition.coerceAtLeast(0)); f.prepare()
    }

    /** old quick dip (kept for reference, unused) */
    @Suppress("unused") private fun quickDip(player: ExoPlayer, skip: () -> Unit) {
        val ms = xPrefs.crossfade * 1000L
        if (ms <= 0 || perfectNow || !player.isPlaying) { blendJob?.cancel(); player.volume = 1f; skip(); return }
        blendJob?.cancel(); fader?.stop()
        val half = (ms / 4).coerceIn(150L, 350L)
        blendJob = scope.launch {
            try {
                val steps = (half / 20).toInt().coerceAtLeast(1)
                // change song straight away (the cover and title follow instantly), then fade the new one in
                player.volume = 0f
                skip()
                var waited = 0
                while (player.playbackState == Player.STATE_BUFFERING && waited < 1500) { kotlinx.coroutines.delay(20); waited += 20 }
                for (i in 1..steps) { kotlinx.coroutines.delay(20); player.volume = i.toFloat() / steps }
            } finally { player.volume = 1f }
        }
    }

    private fun startCrossfade(player: ExoPlayer, prefs: Prefs) {
        xPrefs = prefs
        fader = ExoPlayer.Builder(this, renderers(prefs)).setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(GroveDataSource.Factory(this))).setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false
        ).build()
        // automatic: near the end of a song
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(if (player.isPlaying) 100 else 1000)
                val ms = prefs.crossfade * 1000L
                if (ms <= 0 || perfectNow || !player.isPlaying || blendJob?.isActive == true || player.repeatMode == Player.REPEAT_MODE_ONE || !player.hasNextMediaItem()) continue
                // gapless albums: songs of the same album flow straight into each other, no fade
                if (prefs.gaplessAlbums && !player.shuffleModeEnabled) {
                    val next = player.getMediaItemAt(player.nextMediaItemIndex).mediaMetadata.albumTitle
                    if (next != null && next == player.mediaMetadata.albumTitle && next != "unknown album") continue
                }
                val dur = player.duration
                if (dur <= 0 || dur < ms * 2 || dur - player.currentPosition > ms) continue
                blend(player) { player.seekToNextMediaItem() }
                kotlinx.coroutines.delay(ms + 300)
            }
        }
    }

    /** the player the app, notification and car control: skips go through [blend] so they crossfade too */
    private var fwd: GrovePlayer? = null
    private fun xfade(p: ExoPlayer) = GrovePlayer(p).also { fwd = it }

    inner class GrovePlayer(private val p: ExoPlayer) : androidx.media3.common.ForwardingPlayer(p) {
        private var overlay: androidx.media3.common.MediaMetadata? = null
        private var overlayFor: String? = null
        private val ls = java.util.concurrent.CopyOnWriteArrayList<Player.Listener>()
        override fun addListener(listener: Player.Listener) { ls += listener; super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { ls -= listener; super.removeListener(listener) }
        override fun getMediaMetadata(): androidx.media3.common.MediaMetadata =
            overlay?.takeIf { overlayFor == p.currentMediaItem?.mediaId } ?: super.getMediaMetadata()

        fun setOverlay(m: androidx.media3.common.MediaMetadata?) {
            if (m == overlay) return
            overlay = m; overlayFor = p.currentMediaItem?.mediaId
            val now = getMediaMetadata()
            val ev = Player.Events(androidx.media3.common.FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
            ls.forEach { runCatching { it.onMediaMetadataChanged(now); it.onEvents(this, ev) } }
        }

        override fun seekToNext() = dip(p) { p.seekToNext() }
        override fun seekToNextMediaItem() = dip(p) { p.seekToNextMediaItem() }
        override fun seekToPrevious() { if (p.currentPosition > 3000) p.seekToPrevious() else dip(p) { p.seekToPrevious() } }
        override fun seekToPreviousMediaItem() = dip(p) { p.seekToPreviousMediaItem() }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (mediaItemIndex != p.currentMediaItemIndex) dip(p) { p.seekTo(mediaItemIndex, positionMs) } else p.seekTo(mediaItemIndex, positionMs)
        }
        // tapping a song in a list replaces the queue: crossfade into it as well
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) =
            dip(p) { p.setMediaItems(mediaItems, startIndex, startPositionMs) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
            dip(p) { p.setMediaItems(mediaItems, resetPosition) }
    }

    private var lastSearch: List<Song> = emptyList()
    private fun search(q: String): List<Song> {
        val t = q.trim().lowercase()
        lastSearch = if (t.isEmpty()) songs().shuffled() else songs().filter {
            it.title.lowercase().contains(t) || it.artist.lowercase().contains(t) || it.album.lowercase().contains(t)
        }
        return lastSearch
    }

    /** turns browse ids ("albums::123") back into playable items */
    private fun resolve(items: List<MediaItem>): MutableList<MediaItem> {
        val m by lazy { byId() }
        return items.mapNotNull { item ->
            when {
                item.requestMetadata.mediaUri != null -> item.buildUpon().setUri(item.requestMetadata.mediaUri).build()
                item.localConfiguration != null -> item
                item.requestMetadata.searchQuery != null -> search(item.requestMetadata.searchQuery!!).firstOrNull()?.toMediaItem()
                else -> m[item.mediaId.substringAfterLast("::")]?.toMediaItem()
            }
        }.toMutableList()
    }

    /**
     * The classic "music player" broadcasts (what VLC and the stock music app send). Some phone panels —
     * Nubia / ZTE control centre, scrobblers, car head units — read the song from these instead of the media session.
     */
    private fun musicBroadcast(player: Player, action: String) {
        val m = player.mediaMetadata
        val item = player.currentMediaItem ?: return
        val i = android.content.Intent(action).apply {
            putExtra("id", item.mediaId.toLongOrNull() ?: 0L)
            putExtra("track", m.title?.toString()); putExtra("artist", m.artist?.toString()); putExtra("album", m.albumTitle?.toString())
            putExtra("playing", player.playWhenReady); putExtra("isplaying", player.playWhenReady)
            putExtra("duration", player.duration.coerceAtLeast(0)); putExtra("position", player.currentPosition)
            putExtra("package", packageName); putExtra("player", "Mosaic"); putExtra("scrobbling_source", packageName)
        }
        runCatching { sendBroadcast(i) }
        runCatching { sendBroadcast(android.content.Intent(i).setAction(action.replace("com.android.music", "com.android.music.ext"))) }
    }

    /** true while a USB DAC plays bit-perfect: no software volume, so no crossfade */
    @Volatile private var perfectNow = false

    private fun renderers(prefs: Prefs) = androidx.media3.exoplayer.DefaultRenderersFactory(this)
        .setEnableAudioFloatOutput(prefs.hiRes || prefs.bitPerfect)

    /** output check: bit-perfect USB, hi-res path, and what the now-playing screen shows */
    private fun checkOutput(player: ExoPlayer, prefs: Prefs) {
        val f = player.audioFormat
        val dsd = player.currentMediaItem?.localConfiguration?.uri?.scheme == Dsd.SCHEME
        val bits = when (f?.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 16; C.ENCODING_PCM_24BIT -> 24; C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
            else -> if (dsd) 24 else 0
        }
        val rate = f?.sampleRate?.takeIf { it > 0 } ?: 0
        perfectNow = AudioOut.update(this, prefs, rate, bits, prefs.hiRes || prefs.bitPerfect,
            if (dsd && rate > 0) "DSD → ${rate / 1000.0} kHz 24-bit" else "")
        if (perfectNow) player.volume = 1f
    }

    override fun onCreate() {
        RadioMode.init(this)
        super.onCreate()
        val prefs0 = Prefs(this)
        val player = ExoPlayer.Builder(this, renderers(prefs0))
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(GroveDataSource.Factory(this)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        live = player
        val prefs = Prefs(this)
        startCrossfade(player, prefs)
        bg.submit { songs(); runCatching { mixes() } }
        // listening history for the stats tab
        scope.launch {
            var id: Long? = null; var start = 0L; var heard = 0L
            while (true) {
                kotlinx.coroutines.delay(5000)
                if (!player.isPlaying && id == player.currentMediaItem?.mediaId?.substringAfterLast("::")?.toLongOrNull()) continue
                val cur = player.currentMediaItem?.mediaId?.substringAfterLast("::")?.toLongOrNull()
                if (cur != id) {
                    id?.let { StatsLog.record(this@PlaybackService, start, it, heard) }
                    id = cur; start = System.currentTimeMillis(); heard = 0
                }
                if (player.isPlaying) heard += 5000
                flushStats = { id?.let { StatsLog.record(this@PlaybackService, start, it, heard) }; heard = 0 }
            }
        }
        watchMute(player, prefs)
        // re-check bit-perfect / hi-res when a DAC or earbuds are plugged in or removed
        getSystemService(android.media.AudioManager::class.java).registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out android.media.AudioDeviceInfo>?) { checkOutput(player, prefs) }
            override fun onAudioDevicesRemoved(d: Array<out android.media.AudioDeviceInfo>?) { checkOutput(player, prefs) }
        }, android.os.Handler(android.os.Looper.getMainLooper()))
        // remember the queue so Android can offer "resume" in the media controls later
        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { checkOutput(player, prefs) }
            override fun onMediaMetadataChanged(m: androidx.media3.common.MediaMetadata) {
                musicBroadcast(player, "com.android.music.metachanged")
                Widgets.save(this@PlaybackService, m.title?.toString(), m.artist?.toString(), m.artworkUri, player.playWhenReady)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                session?.setCustomLayout(buttons(player))
                scope.launch { kotlinx.coroutines.delay(1500); if (::xPrefs.isInitialized) warm(player) }
                // radio / radio mix nearly finished: pick any song at random and carry on with a radio from it (never ends)
                if (RadioMode.on && player.mediaItemCount > 0 && player.currentMediaItemIndex >= player.mediaItemCount - 2) {
                    val queued = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId.substringAfterLast("::") }
                    val all = songs()
                    val seed = all.filterNot { it.id.toString() in queued }.randomOrNull() ?: all.randomOrNull()
                    if (seed != null) player.addMediaItems(Radio.build(seed, all).filterNot { it.id.toString() in queued }.map { it.toMediaItem() })
                }
                val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                prefs.saveQueue(ids, player.currentMediaItemIndex, 0)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                musicBroadcast(player, "com.android.music.playstatechanged")
                player.mediaMetadata.let { m -> Widgets.save(this@PlaybackService, m.title?.toString(), m.artist?.toString(), m.artworkUri, playWhenReady) }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // music started: a video playing elsewhere in GroveMedia pauses (only one plays at a time)
                if (isPlaying) runCatching { sendBroadcast(android.content.Intent(VideoActivity.ACT_PAUSE).setPackage(packageName)) }
                if (!isPlaying && player.mediaItemCount > 0) prefs.saveQueuePosition(player.currentMediaItemIndex, player.currentPosition)
            }
        })
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val root = MediaItem.Builder().setMediaId(ROOT).setMediaMetadata(
            MediaMetadata.Builder().setTitle("Mosaic").setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()
        ).build()

        session = MediaLibrarySession.Builder(this, xfade(player), object : MediaLibrarySession.Callback {
            override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                if (isCar(c)) { cars++; startCarLyrics(s.player) }
                val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                    .add(CMD_LIKE).add(CMD_RADIO).build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                    .setAvailableSessionCommands(cmds).setCustomLayout(buttons(s.player)).build()
            }

            // like / radio buttons in the notification, lock screen and car
            override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle)
                : ListenableFuture<SessionResult> {
                val p = s.player
                val song = p.currentMediaItem?.mediaId?.substringAfterLast("::")?.let { byId()[it] }
                    ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
                when (cmd.customAction) {
                    CMD_LIKE.customAction -> PlaylistStore.get(this@PlaybackService).toggleLike(song.id)
                    CMD_RADIO.customAction -> {
                        RadioMode.set(true)
                        // keep the current song playing; the radio follows it
                        val rest = Radio.build(song, songs()).drop(1).map { it.toMediaItem() }
                        p.shuffleModeEnabled = false
                        val idx = p.currentMediaItemIndex
                        if (idx + 1 < p.mediaItemCount) p.removeMediaItems(idx + 1, p.mediaItemCount)
                        if (idx > 0) p.removeMediaItems(0, idx)
                        p.addMediaItems(rest)
                    }
                }
                s.setCustomLayout(buttons(p))
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            override fun onDisconnected(s: MediaSession, c: MediaSession.ControllerInfo) {
                if (isCar(c)) { cars = (cars - 1).coerceAtLeast(0); if (cars == 0) stopCarLyrics(s.player) }
            }

            override fun onGetLibraryRoot(s: MediaLibrarySession, b: MediaSession.ControllerInfo, params: LibraryParams?)
                : ListenableFuture<LibraryResult<MediaItem>> {
                bg.submit { val fresh = loadSongs(); if (fresh.isNotEmpty()) synchronized(this@PlaybackService) { library = fresh; mixCache = null }; mixes() } // refresh quietly
                val extras = Bundle().apply {
                    putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
                    putInt(STYLE_BROWSABLE, 1); putInt(STYLE_PLAYABLE, 1)
                }
                return Futures.immediateFuture(LibraryResult.ofItem(root, LibraryParams.Builder().setExtras(extras).build()))
            }

            override fun onGetChildren(s: MediaLibrarySession, b: MediaSession.ControllerInfo, parentId: String,
                                       page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                return bg.submit<LibraryResult<ImmutableList<MediaItem>>> {
                    val all = runCatching { children(parentId) }.getOrDefault(emptyList())
                    val list = if (pageSize in 1 until Int.MAX_VALUE) all.drop(page * pageSize).take(pageSize) else all
                    LibraryResult.ofItemList(ImmutableList.copyOf(list), params)
                }
            }

            override fun onGetItem(s: MediaLibrarySession, b: MediaSession.ControllerInfo, mediaId: String)
                : ListenableFuture<LibraryResult<MediaItem>> =
                Futures.immediateFuture(
                    byId()[mediaId.substringAfterLast("::")]?.let { LibraryResult.ofItem(it.toMediaItem(), null) }
                        ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )

            override fun onSearch(s: MediaLibrarySession, b: MediaSession.ControllerInfo, query: String, params: LibraryParams?)
                : ListenableFuture<LibraryResult<Void>> {
                val n = search(query).size
                s.notifySearchResultChanged(b, query, n, params)
                return Futures.immediateFuture(LibraryResult.ofVoid())
            }

            override fun onGetSearchResult(s: MediaLibrarySession, b: MediaSession.ControllerInfo, query: String,
                                           page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                return bg.submit<LibraryResult<ImmutableList<MediaItem>>> {
                    val list = search(query).drop(page * pageSize).take(pageSize).map { playable("search", it) }
                    LibraryResult.ofItemList(ImmutableList.copyOf(list), params)
                }
            }

            override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                         mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(resolve(mediaItems))

            // tapping one song in a car list plays that whole list, starting at the tapped song
            override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                         mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long)
                : ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val one = mediaItems.singleOrNull()
                if (one != null && one.mediaId.contains("::")) {
                    val parent = one.mediaId.substringBeforeLast("::")
                    RadioMode.set(parent.startsWith("mix:"))
                    val id = one.mediaId.substringAfterLast("::")
                    val list = songsOf(parent)
                    val idx = list.indexOfFirst { it.id.toString() == id }
                    if (idx >= 0) return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(list.map { it.toMediaItem() }, idx, startPositionMs))
                }
                if (one != null && one.requestMetadata.searchQuery != null) {
                    val list = search(one.requestMetadata.searchQuery!!)
                    if (list.isNotEmpty()) return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(list.map { it.toMediaItem() }, 0, 0))
                }
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(resolve(mediaItems),
                    if (startIndex == C.INDEX_UNSET) 0 else startIndex, startPositionMs))
            }

            override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo)
                : ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val (ids, index, pos) = prefs.loadQueue()
                val m = byId()
                val items = ids.mapNotNull { m[it]?.toMediaItem() }
                val start = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, start, pos))
            }
        }).setSessionActivity(open).build()
        fwd?.let { watchCar(it) }
        // system / OEM music panels (Nubia & ZTE control centre, lock screen) look for a "transport" media notification
        setMediaNotificationProvider(object : androidx.media3.session.MediaNotification.Provider {
            private val d = androidx.media3.session.DefaultMediaNotificationProvider.Builder(this@PlaybackService).build()
            private fun tag(n: androidx.media3.session.MediaNotification) = n.also {
                it.notification.category = android.app.Notification.CATEGORY_TRANSPORT
                it.notification.visibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            override fun createNotification(session: MediaSession, customLayout: com.google.common.collect.ImmutableList<androidx.media3.session.CommandButton>,
                actionFactory: androidx.media3.session.MediaNotification.ActionFactory,
                onNotificationChangedCallback: androidx.media3.session.MediaNotification.Provider.Callback) =
                tag(d.createNotification(session, customLayout, actionFactory) { n -> onNotificationChangedCallback.onNotificationChanged(tag(n)) })
            override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) = d.handleCustomCommand(session, action, extras)
        })
        // keep the notification heart in step when a song is liked inside the app
        scope.launch {
            androidx.compose.runtime.snapshotFlow { PlaylistStore.get(this@PlaybackService).liked.ids }
                .collect { session?.let { s -> s.setCustomLayout(buttons(s.player)) } }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    private var flushStats: (() -> Unit)? = null

    override fun onDestroy() {
        flushStats?.invoke()
        scope.cancel(); bg.shutdownNow()
        fader?.release(); fader = null
        muteReceiver?.let { runCatching { unregisterReceiver(it) } }
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    private fun buttons(p: Player): ImmutableList<CommandButton> {
        val id = p.currentMediaItem?.mediaId?.substringAfterLast("::")?.toLongOrNull()
        val liked = id != null && PlaylistStore.get(this).isLiked(id)
        return ImmutableList.of(
            CommandButton.Builder().setDisplayName(if (liked) "Unlike" else "Like")
                .setIconResId(if (liked) R.drawable.ic_n_heart else R.drawable.ic_n_heart_off).setSessionCommand(CMD_LIKE).build(),
            CommandButton.Builder().setDisplayName("Start radio")
                .setIconResId(R.drawable.ic_n_radio).setSessionCommand(CMD_RADIO).build(),
        )
    }

    companion object {
        @Volatile var live: ExoPlayer? = null
        /** a video started: pause the music */
        fun pauseMusic() { val p = live ?: return; android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { if (p.isPlaying) p.pause() } } }
        val CMD_LIKE = SessionCommand("grove.LIKE", Bundle.EMPTY)
        val CMD_RADIO = SessionCommand("grove.RADIO", Bundle.EMPTY)
        const val ROOT = "root"
        const val STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    }
}

/** UI-side handle to the playback service, exposing Compose state. */
class PlayerConnection(private val ctx: Context) {
    init { RadioMode.init(ctx) }
    val current = mutableStateOf<MediaItem?>(null)
    val isPlaying = mutableStateOf(false)
    val shuffle = mutableStateOf(false)
    val repeatMode = mutableIntStateOf(Player.REPEAT_MODE_OFF)
    val upNext = mutableStateOf<List<MediaItem>>(emptyList())
    /** upcoming songs in play order, with their position in the player's list */
    val queue = mutableStateOf<List<Pair<Int, MediaItem>>>(emptyList())

    private var controller: MediaController? = null
    private val pending = ArrayList<(MediaController) -> Unit>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // rebuilding the up-next list is the heavy part: only when the queue itself changed
            val queueChanged = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)
            sync(player, queueChanged)
        }
    }

    private val future = MediaController.Builder(
        ctx, SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
    ).buildAsync()

    init {
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            sync(c, true)
            pending.forEach { it(c) }
            pending.clear()
        }, ContextCompat.getMainExecutor(ctx))
    }

    private fun run(block: (MediaController) -> Unit) {
        controller?.let(block) ?: pending.add(block)
    }

    private fun sync(p: Player, queueChanged: Boolean) {
        current.value = p.currentMediaItem
        // follow what the user asked for (play / pause), not momentary buffering
        isPlaying.value = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        shuffle.value = p.shuffleModeEnabled
        repeatMode.intValue = p.repeatMode
        if (!queueChanged) return
        val t = p.currentTimeline
        val next = ArrayList<Pair<Int, MediaItem>>()
        if (!t.isEmpty && p.currentMediaItemIndex != C.INDEX_UNSET) {
            var i = p.currentMediaItemIndex
            while (next.size < 500) {
                i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
                if (i == C.INDEX_UNSET) break
                next += i to p.getMediaItemAt(i)
            }
        }
        queue.value = next
        upNext.value = next.take(5).map { it.second }
    }

    fun playSongs(songs: List<Song>, start: Int, shuffled: Boolean = false, radio: Boolean = false) = run {
        if (songs.isEmpty()) return@run
        RadioMode.set(radio)
        it.shuffleModeEnabled = shuffled
        it.setMediaItems(songs.map { s -> s.toMediaItem() }, if (shuffled) songs.indices.random() else start, 0)
        it.prepare(); it.play()
    }

    /** Radio without interrupting: keep the current song playing, replace everything after it with the radio list. */
    fun startRadio(list: List<Song>) = run { p ->
        RadioMode.set(true)
        val cur = p.currentMediaItem
        if (cur == null || p.mediaItemCount == 0) { playSongs(list, 0); return@run }
        val rest = list.filter { it.id.toString() != cur.mediaId }.map { it.toMediaItem() }
        p.shuffleModeEnabled = false
        val idx = p.currentMediaItemIndex
        if (idx + 1 < p.mediaItemCount) p.removeMediaItems(idx + 1, p.mediaItemCount)
        if (idx > 0) p.removeMediaItems(0, idx)
        p.addMediaItems(rest)
        if (!p.isPlaying) p.play()
    }

    fun playUri(uri: Uri) {
        var name = uri.lastPathSegment ?: "track"
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
        }
        val item = MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(name.substringBeforeLast('.'))
                    .setExtras(android.os.Bundle().apply {
                        putString("name", name); putString("fmt", formatOf(null, name))
                    }).build()
            ).build()
        run { it.setMediaItem(item); it.prepare(); it.play() }
    }

    fun playAt(index: Int) = run { it.seekTo(index, 0); it.play() }
    fun move(from: Int, to: Int) = run { if (from in 0 until it.mediaItemCount && to in 0 until it.mediaItemCount) it.moveMediaItem(from, to) }
    fun removeAt(index: Int) = run { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) }
    fun playPause() = run { if (it.playWhenReady && it.playbackState != Player.STATE_ENDED) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() } }
    fun next() = run { it.seekToNext() }
    fun prev() = run { it.seekToPrevious() }
    fun seekTo(ms: Long) = run { it.seekTo(ms.coerceAtLeast(0)) }
    fun toggleShuffle() = run { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = run {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun position(): Long = controller?.currentPosition ?: 0L
    fun duration(): Long = controller?.duration?.takeIf { it > 0 } ?: 0L

    fun release() {
        controller?.removeListener(listener)
        MediaController.releaseFuture(future)
    }
}


/** on while a radio or a radio mix plays: when it runs out, a new radio from a random song follows (remembered across restarts) */
object RadioMode {
    @Volatile var on = false
    private var ctx: android.content.Context? = null
    fun init(c: android.content.Context) { ctx = c.applicationContext; on = c.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE).getBoolean("radio_mode", false) }
    fun set(v: Boolean) { on = v; ctx?.getSharedPreferences("grove", android.content.Context.MODE_PRIVATE)?.edit()?.putBoolean("radio_mode", v)?.apply() }
}
