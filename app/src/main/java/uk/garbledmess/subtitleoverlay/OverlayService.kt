package uk.garbledmess.subtitleoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Foreground service that owns everything long-lived: the MediaSession watcher, the overlay
 * window, the ~10 Hz ticker that refreshes the overlay text, and the phone web server.
 * Running in the foreground (with a notification) makes Fire OS much less likely to kill it.
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OverlayService"
        private const val CHANNEL_ID = "overlay_service"
        private const val NOTIFICATION_ID = 1
        private const val TICK_MS = 100L
        /** Redraw rate while karaoke, fades, moves or animations are on screen (~30 fps). */
        private const val FAST_TICK_MS = 33L
        private const val RETRY_MS = 5_000L
        /** How long the "running" banner shows after start, so you can see the overlay works. */
        private const val STARTUP_BANNER_MS = 8_000L

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Could not start service", e)
                AppState.lastError = "Could not start service: ${e.message}"
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var watcher: MediaWatcher
    private lateinit var overlay: OverlayWindow
    private var server: ApiServer? = null
    private var startedAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            val animated = renderOverlay()
            handler.postDelayed(this, if (animated) FAST_TICK_MS else TICK_MS)
        }
    }

    private val retrier = object : Runnable {
        override fun run() {
            val mediaOk = watcher.tryStart()
            val overlayOk = overlay.attachIfPossible()
            if (!mediaOk || !overlayOk) handler.postDelayed(this, RETRY_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        goForeground()
        startedAt = SystemClock.elapsedRealtime()
        AppState.serviceRunning = true
        watcher = MediaWatcher(this, handler)
        overlay = OverlayWindow(this)
        server = ApiServer(applicationContext).also { it.start() }
        handler.post(retrier)
        handler.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Re-check permissions immediately on every explicit start (e.g. after granting them).
        handler.removeCallbacks(retrier)
        handler.post(retrier)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        server?.stop()
        watcher.stop()
        overlay.detach()
        AppState.serviceRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private var seenSettingsVersion = -1

    /** Returns true when an animated cue is showing. */
    private fun renderOverlay(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val s = Settings.current
        if (seenSettingsVersion != Settings.version) {
            seenSettingsVersion = Settings.version
            if (AppState.listenerGranted) watcher.reevaluate()
        }
        val ps = AppState.playbackState
        val live = AppState.livePositionMs(now)

        // Subtitles.
        val display = if (s.enabled && live != null) SubtitleEngine.displayAt(live, s) else null
        val animated = overlay.showSubtitles(display, s)

        // Small info box: flash messages, then the startup banner, then the optional clock.
        val info: String? = when {
            SubtitleEngine.flashText != null && now < SubtitleEngine.flashUntil -> SubtitleEngine.flashText
            now - startedAt < STARTUP_BANNER_MS ->
                "Subtitle Overlay ${BuildConfig.VERSION_NAME} · ${NetUtils.controlUrl()}"
            s.showClock && live != null && ps != null -> {
                val icon = when (ps.state) {
                    PlaybackState.STATE_PLAYING -> "▶"
                    PlaybackState.STATE_PAUSED -> "❚❚"
                    PlaybackState.STATE_BUFFERING -> "…"
                    else -> AppState.stateName(ps.state)
                }
                val off = SubtitleEngine.offsetMs
                "${formatPosition(live)} $icon" + if (off != 0L) "  (${SubtitleEngine.formatOffset(off)})" else ""
            }
            else -> null
        }
        overlay.showInfo(info)
        return animated
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Overlay service", NotificationManager.IMPORTANCE_MIN)
            )
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = builder
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Control page: ${NetUtils.controlUrl()}")
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
