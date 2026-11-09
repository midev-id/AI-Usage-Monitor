package id.autopreneur.usagemonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Polls the PC monitor's relay and keeps the usage bars pinned in the shade. */
class UsageService : Service() {
    private val thread = HandlerThread("usage-poll").apply { start() }
    private val handler = Handler(thread.looper)

    private val tick = object : Runnable {
        override fun run() {
            notifyUsage(fetch())
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI usage", NotificationManager.IMPORTANCE_LOW)
        )
        val first = build(null, "Menghubungkan ke PC…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, first)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun fetch(): JSONObject? = try {
        val conn = URL(relayUrl(this)).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } catch (e: Exception) {
        null
    }

    private fun notifyUsage(json: JSONObject?) {
        val status = when {
            json == null -> "PC tidak terjangkau"
            nowSec() - json.optLong("updated_unix") > STALE_SEC -> "Data lama, monitor PC berhenti?"
            else -> null
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(json, status))
    }

    private fun build(json: JSONObject?, status: String?): Notification {
        val big = RemoteViews(packageName, R.layout.notif_root)
        val small = RemoteViews(packageName, R.layout.notif_root)
        val data = json?.optJSONObject("data")
        var rows = 0
        PROVIDERS.forEach { p ->
            val usage = data?.optJSONObject(p.key) ?: return@forEach
            big.addView(R.id.rows, row(p, usage))
            if (rows == 0) small.addView(R.id.rows, row(p, usage))
            rows++
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_gauge)
            .setContentTitle("AI Usage")
            .setContentText(status ?: "$rows akun")
            .setSubText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .apply {
                if (rows > 0) {
                    setStyle(Notification.DecoratedCustomViewStyle())
                    setCustomContentView(small)
                    setCustomBigContentView(big)
                }
            }
            .build()
    }

    private fun row(p: Provider, usage: JSONObject): RemoteViews {
        val v = RemoteViews(packageName, R.layout.notif_row)
        v.setTextViewText(R.id.name, p.label)
        bind(v, R.id.bar5h, R.id.text5h, usage.optJSONObject("session"), p)
        bind(v, R.id.bar7d, R.id.text7d, usage.optJSONObject("weekly"), p)
        return v
    }

    private fun bind(v: RemoteViews, bar: Int, text: Int, section: JSONObject?, p: Provider) {
        val pct = section?.takeUnless { it.isNull("percentage") }?.optDouble("percentage")
        val reset = section?.optJSONObject("resets_at")?.optLong("secs_since_epoch")
        v.setProgressBar(bar, 100, (pct ?: 0.0).toInt().coerceIn(0, 100), false)
        if (Build.VERSION.SDK_INT >= 31) {
            v.setColorStateList(bar, "setProgressTintList", ColorStateList.valueOf(p.fill))
        }
        v.setTextColor(text, p.text)
        v.setTextViewText(
            text,
            if (pct == null) "–" else "${pct.toInt()}% " + countdown(reset)
        )
    }

    companion object {
        const val CHANNEL = "usage"
        const val NOTIF_ID = 1
        const val POLL_MS = 60_000L
        const val STALE_SEC = 15 * 60
        const val PREFS = "settings"
        const val KEY_URL = "relay_url"
        const val DEFAULT_URL = "http://100.x.x.x:8765/"

        fun relayUrl(ctx: Context): String =
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL)!!

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, UsageService::class.java))
        }

        fun nowSec() = System.currentTimeMillis() / 1000

        fun countdown(resetSec: Long?): String {
            if (resetSec == null || resetSec == 0L) return ""
            val left = (resetSec - nowSec()).coerceAtLeast(0)
            val d = left / 86_400
            val h = left % 86_400 / 3600
            val m = left % 3600 / 60
            return when {
                d > 0 -> "${d}h${h}j"
                h > 0 -> "${h}j${m}m"
                else -> "${m}m"
            }
        }
    }
}

/** Colours mirror the desktop classic widget's dark palette. */
data class Provider(val key: String, val label: String, val fill: Int, val text: Int)

val PROVIDERS = listOf(
    Provider("claude_code", "Claude", Color.parseColor("#D97757"), Color.parseColor("#F09A7A")),
    Provider("claude_fin", "Claude Fin", Color.parseColor("#D97757"), Color.parseColor("#F09A7A")),
    Provider("codex", "Codex", Color.parseColor("#F5F5F5"), Color.parseColor("#F5F5F5")),
    Provider("antigravity", "Antigravity", Color.parseColor("#4285F4"), Color.parseColor("#8AB4F8")),
    Provider("cursor", "Cursor", Color.parseColor("#4CAF50"), Color.parseColor("#81C784")),
)
