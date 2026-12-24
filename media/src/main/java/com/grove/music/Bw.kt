package com.grove.music

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

/** Mosaic's look: black and white only. Colour comes from covers, photos and videos. */
object BW {
    /** "black", "white" or "system" (follows the phone) */
    val mode = mutableStateOf("black")
    private val phoneDark = mutableStateOf(true)
    val light: Boolean get() = when (mode.value) { "white" -> true; "system" -> !phoneDark.value; else -> false }
    val bg: Color get() = if (light) Color.White else Color.Black
    val fg: Color get() = if (light) Color.Black else Color.White
    /** second-line text */
    val dim: Color get() = if (light) Color(0xFF666666) else Color(0xFF9E9E9E)
    /** boxes: search fields, sheets, chips */
    val card: Color get() = if (light) Color(0xFFF1F1F1) else Color(0xFF1A1A1A)
    /** placeholder behind pictures, selected chips' neighbours */
    val fill: Color get() = if (light) Color(0xFFE2E2E2) else Color(0xFF2A2A2A)
    val line: Color get() = if (light) Color(0xFFD9D9D9) else Color(0xFF333333)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("grove", Context.MODE_PRIVATE)
    private fun dark() = android.content.res.Resources.getSystem().configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_NO
    fun init(ctx: Context) { mode.value = sp(ctx).getString("bw", "black") ?: "black"; phoneDark.value = dark() }
    fun follow(dark: Boolean) { phoneDark.value = dark }
    /** told when the choice changes, so the comics screens follow too */
    var onMode: ((String) -> Unit)? = null
    fun set(ctx: Context, m: String) { mode.value = m; onMode?.invoke(m); sp(ctx).edit().putString("bw", m).apply() }

    /** Material's own widgets (switches, dialogs, cursors) in the same black and white */
    fun scheme() = (if (light) lightColorScheme() else darkColorScheme()).copy(
        primary = fg, onPrimary = bg, primaryContainer = fill, onPrimaryContainer = fg, inversePrimary = bg,
        secondary = fg, onSecondary = bg, secondaryContainer = fill, onSecondaryContainer = fg,
        tertiary = fg, onTertiary = bg, tertiaryContainer = fill, onTertiaryContainer = fg,
        background = bg, onBackground = fg, surface = bg, onSurface = fg, surfaceVariant = card, onSurfaceVariant = dim,
        surfaceContainerLowest = bg, surfaceContainerLow = card, surfaceContainer = card, surfaceContainerHigh = card, surfaceContainerHighest = fill,
        surfaceTint = Color.Transparent, inverseSurface = fg, inverseOnSurface = bg, outline = dim, outlineVariant = line,
        surfaceBright = fill, surfaceDim = bg, error = fg, onError = bg, errorContainer = fill, onErrorContainer = fg,
    )
}

/** corners used everywhere */
val R8 = RoundedCornerShape(8.dp)
val R12 = RoundedCornerShape(12.dp)
val Pill = RoundedCornerShape(50)

/** side margin of every page */
val Edge = 16.dp

/** a tap (and long press): the item fades a little while pressed */
fun Modifier.tap(onClick: () -> Unit): Modifier = tap(null, onClick)

fun Modifier.tap(onLongClick: (() -> Unit)?, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val a by animateFloatAsState(if (down) 0.55f else 1f, tween(if (down) 60 else 180), label = "tap")
    graphicsLayer { alpha = a }.combinedClickable(src, null, role = Role.Button, onLongClick = onLongClick, onClick = onClick)
}

/** first letter in upper case */
fun cap(t: String) = t.replaceFirstChar { it.uppercase() }

@Composable
fun T(text: String, modifier: Modifier = Modifier, size: Int = 15, color: Color = BW.fg, bold: Boolean = false, max: Int = 1) =
    Text(text, modifier, color = color, fontSize = size.sp, lineHeight = (size * 1.35f).sp, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = max, overflow = TextOverflow.Ellipsis)

@Composable
fun Sub(text: String, modifier: Modifier = Modifier, max: Int = 1, size: Int = 13) = T(text, modifier, size, BW.dim, max = max)

@Composable
fun IconBtn(icon: ImageVector, desc: String, modifier: Modifier = Modifier, tint: Color = BW.fg, size: Int = 24, onClick: () -> Unit) =
    Box(modifier.size(44.dp).tap(onClick), contentAlignment = Alignment.Center) { Icon(icon, desc, tint = tint, modifier = Modifier.size(size.dp)) }

/** top of every page: back arrow (when there is somewhere to go back to), the page's name, its actions */
@Composable
fun PageHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(60.dp).padding(start = if (onBack != null) 4.dp else Edge, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onBack)
        T(title, Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 0.dp), 24, bold = true)
        actions()
    }
}

/** the back arrow of a page opened on top of the tabs */
val LocalBack = staticCompositionLocalOf<() -> Unit> { {} }

/** a page opened on top of the tabs: header, then its content */
@Composable
fun SubPage(title: String, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    val back = LocalBack.current
    Column(Modifier.fillMaxSize()) { PageHeader(title, back, actions); content() }
}

/** the sections of a page: plain words, the open one underlined. Always all on screen: the words get a little smaller when there are many */
@Composable
fun TextTabs(items: List<Pair<String, String>>, sel: String, badge: (String) -> Int = { 0 }, onSel: (String) -> Unit) {
    val measure = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val base = androidx.compose.material3.LocalTextStyle.current.merge(TextStyle(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Edge - 6.dp).padding(bottom = 6.dp)) {
        val counted = items.count { badge(it.first) > 0 }
        val room = with(density) { (maxWidth - 12.dp * items.size - 34.dp * counted).toPx() }
        val size = remember(items, room, density, base) {
            (16 downTo 9).firstOrNull { sp -> items.sumOf { measure.measure(it.second, base.copy(fontSize = sp.sp), softWrap = false, maxLines = 1).size.width + 1 } <= room } ?: 9
        }
        // a few tabs sit together on the left; many spread over the whole width
        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (items.size > 4) Arrangement.SpaceBetween else Arrangement.spacedBy(8.dp)) {
            items.forEach { (id, label) ->
                val on = id == sel
                Row(Modifier.height(44.dp).tap { onSel(id) }.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(IntrinsicSize.Max)) {
                        Text(label, color = if (on) BW.fg else BW.dim, fontSize = size.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, letterSpacing = 0.sp, maxLines = 1, softWrap = false)
                        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(2.dp).background(if (on) BW.fg else Color.Transparent))
                    }
                    val b = badge(id)
                    if (b > 0) Text(if (b > 99) "99+" else "$b", color = BW.bg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp).clip(Pill).background(BW.fg).padding(horizontal = 6.dp, vertical = 1.dp))
                }
            }
        }
    }
}

/**
 * The page under [TextTabs]: swipe left or right to go to the next section. It stops at the first and last one, so a swipe
 * never leaves this part of the app. The first few millimetres of a touch decide: a mostly up / down move can't change the section.
 */
@Composable
fun SwipeTabs(keys: List<String>, sel: String, onSel: (String) -> Unit, modifier: Modifier = Modifier, swipe: Boolean = true, page: @Composable (String) -> Unit) {
    val idx = keys.indexOf(sel).coerceAtLeast(0)
    val pager = androidx.compose.foundation.pager.rememberPagerState(idx) { keys.size }
    val now by rememberUpdatedState(sel)
    val pick by rememberUpdatedState(onSel)
    var going by remember { mutableStateOf<Int?>(null) } // where a tapped tab is taking us
    LaunchedEffect(idx) {
        if (pager.currentPage == idx) return@LaunchedEffect
        going = idx
        try { if (kotlin.math.abs(pager.currentPage - idx) == 1) pager.animateScrollToPage(idx, animationSpec = tween(220)) else pager.scrollToPage(idx) }
        finally { if (going == idx) going = null }
    }
    LaunchedEffect(pager) {
        snapshotFlow { Triple(pager.currentPage, pager.isScrollInProgress, going) }.collect { (p, _, g) -> if (g == null) keys.getOrNull(p)?.let { if (it != now) pick(it) } }
    }
    var upDown by remember { mutableStateOf(false) }
    androidx.compose.foundation.pager.HorizontalPager(pager, modifier.pointerInput(Unit) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var d = Offset.Zero; var decided = false
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == first.id } ?: break
                if (!c.pressed) break
                if (!decided) { d += c.position - c.previousPosition; if (d.getDistance() > 7.dp.toPx()) { decided = true; if (kotlin.math.abs(d.y) > kotlin.math.abs(d.x) * 0.6f) upDown = true } }
            }
            upDown = false
        }
    }, userScrollEnabled = swipe && !upDown, key = { keys[it] }, verticalAlignment = Alignment.Top) { i -> Box(Modifier.fillMaxSize()) { page(keys[i]) } }
}

/** small choices inside a page (period, sort order, filters); they go on to the next line when they don't fit */
@Composable
fun Chips(items: List<Pair<String, String>>, sel: String?, modifier: Modifier = Modifier, edge: Dp = Edge, onSel: (String) -> Unit) {
    FlowRow(modifier.fillMaxWidth().padding(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (id, label) ->
            val on = id == sel
            Box(Modifier.height(36.dp).tap { onSel(id) }.clip(Pill).background(if (on) BW.fg else BW.card).padding(horizontal = 13.dp), contentAlignment = Alignment.Center) {
                T(label, size = 14, color = if (on) BW.bg else BW.fg)
            }
        }
    }
}

/** a button. main = filled, otherwise a quiet box; danger asks for care with words, not colour */
@Composable
fun Btn(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = true, onClick: () -> Unit) {
    val c = if (main) BW.bg else BW.fg
    Row(modifier.height(44.dp).tap(onClick).clip(Pill).background(if (main) BW.fg else BW.card).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) Icon(icon, null, tint = c, modifier = Modifier.padding(end = 8.dp).size(20.dp))
        T(text, size = 15, color = c, bold = true)
    }
}

/** heading inside a page, with an optional small action on the right */
@Composable
fun Section(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        T(text, Modifier.weight(1f), 17, bold = true)
        if (action != null) Box(Modifier.heightIn(min = 36.dp).tap(onAction).padding(start = 12.dp), contentAlignment = Alignment.Center) { T(action, size = 14, color = BW.dim) }
    }
}

/** a picture with rounded corners; shows an icon or a letter until there is one */
@Composable
fun Pic(model: Any?, modifier: Modifier, icon: ImageVector? = Icons.Rounded.MusicNote, letter: String? = null, round: Boolean = false) {
    Box(modifier.clip(if (round) CircleShape else R8).background(BW.fill), contentAlignment = Alignment.Center) {
        if (letter != null) T(letter.take(1).uppercase(), size = 20, color = BW.dim, bold = true)
        else if (icon != null) Icon(icon, null, tint = BW.dim, modifier = Modifier.fillMaxSize(0.4f))
        if (model != null) AsyncImage(model, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/** one row of any list: picture, two lines, something on the right */
@Composable
fun Item(title: String, sub: String? = null, modifier: Modifier = Modifier, lead: (@Composable () -> Unit)? = null, tail: (@Composable () -> Unit)? = null,
         bold: Boolean = false, titleMax: Int = 1, subMax: Int = 1, onLong: (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().then(if (onClick != null) Modifier.tap(onLong, onClick) else Modifier).heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        lead?.invoke()
        Column(Modifier.weight(1f).padding(start = if (lead != null) 12.dp else 0.dp)) {
            T(title, size = 16, bold = bold, max = titleMax)
            if (!sub.isNullOrBlank()) Sub(sub, max = subMax)
        }
        tail?.invoke()
    }
}

/** an icon in front of a menu row */
@Composable
fun RowIcon(icon: ImageVector) = Icon(icon, null, tint = BW.fg, modifier = Modifier.size(24.dp))

/** a menu row: icon, words, arrow */
@Composable
fun MenuRow(icon: ImageVector, title: String, sub: String? = null, arrow: Boolean = true, onClick: () -> Unit) =
    Item(title, sub, subMax = 3, lead = { RowIcon(icon) }, tail = if (arrow) ({ Icon(Icons.Rounded.ChevronRight, null, tint = BW.dim) }) else null, onClick = onClick)

@Composable
fun SwitchRow(title: String, sub: String? = null, on: Boolean, set: (Boolean) -> Unit) =
    Item(title, sub, subMax = 6, tail = {
        Switch(on, set, Modifier.padding(start = 12.dp), colors = SwitchDefaults.colors(checkedThumbColor = BW.bg, checkedTrackColor = BW.fg, checkedBorderColor = BW.fg,
            uncheckedThumbColor = BW.dim, uncheckedTrackColor = BW.bg, uncheckedBorderColor = BW.dim))
    }) { set(!on) }

@Composable
fun Tick(on: Boolean, modifier: Modifier = Modifier) =
    Box(modifier.size(24.dp).clip(RoundedCornerShape(6.dp)).background(if (on) BW.fg else Color.Transparent).border(2.dp, if (on) BW.fg else BW.dim, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center) { if (on) Icon(Icons.Rounded.Check, null, tint = BW.bg, modifier = Modifier.size(18.dp)) }

@Composable
fun Field(v: String, set: (String) -> Unit, hint: String, modifier: Modifier = Modifier, label: String? = null, icon: ImageVector? = null, clear: Boolean = false,
          keys: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default, tail: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth()) {
        if (label != null) Sub(label, Modifier.padding(start = 4.dp, bottom = 4.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(R12).background(BW.card).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, tint = BW.dim, modifier = Modifier.padding(end = 10.dp).size(20.dp))
            BasicTextField(v, set, Modifier.weight(1f), singleLine = true, textStyle = TextStyle(color = BW.fg, fontSize = 16.sp), cursorBrush = SolidColor(BW.fg),
                keyboardOptions = keys, keyboardActions = actions, decorationBox = { inner -> Box { if (v.isEmpty()) T(hint, size = 16, color = BW.dim); inner() } })
            if (clear && v.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Clear", size = 20) { set("") }
            tail?.invoke()
        }
    }
}

/** nothing here: what it means and what to do about it */
@Composable
fun Empty(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = BW.dim, fontSize = 15.sp, lineHeight = 21.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) Btn(action, Modifier.padding(top = 16.dp), onClick = onAction)
    }
}

/** thin progress line */
@Composable
fun Line(frac: Float, modifier: Modifier = Modifier, height: Dp = 3.dp) =
    Box(modifier.fillMaxWidth().height(height).clip(Pill).background(BW.line)) { Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(BW.fg)) }

/** a card in a sideways row or a grid: picture, title, second line */
@Composable
fun Card(title: String, sub: String?, modifier: Modifier, ratio: Float = 1f, onLong: (() -> Unit)? = null, onClick: () -> Unit, titleMax: Int = 1, pic: @Composable BoxScope.() -> Unit) {
    Column(modifier.tap(onLong, onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(R8).background(BW.fill), content = pic)
        T(title, Modifier.padding(top = 6.dp), 14, max = titleMax)
        if (!sub.isNullOrBlank()) Sub(sub, size = 12)
    }
}

/** white words on a dark patch, for the corner of a picture */
@Composable
fun BoxScope.Tag(text: String, at: Alignment = Alignment.BottomEnd) =
    Text(text, color = Color.White, fontSize = 11.sp, modifier = Modifier.align(at).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.72f))
        .padding(horizontal = 5.dp, vertical = 1.dp))

/** the first [rows] rows of a list as a grid, with "Show all" under it when there is more */
@Composable
fun <X> Shelf(list: List<X>, cols: Int, rows: Int = 1, item: @Composable (Int, X, Modifier) -> Unit) {
    var all by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val first = cols * rows
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge)) {
        (if (all) list else list.take(first)).withIndex().chunked(cols).forEach { r ->
            Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                r.forEach { (i, x) -> item(i, x, Modifier.weight(1f)) }
                repeat(cols - r.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (list.size > first) Box(Modifier.fillMaxWidth().height(40.dp).tap { all = !all }, contentAlignment = Alignment.CenterStart) { T(if (all) "Show less" else "Show all ${list.size}", size = 14, color = BW.dim) }
    }
}

/** a grid inside a normal list */
fun <X> LazyListScope.grid(list: List<X>, cols: Int, gap: Dp = 12.dp, cell: @Composable (X, Modifier) -> Unit) {
    val rows = list.chunked(cols)
    items(rows.size) { r ->
        Row(Modifier.padding(horizontal = Edge).padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
            rows[r].forEach { cell(it, Modifier.weight(1f)) }
            repeat(cols - rows[r].size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** a question with two answers */
@Composable
fun Ask(title: String, text: String?, yes: String, no: String? = "Cancel", onNo: () -> Unit, onYes: () -> Unit, body: (@Composable () -> Unit)? = null) =
    AlertDialog(onDismissRequest = onNo, containerColor = BW.card, shape = RoundedCornerShape(20.dp),
        title = { T(title, size = 19, bold = true, max = 3) },
        text = { Column { if (text != null) Text(text, color = BW.dim, fontSize = 15.sp, lineHeight = 21.sp); body?.invoke() } },
        confirmButton = { Btn(yes, onClick = onYes) },
        dismissButton = if (no != null) ({ Btn(no, main = false, onClick = onNo) }) else null)

/** options sliding up from the bottom; tap outside, or back, to close */
@Composable
fun Sheet(open: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (open) BackHandler { close() } // added when it opens, so back closes it before anything under it
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(open, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { close() } })
        }
        AnimatedVisibility(open, Modifier.align(Alignment.BottomCenter), enter = slideInVertically(tween(240)) { it }, exit = slideOutVertically(tween(180)) { it }) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(BW.card).pointerInput(Unit) { detectTapGestures { } }
                .navigationBarsPadding().imePadding().heightIn(max = 620.dp).padding(horizontal = 20.dp).padding(top = 10.dp, bottom = 12.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp).size(36.dp, 4.dp).clip(Pill).background(BW.dim.copy(alpha = 0.5f)))
                content()
            }
        }
    }
}

/** a sheet that is just a list of things to do */
@Composable
fun MenuSheet(open: Boolean, close: () -> Unit, items: List<Triple<ImageVector, String, () -> Unit>>) = Sheet(open, close) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        items.forEach { (i, l, act) -> MenuRow(i, l, arrow = false) { close(); act() } }
    }
}

fun toast(ctx: Context, m: String, long: Boolean = false) =
    android.widget.Toast.makeText(ctx, m, if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show()

/** A–Z along the right edge: tap or slide to jump */
@Composable
fun BoxScope.AzBar(letters: Map<Char, Int>, jump: (Int) -> Unit) {
    if (letters.size < 4) return
    val keys = remember(letters) { letters.keys.sorted() }
    fun go(y: Float, h: Int) { letters[keys[(y / h.coerceAtLeast(1) * keys.size).toInt().coerceIn(0, keys.size - 1)]]?.let(jump) }
    Column(Modifier.align(Alignment.CenterEnd).width(26.dp).pointerInput(keys) {
        detectVerticalDragGestures(onDragStart = { go(it.y, size.height) }) { c, _ -> c.consume(); go(c.position.y, size.height) }
    }.pointerInput(keys) { detectTapGestures { go(it.y, size.height) } }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        keys.forEach { Text(it.toString(), color = BW.dim, fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
}

fun letterOf(s: String): Char = s.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() } ?: '#'
