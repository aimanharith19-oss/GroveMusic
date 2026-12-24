package com.grove.music

import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Deleting songs, videos and photos from the phone. Always asks first (GroveMedia's own warning,
 * then Android's), and works on one file or many.
 */
object Deleter {
    class Req(val what: String, val uris: List<Uri>, val done: () -> Unit = {})
    val ask = mutableStateOf<Req?>(null)
    /** the "select many to delete" screen: "songs" or "videos" */
    val bulk = mutableStateOf<String?>(null)
    fun ask(what: String, uris: List<Uri>, done: () -> Unit = {}) { if (uris.isNotEmpty()) ask.value = Req(what, uris, done) }
}

