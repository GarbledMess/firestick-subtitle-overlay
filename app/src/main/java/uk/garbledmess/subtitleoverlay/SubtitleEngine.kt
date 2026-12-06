package uk.garbledmess.subtitleoverlay

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import uk.garbledmess.subtitleoverlay.subtitle.Cue
import uk.garbledmess.subtitleoverlay.subtitle.CueText
import uk.garbledmess.subtitleoverlay.subtitle.CueTrack
import uk.garbledmess.subtitleoverlay.subtitle.TextDecoding
import java.util.concurrent.Executors

/**
 * The loaded subtitle track and its timing, plus the automation that reacts to the followed
 * app's now-playing metadata (auto-load / auto-search).
 *
 * Timing: subtitle time = (video position − offset) × timeScale.
 * A positive offset makes subtitles appear later.
 */
object SubtitleEngine {
    private const val TAG = "SubtitleEngine"
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile var track: CueTrack? = null
        private set
    @Volatile var item: Library.Item? = null
        private set

    /** Current now-playing key (app + metadata), and what we derived from it. */
    @Volatile var nowPlayingKey: String? = null
        private set
    @Volatile var nowPlayingQuery: SearchQuery? = null
        private set

    /** A short message shown on the TV for a moment (e.g. "Offset +1.5 s"). */
    @Volatile var flashText: String? = null
        private set
    @Volatile var flashUntil: Long = 0
        private set

    fun flash(text: String, ms: Long = 2500) {
        flashText = text
        flashUntil = SystemClock.elapsedRealtime() + ms
    }

    val offsetMs: Long get() = item?.offsetMs ?: 0
    val timeScale: Double get() = item?.timeScale ?: 1.0

    fun subtitleTime(videoMs: Long): Long = ((videoMs - offsetMs) * timeScale).toLong()

    /** HTML to display at video position [videoMs], and whether it should go at the top. */
    fun displayAt(videoMs: Long, settings: Settings): Pair<String, Boolean>? {
        val t = track ?: return null
        val cues = t.activeAt(subtitleTime(videoMs))
        if (cues.isEmpty()) return null
        var html = cues.joinToString("<br>") { it.html }
        if (settings.hideHearingImpaired) html = CueText.removeHearingImpaired(html)
        if (html.isBlank()) return null
        return html to cues.any { it.top }
    }

    fun load(id: String, rememberForTitle: Boolean = true) {
        val newTrack = Library.loadTrack(id)
        val newItem = Library.get(id) ?: return
        track = newTrack
        item = newItem
        if (rememberForTitle) nowPlayingKey?.let { Library.mapTitle(it, id) }
        flash("Subtitles: ${newItem.name}")
    }

    fun unload() {
        track = null
        item = null
        flash("Subtitles off")
    }

    fun setOffset(ms: Long) {
        val id = item?.id ?: return
        item = Library.update(id) { it.copy(offsetMs = ms) }
        flash("Offset ${formatOffset(ms)}")
    }

    fun setTimeScale(scale: Double) {
        val id = item?.id ?: return
        item = Library.update(id) { it.copy(timeScale = scale) }
        flash("Speed correction ×%.4f".format(scale))
    }

    /** Makes cue [index] start right now (tap a line on the phone when you hear it). */
    fun syncCueToNow(index: Int, videoMs: Long) {
        val cue = track?.cues?.getOrNull(index) ?: return
        setOffset(videoMs - (cue.startMs / timeScale).toLong())
    }

    /** Cues around the current position, for the phone page's tap-to-sync list. */
    fun cuesAround(videoMs: Long, before: Int = 4, after: Int = 8): JSONArray {
        val t = track ?: return JSONArray()
        val st = subtitleTime(videoMs)
        val idx = t.lastStartingAtOrBefore(st)
        val from = (idx - before + 1).coerceAtLeast(0)
        val to = (idx + after).coerceAtMost(t.size - 1)
        val arr = JSONArray()
        for (i in from..to) {
            val c: Cue = t.cues[i]
            arr.put(JSONObject().apply {
                put("index", i)
                put("startMs", c.startMs)
                // Where this cue lands on the video's clock with the current offset.
                put("videoMs", (c.startMs / timeScale).toLong() + offsetMs)
                put("text", c.plainText)
                put("active", st >= c.startMs && st < c.endMs)
            })
        }
        return arr
    }

    // ------------------------------------------------------------ automation

    /** Called (on any thread) when the followed app's metadata changes. */
    fun onNowPlaying(packageName: String?, rawTitle: String?, rawSubtitle: String?, mediaId: String? = null) {
        // Some apps report only their own name ("Prime Video") as the title. Treat that as no
        // title at all: no search, and no remembered subtitle keyed by the app name (earlier
        // versions saved one, which made every show reload the same wrong file).
        val label = packageName?.let { AppState.mediaLabel?.takeIf { l -> l.isNotEmpty() } ?: KNOWN_APPS[it] }
        val title = rawTitle?.takeUnless { TitleMatch.isGeneric(it, label) }
        val subtitle = rawSubtitle?.takeUnless { TitleMatch.isGeneric(it, label) }
        // No usable title (Prime): key on the app's own video id so a manual pick is remembered
        // for that exact video, and try to look the id up to get a name to search for.
        val key = titleKey(packageName, title, subtitle)
            ?: mediaId?.let { "${packageName ?: "?"} | id:$it" }
        if (key == nowPlayingKey) return
        nowPlayingKey = key
        nowPlayingQuery = if (title != null || subtitle != null) buildQuery(title, subtitle, Settings.current, label) else null
        if (key == null) return
        worker.execute {
            if (nowPlayingQuery == null && TitleLookup.isAmazonId(mediaId)) {
                TitleLookup.lookup(mediaId!!)?.let { f ->
                    if (nowPlayingKey == key) {
                        val q = buildQuery(f.title, null, Settings.current, label)
                        nowPlayingQuery = q.copy(season = f.season ?: q.season, episode = f.episode ?: q.episode)
                    }
                }
            }
            if (nowPlayingKey == key) autoForTitle(key)
        }
    }

    private fun autoForTitle(key: String) {
        val s = Settings.current
        try {
            if (s.autoLoad) {
                Library.idForTitle(key)?.let { id ->
                    if (item?.id != id) load(id, rememberForTitle = false)
                    return
                }
            }
            // A new title with no remembered subtitle: drop the previous episode's subtitles.
            if (item != null) { track = null; item = null }
            val q = nowPlayingQuery
            if (q == null || q.query.isBlank()) {
                if (s.autoSearch != "off") flash("Couldn't tell what's playing · search on your phone", 5000)
                return
            }
            if (s.autoSearch == "off") return
            val results = SearchState.search(q, s, "auto")
            // A show with no known episode number: don't guess which episode to download.
            val sureEnough = q.season == null || q.episode != null
            if (s.autoSearch == "download" && sureEnough && results.isNotEmpty()) {
                downloadResult(results.first(), q)
                flash("Auto-loaded: ${item?.name}")
            } else if (results.isNotEmpty()) {
                flash("${results.size} subtitles found · pick one on your phone", 5000)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Auto subtitle failed", e)
            AppState.lastError = "Auto subtitles: ${e.message}"
        }
    }

    /** Downloads a search result into the library and loads it. Blocking. */
    fun downloadResult(r: SearchResult, q: SearchQuery? = SearchState.lastQuery): Library.Item {
        val provider = SearchState.provider(r.source)
        val (name, bytes) = provider.download(r, Settings.current)
        val items = Library.add(
            name, bytes, source = provider.label, language = SearchState.normaliseLang(r.language),
            season = r.season ?: q?.season, episode = r.episode ?: q?.episode,
        )
        load(items.first().id)
        return items.first()
    }

    /** "package | title | subtitle": remembered subtitles are per app and per episode. */
    fun titleKey(packageName: String?, title: String?, subtitle: String?): String? {
        val parts = listOfNotNull(title, subtitle).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return if (parts.isEmpty()) null else (listOf(packageName ?: "?") + parts).joinToString(" | ")
    }

    private val seasonEpisodeText = listOf(
        Regex("""[Ss](?:eason)?\s*(\d{1,2})\s*[,:.\-]?\s*[Ee](?:p(?:isode)?)?\.?\s*(\d{1,3})"""),
        Regex("""(\d{1,2})x(\d{1,3})"""),
    )

    /**
     * Builds a search from the app's metadata. Apps differ in what they put in
     * title/subtitle (not yet checked for any app), so this looks for "S1 E3" / "Season 1, Episode 3" in either field and
     * uses the remaining text as the show name. The query can be edited on the phone.
     */
    fun buildQuery(title: String?, subtitle: String?, s: Settings, appLabel: String? = null): SearchQuery {
        var season: Int? = null
        var episode: Int? = null
        // Some apps put their own name ("Prime Video") in the title; never search for that.
        val fields = listOf(title, subtitle).filterNot { TitleMatch.isGeneric(it, appLabel) }.filterNotNull()
        for (f in fields) for (r in seasonEpisodeText) {
            if (season != null) break
            r.find(f)?.let { season = it.groupValues[1].toInt(); episode = it.groupValues[2].toInt() }
        }
        if (season == null) fields.firstNotNullOfOrNull { TextDecoding.seasonEpisode(it) }?.let { season = it.first; episode = it.second }
        var name = fields.firstOrNull() ?: ""
        for (r in seasonEpisodeText) name = name.replace(r, "")
        name = name.replace(Regex("""\s*[-:–|·]\s*$"""), "").replace(Regex("""\s{2,}"""), " ").trim()
        return SearchQuery(name, season, episode, s.languages.split(',').map { it.trim() }.filter { it.isNotEmpty() })
    }

    fun formatOffset(ms: Long): String = (if (ms >= 0) "+" else "−") + "%.1f s".format(kotlin.math.abs(ms) / 1000.0)

    fun statusJson(videoMs: Long?): JSONObject = JSONObject().apply {
        put("item", item?.toJson() ?: JSONObject.NULL)
        put("offsetMs", offsetMs)
        put("timeScale", timeScale)
        put("subtitleTimeMs", videoMs?.let { p -> subtitleTime(p) } ?: JSONObject.NULL)
        put("currentText", videoMs?.let { p -> displayAt(p, Settings.current)?.first?.let(CueText::toPlain) } ?: JSONObject.NULL)
        put("nowPlayingKey", nowPlayingKey ?: JSONObject.NULL)
        put("titleLookup", TitleLookup.lastResult ?: JSONObject.NULL)
        put("suggestedQuery", nowPlayingQuery?.let { q ->
            JSONObject().put("query", q.query).put("season", q.season ?: JSONObject.NULL).put("episode", q.episode ?: JSONObject.NULL)
        } ?: JSONObject.NULL)
    }
}
