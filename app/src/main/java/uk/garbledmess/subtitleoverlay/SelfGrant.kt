package uk.garbledmess.subtitleoverlay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings as AndroidSettings
import android.util.Log
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File

/**
 * Grants the app's two special permissions by talking to the Fire TV's own ADB daemon over
 * the network (the same "ADB debugging" Home Assistant uses), so no commands need typing.
 *
 * The first time, Fire OS shows "Allow USB debugging?" on the TV for this app's key. Tick
 * "Always allow from this computer" and press OK with the remote. After that it's silent.
 *
 * Blocking: call from a background thread.
 */
object SelfGrant {
    private const val TAG = "SelfGrant"
    private const val ADB_PORT = 5555

    @Volatile var running = false
        private set
    @Volatile var lastResult: String? = null
        private set

    fun overlayGranted(context: Context) = AndroidSettings.canDrawOverlays(context)

    fun listenerGranted(context: Context): Boolean {
        val listener = ComponentName(context, MediaListenerService::class.java)
        val enabled = AndroidSettings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.split(":").any { ComponentName.unflattenFromString(it) == listener }
    }

    fun allGranted(context: Context) = overlayGranted(context) && listenerGranted(context)

    /** Returns true if both permissions are granted afterwards. */
    @Synchronized fun run(context: Context): Boolean {
        if (allGranted(context)) { lastResult = "Permissions already granted"; return true }
        running = true
        lastResult = "Connecting to ADB… if the TV asks \"Allow USB debugging?\", tick Always allow and press OK."
        try {
            val keys = keyPair(context)
            val pkg = context.packageName
            val component = ComponentName(context, MediaListenerService::class.java).flattenToString()
            val hosts = listOfNotNull("127.0.0.1", NetUtils.lanAddress()).distinct()
            var lastError: Exception? = null
            for (host in hosts) {
                try {
                    // connectTimeout 3 s; socketTimeout 120 s so there's time to answer the TV prompt.
                    Dadb.create(host, ADB_PORT, keys, 3_000, 120_000).use { adb ->
                        val out = StringBuilder()
                        if (!overlayGranted(context)) {
                            out.append(adb.shell("appops set $pkg SYSTEM_ALERT_WINDOW allow").allOutput)
                        }
                        if (!listenerGranted(context)) {
                            val r = adb.shell("cmd notification allow_listener $component")
                            out.append(r.allOutput)
                            if (!listenerGranted(context)) {
                                // Older Fire OS without "cmd notification": append to the secure setting.
                                val current = adb.shell("settings get secure enabled_notification_listeners").output.trim()
                                val list = current.takeIf { it.isNotEmpty() && it != "null" }?.let { "$it:$component" } ?: component
                                out.append(adb.shell("settings put secure enabled_notification_listeners $list").allOutput)
                            }
                        }
                        Log.i(TAG, "ADB via $host: $out")
                    }
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "ADB via $host failed", e)
                    lastError = e
                }
            }
            val ok = allGranted(context)
            lastResult = when {
                ok -> "Permissions granted"
                lastError != null -> "Couldn't reach ADB (${lastError.message}). Check Settings → My Fire TV → Developer options → ADB debugging is on."
                else -> "ADB ran but permissions still missing: overlay=${overlayGranted(context)}, media=${listenerGranted(context)}"
            }
            if (ok) OverlayService.start(context)
            return ok
        } catch (e: Exception) {
            Log.e(TAG, "Self-grant failed", e)
            lastResult = "Self-grant failed: ${e.message}"
            return false
        } finally {
            running = false
        }
    }

    private fun keyPair(context: Context): AdbKeyPair {
        val dir = File(context.filesDir, "adb").apply { mkdirs() }
        val priv = File(dir, "adbkey")
        val pub = File(dir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
        return AdbKeyPair.read(priv, pub)
    }
}
