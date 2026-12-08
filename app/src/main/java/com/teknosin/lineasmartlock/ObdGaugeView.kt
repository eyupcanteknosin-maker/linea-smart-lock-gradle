package com.teknosin.lineasmartlock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Gerçek ECU ölçümünü gösterir; null değerde ibre çizilmez. */
class ObdGaugeView(
    context: Context,
    private val label: String,
    private val unit: String,
    private val minValue: Double,
    private val maxValue: Double,
    private val accent: Int,
    private val track: Int,
    private val textColor: Int,
    private val muted: Int
) : View(context) {
    private val density = resources.displayMetrics.density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private var reading: Double? = null

    fun setReading(value: Double?) {
        reading = value?.takeIf { it.isFinite() }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height * 0.68f
        val radius = min(width * 0.34f, height * 0.48f).coerceAtLeast(24f * density)
        val bounds = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        arcPaint.color = track
        canvas.drawArc(bounds, 135f, 270f, false, arcPaint)

        val current = reading
        if (current != null && maxValue > minValue) {
            val fraction = ((current - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
            arcPaint.color = accent
            canvas.drawArc(bounds, 135f, (270.0 * fraction).toFloat(), false, arcPaint)
            val angle = Math.toRadians(135.0 + 270.0 * fraction)
            val nx = cx + cos(angle).toFloat() * radius * 0.78f
            val ny = cy + sin(angle).toFloat() * radius * 0.78f
            canvas.drawLine(cx, cy, nx, ny, needlePaint)
            needlePaint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, 5f * density, needlePaint)
            needlePaint.style = Paint.Style.STROKE
            textPaint.color = textColor
            textPaint.textSize = 23f * density
            textPaint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            canvas.drawText(String.format(Locale.getDefault(), "%.1f", current), cx, cy + 31f * density, textPaint)
        } else {
            textPaint.color = muted
            textPaint.textSize = 22f * density
            canvas.drawText("—", cx, cy + 31f * density, textPaint)
        }

        textPaint.color = textColor
        textPaint.textSize = 12f * density
        textPaint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        canvas.drawText(label, cx, 18f * density, textPaint)
        textPaint.color = muted
        textPaint.textSize = 10f * density
        canvas.drawText(unit, cx, height - 5f * density, textPaint)
    }
}
