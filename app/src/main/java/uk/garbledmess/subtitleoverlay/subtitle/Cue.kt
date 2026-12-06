package uk.garbledmess.subtitleoverlay.subtitle

/**
 * One subtitle cue. [html] uses a small safe HTML subset that every parser normalises to:
 * `<i> <b> <u> <font color="#rrggbb"> <br>` with everything else escaped.
 * [top] means the cue asked to be shown at the top of the screen (e.g. ASS `{\an8}`).
 */
data class Cue(
    val startMs: Long,
    val endMs: Long,
    val html: String,
    val top: Boolean = false,
    /** Full styling and positioning, when the format carries any (see [RichCue]). */
    val rich: RichCue? = null,
) {
    val plainText: String get() = if (html.isEmpty() && rich != null) rich.plainText else CueText.toPlain(html)
}

/** Cues sorted by start time with fast lookup of the cue(s) active at a moment. */
class CueTrack(cues: List<Cue>) {
    val cues: List<Cue> = cues
        .filter { it.endMs > it.startMs && (it.html.isNotBlank() || it.rich?.hasVisual == true) }
        .sortedWith(compareBy({ it.startMs }, { it.endMs }))

    /** Running maximum of endMs, so overlapping long cues are still found. */
    private val maxEndUpTo: LongArray = LongArray(this.cues.size).also { arr ->
        var max = Long.MIN_VALUE
        this.cues.forEachIndexed { i, c -> max = maxOf(max, c.endMs); arr[i] = max }
    }

    val size get() = cues.size
    val durationMs: Long get() = cues.lastOrNull()?.endMs ?: 0

    /** Index of the last cue whose start <= t, or -1. */
    fun lastStartingAtOrBefore(t: Long): Int {
        var lo = 0
        var hi = cues.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** All cues active at [t] (start <= t < end), in start order. Usually 0 or 1. */
    fun activeAt(t: Long): List<Cue> {
        var i = lastStartingAtOrBefore(t)
        if (i < 0) return emptyList()
        val out = ArrayList<Cue>(2)
        while (i >= 0 && maxEndUpTo[i] > t) {
            val c = cues[i]
            if (c.endMs > t) out.add(c)
            i--
        }
        out.reverse()
        return out
    }
}
