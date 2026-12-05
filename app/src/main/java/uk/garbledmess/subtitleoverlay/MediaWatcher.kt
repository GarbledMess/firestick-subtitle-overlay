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
 * Watches every app's MediaSession and follows one of them, mirroring its PlaybackState and
 * metadata into [AppState]. Which one is followed depends on [Settings.followApp]:
 *  - "auto": whichever app is playing (sticking with the current one while it plays),
 *    skipping [Settings.ignoredApps] (music apps by default);
 *  - a package name: only that app.
 * Must be created and used on the main thread.
 */
class MediaWatcher(private val context: Context, private val handler: Handler) {

    private val tag = "MediaWatcher"
    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MediaListenerService::class.java)
    private var registered = false

    /** All sessions we have a callback on, in the order Android lists them. */
    private val watched = LinkedHashMap<MediaSessionToken, Watched>()
    private var followed: Watched? = null

    private class Watched(val controller: MediaController, val callback: MediaController.Callback)
    private data class MediaSessionToken(val token: android.media.session.MediaSession.Token)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        onSessionsChanged(list ?: emptyList())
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
            try { sessionManager.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        }
        registered = false
        watched.values.forEach { it.controller.unregisterCallback(it.callback) }
        watched.clear()
        follow(null)
    }

    /** Re-applies the follow rules, e.g. after the setting changed. */
    fun reevaluate() = evaluate()

    private fun onSessionsChanged(list: List<MediaController>) {
        val own = context.packageName
        val keep = list.filter { it.packageName != own }
        val keepTokens = keep.map { MediaSessionToken(it.sessionToken) }.toSet()
        // Drop sessions that went away.
        val it = watched.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keepTokens) { e.value.controller.unregisterCallback(e.value.callback); it.remove() }
        }
        // Add new ones, keeping Android's order (most relevant first).
        val ordered = LinkedHashMap<MediaSessionToken, Watched>()
        for (c in keep) {
            val key = MediaSessionToken(c.sessionToken)
            ordered[key] = watched[key] ?: Watched(c, makeCallback(c)).also { w -> c.registerCallback(w.callback, handler) }
        }
        watched.clear(); watched.putAll(ordered)
        evaluate()
    }

    private fun makeCallback(c: MediaController) = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (followed?.controller === c) onPlayback(state)
            evaluate()
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (followed?.controller === c) onMetadata(metadata)
        }
        override fun onSessionDestroyed() {
            Log.i(tag, "Session destroyed: ${c.packageName}")
            watched.entries.removeAll { it.value.controller === c }
            evaluate()
        }
    }

    private fun isPlaying(w: Watched) = w.controller.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun evaluate() {
        val s = Settings.current
        val ignored = s.ignoredAppList
        val candidates = watched.values.filter { w ->
            if (s.followApp == "auto") w.controller.packageName !in ignored else w.controller.packageName == s.followApp
        }
        val current = followed?.takeIf { it in candidates }
        val next = when {
            current != null && isPlaying(current) -> current
            else -> candidates.firstOrNull(::isPlaying) ?: current ?: candidates.firstOrNull()
        }
        if (next !== followed) follow(next)
        publishSessions()
    }

    private fun follow(w: Watched?) {
        followed = w
        if (w == null) {
            AppState.mediaPresent = false
            AppState.mediaPackage = null
            AppState.mediaLabel = null
            AppState.playbackState = null
            AppState.metadata = null
            return
        }
        Log.i(tag, "Following ${w.controller.packageName}")
        AppState.mediaPresent = true
        AppState.mediaPackage = w.controller.packageName
        AppState.mediaLabel = AppLabels.label(context, w.controller.packageName)
        AppState.playbackState = null // so the event log doesn't compare against another app
        onMetadata(w.controller.metadata)
        onPlayback(w.controller.playbackState)
    }

    private fun publishSessions() {
        val now = SystemClock.elapsedRealtime()
        AppState.sessions = watched.values.map { w ->
            val ps = w.controller.playbackState
            AppState.SessionInfo(
                packageName = w.controller.packageName,
                label = AppLabels.label(context, w.controller.packageName),
                state = ps?.state,
                positionMs = ps?.let { AppState.extrapolate(it, now) },
                title = w.controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            )
        }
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
                    packageName = followed?.controller?.packageName ?: "",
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
            AppState.metadata?.let { SubtitleEngine.onNowPlaying(AppState.mediaPackage, it.title, it.subtitle) }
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

/** App display names and icons, cached. Falls back to [KNOWN_APPS], then a tidied package name. */
object AppLabels {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val icons = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    fun label(context: Context, pkg: String): String = cache.getOrPut(pkg) {
        KNOWN_APPS[pkg] ?: try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().takeIf { it.isNotBlank() && it != pkg }
        } catch (_: Exception) { null } ?: prettify(pkg)
    }

    /** "com.example.coolplayer.tv" -> "Coolplayer". Last resort when Android won't say. */
    fun prettify(pkg: String): String {
        val skip = setOf("com", "org", "net", "tv", "android", "app", "firetv", "ftv", "amazon", "ott", "player", "mobile")
        val part = pkg.split('.').lastOrNull { it.lowercase() !in skip && it.length > 1 } ?: pkg
        return part.replaceFirstChar { it.uppercase() }
    }

    /** The app's icon as a 96 px PNG, or null if it can't be loaded. */
    fun iconPng(context: Context, pkg: String): ByteArray? = icons[pkg] ?: try {
        val d = context.packageManager.getApplicationIcon(pkg)
        val size = 96
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        out.toByteArray().also { icons[pkg] = it }
    } catch (_: Exception) { null }
}
