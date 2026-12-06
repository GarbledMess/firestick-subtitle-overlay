package uk.garbledmess.subtitleoverlay.subtitle

import kotlin.math.min

/**
 * Scores how much a subtitle file actually *uses* styling, so that among equally good matches
 * the one with speaker colours, positions and split lines wins over plain text. A file in a rich
 * format that doesn't use its features scores the same as plain SRT.
 */
object Richness {
    data class Score(val points: Int, val features: List<String>, val cueCount: Int, val durationMs: Long)

    private fun isPlainWhite(c: Int?): Boolean {
        if (c == null) return true
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        return r > 225 && g > 225 && b > 225
    }

    fun score(cues: List<Cue>): Score {
        val n = cues.size
        if (n == 0) return Score(0, emptyList(), 0, 0)
        var coloured = 0; var positioned = 0; var styled = 0; var karaoke = 0; var animated = 0
        var boxed = 0; var sized = 0; var drawings = 0; var images = 0; var overlapping = 0
        val colours = HashSet<Int>(); val voices = HashSet<String>(); val fonts = HashSet<String>()
        val sorted = cues.sortedBy { it.startMs }
        var maxEnd = Long.MIN_VALUE
        for (c in sorted) {
            if (c.startMs < maxEnd) overlapping++
            maxEnd = maxOf(maxEnd, c.endMs)
            val r = c.rich
            if (r == null) {
                if (c.html.contains("<font color")) coloured++
                if (c.html.contains("<i>") || c.html.contains("<b>")) styled++
                if (c.top) positioned++
                continue
            }
            val p = r.placement
            if (r.runs.any { !isPlainWhite(it.style.color) && !it.style.hidden }) coloured++
            r.runs.mapNotNullTo(colours) { it.style.color?.takeUnless { c2 -> isPlainWhite(c2) }?.let { c2 -> c2 or 0xFF000000.toInt() } }
            r.runs.mapNotNullTo(voices) { it.style.voice?.lowercase() }
            r.runs.mapNotNullTo(fonts) { it.style.fontFamily?.lowercase() }
            if (p.align != 2 || p.posX != null || p.linePercent != null || p.lineNumber?.let { it != -1 } == true) positioned++
            if (r.runs.any { it.style.italic || it.style.bold || it.style.underline }) styled++
            if (r.runs.any { it.style.karaokeStartMs != null || it.style.showFromMs != null }) karaoke++
            if (r.runs.any { it.style.anims.isNotEmpty() } || p.moveX != null || p.fadeInMs > 0 || p.complexFade != null || p.rotZ != 0f) animated++
            if (p.box || p.blockBox || r.runs.any { it.style.backColor != null }) boxed++
            if (r.runs.any { it.style.sizeScale != 1f }) sized++
            if (r.drawings.isNotEmpty()) drawings++
            if (r.image != null) images++
        }
        val features = ArrayList<String>()
        var pts = 0.0
        fun frac(k: Int) = k.toDouble() / n
        // Colour: how much of the file is coloured, plus how many distinct colours (speakers).
        if (coloured > 0) {
            pts += 30 * min(1.0, frac(coloured) * 3) + 4 * min(colours.size, 6)
            features.add(if (colours.size >= 2) "${colours.size} colours" else "colour")
        }
        if (voices.size >= 2) { pts += 15; features.add("${voices.size} named speakers") }
        if (positioned > 0) { pts += 20 * min(1.0, frac(positioned) * 5); features.add("positioned lines") }
        if (overlapping > 0) { pts += 10 * min(1.0, frac(overlapping) * 10); features.add("simultaneous lines") }
        if (styled > 0) { pts += 5 * min(1.0, frac(styled) * 10); features.add("italics/bold") }
        if (karaoke > 0) { pts += 5; features.add("timed words") }
        if (animated > 0) { pts += 5; features.add("animation") }
        if (boxed > 0) { pts += 3; features.add("backgrounds") }
        if (sized > 0 || fonts.size >= 2) { pts += 3; features.add("fonts/sizes") }
        if (drawings > 0) { pts += 2; features.add("drawings") }
        if (images > 0) features.add("images")
        return Score(pts.toInt(), features, n, sorted.maxOf { it.endMs })
    }

    /**
     * Picks the best of several downloaded candidates (index into [scores]). A file with far fewer
     * lines or a much shorter run time than the fullest one is probably incomplete (or forced
     * subtitles only), so it can't win on styling alone. Ties keep the search order.
     */
    fun pickBest(scores: List<Score>): Int {
        if (scores.isEmpty()) return -1
        val maxCues = scores.maxOf { it.cueCount }
        val maxDur = scores.maxOf { it.durationMs }
        fun complete(s: Score) = s.cueCount >= maxCues * 0.75 && s.durationMs >= maxDur * 0.85
        return scores.indices.sortedWith(compareBy({ if (complete(scores[it])) 0 else 1 }, { -scores[it].points }, { it })).first()
    }
}

/** Release-name tags for the streaming service that's playing, so matching rips sync best. */
object SourceTags {
    private val byPackage = mapOf(
        "com.amazon.firebat" to listOf("AMZN"),
        "com.amazon.avod" to listOf("AMZN"),
        "com.amazon.imdb.tv.android.app" to listOf("AMZN"),
        "com.netflix.ninja" to listOf("NF"),
        "com.disney.disneyplus" to listOf("DSNP", "DSNY"),
        "com.apple.atve.amazon.appletv" to listOf("ATVP"),
        "com.hbo.hbonow" to listOf("HMAX", "MAX"),
        "com.wbd.stream" to listOf("MAX", "HMAX"),
        "com.peacocktv.peacockandroid" to listOf("PCOK"),
        "com.cbs.ott" to listOf("PMTP"),
        "com.bbc.iplayer.tv" to listOf("iP"),
        "air.ITVMobilePlayer" to listOf("ITVX", "ITV"),
        "com.channel4.ondemand" to listOf("ALL4", "C4"),
        "com.nowtv.firetv" to listOf("NOW"),
        "com.hulu.plus" to listOf("HULU"),
    )

    fun forPackage(pkg: String?): List<String> = pkg?.let { byPackage[it] }.orEmpty()

    /** True if [release] carries one of [tags] as a separate word ("Show.S01E01.1080p.AMZN.WEB-DL"). */
    fun matches(release: String, tags: List<String>): Boolean = tags.any { tag ->
        Regex("""(?<![A-Za-z0-9])${Regex.escape(tag)}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE).containsMatchIn(release)
    }

    /** Distinctive streaming-service tags (short ones like NOW or iP also appear as ordinary words). */
    private val streamingTags = listOf("AMZN", "NF", "DSNP", "DSNY", "ATVP", "HMAX", "PCOK", "PMTP", "HULU", "ALL4", "ITVX")
    private val webWords = Regex("""(?<![A-Za-z0-9])(WEB[ ._-]?DL|WEB[ ._-]?Rip|WEB)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)

    /**
     * How likely a release is to be the same cut as the stream: 0 = from this service (AMZN on
     * Prime), 1 = from some streaming service (WEB-DL / WEBRip), 2 = anything else (HDTV, Blu-ray,
     * DVD, unknown). TV broadcast rips in particular are often edited differently around ad breaks,
     * so their lines slide a few seconds away from the stream part-way through.
     */
    fun releaseKind(release: String, tags: List<String>): Int = when {
        tags.isNotEmpty() && matches(release, tags) -> 0
        webWords.containsMatchIn(release) || matches(release, streamingTags) -> 1
        else -> 2
    }

    /** Release names or comments that admit to machine translation. */
    private val machineWords = Regex("""machine[ ._-]?translat|auto[ ._-]?translat|google[ ._-]?translat|deepl|\bAI[ ._-]?translat""", RegexOption.IGNORE_CASE)
    fun looksMachine(text: String) = machineWords.containsMatchIn(text)
}
