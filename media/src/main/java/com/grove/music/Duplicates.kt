package com.grove.music

import android.app.Activity
import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Same song more than once: same title + artist (ignoring "remastered", "official audio", case…) and about the same length. */
object Dupes {
    private val junk = Regex("""(?i)\s*[\[(][^\])]*(remaster|official|audio|lyric|video|hq|hd|explicit|clean|radio edit|\d{3,4}\s*kbps)[^\])]*[\])]""")
    private fun norm(s: String) = s.replace(junk, "").lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    class Copy(val song: Song, val size: Long, val kbps: Long, val lossless: Boolean)
    class Group(val copies: List<Copy>) { val best get() = copies.first() }

    fun find(songs: List<Song>): List<Group> =
        songs.groupBy { norm(it.title) + "|" + norm(ArtistRepository.primary(it.artist)) }.values
            .filter { it.size > 1 }
            .flatMap { same ->
                // split by length: within 4 seconds counts as the same recording
                val sorted = same.sortedBy { it.duration }
                val parts = ArrayList<MutableList<Song>>()
                for (s in sorted) if (parts.isNotEmpty() && s.duration - parts.last().last().duration <= 4000) parts.last() += s else parts += mutableListOf(s)
                parts.filter { it.size > 1 }
            }
            .map { g ->
                Group(g.map { s ->
                    val size = runCatching { s.path?.let { File(it).length() } ?: 0L }.getOrDefault(0L)
                    val lossless = s.mime?.let { it.contains("flac") || it.contains("wav") || it.contains("alac") || it.contains("dsd") } == true ||
                        s.path?.substringAfterLast('.')?.lowercase() in setOf("flac", "wav", "alac", "dsf", "dff", "ape")
                    Copy(s, size, if (s.duration > 0) size * 8 / s.duration else 0, lossless)
                }.sortedWith(compareByDescending<Copy> { it.lossless }.thenByDescending { it.kbps }.thenByDescending { it.size }))
            }
            .sortedBy { it.best.song.title.lowercase() }
}

