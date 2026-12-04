package id.autopreneur.usagemonitor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

data class Section(val pct: Double, val resetSec: Long?) {
    companion object {
        fun from(json: JSONObject?): Section? {
            if (json == null) return null
            val reset = json.optJSONObject("resets_at")?.optLong("secs_since_epoch")
            return Section(json.optDouble("percentage", 0.0), reset?.takeIf { it > 0 })
        }
    }
}

/**
 * Two segmented rings: inner = 5-hour window in 5 parts, outer = 7-day window
 * in 7 parts. Arc fill is the share of the limit used; the white dot is where
 * "now" sits inside that window, so a fill running ahead of its dot means the
 * limit will run out before it resets.
 */
@SuppressLint("ViewConstructor")
class RingView(ctx: Context, val provider: Provider) : View(ctx) {
    var session: Section? = null
    var weekly: Section? = null
    var stale = false

    private val d = resources.displayMetrics.density
    private val size = (64 * d).toInt()
    private val stroke = 5 * d
    private val oval = RectF()
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    // Shadow keeps the white figures legible over light wallpapers.
    private val big = text(13 * d, true)
    private val small = text(8 * d, false)

    private fun text(px: Float, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = px
        textAlign = Paint.Align.CENTER
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setShadowLayer(2.5f * d, 0f, 0f, Color.BLACK)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)

    override fun onDraw(canvas: Canvas) {
        alpha = if (stale) 0.45f else 1f
        val c = size / 2f
        val outer = c - stroke / 2 - d
        ring(canvas, c, outer, 7, weekly, WEEK_SEC)
        ring(canvas, c, outer - stroke - 2 * d, 5, session, SESSION_SEC)

        val main = session ?: weekly
        canvas.drawText(main?.let { "${it.pct.toInt()}%" } ?: "–", c, c + 3 * d, big)
        canvas.drawText(provider.short, c, c + 12 * d, small)
    }

    private fun ring(canvas: Canvas, c: Float, r: Float, parts: Int, sec: Section?, windowSec: Long) {
        oval.set(c - r, c - r, c + r, c + r)
        val seg = 360f / parts
        val gap = 7f
        val sweep = seg - gap
        val filledDeg = ((sec?.pct ?: 0.0) / 100.0).coerceIn(0.0, 1.0).toFloat() * 360f
        for (i in 0 until parts) {
            val start = -90f + i * seg + gap / 2
            // Track: dark base so the ring reads on light wallpapers, tinted on top.
            arc.color = 0x66000000
            canvas.drawArc(oval, start, sweep, false, arc)
            arc.color = withAlpha(provider.fill, 0x55)
            canvas.drawArc(oval, start, sweep, false, arc)
            val filled = (filledDeg - i * seg - gap / 2).coerceIn(0f, sweep)
            if (filled > 0f) {
                arc.color = provider.fill
                canvas.drawArc(oval, start, filled, false, arc)
            }
        }
        val reset = sec?.resetSec ?: return
        val elapsed = (1f - (reset - nowSec()).toFloat() / windowSec).coerceIn(0f, 1f)
        val a = Math.toRadians((-90f + elapsed * 360f).toDouble())
        val x = c + r * cos(a).toFloat()
        val y = c + r * sin(a).toFloat()
        dot.color = Color.BLACK
        canvas.drawCircle(x, y, stroke * 0.55f + d, dot)
        dot.color = Color.WHITE
        canvas.drawCircle(x, y, stroke * 0.55f, dot)
    }

    fun summary(): String {
        fun line(name: String, s: Section?) =
            if (s == null) "$name: –" else "$name: ${s.pct.toInt()}% · reset ${UsageService.countdown(s.resetSec)}"
        val tail = if (stale) "\n(data lama)" else ""
        return "${provider.label}\n${line("5 jam", session)}\n${line("7 hari", weekly)}$tail"
    }

    companion object {
        const val SESSION_SEC = 5 * 3600L
        const val WEEK_SEC = 7 * 86_400L
        fun nowSec() = System.currentTimeMillis() / 1000
        fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)
    }
}

/** One draggable floating ring per provider, positions remembered per provider. */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = ctx.getSharedPreferences(UsageService.PREFS, Context.MODE_PRIVATE)
    private val rings = linkedMapOf<String, RingView>()

    fun show(json: JSONObject?) {
        if (!Settings.canDrawOverlays(ctx)) return
        if (json == null) {
            rings.values.forEach { it.stale = true; it.invalidate() }
            return
        }
        val pcStale = RingView.nowSec() - json.optLong("updated_unix") > UsageService.STALE_SEC
        val data = json.optJSONObject("data")
        val seen = mutableSetOf<String>()
        PROVIDERS.forEachIndexed { i, p ->
            val usage = data?.optJSONObject(p.key) ?: return@forEachIndexed
            val s = Section.from(usage.optJSONObject("session"))
            val w = Section.from(usage.optJSONObject("weekly"))
            // ponytail: credit-only providers (OpenRouter, Zen) have no 5h/7d window to draw.
            if (s?.resetSec == null && w?.resetSec == null) return@forEachIndexed
            seen += p.key
            rings.getOrPut(p.key) { add(p, i) }.apply {
                session = s
                weekly = w
                stale = pcStale || usage.optBoolean("stale")
                invalidate()
            }
        }
        (rings.keys - seen).forEach { wm.removeView(rings.remove(it)) }
    }

    fun clear() {
        rings.values.forEach { wm.removeView(it) }
        rings.clear()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun add(p: Provider, index: Int): RingView {
        val d = ctx.resources.displayMetrics.density
        val view = RingView(ctx, p)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x_${p.key}", (8 * d).toInt())
            y = prefs.getInt("y_${p.key}", ((160 + index * 72) * d).toInt())
        }
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        view.contentDescription = p.label
        view.setOnClickListener { Toast.makeText(ctx, view.summary(), Toast.LENGTH_LONG).show() }
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        prefs.edit().putInt("x_${p.key}", lp.x).putInt("y_${p.key}", lp.y).apply()
                    } else {
                        v.performClick()
                    }
                }
            }
            true
        }
        wm.addView(view, lp)
        return view
    }
}
