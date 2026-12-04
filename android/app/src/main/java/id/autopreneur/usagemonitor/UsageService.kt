package id.autopreneur.usagemonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Polls the PC monitor's tailnet relay and keeps the floating rings current. */
class UsageService : Service() {
    private val thread = HandlerThread("usage-poll").apply { start() }
    private val poll = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: Overlay

    private val tick = object : Runnable {
        override fun run() {
            val json = fetch()
            main.post { overlay.show(json) }
            notifyStatus(json)
            poll.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlay = Overlay(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI usage", NotificationManager.IMPORTANCE_MIN)
        )
        val first = build("Menghubungkan ke PC…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, first)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        poll.removeCallbacks(tick)
        poll.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        poll.removeCallbacks(tick)
        thread.quitSafely()
        overlay.clear()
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

    private fun notifyStatus(json: JSONObject?) {
        val status = when {
            json == null -> "PC tidak terjangkau, cincin diredupkan"
            RingView.nowSec() - json.optLong("updated_unix") > STALE_SEC -> "Data lama, monitor PC berhenti?"
            else -> "Terhubung ke PC"
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(status))
    }

    private fun build(status: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_gauge)
            .setContentTitle("AI Usage")
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val CHANNEL = "usage"
        const val NOTIF_ID = 1
        const val POLL_MS = 60_000L
        const val STALE_SEC = 15 * 60
        const val PREFS = "settings"
        const val KEY_URL = "relay_url"
        const val DEFAULT_URL = "http://100.67.73.15:8765/"

        fun relayUrl(ctx: Context): String =
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL)!!

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, UsageService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, UsageService::class.java))
        }

        fun countdown(resetSec: Long?): String {
            if (resetSec == null || resetSec == 0L) return "–"
            val left = (resetSec - RingView.nowSec()).coerceAtLeast(0)
            val d = left / 86_400
            val h = left % 86_400 / 3600
            val m = left % 3600 / 60
            return when {
                d > 0 -> "${d}h ${h}j"
                h > 0 -> "${h}j ${m}m"
                else -> "${m}m"
            }
        }
    }
}

/** Colours mirror the desktop classic widget; `short` tells same-colour rings apart. */
data class Provider(val key: String, val label: String, val short: String, val fill: Int)

val PROVIDERS = listOf(
    Provider("claude_code", "Claude", "CLAUDE", Color.parseColor("#D97757")),
    Provider("claude_fin", "Claude Fin", "FIN", Color.parseColor("#D97757")),
    Provider("codex", "Codex", "CODEX", Color.parseColor("#F5F5F5")),
    Provider("antigravity", "Antigravity", "AG", Color.parseColor("#4285F4")),
    Provider("opencode", "OpenCode", "OC", Color.parseColor("#1FA97A")),
    Provider("cursor", "Cursor", "CURSOR", Color.parseColor("#4CAF50")),
)
