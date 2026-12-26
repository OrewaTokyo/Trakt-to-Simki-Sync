package com.orewa.traktsimklsync.ui.theme

import com.orewa.traktsimklsync.data.store.Store
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

/** The app's colours for light and dark mode. */
class Palette(val night: Boolean, private val black: Boolean = false) {
    private fun pick(light: String, dark: String): Int = Color.parseColor(if (night) dark else light)

    val bg = pick("#F5F4F0", if (black) "#000000" else "#0E0E10")
    val fg = pick("#1A1A1A", "#EDEDED")
    val muted = pick("#6F6C65", "#9A9AA2")
    val line = pick("#E3E0D8", "#2A2A2F")
    val panel = pick("#FFFFFF", if (black) "#0A0A0A" else "#1A1A1D")
    val panel2 = pick("#EDEBE5", "#2A2A30")
    val accent = pick("#3750E6", "#92A5FF")
    val accentFg = pick("#FFFFFF", "#0E1022")
    val ok = pick("#17803D", "#5FD38D")
    val err = pick("#C62828", "#FF8A80")
    val warn = pick("#B26A00", "#FFC857")
    val logBg = pick("#16161C", if (black) "#000000" else "#0A0A0C")
    val logFg = pick("#E6E6EA", "#D6D6DC")
    val ripple = if (night) 0x33FFFFFF else 0x22000000

    /** Soft accent wash behind the main status card. */
    val heroBg = pick("#E8ECFF", "#1B2036")

    companion object {
        fun of(ctx: Context): Palette {
            val mode = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return Palette(mode == Configuration.UI_MODE_NIGHT_YES, Store.amoled)
        }
    }
}
