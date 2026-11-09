package id.autopreneur.usagemonitor

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** One field: the PC relay URL. Saving (re)starts the notification service. */
class MainActivity : Activity() {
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
        val save = Button(this).apply {
            text = "Simpan & jalankan"
            setOnClickListener {
                prefs.edit().putString(UsageService.KEY_URL, url.text.toString().trim()).apply()
                UsageService.start(this@MainActivity)
                finish()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@MainActivity).apply {
                text = "Alamat monitor PC (IP Tailscale PC, port 8765):"
            })
            addView(url)
            addView(save)
        })
    }
}
