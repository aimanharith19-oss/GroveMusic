package com.grove.music

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** The Web tab: your websites, or the one you opened. */
@Composable
fun WebPage() {
    var edit by remember { mutableStateOf<Site?>(null) }
    val site = Webs.site(Webs.current.value)
    if (site != null) SitePage(site) { edit = it } else SiteList { edit = it }
    edit?.let { SiteEditor(it) { edit = null } }
}

@Composable
private fun SiteList(edit: (Site) -> Unit) {
    val ctx = LocalContext.current
    var typed by remember { mutableStateOf("") }
    val go = { val u = Webs.address(typed); if (u == null) toast(ctx, "Type an address, such as facebook.com") else { typed = ""; Webs.show(Webs.add(ctx, "", u).id) } }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Web")
        Field(typed, { typed = it }, "Add a website", Modifier.padding(horizontal = Edge), icon = Icons.Rounded.Language,
            keys = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), actions = KeyboardActions(onGo = { go() }), tail = { IconBtn(Icons.Rounded.Add, "Add") { go() } })
        val sites = Webs.sites.value
        if (sites.isEmpty()) Empty("No websites yet. Type an address above, such as facebook.com. It opens, and stays in this list.")
        else LazyColumn(contentPadding = PaddingValues(top = 16.dp, bottom = 20.dp)) {
            grid(sites, 3) { s, m ->
                val tab = Webs.tab(s.id)
                Card(s.name, if (tab == null) null else if (WebNow.tab == s.id && WebNow.playing.value) "Playing" else "Open", m, onLong = {
                    Menu.show(s.name, buildList {
                        add(Triple(Icons.Rounded.Edit, "Edit") { edit(s) })
                        if (tab != null) add(Triple(Icons.Rounded.Close, "Close") { Webs.close(s.id) })
                        add(Triple(Icons.Rounded.Delete, "Remove from the list") { Webs.remove(ctx, s.id) }) }) }, onClick = { Webs.show(s.id) }) {
                    T(s.name.take(1).uppercase(), Modifier.align(Alignment.Center), 34, BW.dim, bold = true)
                    if (s.icon != null) coil.compose.AsyncImage(s.icon, null, modifier = Modifier.align(Alignment.Center).fillMaxSize(0.56f).clip(R12))
                }
            }
        }
    }
}

@Composable
private fun SitePage(site: Site, edit: (Site) -> Unit) {
    val ctx = LocalContext.current
    val tab = Webs.tab(site.id)
    LaunchedEffect(site.id, tab == null) { if (tab == null) Webs.show(site.id) else tab.wake() }
    BackHandler { if (tab != null && tab.canBack.value) tab.back() else Webs.current.value = null }
    DisposableEffect(Unit) { onDispose { Webs.slot.value = null; Webs.restSoon() } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.Apps, "All websites") { Webs.current.value = null }
            T(site.name, Modifier.weight(1f).padding(horizontal = 6.dp), 17, bold = true)
            IconBtn(Icons.Rounded.Refresh, "Reload") { tab?.reload() }
            IconBtn(Icons.Rounded.MoreVert, "More") {
                Menu.show(site.name, buildList {
                    add(if (site.keep) Triple(Icons.Rounded.PauseCircle, "Stop playing when I leave Mosaic") { Webs.change(ctx, site.copy(keep = false)); tab?.reload() }
                        else Triple(Icons.Rounded.PlayCircle, "Keep playing when I leave Mosaic") { Webs.change(ctx, site.copy(keep = true)); tab?.reload() })
                    if (tab != null) add(Triple(Icons.Rounded.Block, if (tab.noGuard.value) "Block ads here" else "Don't block ads here") { tab.noGuard.value = !tab.noGuard.value; tab.reload() })
                    add(Triple(Icons.Rounded.OpenInBrowser, "Open in your browser") {
                        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tab?.url() ?: site.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { android.util.Log.w("Mosaic", "no browser", e); toast(ctx, "No browser found") } })
                    add(Triple(Icons.Rounded.Edit, "Edit") { edit(site) })
                    add(Triple(Icons.Rounded.Close, "Close this website") { Webs.close(site.id) })
                })
            }
        }
        val p = tab?.progress?.intValue ?: 0
        Box(Modifier.fillMaxWidth().height(2.dp)) { if (p in 1..99) Box(Modifier.fillMaxWidth(p / 100f).height(2.dp).background(BW.fg)) }
        // only the website's place: the page itself lies over it ([WebHost]) and is never taken out of the window
        Box(Modifier.fillMaxSize().onGloballyPositioned { Webs.slot.value = it.boundsInRoot() }) {
            if (tab?.failed?.value == true) Column(Modifier.fillMaxSize().background(BW.bg).padding(horizontal = Edge), Arrangement.Center, Alignment.CenterHorizontally) {
                T("Couldn't open ${site.name}", size = 17, bold = true); Sub(tab.why.value.ifBlank { "Check your internet connection" }, Modifier.padding(top = 4.dp, bottom = 16.dp), max = 4)
                Btn("Try again", icon = Icons.Rounded.Refresh) { tab.reload() }
                Btn("Edit the address", Modifier.padding(top = 10.dp), main = false) { edit(site) }
            }
        }
    }
}

@Composable
private fun SiteEditor(s: Site, done: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(s.name) }
    var url by remember { mutableStateOf(s.url) }
    var keep by remember { mutableStateOf(s.keep) }
    Ask("Edit website", null, "Save", onNo = done, onYes = {
        val u = Webs.address(url)
        if (u == null) toast(ctx, "That isn't a web address") else {
            Webs.change(ctx, s.copy(name = name.trim().ifEmpty { Webs.nameOf(u) }, url = u, keep = keep, icon = if (u == s.url) s.icon else null))
            if (u != s.url || keep != s.keep) { val was = Webs.current.value == s.id; Webs.close(s.id); if (was) Webs.show(s.id) }
            done()
        }
    }) {
        Field(name, { name = it }, "Name", label = "Name")
        Field(url, { url = it }, "Address", Modifier.padding(top = 12.dp), label = "Address", keys = KeyboardOptions(keyboardType = KeyboardType.Uri))
        SwitchRow("Keep playing in the background", "The website is told it's still on screen", keep) { keep = it }
    }
}

/**
 * The open websites, part of Mosaic's window all the time: the chosen one over the Web tab ([here]), the others beside the screen.
 * Taking a page out of the window made the web engine treat it as closed: the sound stopped and the page hung.
 */
@Composable
fun WebHost(here: Boolean) {
    if (Webs.open.isEmpty()) return
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        Webs.picked?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)); Webs.picked = null }
    DisposableEffect(Unit) { Webs.pick = { pick.launch(it) }; onDispose { Webs.pick = null } }
    val slot = Webs.slot.value
    var size by remember { mutableStateOf(IntSize.Zero) }
    if (slot != null && slot.width >= 1f && slot.height >= 1f) IntSize(slot.width.toInt(), slot.height.toInt()).let { if (size != it) size = it }
    if (size == IntSize.Zero) return
    Webs.open.forEach { t ->
        key(t.id, t.made.intValue) {
            val show = here && slot != null && Webs.current.value == t.id && !t.failed.value
            AndroidView({ t.get(ctx) }, Modifier.layout { m, _ ->
                val p = m.measure(Constraints.fixed(size.width, size.height))
                layout(p.width, p.height) { if (show) p.place(slot!!.left.toInt(), slot.top.toInt()) else p.place(20_000, 0) }
            }.clipToBounds())
        }
    }
}

/** a website's video in full screen, turned sideways when it's a wide one */
@Composable
fun WebFull() {
    val v = Webs.full.value ?: return
    val act = LocalContext.current as? MainActivity
    BackHandler { Webs.endFull?.invoke() ?: run { Webs.full.value = null } }
    DisposableEffect(v) { act?.webFull(true); onDispose { act?.webFull(false) } }
    key(v) { AndroidView({ c -> android.widget.FrameLayout(c).apply { setBackgroundColor(android.graphics.Color.BLACK); (v.parent as? android.view.ViewGroup)?.removeView(v); addView(v, android.widget.FrameLayout.LayoutParams(-1, -1)) } },
        Modifier.fillMaxSize().background(Color.Black), onRelease = { it.removeAllViews() }) }
}
