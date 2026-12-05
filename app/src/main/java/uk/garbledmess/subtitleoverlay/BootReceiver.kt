package uk.garbledmess.subtitleoverlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the overlay service after boot, and again after the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                OverlayService.start(context)
        }
    }
}
