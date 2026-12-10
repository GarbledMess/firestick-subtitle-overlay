package uk.garbledmess.subtitleoverlay

/**
 * Pure playback logic (no Android types), so it can be unit tested on the JVM.
 */
object FollowRules {
    /**
     * One media session as far as following is concerned.
     * [lastReportMs] is when (our elapsedRealtime) the app last sent us any PlaybackState change,
     * [lastPlayReportMs] when it last sent one saying "playing". Both are 0 if it hasn't sent
     * anything since we started watching it.
     */
    data class Session(
        val key: Any,
        val playing: Boolean,
        val lastReportMs: Long,
        val lastPlayReportMs: Long,
    )

    /**
     * Which session to follow, given the one followed now ([current]) and the allowed [candidates]
     * (in Android's order, most relevant first).
     *
     * A session that merely *says* it is playing isn't enough to take over: many apps leave a
     * session stuck in "playing" after they stop (Fire OS has several). Earlier versions switched
     * to such a session whenever the followed app paused and then stayed on it, so the subtitles
     * ran on the wrong app's clock. Now another app only takes over if it actually reported
     * "playing" after the followed app's last change.
     */
    fun choose(current: Session?, candidates: List<Session>): Session? {
        if (candidates.isEmpty()) return null
        val cur = current?.let { c -> candidates.firstOrNull { it.key == c.key } }
        if (cur == null) {
            // Nothing followed yet (or it went away): the one that most recently reported playing,
            // else whatever claims to be playing, else the first.
            return candidates.filter { it.playing && it.lastPlayReportMs > 0 }.maxByOrNull { it.lastPlayReportMs }
                ?: candidates.firstOrNull { it.playing }
                ?: candidates.first()
        }
        val challenger = candidates
            .filter { it.key != cur.key && it.playing && it.lastPlayReportMs > 0 && it.lastPlayReportMs > cur.lastReportMs }
            .maxByOrNull { it.lastPlayReportMs }
        if (challenger == null) return cur
        // The followed app is playing and has been talking to us: keep it. If it has never sent an
        // update (we picked it at start-up only because it claimed to be playing), let an app that
        // really is reporting playback take over.
        if (cur.playing && cur.lastReportMs > 0) return cur
        return challenger
    }
}

object PositionMath {
    /**
     * Live position in ms from the last reported PlaybackState.
     *
     * position + (now − lastPositionUpdateTime) × speed, made robust against apps that:
     *  - report speed 0 (or NaN) while playing: assume normal speed;
     *  - leave lastPositionUpdateTime at 0, or use another clock so it lies in the future:
     *    count from when we received the state instead;
     *  - run past the known duration.
     */
    fun extrapolate(
        playing: Boolean,
        positionMs: Long,
        updateTimeMs: Long,
        speed: Float,
        receivedAtMs: Long,
        nowMs: Long,
        durationMs: Long? = null,
    ): Long {
        if (!playing) return positionMs
        val rate = if (speed.isNaN() || speed == 0f) 1f else speed
        // A sane update time is at or before the moment the state reached us.
        val from = if (updateTimeMs <= 0 || (receivedAtMs > 0 && updateTimeMs > receivedAtMs + CLOCK_SLACK_MS)) {
            if (receivedAtMs > 0) receivedAtMs else return positionMs
        } else updateTimeMs
        var p = positionMs + ((nowMs - from) * rate).toLong()
        if (durationMs != null && durationMs > 0) p = p.coerceAtMost(durationMs)
        return p.coerceAtLeast(0)
    }

    private const val CLOCK_SLACK_MS = 1_000L
}

/**
 * Works out speed correction from two tap-to-sync points. Subtitle time = (video − offset) × scale,
 * so two points (video, subtitle) far enough apart give the scale, and the latest one the offset.
 */
object SyncMath {
    /** Frame-rate conversions that cause slow drift in practice. */
    val KNOWN_SCALES = listOf(
        1.0,
        0.999000999, // made for 24 fps, video is 23.976
        1.001, // made for 23.976, video is 24
        0.959040959, // made for 25 fps (PAL), video is 23.976
        1.042708333, // made for 23.976, video is 25
        0.96, // made for 25, video is 24
        1.041666667, // made for 24, video is 25
    )

    /** Taps closer together than this can't tell a 0.1 % drift from tapping a little early or late. */
    const val MIN_SPAN_MS = 5 * 60_000L

    /** Snap to a known conversion when the measurement is this close to it (relative). */
    private const val SNAP = 0.0005

    /** The scale implied by two points, or null if they are too close together or it is implausible. */
    fun scaleFrom(video1: Long, sub1: Long, video2: Long, sub2: Long): Double? {
        val dv = video2 - video1
        if (kotlin.math.abs(dv) < MIN_SPAN_MS) return null
        val raw = (sub2 - sub1).toDouble() / dv
        if (raw.isNaN() || raw < 0.9 || raw > 1.1) return null
        val near = KNOWN_SCALES.minBy { kotlin.math.abs(it - raw) }
        return if (kotlin.math.abs(near - raw) / near < SNAP) near else raw
    }

    /** Offset that puts subtitle time [subtitleMs] at video position [videoMs]. */
    fun offsetFor(videoMs: Long, subtitleMs: Long, scale: Double): Long = videoMs - Math.round(subtitleMs / scale)
}

/**
 * What is playing, as far as choosing subtitles goes: the followed app and its now-playing key
 * (null when the app doesn't say what it is playing, e.g. Netflix publishes no metadata).
 */
data class NowPlaying(val packageName: String?, val key: String?)

object NowPlayingRules {
    /**
     * Whether subtitles loaded while [loadedFor] was playing still belong to [now].
     *
     * Earlier versions only compared titles, and only when there was one, so after switching from
     * Prime to Netflix (which publishes no title) the Prime show's subtitles kept running on
     * Netflix's clock. Now subtitles are kept only while it is clearly the same thing:
     *  - another app: drop;
     *  - the same app, a different title, or the title became unknown: drop;
     *  - the same app and the title just became known (picked by hand while it was unknown): keep;
     *  - loaded while no app was followed at all (picked before pressing play): keep, it is for
     *    whatever starts next.
     */
    fun keepLoaded(loadedFor: NowPlaying?, now: NowPlaying): Boolean {
        if (loadedFor?.packageName == null) return true
        if (loadedFor.packageName != now.packageName) return false
        if (loadedFor.key == now.key) return true
        return loadedFor.key == null && now.key != null
    }
}
