package com.teknosin.lineasmartlock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

/** Tek yerden yönetilen renk paleti (koyu / açık). */
class Palette(val dark: Boolean, val accentIdx: Int = 0, val bgIdx: Int = 0) {
    companion object {
        val ACCENT_NAMES = listOf("Kırmızı", "Mavi", "Turuncu", "Pembe", "Camgöbeği")
        private val ACC_DARK = listOf("#E8384F", "#4C8DFF", "#FF7A2F", "#F0568F", "#22D3EE")
        private val ACC_LIGHT = listOf("#D12A40", "#2563EB", "#E8590C", "#D6336C", "#0891B2")
        private val ACC_DEEP = listOf("#9C1A2E", "#2147B8", "#B23F05", "#A61E4D", "#0E7490")
        val BG_NAMES = listOf("Varsayılan", "AMOLED", "Gece mavisi", "Grafit", "Mor gece")
        // bg, surface, surface2, line
        private val BG = listOf(
            listOf("#0A0C11", "#141821", "#1C212C", "#262B38"),
            listOf("#000000", "#0F1115", "#181B21", "#23262E"),
            listOf("#0A0F1E", "#121A2E", "#1A2440", "#25315A"),
            listOf("#121316", "#1B1D22", "#25282F", "#30343D"),
            listOf("#120B1E", "#1A1230", "#241A40", "#34285A")
        )
        fun accentColor(i: Int, dark: Boolean): Int = Color.parseColor((if (dark) ACC_DARK else ACC_LIGHT)[i])
        fun bgSwatch(i: Int): Int = Color.parseColor(BG[i][2])
    }

    private val ai = accentIdx.coerceIn(0, ACC_DARK.size - 1)
    private val bi = bgIdx.coerceIn(0, BG.size - 1)
    private fun c(hex: String): Int = Color.parseColor(hex)
    val bg = c(if (dark) BG[bi][0] else "#F1F2F6")
    val surface = c(if (dark) BG[bi][1] else "#FFFFFF")
    val surface2 = c(if (dark) BG[bi][2] else "#ECEEF3")
    val line = c(if (dark) BG[bi][3] else "#E1E4EB")
    val ink = c(if (dark) "#F4F5F8" else "#12151D")
    val muted = c(if (dark) "#9BA2B4" else "#5C6579")
    val faint = c(if (dark) "#6A7185" else "#9098AA")
    val accent = c((if (dark) ACC_DARK else ACC_LIGHT)[ai])
    val accentDeep = c(ACC_DEEP[ai])
    val ok = c(if (dark) "#3DD6A0" else "#0E9F72")
    val warn = c(if (dark) "#F6B756" else "#B9761A")
    val demo = c(if (dark) "#9D8DFF" else "#6552E6")
    fun blend(a: Int, b: Int, t: Float): Int = ColorUtils.blendARGB(a, b, t)
    fun alpha(color: Int, a: Int): Int = ColorUtils.setAlphaComponent(color, a)
}

/** Animasyonlu açma/kapama anahtarı. onChange true dönerse yeni konum kabul edilir. */
class ToggleView(
    ctx: Context,
    private val p: Palette,
    on: Boolean,
    private val activeColor: Int,
    private val onChange: (Boolean) -> Boolean
) : View(ctx) {
    var checked: Boolean = on
        private set
    private var t = if (on) 1f else 0f
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        setOnClickListener {
            val target = !checked
            if (onChange(target)) setOn(target)
        }
    }

    fun setOn(v: Boolean) {
        if (v == checked && t == (if (v) 1f else 0f)) return
        checked = v
        anim?.cancel()
        anim = ValueAnimator.ofFloat(t, if (v) 1f else 0f).apply {
            duration = 170
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(50), context.dp(30))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        paint.color = ColorUtils.blendARGB(p.line, activeColor, t)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)
        val pad = context.dpf(3f)
        val tr = r - pad
        val cx = pad + tr + (w - 2f * pad - 2f * tr) * t
        paint.color = Color.WHITE
        canvas.drawCircle(cx, r, tr, paint)
    }
}

/**
 * Basılı tutarak onaylanan kilit düğmesi: yanlışlıkla dokunma ile araca komut gitmez.
 * Halka dolunca komut tetiklenir.
 */
class HoldLockButton(
    ctx: Context,
    private val p: Palette,
    private val tint: Int,
    private val onTrigger: () -> Unit,
    private val onEarlyRelease: () -> Unit
) : View(ctx) {
    var open: Boolean = false
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    var holdMs: Int = 900          // kilit için basılı tutma süresi (ms)
    var active: Boolean = true
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    private var progress = 0f
    private var flash = 0f
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ctx.dpf(1.6f); strokeCap = Paint.Cap.ROUND }
    private var holdAnim: ValueAnimator? = null
    private var flashAnim: ValueAnimator? = null
    private var downAt = 0L

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = p.line; strokeWidth = ctx.dpf(5f) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = ctx.dpf(5f) }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = p.line; strokeWidth = ctx.dpf(1f) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val lockIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_lock)!!.mutate()
    private val openIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_lock_open)!!.mutate()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val r = min(w, h) / 2f
        val cy = h / 2f
        disc.shader = LinearGradient(0f, cy - r, 0f, cy + r, p.surface2, p.surface, Shader.TileMode.CLAMP)
        glow.shader = RadialGradient(
            w / 2f, cy, r,
            intArrayOf(p.alpha(tint, 60), p.alpha(tint, 0)),
            floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val half = min(width, height) / 2f
        val outer = half - context.dpf(15f)
        val phase = (SystemClock.uptimeMillis() % 3200L) / 3200f
        val breath = if (active) 0.6f + 0.4f * sin(phase * 2f * Math.PI.toFloat()) else 0.2f
        glow.alpha = (255 * breath).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, half, glow)
        arc.color = ColorUtils.blendARGB(tint, p.ok, flash)
        val ticks = 60
        for (i in 0 until ticks) {
            val a = Math.toRadians(-90.0 + i * 360.0 / ticks)
            val c = cos(a).toFloat()
            val s = sin(a).toFloat()
            tick.color = if (i < progress * ticks) arc.color else p.line
            canvas.drawLine(
                cx + c * (half - context.dpf(7f)), cy + s * (half - context.dpf(7f)),
                cx + c * (half - context.dpf(3f)), cy + s * (half - context.dpf(3f)), tick
            )
        }
        canvas.drawCircle(cx, cy, outer, track)
        if (progress > 0f) {
            rect.set(cx - outer, cy - outer, cx + outer, cy + outer)
            canvas.drawArc(rect, -90f, 360f * progress, false, arc)
        }
        val inner = (outer - context.dpf(14f)) * (1f - 0.04f * progress)
        canvas.drawCircle(cx, cy, inner, disc)
        canvas.drawCircle(cx, cy, inner, ring)
        val d = if (open) openIcon else lockIcon
        d.setTint(ColorUtils.blendARGB(p.ink, p.ok, flash))
        val s = context.dp(54) / 2
        d.setBounds((cx - s).toInt(), (cy - s).toInt(), (cx + s).toInt(), (cy + s).toInt())
        d.draw(canvas)
        if (active) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downAt = SystemClock.uptimeMillis()
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                startHold()
            }
            MotionEvent.ACTION_UP -> {
                val running = holdAnim?.isRunning == true
                if (running) {
                    cancelHold()
                    if (SystemClock.uptimeMillis() - downAt < 450) onEarlyRelease()
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelHold()
        }
        return true
    }

    /** Açılışta halkayı bir kez doldurup boşaltır. */
    fun playIntro() {
        holdAnim?.cancel()
        flashAnim?.cancel()
        flash = 0f
        flashAnim = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 1100
            startDelay = 450
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun startHold() {
        flashAnim?.cancel()
        holdAnim?.cancel()
        flash = 0f
        progress = 0f
        var cancelled = false
        holdAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = holdMs.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) complete() }
            })
            start()
        }
    }

    private fun cancelHold() {
        holdAnim?.cancel()
        flashAnim?.cancel()
        flashAnim = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = 180
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun complete() {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        flash = 1f
        progress = 1f
        invalidate()
        onTrigger()
        flashAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 800
            startDelay = 150
            addUpdateListener {
                val v = it.animatedValue as Float
                flash = v
                progress = v
                invalidate()
            }
            start()
        }
    }
}

/** Son ölçümlerin çizgi grafiği + yakın/uzak eşik çizgileri. */
class Sparkline(ctx: Context, private val p: Palette) : View(ctx) {
    private var data: List<Int> = emptyList()
    private var near = -65
    private var far = -82
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2f)
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = p.accent
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1f)
        pathEffect = DashPathEffect(floatArrayOf(ctx.dpf(4f), ctx.dpf(4f)), 0f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ctx.dpf(10.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.accent }
    private val path = Path()
    private val area = Path()

    fun setData(d: List<Int>, n: Int, f: Int) {
        data = d
        near = n
        far = f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fill.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), p.alpha(p.accent, 70), p.alpha(p.accent, 0), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = h * 0.1f
        val bottom = h * 0.9f
        fun yOf(v: Int): Float = top + (bottom - top) * ((-35 - v.coerceIn(-100, -35)) / 65f)

        dash.color = p.ok
        canvas.drawLine(0f, yOf(near), w, yOf(near), dash)
        label.color = p.ok
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText("yakın  $near", w, yOf(near) - context.dpf(4f), label)
        dash.color = p.warn
        canvas.drawLine(0f, yOf(far), w, yOf(far), dash)
        label.color = p.warn
        canvas.drawText("uzak  $far", w, yOf(far) - context.dpf(4f), label)

        if (data.size < 2) {
            label.color = p.muted
            label.textAlign = Paint.Align.CENTER
            canvas.drawText("Ölçüm bekleniyor", w / 2f, h / 2f, label)
            return
        }
        val pad = context.dpf(5f)
        val step = (w - pad) / 59f
        path.reset()
        area.reset()
        data.forEachIndexed { i, v ->
            val x = w - pad - (data.size - 1 - i) * step
            val y = yOf(v)
            if (i == 0) {
                path.moveTo(x, y)
                area.moveTo(x, bottom)
                area.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                area.lineTo(x, y)
            }
        }
        area.lineTo(w - pad, bottom)
        area.close()
        canvas.drawPath(area, fill)
        canvas.drawPath(path, line)
        canvas.drawCircle(w - pad, yOf(data.last()), context.dpf(4f), dot)
    }
}

/** Dönen tarama çizgili yakınlık radarı; yakın/uzak eşikleri halka olarak gösterir. */
class RadarView(ctx: Context, private val p: Palette) : View(ctx) {
    private var signal = 0
    private var linked = false
    private var near = -65
    private var far = -82
    private val t0 = SystemClock.uptimeMillis()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.surface2 }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1f); color = p.line }
    private val sweep = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ctx.dpf(2f); strokeCap = Paint.Cap.ROUND; color = p.alpha(p.accent, 210) }
    private val thr = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1.4f)
        pathEffect = DashPathEffect(floatArrayOf(ctx.dpf(5f), ctx.dpf(5f)), 0f)
    }
    private val blip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ctx.dpf(10.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    fun setSignal(rssi: Int, connected: Boolean, nearValue: Int, farValue: Int) {
        signal = rssi
        linked = connected
        near = nearValue
        far = farValue
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sweep.shader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(Color.TRANSPARENT, p.alpha(p.accent, 120)),
            floatArrayOf(0.8f, 1f)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - context.dpf(6f)
        val t = SystemClock.uptimeMillis() - t0
        val angle = (t % 4200L) / 4200f * 360f
        fun rad(v: Int): Float = radius * (1f - ((v.coerceIn(-100, -35) + 100) / 65f) * 0.78f)

        canvas.drawCircle(cx, cy, radius, bgPaint)
        for (i in 1..4) canvas.drawCircle(cx, cy, radius * i / 4f, grid)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, grid)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, grid)

        thr.color = p.ok
        canvas.drawCircle(cx, cy, rad(near), thr)
        thr.color = p.warn
        canvas.drawCircle(cx, cy, rad(far), thr)
        txt.color = p.ok
        canvas.drawText("yakın", cx, cy - rad(near) - context.dpf(5f), txt)
        txt.color = p.warn
        canvas.drawText("uzak", cx, cy - rad(far) - context.dpf(5f), txt)

        canvas.save()
        canvas.rotate(angle, cx, cy)
        canvas.drawCircle(cx, cy, radius, sweep)
        canvas.drawLine(cx, cy, cx + radius, cy, edge)
        canvas.restore()

        if (linked && signal != 0) {
            val rr = rad(signal)
            val a = Math.toRadians(-48.0)
            val bx = cx + cos(a).toFloat() * rr
            val by = cy + sin(a).toFloat() * rr
            val col = when {
                signal >= near -> p.ok
                signal <= far -> p.warn
                else -> p.accent
            }
            val pulse = (t % 1600L) / 1600f
            blip.color = p.alpha(col, (90 * (1f - pulse)).toInt())
            canvas.drawCircle(bx, by, context.dpf(6f) + context.dpf(22f) * pulse, blip)
            blip.color = p.alpha(col, 60)
            canvas.drawCircle(bx, by, context.dpf(11f), blip)
            blip.color = col
            canvas.drawCircle(bx, by, context.dpf(5f), blip)
        } else {
            txt.color = p.muted
            canvas.drawText(if (linked) "Sinyal bekleniyor" else "Bağlantı bekleniyor", cx, cy + radius * 0.58f, txt)
        }
        blip.color = p.ink
        canvas.drawCircle(cx, cy, context.dpf(4f), blip)
        txt.color = p.faint
        canvas.drawText("Linea_", cx, cy + context.dpf(20f), txt)
        postInvalidateOnAnimation()
    }
}

/** 4 çubuklu sinyal göstergesi. */
class SignalBars(ctx: Context, private val p: Palette) : View(ctx) {
    var level: Int = 0
        set(v) {
            if (field != v) { field = v; invalidate() }
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val heights = floatArrayOf(0.32f, 0.55f, 0.78f, 1f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(24), context.dp(18))
    }

    override fun onDraw(canvas: Canvas) {
        val bw = context.dpf(4f)
        val gap = context.dpf(2.5f)
        val active = if (level >= 3) p.ok else p.warn
        for (i in 0 until 4) {
            val x = i * (bw + gap)
            val bh = height * heights[i]
            paint.color = if (i < level) active else p.line
            rect.set(x, height - bh, x + bw, height.toFloat())
            canvas.drawRoundRect(rect, context.dpf(1.5f), context.dpf(1.5f), paint)
        }
    }
}

/** Yürüyüş testi grafiği: zamana karşı sinyal gücü, eşik çizgileri ve bağlantının koptuğu an. */
class WalkChart(ctx: Context, private val p: Palette) : View(ctx) {
    private var ts: List<Long> = emptyList()
    private var vs: List<Int> = emptyList()
    private var lostAt = -1L
    private var near = -65
    private var far = -82
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2f)
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = p.accent
    }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1f)
        pathEffect = DashPathEffect(floatArrayOf(ctx.dpf(4f), ctx.dpf(4f)), 0f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ctx.dpf(10.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun setData(t: List<Long>, v: List<Int>, lost: Long, n: Int, f: Int) {
        ts = t; vs = v; lostAt = lost; near = n; far = f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = h * 0.08f
        val bottom = h * 0.92f
        fun yOf(v: Int): Float = top + (bottom - top) * ((-35 - v.coerceIn(-100, -35)) / 65f)
        dash.color = p.ok
        canvas.drawLine(0f, yOf(near), w, yOf(near), dash)
        label.color = p.ok; label.textAlign = Paint.Align.RIGHT
        canvas.drawText("yakın  $near", w, yOf(near) - context.dpf(4f), label)
        dash.color = p.warn
        canvas.drawLine(0f, yOf(far), w, yOf(far), dash)
        label.color = p.warn
        canvas.drawText("uzak  $far", w, yOf(far) - context.dpf(4f), label)
        if (vs.size < 2) {
            label.color = p.muted; label.textAlign = Paint.Align.CENTER
            canvas.drawText("Test başlayınca grafik burada çizilir", w / 2f, h / 2f, label)
            return
        }
        val maxT = maxOf(ts.last(), 10000L).toFloat()
        path.reset()
        vs.forEachIndexed { i, v ->
            val x = (ts[i] / maxT) * (w - context.dpf(6f))
            val y = yOf(v)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, line)
        if (lostAt >= 0) {
            val x = (lostAt / maxT) * (w - context.dpf(6f))
            dash.color = p.accent
            canvas.drawLine(x, top, x, bottom, dash)
            label.color = p.accent; label.textAlign = Paint.Align.RIGHT
            canvas.drawText("koptu", x - context.dpf(4f), top + context.dpf(12f), label)
        }
        dot.color = p.accent
        canvas.drawCircle((ts.last() / maxT) * (w - context.dpf(6f)), yOf(vs.last()), context.dpf(4f), dot)
    }
}
