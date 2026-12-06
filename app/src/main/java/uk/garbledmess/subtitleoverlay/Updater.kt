package uk.garbledmess.subtitleoverlay

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * In-app updates from this repo's GitHub Releases. It downloads the APK and hands it to
 * Android's installer, which shows its usual "Install" confirmation on the TV (Android never
 * lets a normal app update itself silently). Updates keep the app's permissions and settings
 * because every release is signed with the same key.
 */
object Updater {
    private const val TAG = "Updater"
    private const val LATEST = "https://api.github.com/repos/GarbledMess/firestick-subtitle-overlay/releases/latest"
    /** Only APKs attached to this repo's releases are downloaded. Android also refuses an update
     *  that isn't signed with the installed app's key, so a swapped file can't be installed. */
    private const val RELEASE_DOWNLOADS = "https://github.com/GarbledMess/firestick-subtitle-overlay/releases/download/"
    private const val ACTION_STATUS = "uk.garbledmess.subtitleoverlay.INSTALL_STATUS"

    private val worker = Executors.newSingleThreadExecutor()

    @Volatile var latestVersion: String? = null; private set
    @Volatile var apkUrl: String? = null; private set
    @Volatile var notes: String? = null; private set
    /** idle, checking, downloading, installing, needs-permission, error, up-to-date */
    @Volatile var state: String = "idle"; private set
    @Volatile var message: String? = null; private set
    @Volatile var checkedAt: Long = 0; private set

    val current: String get() = BuildConfig.VERSION_NAME

    val available: Boolean get() = latestVersion?.let { newer(it, current) } == true

    /** True when "1.2.10" is later than "1.2.9". Ignores a leading "v" and any "-suffix". */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Blocking. Asks GitHub for the latest release. */
    fun check() {
        state = "checking"; message = null
        try {
            val j = JSONObject(String(Http.request(LATEST, headers = mapOf("Accept" to "application/vnd.github+json"))))
            latestVersion = j.optString("tag_name").removePrefix("v").ifEmpty { null }
            notes = j.optString("body").takeIf { it.isNotBlank() }?.take(2000)
            val assets = j.optJSONArray("assets")
            apkUrl = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url")
                ?.takeIf { it.startsWith(RELEASE_DOWNLOADS) }
            checkedAt = System.currentTimeMillis()
            state = if (available) "idle" else "up-to-date"
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            state = "error"; message = "Couldn't check for updates: ${e.message}"
        }
    }

    fun checkAsync() = worker.execute { check() }

    /** Checks at most every 6 hours, in the background. */
    fun maybeCheck() {
        if (System.currentTimeMillis() - checkedAt > 6 * 3600_000L && state != "checking") checkAsync()
    }

    /**
     * Downloads and installs the latest APK. If Android hasn't allowed this app to install apps
     * yet, opens that settings page on the TV instead and returns false.
     */
    fun install(context: Context): Boolean {
        val app = context.applicationContext
        if (!canInstall(app)) {
            state = "needs-permission"
            message = "Allow Subtitle Overlay to install apps on the TV, then press Update again."
            openInstallPermission(app)
            return false
        }
        worker.execute {
            try {
                if (apkUrl == null) check()
                val url = apkUrl ?: throw IllegalStateException("No APK in the latest release")
                state = "downloading"; message = "Downloading v$latestVersion…"
                val apk = Http.request(url, maxBytes = 100_000_000)
                state = "installing"; message = "Confirm the install on the TV."
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(app.packageName) }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("subtitle-overlay.apk", 0, apk.size.toLong()).use { it.write(apk); session.fsync(it) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val pi = PendingIntent.getBroadcast(
                        app, id, Intent(ACTION_STATUS).setPackage(app.packageName), flags,
                    )
                    session.commit(pi.intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Update failed", e)
                state = "error"; message = "Update failed: ${e.message}"
            }
        }
        return true
    }

    fun openInstallPermission(context: Context) {
        try {
            val i = if (Build.VERSION.SDK_INT >= 26)
                Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            else Intent(AndroidSettings.ACTION_SECURITY_SETTINGS)
            context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            message = "Allow it under Settings → My Fire TV → Developer options → Install unknown apps."
        }
    }

    internal fun onStatus(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
                state = "installing"; message = "Press Install on the TV."
            }
            PackageInstaller.STATUS_SUCCESS -> { state = "up-to-date"; message = "Updated." }
            else -> {
                state = "error"
                message = "Install failed: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled")
            }
        }
    }

    fun toJson(context: Context) = JSONObject().apply {
        put("current", current)
        put("latest", latestVersion ?: JSONObject.NULL)
        put("available", available)
        put("state", state)
        put("message", message ?: JSONObject.NULL)
        put("canInstall", canInstall(context))
        put("checkedAt", checkedAt)
    }
}

/** Receives the installer's progress (including "needs the user to confirm"). */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onStatus(context, intent)
}
