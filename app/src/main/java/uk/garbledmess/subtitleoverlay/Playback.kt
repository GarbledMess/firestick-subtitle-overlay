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
