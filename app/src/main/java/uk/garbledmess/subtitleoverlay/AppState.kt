package uk.garbledmess.subtitleoverlay

import android.media.session.PlaybackState
import android.os.SystemClock
import java.util.ArrayDeque

/**
 * Friendly names for common Fire TV apps, used when Android won't tell us an app's label.
 * Only com.amazon.firebat (Prime Video) has been seen on the test Stick; the rest are the
 * usual Android TV package names.
 */
val KNOWN_APPS = mapOf(
    "com.amazon.firebat" to "Prime Video",
    "com.netflix.ninja" to "Netflix",
    "com.disney.disneyplus" to "Disney+",
    "com.amazon.firetv.youtube" to "YouTube",
    "com.google.android.youtube.tv" to "YouTube",
    "com.plexapp.android" to "Plex",
    "org.xbmc.kodi" to "Kodi",
    "org.videolan.vlc" to "VLC",
    "org.jellyfin.androidtv" to "Jellyfin",
    "com.spotify.tv.android" to "Spotify",
    "com.amazon.alexamediaplayer.runtime.ftv" to "Alexa media player",
    "com.amazon.avod" to "Prime Video",
    "com.amazon.tv.launcher" to "Fire TV Home",
    "com.amazon.cloud9" to "Silk Browser",
    "com.amazon.venezia" to "Appstore",
    "com.amazon.bueller.music" to "Amazon Music",
    "com.amazon.music.tv" to "Amazon Music",
    "com.amazon.hedwig" to "Fire TV media",
    "com.amazon.tv.livetv" to "Live TV",
    "com.amazon.imdb.tv.android.app" to "Freevee",
    "com.amazon.rialto" to "Fire TV media",
    "com.bbc.iplayer.tv" to "BBC iPlayer",
    "air.ITVMobilePlayer" to "ITVX",
    "com.channel4.ondemand" to "Channel 4",
    "com.nowtv.firetv" to "NOW",
    "com.apple.atve.amazon.appletv" to "Apple TV",
    "com.hbo.hbonow" to "Max",
    "com.wbd.stream" to "Max",
    "com.cbs.ott" to "Paramount+",
    "com.peacocktv.peacockandroid" to "Peacock",
    "com.hulu.livingroomplus" to "Hulu",
    "tv.twitch.android.viewer" to "Twitch",
)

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
    @Volatile var overlayAttached = false
    @Volatile var lastError: String? = null

    /** Every media session we can see, for the phone page's app picker. */
    data class SessionInfo(val packageName: String, val label: String, val state: Int?, val positionMs: Long?, val title: String?)
    @Volatile var sessions: List<SessionInfo> = emptyList()

    /** True while we're following a media session; which app it belongs to. */
    @Volatile var mediaPresent = false
    @Volatile var mediaPackage: String? = null
    @Volatile var mediaLabel: String? = null
    @Volatile var playbackState: PlaybackState? = null
        private set
    /** elapsedRealtime when [playbackState] reached us. */
    @Volatile var playbackReceivedAt: Long = 0
        private set

    fun setPlayback(state: PlaybackState?, receivedAt: Long = SystemClock.elapsedRealtime()) {
        playbackReceivedAt = receivedAt
        playbackState = state
    }
    @Volatile var metadata: MetadataInfo? = null

    data class MetadataInfo(
        val title: String?,
        val subtitle: String?,
        val durationMs: Long?,
        val keys: List<String>,
        /** Every text/number value the app published, for Diagnostics. */
        val values: Map<String, String> = emptyMap(),
        val mediaId: String? = null,
    )

    /** One recorded PlaybackState change, used to check how an app reports pause/seek/next. */
    data class PlaybackEvent(
        val wallClockMs: Long,
        val elapsedMs: Long,
        val packageName: String,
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
     * Live playback position in ms, or null if no media session is being followed.
     * PlaybackState only updates on state changes, so while playing we extrapolate:
     * position + (elapsedRealtime − lastPositionUpdateTime) × speed (see [PositionMath]).
     */
    fun livePositionMs(now: Long = SystemClock.elapsedRealtime()): Long? {
        val ps = playbackState ?: return null
        if (!mediaPresent) return null
        // Some apps publish a session without a position (PLAYBACK_POSITION_UNKNOWN = -1).
        if (ps.position < 0) return null
        return extrapolate(ps, now, playbackReceivedAt, metadata?.durationMs)
    }

    fun extrapolate(ps: PlaybackState, now: Long, receivedAt: Long, durationMs: Long? = null): Long =
        PositionMath.extrapolate(
            playing = ps.state == PlaybackState.STATE_PLAYING,
            positionMs = ps.position,
            updateTimeMs = ps.lastPositionUpdateTime,
            speed = ps.playbackSpeed,
            receivedAtMs = receivedAt,
            nowMs = now,
            durationMs = durationMs,
        )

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
