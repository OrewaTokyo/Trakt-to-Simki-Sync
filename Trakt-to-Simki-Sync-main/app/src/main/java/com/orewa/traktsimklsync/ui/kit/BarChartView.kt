package com.orewa.traktsimklsync.ui.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.orewa.traktsimklsync.data.store.Usage
import com.orewa.traktsimklsync.ui.theme.Palette
import kotlin.math.max
import kotlin.math.min

/** Two bars per day (Trakt reads, Simkl requests), drawn directly: no chart library. */
class BarChartView(ctx: Context, private val pal: Palette, private val colorA: Int, private val colorB: Int) : View(ctx) {
    private var days: List<Usage.DayUsage> = emptyList()
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = ctx.resources.displayMetrics.density

    init {
        line.color = pal.line
        line.strokeWidth = density
        label.color = pal.muted
        label.textSize = 10f * density
    }

    fun setData(d: List<Usage.DayUsage>) {
        days = d
        invalidate()
    }

    private fun dp(v: Float): Float = v * density

    override fun onDraw(canvas: Canvas) {
        val n = days.size
        if (n == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val left = dp(30f)
        val top = dp(6f)
        val bottom = h - dp(18f)
        var peak = 1
        for (d in days) peak = max(peak, max(d.trakt, d.simkl))
        // guide lines at the top and halfway, with the top value on the left
        val half = top + (bottom - top) / 2f
        canvas.drawLine(left, top, w, top, line)
        canvas.drawLine(left, half, w, half, line)
        canvas.drawLine(left, bottom, w, bottom, line)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(peak.toString(), left - dp(4f), top + dp(8f), label)
        canvas.drawText((peak / 2).toString(), left - dp(4f), half + dp(4f), label)
        canvas.drawText("0", left - dp(4f), bottom + dp(1f), label)

        val slot = (w - left) / n
        val barW = min(slot * 0.36f, dp(14f))
        val radius = dp(2f)
        label.textAlign = Paint.Align.CENTER
        val labelEvery = if (n <= 8) 1 else if (n <= 16) 2 else 5
        for (i in 0 until n) {
            val d = days[i]
            val cx = left + slot * (i + 0.5f)
            drawBar(canvas, cx - barW - dp(1f), cx - dp(1f), bottom, top, d.trakt, peak, colorA, radius)
            drawBar(canvas, cx + dp(1f), cx + barW + dp(1f), bottom, top, d.simkl, peak, colorB, radius)
            if ((n - 1 - i) % labelEvery == 0) {
                canvas.drawText(d.date.substring(8), cx, h - dp(4f), label)
            }
        }
    }

    private fun drawBar(c: Canvas, l: Float, r: Float, bottom: Float, top: Float, v: Int, peak: Int, color: Int, radius: Float) {
        if (v <= 0) return
        val height = max(dp(2f), (bottom - top) * v / peak)
        bar.color = color
        c.drawRoundRect(RectF(l, bottom - height, r, bottom), radius, radius, bar)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (dp(160f)).toInt())
    }
}
