package id.autopreneur.usagemonitor

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import org.json.JSONObject
import kotlin.math.abs

data class Section(val pct: Double, val resetSec: Long?) {
    /** Share of the window already elapsed, 0..1. */
    fun elapsed(windowSec: Long): Float {
        val reset = resetSec ?: return 0f
        return (1f - (reset - nowSec()).toFloat() / windowSec).coerceIn(0f, 1f)
    }

    companion object {
        fun from(json: JSONObject?): Section? {
            if (json == null) return null
            val reset = json.optJSONObject("resets_at")?.optLong("secs_since_epoch")
            return Section(json.optDouble("percentage", 0.0), reset?.takeIf { it > 0 })
        }
    }
}

const val SESSION_SEC = 5 * 3600L
const val WEEK_SEC = 7 * 86_400L
fun nowSec() = System.currentTimeMillis() / 1000

/** Soft white: time already elapsed in the window, drawn behind the usage fill. */
const val ELAPSED_COLOR = 0x61FFFFFF
const val TRACK_COLOR = 0x38FFFFFF

/**
 * Inner ring = 5-hour window in 5 parts, outer = 7-day window in 7 parts.
 * Colour = share used; soft white behind it = time elapsed. White still
 * showing ahead of the colour means there is headroom; colour covering it
 * means the limit is being spent faster than the window runs.
 * Centre: time until the 5-hour limit resets, and the model.
 */
@SuppressLint("ViewConstructor")
class RingView(ctx: Context, val provider: Provider) : View(ctx) {
    var session: Section? = null
    var weekly: Section? = null
    var stale = false
    var picked = false

    private val d = resources.displayMetrics.density
    private val ring = 64 * d
    private val pad = 4 * d
    private val stroke = 5 * d
    private val oval = RectF()
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x29FFFFFF }
    private val big = text(13 * d)
    private val small = text(8 * d)

    private fun text(px: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = px
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    override fun onMeasure(w: Int, h: Int) {
        val size = (ring + 2 * pad).toInt()
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        alpha = if (stale) 0.45f else 1f
        val c = width / 2f
        if (picked) canvas.drawCircle(c, c, c, halo)
        val outer = ring / 2 - stroke / 2 - d
        draw(canvas, c, outer, 7, weekly, WEEK_SEC)
        draw(canvas, c, outer - stroke - 2 * d, 5, session, SESSION_SEC)
        canvas.drawText(UsageService.shortLeft(session?.resetSec), c, c + 1 * d, big)
        canvas.drawText(provider.short, c, c + 11 * d, small)
    }

    private fun draw(canvas: Canvas, c: Float, r: Float, parts: Int, sec: Section?, windowSec: Long) {
        oval.set(c - r, c - r, c + r, c + r)
        val seg = 360f / parts
        val gap = 7f
        val sweep = seg - gap
        val usedDeg = ((sec?.pct ?: 0.0) / 100.0).coerceIn(0.0, 1.0).toFloat() * 360f
        val nowDeg = (sec?.elapsed(windowSec) ?: 0f) * 360f
        for (i in 0 until parts) {
            val start = -90f + i * seg + gap / 2
            val offset = i * seg + gap / 2
            arc.color = TRACK_COLOR
            canvas.drawArc(oval, start, sweep, false, arc)
            val now = (nowDeg - offset).coerceIn(0f, sweep)
            if (now > 0f) {
                arc.color = ELAPSED_COLOR
                canvas.drawArc(oval, start, now, false, arc)
            }
            val used = (usedDeg - offset).coerceIn(0f, sweep)
            if (used > 0f) {
                arc.color = provider.fill
                canvas.drawArc(oval, start, used, false, arc)
            }
        }
    }
}

/**
 * The hidden state: a thin 7-day usage bar flush with the screen edge.
 * `lift` (0..1) animates it off the edge while it is being moved.
 */
class EdgeBar(ctx: Context) : View(ctx) {
    var color = Color.WHITE
    var used = 0f
    var elapsed = 0f
    var onRight = true
    var lift = 0f
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Keep the system back gesture from stealing swipes that start on the bar.
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, width, height))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = (4 + 2 * lift) * d
        val edgeX = if (onRight) width - w else 0f
        val liftX = width / 2f - w / 2
        val x = edgeX + (liftX - edgeX) * lift
        val h = height.toFloat()
        val radius = (2 + 2 * lift) * d
        fun bar(top: Float, c: Int) {
            paint.color = c
            rect.set(x, top, x + w, h)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
        bar(0f, 0x73282A30)
        if (elapsed > 0f) bar(h * (1 - elapsed), ELAPSED_COLOR)
        if (used > 0f) bar(h * (1 - used), color)
        if (lift > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = Color.argb((90 * lift).toInt(), 255, 255, 255)
            rect.set(x, 0f, x + w, h)
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
    }
}

/**
 * All rings in one floating glass container. Tap outside hides it into the
 * edge bar; drag the bar inward to bring it back at the bar's height; hold
 * the bar to lift it off the edge and move it, it snaps to the nearer side.
 */
@SuppressLint("ClickableViewAccessibility")
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = ctx.getSharedPreferences(UsageService.PREFS, Context.MODE_PRIVATE)
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val rings = linkedMapOf<String, RingView>()
    private var right = prefs.getString("side", "right") == "right"
    private var started = false
    private var panelShown = false

    private val panel = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(14), dp(10), dp(14))
        // ponytail: no public API blurs behind an overlay window, so the glass is a tinted, slightly darker pane.
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xD03C3F48.toInt(), 0xC822242A.toInt()),
        ).apply {
            cornerRadius = 40 * d
            setStroke(dp(1), 0x47FFFFFF)
        }
        setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) hidePanel()
            false
        }
    }
    private val bar = EdgeBar(ctx).apply { onRight = this@Overlay.right }

    private val panelLp = params(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
    )
    private val barLp = params(dp(44), dp(180), 0).apply {
        y = prefs.getInt("bar_y", dp(240))
    }

    private fun params(w: Int, h: Int, extra: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or extra,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private val screenW get() = ctx.resources.displayMetrics.widthPixels
    private val screenH get() = ctx.resources.displayMetrics.heightPixels

    init {
        bar.setOnTouchListener(BarTouch())
    }

    fun show(json: JSONObject?) {
        if (!Settings.canDrawOverlays(ctx)) return
        if (json == null) {
            rings.values.forEach { it.stale = true; it.invalidate() }
            refreshBar()
            return
        }
        val pcStale = nowSec() - json.optLong("updated_unix") > UsageService.STALE_SEC
        val data = json.optJSONObject("data")
        val seen = mutableSetOf<String>()
        PROVIDERS.forEach { p ->
            val usage = data?.optJSONObject(p.key) ?: return@forEach
            val s = Section.from(usage.optJSONObject("session"))
            val w = Section.from(usage.optJSONObject("weekly"))
            // ponytail: credit-only providers (OpenRouter, Zen) have no 5h/7d window to draw.
            if (s?.resetSec == null && w?.resetSec == null) return@forEach
            seen += p.key
            rings.getOrPut(p.key) { addRing(p) }.apply {
                session = s
                weekly = w
                stale = pcStale || usage.optBoolean("stale")
                invalidate()
            }
        }
        (rings.keys - seen).forEach { panel.removeView(rings.remove(it)) }
        refreshBar()
        if (!started) {
            started = true
            barLp.x = edgeX()
            wm.addView(bar, barLp)
        }
    }

    fun clear() {
        if (panelShown) wm.removeView(panel)
        if (started) wm.removeView(bar)
        panelShown = false
        started = false
    }

    private fun addRing(p: Provider): RingView {
        val view = RingView(ctx, p)
        view.contentDescription = p.label
        view.setOnClickListener {
            prefs.edit().putString("sel", p.key).apply()
            refreshBar()
        }
        panel.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { if (panel.childCount > 0) topMargin = dp(8) })
        return view
    }

    private fun refreshBar() {
        val key = prefs.getString("sel", null)?.takeIf { it in rings } ?: rings.keys.firstOrNull()
        rings.forEach { (k, v) -> v.picked = k == key; v.invalidate() }
        val ring = rings[key] ?: return
        bar.color = ring.provider.fill
        bar.used = ((ring.weekly?.pct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
        bar.elapsed = ring.weekly?.elapsed(WEEK_SEC) ?: 0f
        bar.alpha = if (ring.stale) 0.45f else 1f
        bar.invalidate()
    }

    private fun edgeX() = if (right) screenW - barLp.width else 0

    private fun showPanel() {
        if (panelShown || rings.isEmpty()) return
        panelShown = true
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = panel.measuredWidth
        val h = panel.measuredHeight
        panelLp.y = (barLp.y + barLp.height / 2 - h / 2).coerceIn(dp(20), maxOf(dp(20), screenH - h - dp(20)))
        val from = if (right) screenW else -w
        val to = if (right) screenW - w - dp(10) else dp(10)
        panelLp.x = from
        panel.alpha = 0f
        wm.addView(panel, panelLp)
        bar.visibility = View.INVISIBLE
        slide(from, to, 1f) {}
    }

    private fun hidePanel() {
        if (!panelShown) return
        panelShown = false
        val to = if (right) screenW else -panel.width
        slide(panelLp.x, to, 0f) {
            wm.removeView(panel)
            bar.visibility = View.VISIBLE
        }
    }

    private fun slide(from: Int, to: Int, alphaTo: Float, end: () -> Unit) {
        val alphaFrom = panel.alpha
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                val t = it.animatedValue as Float
                panelLp.x = (from + (to - from) * t).toInt()
                panel.alpha = alphaFrom + (alphaTo - alphaFrom) * t
                if (panel.isAttachedToWindow) wm.updateViewLayout(panel, panelLp)
            }
            doOnEnd(end)
            start()
        }
    }

    private fun ValueAnimator.doOnEnd(end: () -> Unit) = addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) = end()
    })

    private inner class BarTouch : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var lifted = false
        private var cancelled = false
        private val liftNow = Runnable {
            lifted = true
            bar.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220
                interpolator = OvershootInterpolator(2f)
                addUpdateListener { bar.lift = it.animatedValue as Float }
                start()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = barLp.x; startY = barLp.y
                    lifted = false; cancelled = false
                    v.postDelayed(liftNow, 450)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (lifted) {
                        barLp.x = (startX + dx.toInt()).coerceIn(0, screenW - barLp.width)
                        barLp.y = (startY + dy.toInt()).coerceIn(0, screenH - barLp.height)
                        wm.updateViewLayout(bar, barLp)
                        return true
                    }
                    if (cancelled) return true
                    val inward = if (right) -dx else dx
                    if (abs(dy) > dp(8) || inward > dp(8)) v.removeCallbacks(liftNow)
                    if (inward > dp(24)) {
                        cancelled = true
                        showPanel()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(liftNow)
                    if (lifted) snap()
                }
            }
            return true
        }

        private fun snap() {
            right = barLp.x + barLp.width / 2 > screenW / 2
            bar.onRight = right
            prefs.edit().putString("side", if (right) "right" else "left").putInt("bar_y", barLp.y).apply()
            val from = barLp.x
            val to = edgeX()
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260
                interpolator = DecelerateInterpolator(2f)
                addUpdateListener {
                    val t = it.animatedValue as Float
                    barLp.x = (from + (to - from) * t).toInt()
                    bar.lift = 1f - t
                    wm.updateViewLayout(bar, barLp)
                }
                start()
            }
        }
    }
}
