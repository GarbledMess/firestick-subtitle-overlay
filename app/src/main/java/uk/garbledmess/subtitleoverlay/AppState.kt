package uk.garbledmess.subtitleoverlay

import android.media.session.PlaybackState
import android.os.SystemClock
import java.util.ArrayDeque

/** Package name of Prime Video on Fire TV (verified with dumpsys media_session, 5 Dec 2026). */
const val PRIME_PACKAGE = "com.amazon.firebat"

/** Port the phone control page is served on. */
const val HTTP_PORT = 8765

/**
 * Shared, process-wide state. Written by [OverlayService] / [MediaWatcher] on the main thread,
 * read by the overlay ticker and the web server thread. Fields are @Volatile and the event log
 * is guarded by its own lock, which is enough for this read-mostly status data.
 */
object AppState {
    @Volatile var serviceRunning = false
    @Volatile var listenerGranted = false
    @Volatile var overlayGranted = false
    @Volatile var overlayEnabled = true
    @Volatile var overlayAttached = false
    @Volatile var lastError: String? = null

    /** Packages of every active MediaSession we can see (for debugging). */
    @Volatile var activeSessions: List<String> = emptyList()

    /** True while a Prime Video session exists. */
    @Volatile var primePresent = false
    @Volatile var playbackState: PlaybackState? = null
    @Volatile var metadata: MetadataInfo? = null

    data class MetadataInfo(
        val title: String?,
        val subtitle: String?,
        val durationMs: Long?,
        val keys: List<String>,
    )

    /** One recorded PlaybackState change, used to check how Prime reports pause/seek/next. */
    data class PlaybackEvent(
        val wallClockMs: Long,
        val elapsedMs: Long,
        val state: Int,
        val positionMs: Long,
        val updateTimeMs: Long,
        val speed: Float,
        /** What we had extrapolated just before this update arrived (null if not playing). */
        val predictedMs: Long?,
    )

    private const val MAX_EVENTS = 40
    private val events = ArrayDeque<PlaybackEvent>()

    fun recordEvent(e: PlaybackEvent) = synchronized(events) {
        events.addFirst(e)
        while (events.size > MAX_EVENTS) events.removeLast()
    }

    fun recentEvents(): List<PlaybackEvent> = synchronized(events) { events.toList() }

    /**
     * Live playback position in ms, or null if Prime isn't present.
     * PlaybackState only updates on state changes, so while playing we extrapolate:
     * position + (elapsedRealtime − lastPositionUpdateTime) × speed.
     */
    fun livePositionMs(now: Long = SystemClock.elapsedRealtime()): Long? {
        val ps = playbackState ?: return null
        if (!primePresent) return null
        return extrapolate(ps, now)
    }

    fun extrapolate(ps: PlaybackState, now: Long): Long {
        val base = ps.position
        if (ps.state != PlaybackState.STATE_PLAYING) return base
        val updated = ps.lastPositionUpdateTime
        if (updated <= 0) return base
        val delta = ((now - updated) * ps.playbackSpeed).toLong()
        return (base + delta).coerceAtLeast(0)
    }

    fun stateName(state: Int?): String = when (state) {
        null -> "none"
        PlaybackState.STATE_NONE -> "none"
        PlaybackState.STATE_STOPPED -> "stopped"
        PlaybackState.STATE_PAUSED -> "paused"
        PlaybackState.STATE_PLAYING -> "playing"
        PlaybackState.STATE_FAST_FORWARDING -> "fast_forwarding"
        PlaybackState.STATE_REWINDING -> "rewinding"
        PlaybackState.STATE_BUFFERING -> "buffering"
        PlaybackState.STATE_ERROR -> "error"
        PlaybackState.STATE_CONNECTING -> "connecting"
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> "skipping_to_previous"
        PlaybackState.STATE_SKIPPING_TO_NEXT -> "skipping_to_next"
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> "skipping_to_queue_item"
        else -> "unknown($state)"
    }
}

/** Formats ms as m:ss.t or h:mm:ss.t. */
fun formatPosition(ms: Long): String {
    val tenths = (ms / 100) % 10
    val totalSec = ms / 1000
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return if (h > 0) "%d:%02d:%02d.%d".format(h, m, s, tenths)
    else "%d:%02d.%d".format(m, s, tenths)
}
