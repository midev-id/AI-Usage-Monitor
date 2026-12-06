package id.autopreneur.usagemonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the rings after a reboot or an app update, unless turned off in the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val on = ctx.getSharedPreferences(UsageService.PREFS, Context.MODE_PRIVATE)
            .getBoolean(UsageService.KEY_BOOT, true)
        if (on) UsageService.start(ctx)
    }
}
