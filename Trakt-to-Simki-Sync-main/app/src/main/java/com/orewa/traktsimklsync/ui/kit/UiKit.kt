package com.orewa.traktsimklsync.ui.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.orewa.traktsimklsync.ui.theme.Palette

enum class Kind { PRIMARY, TONAL, DANGER }

/** A row of options of which exactly one is selected (like tabs inside a card). */
class Segmented(val view: LinearLayout, private val buttons: List<TextView>, private val kit: UiKit) {
    fun select(i: Int) {
        for (k in buttons.indices) kit.styleSegment(buttons[k], k == i)
    }
}

/**
 * Small view-building helpers shared by every screen. The whole UI is built in code (no layout files, no
 * libraries); this class holds the colours and the common pieces: cards, buttons, switches, chips.
 */
class UiKit(val ctx: Context, val pal: Palette) {
    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor)
        return d
    }

    fun lp(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        p.bottomMargin = dp(bottom)
        return p
    }

    fun weight(leftMargin: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        p.leftMargin = dp(leftMargin)
        return p
    }

    fun wrap(leftMargin: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        p.leftMargin = dp(leftMargin)
        return p
    }

    fun text(s: String, sp: Float, color: Int, bold: Boolean): TextView {
        val t = TextView(ctx)
        t.text = s
        t.textSize = sp
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD)
        return t
    }

    fun enable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    fun toast(msg: String) {
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
    }

    fun vertical(): LinearLayout {
        val l = LinearLayout(ctx)
        l.orientation = LinearLayout.VERTICAL
        return l
    }

    fun horizontal(): LinearLayout {
        val l = LinearLayout(ctx)
        l.orientation = LinearLayout.HORIZONTAL
        return l
    }

    /** A rounded panel. */
    fun card(): LinearLayout {
        val c = vertical()
        c.background = rounded(pal.panel, 20, pal.line, 1)
        c.setPadding(dp(18), dp(18), dp(18), dp(18))
        return c
    }

    fun sectionLabel(s: String): TextView {
        val t = text(s.uppercase(), 11f, pal.muted, true)
        t.letterSpacing = 0.1f
        t.setPadding(dp(4), dp(14), 0, dp(6))
        return t
    }

    fun pageTitle(s: String): TextView = text(s, 28f, pal.fg, true)

    fun cardTitle(s: String): TextView = text(s, 16f, pal.fg, true)

    fun cardText(s: String): TextView {
        val t = text(s, 13f, pal.muted, false)
        t.setPadding(0, dp(2), 0, dp(10))
        return t
    }

    private fun divider(): View {
        val v = View(ctx)
        v.setBackgroundColor(pal.line)
        return v
    }

    /** A thin line with margins (a bare View would measure 0 high). */
    fun addDivider(parent: LinearLayout, top: Int, bottom: Int) {
        val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        p.topMargin = dp(top)
        p.bottomMargin = dp(bottom)
        parent.addView(divider(), p)
    }

    fun thinLine(): View = divider()

    fun btn(label: String, kind: Kind, onClick: () -> Unit): Button {
        val b = Button(ctx)
        b.text = label
        b.isAllCaps = false
        b.textSize = 14f
        b.setTypeface(Typeface.DEFAULT_BOLD)
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = dp(48)
        b.minimumHeight = dp(48)
        b.setPadding(dp(16), dp(10), dp(16), dp(10))
        val base: GradientDrawable
        if (kind == Kind.PRIMARY) {
            base = rounded(pal.accent, 14)
            b.setTextColor(pal.accentFg)
        } else if (kind == Kind.DANGER) {
            base = rounded(Color.TRANSPARENT, 14, pal.err, 1)
            b.setTextColor(pal.err)
        } else {
            base = rounded(pal.panel2, 14)
            b.setTextColor(pal.fg)
        }
        b.background = RippleDrawable(ColorStateList.valueOf(pal.ripple), base, null)
        b.stateListAnimator = null
        b.setOnClickListener { onClick() }
        return b
    }

    /** Buttons side by side, equal width. */
    fun rowOf(vararg views: View): LinearLayout {
        val r = horizontal()
        var first = true
        for (v in views) {
            r.addView(v, weight(if (first) 0 else 8))
            first = false
        }
        return r
    }

    fun edit(hint: String, secret: Boolean, id: Int): EditText {
        val e = EditText(ctx)
        e.id = id
        e.hint = hint
        e.textSize = 14f
        e.minHeight = dp(48)
        e.setTextColor(pal.fg)
        e.setHintTextColor(pal.muted)
        e.inputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        return e
    }

    fun switchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val box = vertical()
        box.setPadding(0, dp(10), 0, dp(10))
        val sw = Switch(ctx)
        sw.text = label
        sw.textSize = 15f
        sw.setTextColor(pal.fg)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, c -> onChange(c) }
        box.addView(sw)
        if (hint.isNotEmpty()) {
            val h = text(hint, 12f, pal.muted, false)
            h.setPadding(0, dp(2), dp(56), 0)
            box.addView(h)
        }
        return box
    }

    fun chip(): TextView {
        val t = text("", 12f, pal.muted, true)
        t.setPadding(dp(12), dp(6), dp(12), dp(6))
        return t
    }

    fun setChip(t: TextView, label: String, color: Int) {
        t.text = label
        t.setTextColor(color)
        t.background = rounded((color and 0x00FFFFFF) or 0x26000000, 20)
    }

    fun stat(value: TextView, label: String): LinearLayout {
        val box = vertical()
        box.background = rounded(pal.panel, 16, pal.line, 1)
        box.setPadding(dp(14), dp(14), dp(14), dp(14))
        value.textSize = 22f
        value.setTypeface(Typeface.DEFAULT_BOLD)
        value.setTextColor(pal.fg)
        box.addView(value)
        box.addView(text(label, 11f, pal.muted, false))
        return box
    }

    fun styleSegment(t: TextView, selected: Boolean) {
        t.setTextColor(if (selected) pal.accentFg else pal.fg)
        t.background = rounded(if (selected) pal.accent else Color.TRANSPARENT, 12)
    }

    fun segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): Segmented {
        val row = horizontal()
        row.background = rounded(pal.panel2, 14)
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        val buttons = ArrayList<TextView>()
        val seg = Segmented(row, buttons, this)
        for (i in options.indices) {
            val t = text(options[i], 13f, pal.fg, true)
            t.gravity = android.view.Gravity.CENTER
            t.minHeight = dp(40)
            t.setPadding(dp(8), dp(10), dp(8), dp(10))
            t.setOnClickListener {
                seg.select(i)
                onPick(i)
            }
            buttons.add(t)
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        seg.select(selected)
        return seg
    }

    /** A scrolling page with a padded body. */
    fun page(): Pair<ScrollView, LinearLayout> {
        val body = vertical()
        body.setPadding(dp(18), dp(22), dp(18), dp(30))
        val sv = ScrollView(ctx)
        sv.isFillViewport = false
        sv.addView(body)
        return Pair(sv, body)
    }
}
