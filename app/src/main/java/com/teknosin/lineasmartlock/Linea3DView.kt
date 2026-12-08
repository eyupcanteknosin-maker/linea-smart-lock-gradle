package com.teknosin.lineasmartlock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class Linea3DView(context: Context) : View(context) {
    private data class V3(val x: Float, val y: Float, val z: Float)
    private data class V2(val x: Float, val y: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val wheelRect = RectF()
    private var angle = Math.toRadians(28.0)
    private var lastX = 0f

    init {
        contentDescription = "Kırmızı 2009 Fiat Linea Emotion 3D görünümü. Yatay sürükleyerek döndürülebilir."
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        paint.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(27, 35, 48), Color.rgb(8, 11, 17), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        val scale = min(w / 4.25f, h / 2.45f)
        val ox = w / 2f
        val oy = h * 0.75f
        val side = if (cos(angle) >= 0.0) -1f else 1f

        paint.color = Color.argb(65, 0, 0, 0)
        canvas.drawOval(w * 0.16f, oy + scale * 0.07f, w * 0.84f, oy + scale * 0.24f, paint)
        wheel(canvas, V3(-1.02f, -side * 0.58f, 0.28f), scale, ox, oy, false)
        wheel(canvas, V3(1.02f, -side * 0.58f, 0.28f), scale, ox, oy, false)
        wheel(canvas, V3(-1.02f, side * 0.61f, 0.28f), scale, ox, oy, false)
        wheel(canvas, V3(1.02f, side * 0.61f, 0.28f), scale, ox, oy, false)

        polygon(canvas, scale, ox, oy, listOf(
            V3(-1.72f, side * 0.55f, 0.34f), V3(1.62f, side * 0.55f, 0.34f),
            V3(1.67f, side * 0.55f, 0.57f), V3(1.47f, side * 0.55f, 0.72f),
            V3(0.94f, side * 0.55f, 0.82f), V3(-1.23f, side * 0.55f, 0.81f),
            V3(-1.61f, side * 0.55f, 0.69f)
        ), Color.rgb(225, 28, 43), Color.rgb(126, 14, 29), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(-1.66f, side * 0.56f, 0.66f), V3(-1.22f, side * 0.56f, 0.81f),
            V3(-0.74f, side * 0.56f, 1.34f), V3(0.43f, side * 0.56f, 1.34f),
            V3(0.92f, side * 0.56f, 0.82f), V3(0.67f, side * 0.56f, 0.79f),
            V3(0.23f, side * 0.56f, 1.23f), V3(-0.48f, side * 0.56f, 1.23f),
            V3(-0.87f, side * 0.56f, 0.79f)
        ), Color.rgb(244, 44, 57), Color.rgb(141, 18, 35), true)

        polygon(canvas, scale, ox, oy, listOf(
            V3(0.91f, -0.49f, 0.83f), V3(0.46f, -0.43f, 1.29f),
            V3(0.46f, 0.43f, 1.29f), V3(0.91f, 0.49f, 0.83f)
        ), Color.rgb(43, 62, 80), Color.rgb(10, 18, 29), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(-1.22f, -0.49f, 0.83f), V3(-0.74f, -0.43f, 1.29f),
            V3(-0.74f, 0.43f, 1.29f), V3(-1.22f, 0.49f, 0.83f)
        ), Color.rgb(35, 51, 68), Color.rgb(10, 18, 29), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(-0.70f, side * 0.575f, 0.86f), V3(-0.45f, side * 0.575f, 1.18f),
            V3(-0.12f, side * 0.575f, 1.18f), V3(-0.12f, side * 0.575f, 0.87f)
        ), Color.rgb(25, 39, 55), Color.rgb(8, 13, 22), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(-0.04f, side * 0.575f, 0.87f), V3(-0.04f, side * 0.575f, 1.18f),
            V3(0.38f, side * 0.575f, 1.18f), V3(0.72f, side * 0.575f, 0.86f)
        ), Color.rgb(27, 43, 60), Color.rgb(8, 13, 22), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(0.91f, -0.54f, 0.82f), V3(1.49f, -0.54f, 0.72f),
            V3(1.65f, -0.54f, 0.57f), V3(1.45f, 0.54f, 0.57f),
            V3(1.35f, 0.54f, 0.76f), V3(0.94f, 0.54f, 0.82f)
        ), Color.rgb(215, 28, 42), Color.rgb(91, 13, 27), true)
        polygon(canvas, scale, ox, oy, listOf(
            V3(1.25f, side * 0.45f, 0.81f), V3(1.46f, side * 0.37f, 0.79f),
            V3(1.51f, side * 0.30f, 0.73f), V3(1.25f, side * 0.30f, 0.73f)
        ), Color.rgb(255, 236, 188), Color.rgb(240, 182, 111), false)

        wheel(canvas, V3(-1.02f, side * 0.62f, 0.28f), scale, ox, oy, true)
        wheel(canvas, V3(1.02f, side * 0.62f, 0.28f), scale, ox, oy, true)
        paint.color = Color.argb(180, 236, 241, 249)
        paint.textSize = context.dp(10).toFloat()
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("SÜRÜKLE · 360°", w / 2f, h - context.dp(9).toFloat(), paint)
    }

    private fun wheel(canvas: Canvas, point: V3, scale: Float, ox: Float, oy: Float, rim: Boolean) {
        val center = project(point, scale, ox, oy)
        val radius = scale * (if (rim) 0.205f else 0.29f)
        canvas.save()
        canvas.rotate(-Math.toDegrees(angle).toFloat() * 0.55f, center.x, center.y)
        wheelRect.set(center.x - radius * 0.72f, center.y - radius, center.x + radius * 0.72f, center.y + radius)
        paint.color = if (rim) Color.rgb(184, 193, 204) else Color.rgb(12, 14, 19)
        canvas.drawOval(wheelRect, paint)
        if (rim) {
            paint.color = Color.rgb(58, 67, 78)
            canvas.drawCircle(center.x, center.y, radius * 0.76f, paint)
            paint.color = Color.rgb(208, 215, 222)
            canvas.drawCircle(center.x, center.y, radius * 0.56f, paint)
            paint.color = Color.rgb(74, 82, 94)
            canvas.drawCircle(center.x, center.y, radius * 0.18f, paint)
        }
        canvas.restore()
    }

    private fun polygon(
        canvas: Canvas, scale: Float, ox: Float, oy: Float, points: List<V3>,
        light: Int, dark: Int, outline: Boolean
    ) {
        val start = project(points.first(), scale, ox, oy)
        path.reset()
        path.moveTo(start.x, start.y)
        points.drop(1).forEach {
            val p = project(it, scale, ox, oy)
            path.lineTo(p.x, p.y)
        }
        path.close()
        paint.shader = LinearGradient(0f, height * 0.38f, 0f, height * 0.84f, light, dark, Shader.TileMode.CLAMP)
        canvas.drawPath(path, paint)
        paint.shader = null
        if (outline) {
            paint.color = Color.argb(175, 55, 8, 19)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dp(1).toFloat()
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun project(p: V3, scale: Float, ox: Float, oy: Float): V2 {
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        val horizontal = p.x * c - p.y * s
        val depth = p.x * s + p.y * c
        return V2(ox + horizontal * scale, oy + (depth * 0.22f - p.z) * scale)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                angle += (event.x - lastX).toDouble() * 0.012
                lastX = event.x
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                performClick()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
