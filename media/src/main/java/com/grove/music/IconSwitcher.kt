package com.grove.music

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** the old colour choices: each has its own launcher entry, all showing the black icon now, so it keeps its place on your home screen */
private val Accents = listOf(
    0xFFA4C400, 0xFF60A917, 0xFF008A00, 0xFF00ABA9, 0xFF1BA1E2, 0xFF0050EF, 0xFF6A00FF,
    0xFFAA00FF, 0xFFF472D0, 0xFFD80073, 0xFFA20025, 0xFFE51400, 0xFFFA6800, 0xFFF0A30A,
    0xFFE3C800, 0xFF825A2C, 0xFF6D8764, 0xFF647687, 0xFF76608A, 0xFF87794E,
).map { it.toInt() }

/** Switches the launcher icon to the chosen style. */
object IconSwitcher {
    val styles = listOf("black", "white")
    fun apply(ctx: Context, accent: Int) {
        val style = Prefs(ctx).iconStyle
        val idx = if (style == "white") -1 else Accents.indexOf(accent).takeIf { it >= 0 } ?: Accents.indexOf(0xFF0050EF.toInt())
        val pm = ctx.packageManager
        // the white icon sits on the old "mono" entry; the old neon and glass entries are switched off
        listOf("neon", "mono", "glass").forEach { st ->
            val want = if (st == "mono" && style == "white") PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val c = ComponentName(ctx, "com.grove.music.IconStyle" + st.replaceFirstChar { it.uppercase() })
            if (pm.getComponentEnabledSetting(c) != want) pm.setComponentEnabledSetting(c, want, PackageManager.DONT_KILL_APP)
        }
        Accents.indices.forEach { i ->
            val want = if (i == idx) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val c = ComponentName(ctx, "com.grove.music.Icon$i")
            if (pm.getComponentEnabledSetting(c) != want) pm.setComponentEnabledSetting(c, want, PackageManager.DONT_KILL_APP)
        }
    }
}
