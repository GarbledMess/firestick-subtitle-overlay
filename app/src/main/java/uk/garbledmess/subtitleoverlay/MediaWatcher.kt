package uk.garbledmess.subtitleoverlay

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.util.Log

/**
 * Finds Prime Video's MediaSession and mirrors its PlaybackState / metadata into [AppState].
 * Must be created and used on the main thread.
 */
class MediaWatcher(private val context: Context, private val handler: Handler) {

    private val tag = "MediaWatcher"
    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MediaListenerService::class.java)
    private var controller: MediaController? = null
    private var registered = false

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        onSessionsChanged(list ?: emptyList())
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = onPlayback(state)
        override fun onMetadataChanged(metadata: MediaMetadata?) = onMetadata(metadata)
        override fun onSessionDestroyed() {
            Log.i(tag, "Prime session destroyed")
            detach()
        }
    }

    /**
     * Try to start watching. Returns false if notification-listener access hasn't been granted
     * yet; the caller should retry later (granting doesn't need an app restart).
     */
    fun tryStart(): Boolean {
        if (registered) return true
        return try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
            registered = true
            AppState.listenerGranted = true
            onSessionsChanged(sessionManager.getActiveSessions(listenerComponent))
            true
        } catch (e: SecurityException) {
            AppState.listenerGranted = false
            AppState.lastError = "Media session access not granted (notification listener disabled)"
            false
        }
    }

    fun stop() {
        if (registered) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
            } catch (_: Exception) {
            }
        }
        registered = false
        detach()
    }

    private fun onSessionsChanged(list: List<MediaController>) {
        AppState.activeSessions = list.map { it.packageName }
        val prime = list.firstOrNull { it.packageName == PRIME_PACKAGE }
        if (prime == null) {
            detach()
            return
        }
        if (controller?.sessionToken == prime.sessionToken) return
        detach()
        Log.i(tag, "Attaching to Prime session")
        controller = prime
        prime.registerCallback(callback, handler)
        AppState.primePresent = true
        onMetadata(prime.metadata)
        onPlayback(prime.playbackState)
    }

    private fun detach() {
        controller?.unregisterCallback(callback)
        controller = null
        AppState.primePresent = false
        AppState.playbackState = null
        AppState.metadata = null
    }

    private fun onPlayback(state: PlaybackState?) {
        val now = SystemClock.elapsedRealtime()
        val previous = AppState.playbackState
        val predicted = previous
            ?.takeIf { it.state == PlaybackState.STATE_PLAYING }
            ?.let { AppState.extrapolate(it, now) }
        AppState.playbackState = state
        if (state != null) {
            AppState.recordEvent(
                AppState.PlaybackEvent(
                    wallClockMs = System.currentTimeMillis(),
                    elapsedMs = now,
                    state = state.state,
                    positionMs = state.position,
                    updateTimeMs = state.lastPositionUpdateTime,
                    speed = state.playbackSpeed,
                    predictedMs = predicted,
                )
            )
        }
    }

    private fun onMetadata(md: MediaMetadata?) {
        if (md == null) {
            AppState.metadata = null
            return
        }
        try {
            readMetadata(md)
        } finally {
            AppState.metadata?.let { SubtitleEngine.onNowPlaying(it.title, it.subtitle) }
        }
    }

    private fun readMetadata(md: MediaMetadata) {
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }
        val desc = md.description
        AppState.metadata = AppState.MetadataInfo(
            title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: desc?.title?.toString(),
            subtitle = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: desc?.subtitle?.toString(),
            durationMs = duration,
            keys = md.keySet().sorted(),
        )
    }
}
