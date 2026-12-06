package uk.garbledmess.subtitleoverlay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings as AndroidSettings

/**
 * Permission checks and the one-line adb command that grants both permissions.
 *
 * Fire OS has no settings screen for either permission, and since Fire OS 8.1.0.3 / 7.6.6.9
 * Amazon blocks apps from opening ADB connections to their own device, so the app can't
 * grant them itself. They have to come from outside, over ADB from another device (a computer,
 * a phone ADB app, or Home Assistant). They survive app updates; only an uninstall clears them.
 */
object SelfGrant {
    fun overlayGranted(context: Context) = AndroidSettings.canDrawOverlays(context)

    fun listenerGranted(context: Context): Boolean {
        val listener = ComponentName(context, MediaListenerService::class.java)
        val enabled = AndroidSettings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.split(":").any { ComponentName.unflattenFromString(it) == listener }
    }

    fun allGranted(context: Context) = overlayGranted(context) && listenerGranted(context)

    /** Both grants plus starting the app, as one shell line to paste into adb. */
    fun oneLineCommand(context: Context): String {
        val pkg = context.packageName
        val component = ComponentName(context, MediaListenerService::class.java).flattenToString()
        return "appops set $pkg SYSTEM_ALERT_WINDOW allow; " +
            "appops set $pkg REQUEST_INSTALL_PACKAGES allow; " +
            "cmd notification allow_listener $component; " +
            "am start -n $pkg/.MainActivity"
    }

    /** The same grant, as commands for a computer with Android platform-tools installed. */
    fun computerCommand(context: Context): String {
        val ip = NetUtils.lanAddress() ?: "<stick-ip>"
        return "adb connect $ip:5555 && adb shell \"${oneLineCommand(context)}\""
    }
}
