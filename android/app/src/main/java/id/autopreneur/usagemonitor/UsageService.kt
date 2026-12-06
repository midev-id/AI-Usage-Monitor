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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Polls the PC monitor over the tailnet and keeps the floating rings current. */
class UsageService : Service() {
    private val thread = HandlerThread("usage-poll").apply { start() }
    private val poll = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: Overlay
    private var lastOk = 0L
    private var alerted: String? = null

    private val tick = object : Runnable {
        override fun run() {
            val (json, link) = check()
            main.post { overlay.show(json, link) }
            notifyStatus(link)
            poll.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlay = Overlay(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Status", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(ALERT, "Putus dari PC", NotificationManager.IMPORTANCE_DEFAULT))
        val first = ongoing("Menghubungkan ke PC…")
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

    /** Fetch, and when it fails say why in words a person can act on. */
    private fun check(): Pair<JSONObject?, Link> {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return null to Link(false, "HP tidak ada internet", "Nyalakan data/Wi-Fi.")
        }
        // ponytail: Tailscale is the only VPN expected here; another VPN hides a stopped Tailscale.
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            return null to Link(false, "Tailscale di HP mati", "Buka Tailscale dan sambungkan.")
        }
        val json = try {
            val conn = URL(relayUrl(this)).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } catch (e: ConnectException) {
            return null to Link(false, "Aplikasi monitor di PC tidak jalan", "PC menyala tapi AI Usage Monitor tertutup." + since())
        } catch (e: UnknownHostException) {
            return null to Link(false, "Nama PC tidak ditemukan", "Cek alamat di aplikasi, atau MagicDNS Tailscale." + since())
        } catch (e: SocketTimeoutException) {
            return null to Link(false, "PC mati atau Tailscale PC mati", "PC tidak menjawab lewat Tailscale." + since())
        } catch (e: NoRouteToHostException) {
            return null to Link(false, "PC mati atau Tailscale PC mati", "PC tidak menjawab lewat Tailscale." + since())
        } catch (e: Exception) {
            return null to Link(false, "Gagal membaca data PC", (e.message ?: e.javaClass.simpleName) + since())
        }
        lastOk = nowSec()
        if (nowSec() - json.optLong("updated_unix") > STALE_SEC) {
            return json to Link(false, "Monitor PC gagal memperbarui data", "Data terakhir dari ${clock(json.optLong("updated_unix"))}.")
        }
        return json to Link(true)
    }

    private fun since() = if (lastOk > 0) "\nTerakhir tersambung ${clock(lastOk)}." else ""
    private fun clock(sec: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(sec * 1000))

    private fun notifyStatus(link: Link) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, ongoing(if (link.ok) "Terhubung ke PC" else link.title))
        if (link.ok) {
            alerted = null
            nm.cancel(ALERT_ID)
        } else if (alerted != link.title) {
            alerted = link.title
            nm.notify(ALERT_ID, Notification.Builder(this, ALERT)
                .setSmallIcon(R.drawable.ic_gauge)
                .setContentTitle(link.title)
                .setStyle(Notification.BigTextStyle().bigText(link.hint))
                .setContentText(link.hint)
                .setContentIntent(openApp())
                .build())
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun ongoing(status: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_gauge)
            .setContentTitle("AI Usage")
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()

    companion object {
        const val CHANNEL = "usage"
        const val ALERT = "link"
        const val NOTIF_ID = 1
        const val ALERT_ID = 2
        const val POLL_MS = 60_000L
        const val STALE_SEC = 15 * 60
        const val PREFS = "settings"
        const val KEY_URL = "relay_url"
        const val KEY_BOOT = "start_on_boot"
        const val DEFAULT_URL = "http://hermes:8765/"

        fun relayUrl(ctx: Context): String =
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL)!!

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, UsageService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, UsageService::class.java))
        }

        /** Time until reset, rounded down: "4h" from one hour up, else "30m". */
        fun shortLeft(resetSec: Long?): String {
            if (resetSec == null) return "–"
            val left = (resetSec - nowSec()).coerceAtLeast(0)
            return if (left >= 3600) "${left / 3600}h" else "${maxOf(1, left / 60)}m"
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
