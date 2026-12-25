package com.grove.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** The reading controls over a book: small while you follow along, complete after a tap in the middle of the page. [shown]: the page on screen. */
@Composable
fun ReadBar(full: Boolean, shown: Int, setFull: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val b = ReadAloud.book.value ?: return
    val note = ReadAloud.note.value; val on = ReadAloud.playing.value
    var more by remember { mutableStateOf(false) }
    val busy = VoicePack.progress.floatValue
    if (!full && note == null && !ReadAloud.needVoice.value) {
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.size(52.dp).tap { ReadAloud.toggle() }.clip(CircleShape).background(BW.fg), contentAlignment = Alignment.Center) {
                Icon(if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (on) "Pause reading" else "Go on reading", tint = BW.bg, modifier = Modifier.size(28.dp)) }
        }
        return
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(BW.card).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(if (ReadAloud.needVoice.value) "Read aloud" else if (ReadAloud.natural.value) "Read by ${ReadAloud.narrator.value.name}" else "Read in ${ReadAloud.languageName()}", size = 17, bold = true)
                Sub(note ?: ("Page ${ReadAloud.page.intValue + 1} of ${b.pages}" + if (ReadAloud.tooSlow.value) ". This phone is a little slow for this voice, so expect pauses" else ""), max = 3)
            }
            if (!ReadAloud.needVoice.value && note == null) IconBtn(Icons.Rounded.KeyboardArrowDown, "Smaller") { more = false; setFull(false) }
            IconBtn(Icons.Rounded.Close, "Stop reading") { ReadAloud.stop() }
        }
        if (ReadAloud.needVoice.value) {
            if (busy >= 0f) {
                Sub(if (busy < 0.85f) "Downloading the voices, ${(busy / 0.85f * 100).toInt()} %" else "Unpacking the voices", Modifier.padding(top = 8.dp, bottom = 6.dp)); Line(busy)
                Spacer(Modifier.height(10.dp))
            } else {
                Sub(VoicePack.problem.value ?: "Human-like British voices read to you. They're downloaded once (${VoicePack.SIZE}) and then work without internet.", Modifier.padding(vertical = 8.dp), max = 4)
                Btn(if (VoicePack.problem.value == null) "Download the voices" else "Try again", Modifier.fillMaxWidth(), Icons.Rounded.Download) { VoicePack.fetch(ctx) { ReadAloud.ready() } }
            }
            return@Column
        }
        BigControls(on, ReadAloud::toggle, ReadAloud::previous, ReadAloud::next,
            { Box(Modifier.size(56.dp).tap { val l = listOf(0.8f, 0.9f, 1f, 1.1f, 1.25f, 1.5f); ReadAloud.setPace(l[(l.indexOfFirst { it >= ReadAloud.pace.floatValue - 0.01f } + 1) % l.size]) }, contentAlignment = Alignment.Center) {
                T("${ReadAloud.pace.floatValue.toString().removeSuffix(".0")}×", size = 17, bold = true) } },
            { IconBtn(Icons.Rounded.Tune, "Voice and timer", tint = if (more) BW.fg else BW.dim, size = 26) { more = !more } }, size = 60)
        if (shown != ReadAloud.page.intValue) Btn("Read from this page", Modifier.fillMaxWidth().padding(bottom = 6.dp), Icons.Rounded.MenuBook, main = false) { ReadAloud.readFrom(shown) }
        if (more) {
            if (ReadAloud.natural.value) {
                Sub("Voice", Modifier.padding(top = 6.dp, bottom = 8.dp))
                Chips(VoicePack.narrators.map { it.id to it.name }, ReadAloud.narrator.value.id, edge = 0.dp) { id -> VoicePack.narrators.firstOrNull { it.id == id }?.let(ReadAloud::setNarrator) }
                SwitchRow("Characters have their own voice", "A man's or a woman's voice for what he or she says", ReadAloud.voices.value) { ReadAloud.setVoices(it) }
            }
            Sub("Stop by itself", Modifier.padding(top = 6.dp, bottom = 8.dp))
            Chips(listOf("0" to "Never", "15" to "15 min", "30" to "30 min", "60" to "1 hour"), ReadAloud.sleep.intValue.toString(), edge = 0.dp) { ReadAloud.setSleep(it.toInt()) }
            Spacer(Modifier.height(8.dp))
        }
    }
}
