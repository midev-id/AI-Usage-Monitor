package id.autopreneur.usagemonitor

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Relay URL, overlay permission, start/stop. */
class MainActivity : Activity() {
    private lateinit var grant: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val prefs = getSharedPreferences(UsageService.PREFS, MODE_PRIVATE)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val url = EditText(this).apply {
            setText(UsageService.relayUrl(this@MainActivity))
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        grant = Button(this).apply {
            text = "Izinkan tampil di atas aplikasi lain"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
        val save = Button(this).apply {
            text = "Simpan & tampilkan cincin"
            setOnClickListener {
                prefs.edit().putString(UsageService.KEY_URL, url.text.toString().trim()).apply()
                UsageService.start(this@MainActivity)
                finish()
            }
        }
        val boot = CheckBox(this).apply {
            text = "Jalan otomatis saat HP menyala"
            isChecked = prefs.getBoolean(UsageService.KEY_BOOT, true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(UsageService.KEY_BOOT, on).apply() }
        }
        val stop = Button(this).apply {
            text = "Sembunyikan cincin"
            setOnClickListener { UsageService.stop(this@MainActivity) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@MainActivity).apply {
                text = "Alamat PC di Tailscale (nama PC atau IP, port 8765):"
            })
            addView(url)
            addView(grant)
            addView(save)
            addView(stop)
            addView(boot)
            addView(TextView(this@MainActivity).apply {
                setPadding(0, pad, 0, 0)
                val full = runCatching { Build.VERSION::class.java.getField("SDK_INT_FULL").getInt(null) }.getOrNull()
                text = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}${full?.let { ", full $it" } ?: ""}). " +
                    "API kaca backdrop: " + if (BackdropBox.SET_BACKDROP != null) "ADA, sedang dicoba di kontainer" else "tidak ada" +
                    ". Blur jendela: " + if (Build.VERSION.SDK_INT >= 31 &&
                        getSystemService(android.view.WindowManager::class.java).isCrossWindowBlurEnabled) "aktif" else "dimatikan sistem"
            })
            addView(TextView(this@MainActivity).apply {
                setPadding(0, pad, 0, 0)
                text = "Cincin dalam: limit 5 jam. Cincin luar: limit 7 hari. Tengah: sisa waktu reset 5 jam.\n" +
                    "Warna = terpakai. Putih lembut = waktu berjalan; masih kelihatan berarti ada sisa, tertutup berarti boros.\n" +
                    "Ketuk cincin untuk memilih model di garis samping. Ketuk luar kontainer untuk menyembunyikan.\n" +
                    "Tarik garis ke dalam untuk membuka. Tahan lama garis untuk memindah."
            })
        })
    }

    override fun onResume() {
        super.onResume()
        grant.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }
}
