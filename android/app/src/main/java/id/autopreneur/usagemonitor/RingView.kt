package id.autopreneur.usagemonitor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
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

// Rings and bar are solid; only the container is see-through.
val TRACK_COLOR = Color.rgb(74, 77, 85)
/** Soft white: time already elapsed in the window, drawn behind the usage fill. */
val ELAPSED_COLOR = Color.rgb(178, 181, 189)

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
    /** The PC could not refresh this provider; figures are from an earlier poll. */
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
        val c = width / 2f
        if (picked) canvas.drawCircle(c, c, c, halo)
        val outer = ring / 2 - stroke / 2 - d
        draw(canvas, c, outer, 7, weekly, WEEK_SEC)
        draw(canvas, c, outer - stroke - 2 * d, 5, session, SESSION_SEC)
        canvas.drawText(UsageService.shortLeft(session?.resetSec), c, c + 1 * d, big)
        // Stale (PC could not refresh this provider): the model name goes grey, figures stay.
        small.color = if (stale) Color.rgb(150, 153, 160) else Color.WHITE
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
 * `lift` (0..1) animates it off the edge while it is being moved. With
 * `broken` it shows only an empty track, so no figures are implied.
 */
class EdgeBar(ctx: Context) : View(ctx) {
    var color = Color.WHITE
    var used = 0f
    var elapsed = 0f
    var broken = false
    var onRight = true
    var lift = 0f
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Keep the system back gesture from stealing swipes that start on the bar.
        if (Build.VERSION.SDK_INT >= 29) {
            systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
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
        bar(0f, Color.rgb(58, 60, 67))
        if (!broken) {
            if (elapsed > 0f) bar(h * (1 - elapsed), ELAPSED_COLOR)
            if (used > 0f) bar(h * (1 - used), color)
        }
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

/** Connection state shown by the overlay and the notifications. */
data class Link(val ok: Boolean, val title: String = "", val hint: String = "")

/**
 * All rings in one floating glass container. Tap outside hides it into the
 * edge bar; drag the bar inward to bring it back at the bar's height; hold
 * the bar to lift it off the edge and move it, it snaps to the nearer side.
 * While the PC cannot be reached the rings are replaced by the reason.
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
    private var link = Link(ok = false, title = "Menghubungkan ke PC…")

    private val ringBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val errorBox = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        maxWidth = dp(170)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }
    private val content = BackdropBox(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(14), dp(10), dp(14))
        addView(ringBox)
        addView(errorBox)
    }

    /**
     * A Dialog rather than a bare view: only a Window can blur what is behind
     * it (Android 12+, when the device allows cross-window blur).
     */
    private val panel = object : Dialog(ctx) {
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_OUTSIDE) hidePanel()
            return false
        }
    }.apply {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        setContentView(content)
        window!!.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.TOP or Gravity.START)
            setWindowAnimations(0)
        }
    }

    private val bar = EdgeBar(ctx).apply { onRight = this@Overlay.right }
    private val barLp = WindowManager.LayoutParams(
        dp(44), dp(180),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        y = prefs.getInt("bar_y", dp(240))
    }

    private val screenW get() = ctx.resources.displayMetrics.widthPixels
    private val screenH get() = ctx.resources.displayMetrics.heightPixels

    init {
        bar.setOnTouchListener(BarTouch())
        applyGlass()
    }

    /** The earlier dark glass, with the system blur behind it where the device allows. */
    private fun applyGlass() {
        val blur = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        val glass = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xD03C3F48.toInt(), 0xC822242A.toInt()),
        ).apply {
            cornerRadius = 40 * d
            setStroke(dp(1), 0x47FFFFFF)
        }
        panel.window!!.setBackgroundDrawable(glass)
        if (blur) panel.window!!.setBackgroundBlurRadius(dp(80))
    }

    fun show(json: JSONObject?, link: Link) {
        if (!Settings.canDrawOverlays(ctx)) return
        this.link = link
        if (json != null) updateRings(json)
        ringBox.visibility = if (link.ok) View.VISIBLE else View.GONE
        errorBox.visibility = if (link.ok) View.GONE else View.VISIBLE
        errorBox.text = "${link.title}\n${link.hint}".trim()
        refreshBar()
        if (!started) {
            started = true
            barLp.x = edgeX()
            wm.addView(bar, barLp)
        }
        if (panelShown) placePanel(animate = false)
    }

    private fun updateRings(json: JSONObject) {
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
                stale = usage.optBoolean("stale")
                invalidate()
            }
        }
        (rings.keys - seen).forEach { ringBox.removeView(rings.remove(it)) }
    }

    fun clear() {
        if (panelShown) panel.dismiss()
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
        ringBox.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { if (ringBox.childCount > 0) topMargin = dp(8) })
        return view
    }

    private fun refreshBar() {
        val key = prefs.getString("sel", null)?.takeIf { it in rings } ?: rings.keys.firstOrNull()
        rings.forEach { (k, v) -> v.picked = k == key; v.invalidate() }
        val ring = rings[key]
        bar.broken = !link.ok || ring == null
        if (ring != null) {
            bar.color = ring.provider.fill
            bar.used = ((ring.weekly?.pct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
            bar.elapsed = ring.weekly?.elapsed(WEEK_SEC) ?: 0f
        }
        bar.invalidate()
    }

    private fun edgeX() = if (right) screenW - barLp.width else 0

    private fun panelSize(): Pair<Int, Int> {
        content.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        return content.measuredWidth to content.measuredHeight
    }

    private fun placePanel(animate: Boolean) {
        val (w, h) = panelSize()
        val lp = panel.window!!.attributes
        // Exact size: WRAP_CONTENT lets the dialog theme's minimum width stretch the glass.
        lp.width = w
        lp.height = h
        lp.y = (barLp.y + barLp.height / 2 - h / 2).coerceIn(dp(20), maxOf(dp(20), screenH - h - dp(20)))
        val to = if (right) screenW - w - dp(10) else dp(10)
        if (!animate) {
            lp.x = to
            panel.window!!.attributes = lp
            return
        }
        val from = if (right) screenW else -w
        lp.x = from
        panel.window!!.attributes = lp
        content.alpha = 0f
        slide(from, to, 1f) {}
    }

    private fun showPanel() {
        if (panelShown) return
        panelShown = true
        panel.show()
        placePanel(animate = true)
        bar.visibility = View.INVISIBLE
    }

    private fun hidePanel() {
        if (!panelShown) return
        panelShown = false
        val (w, _) = panelSize()
        val to = if (right) screenW else -w
        slide(panel.window!!.attributes.x, to, 0f) {
            panel.dismiss()
            bar.visibility = View.VISIBLE
        }
    }

    private fun slide(from: Int, to: Int, alphaTo: Float, end: () -> Unit) {
        val alphaFrom = content.alpha
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                val t = it.animatedValue as Float
                val lp = panel.window!!.attributes
                lp.x = (from + (to - from) * t).toInt()
                content.alpha = alphaFrom + (alphaTo - alphaFrom) * t
                if (panel.isShowing) panel.window!!.attributes = lp
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = end()
            })
            start()
        }
    }

    private inner class BarTouch : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var lifted = false
        private var cancelled = false
        private val liftNow = Runnable {
            lifted = true
            bar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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

/**
 * Test of Android 17 QPR2's RenderNode.setBackdropRenderEffect (API 37.2):
 * blurs whatever is drawn behind the panel, if the platform hands it other
 * apps' pixels. Called by reflection so the app still builds against SDK 34.
 */
class BackdropBox(ctx: Context) : LinearLayout(ctx) {
    private val node = if (Build.VERSION.SDK_INT >= 31) RenderNode("backdrop") else null

    init { setWillNotDraw(false) }

    override fun draw(canvas: Canvas) {
        val set = SET_BACKDROP
        if (node != null && set != null && canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 31) {
            val r = 30 * resources.displayMetrics.density
            node.setPosition(0, 0, width, height)
            set.invoke(node, RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            node.beginRecording().drawColor(0x14FFFFFF)
            node.endRecording()
            canvas.drawRenderNode(node)
        }
        super.draw(canvas)
    }

    companion object {
        val SET_BACKDROP = if (Build.VERSION.SDK_INT >= 31) runCatching {
            RenderNode::class.java.getMethod("setBackdropRenderEffect", RenderEffect::class.java)
        }.getOrNull() else null
    }
}
