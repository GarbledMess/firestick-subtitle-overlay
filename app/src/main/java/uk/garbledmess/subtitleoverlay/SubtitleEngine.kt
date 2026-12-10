package uk.garbledmess.subtitleoverlay

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import uk.garbledmess.subtitleoverlay.subtitle.Cue
import uk.garbledmess.subtitleoverlay.subtitle.CueText
import uk.garbledmess.subtitleoverlay.subtitle.CueTrack
import uk.garbledmess.subtitleoverlay.subtitle.RichFilter
import uk.garbledmess.subtitleoverlay.subtitle.Richness
import uk.garbledmess.subtitleoverlay.subtitle.SourceTags
import uk.garbledmess.subtitleoverlay.subtitle.SubtitleParser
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

    /** The followed app and its key right now, and what was playing when [item] was loaded. */
    @Volatile private var nowPlaying = NowPlaying(null, null)
    @Volatile private var loadedFor: NowPlaying? = null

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

    /** What to draw: the active cues (hearing-impaired notes removed if asked) at subtitle time [subtitleMs]. */
    class Display(val cues: List<Cue>, val subtitleMs: Long) {
        val plainText: String get() = cues.joinToString("\n") { it.plainText }.trim()
    }

    private var lastActive: List<Cue>? = null
    private var lastHi = false
    private var lastFiltered: List<Cue> = emptyList()

    /** Cues to display at video position [videoMs], or null when nothing is showing. */
    fun displayAt(videoMs: Long, settings: Settings): Display? {
        val t = track ?: return null
        val st = subtitleTime(videoMs)
        val active = t.activeAt(st)
        if (active.isEmpty()) return null
        val filtered = synchronized(this) {
            if (active != lastActive || settings.hideHearingImpaired != lastHi) {
                lastActive = active; lastHi = settings.hideHearingImpaired
                lastFiltered = if (!settings.hideHearingImpaired) active else active.mapNotNull { c ->
                    val html = CueText.removeHearingImpaired(c.html)
                    val rich = c.rich?.let { RichFilter.removeHearingImpaired(it) }
                    if (html.isBlank() && rich?.hasVisual != true) null else c.copy(html = html, rich = rich)
                }
            }
            lastFiltered
        }
        if (filtered.isEmpty()) return null
        return Display(filtered, st)
    }

    /**
     * Loads library item [id]. Returns false if it doesn't exist, or if [onlyFor] is given and
     * something else is playing by now (an automatic pick that finished after the user switched).
     */
    fun load(id: String, rememberForTitle: Boolean = true, onlyFor: NowPlaying? = null): Boolean {
        val newTrack = Library.loadTrack(id)
        val newItem = Library.get(id) ?: return false
        if (onlyFor != null && onlyFor != nowPlaying) return false
        if (newItem.id != item?.id) syncAnchor = null
        track = newTrack
        item = newItem
        loadedFor = nowPlaying
        if (rememberForTitle) nowPlayingKey?.let { Library.mapTitle(it, id) }
        flash("Subtitles: ${newItem.name}")
        return true
    }

    fun unload() {
        drop()
        flash("Subtitles off")
    }

    private fun drop() {
        syncAnchor = null
        track = null
        item = null
        loadedFor = null
    }

    /**
     * No app is followed any more (its session went away). Subtitles stay loaded: if the same app
     * and title come back they carry on, and anything else drops them in [onNowPlaying].
     */
    fun onNothingFollowed() {
        nowPlaying = NowPlaying(null, null)
    }

    fun setOffset(ms: Long) {
        val id = item?.id ?: return
        item = Library.update(id) { it.copy(offsetMs = ms) }
        flash("Offset ${formatOffset(ms)}")
    }

    /**
     * Sets speed correction by hand. If the subtitles have been synced (offset not 0), keep the line
     * that should be showing at [videoMs] where it is, so picking a correction mid-episode doesn't
     * throw away that sync; otherwise the correction counts from the start of the video.
     */
    fun setTimeScale(scale: Double, videoMs: Long? = null) {
        val id = item?.id ?: return
        val keepAt = videoMs?.takeIf { offsetMs != 0L }
        val offset = keepAt?.let { SyncMath.offsetFor(it, subtitleTime(it), scale) } ?: offsetMs
        item = Library.update(id) { it.copy(timeScale = scale, offsetMs = offset) }
        flash("Speed correction ×%.4f".format(scale))
    }

    /**
     * The first tap-to-sync point for the loaded subtitles: video position and the line's subtitle
     * time. It records where a line really is, so it stays valid when the offset or speed is
     * changed by hand; it is forgotten only when other subtitles are loaded.
     */
    @Volatile private var syncAnchor: Pair<Long, Long>? = null

    /**
     * Makes cue [index] start right now (tap a line on the phone when you hear it). Two taps at
     * least [SyncMath.MIN_SPAN_MS] apart also set the speed correction, which fixes subtitles that
     * slowly slide out of sync (a file made for a different frame rate).
     */
    @Synchronized fun syncCueToNow(index: Int, videoMs: Long) {
        val cue = track?.cues?.getOrNull(index) ?: return
        val id = item?.id ?: return
        val anchor = syncAnchor
        val scale = anchor?.let { SyncMath.scaleFrom(it.first, it.second, videoMs, cue.startMs) }
        if (anchor == null) syncAnchor = videoMs to cue.startMs
        if (scale == null) {
            setOffset(SyncMath.offsetFor(videoMs, cue.startMs, timeScale))
            return
        }
        val offset = SyncMath.offsetFor(videoMs, cue.startMs, scale)
        val changed = kotlin.math.abs(scale - timeScale) > 1e-9
        item = Library.update(id) { it.copy(offsetMs = offset, timeScale = scale) }
        flash("Offset ${formatOffset(offset)}" + if (changed) " · speed ×%.4f".format(scale) else "")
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
        val now = NowPlaying(packageName, key)
        if (now == nowPlaying) return
        nowPlaying = now
        nowPlayingKey = key
        nowPlayingQuery = if (title != null || subtitle != null) buildQuery(title, subtitle, Settings.current, label, packageName) else null
        // Never carry subtitles over to another app or another title (or one we can't identify):
        // they would run on the wrong show's clock.
        val loaded = item
        var dropped = false
        if (loaded != null) {
            if (!NowPlayingRules.keepLoaded(loadedFor, now)) {
                drop()
                dropped = true
            } else if (loadedFor?.key != key) {
                // Picked by hand before the app said what was playing: remember it for this title.
                key?.let { Library.mapTitle(it, loaded.id) }
                loadedFor = now
            }
        }
        if (key == null) {
            if (dropped) flash("Subtitles off · couldn't tell what ${label ?: "this app"} is playing", 5000)
            else if (packageName != null && item == null && Settings.current.autoSearch != "off") flash("Couldn't tell what's playing · search on your phone", 5000)
            return
        }
        if (dropped) flash("Subtitles off · new title")
        worker.execute {
            if (nowPlayingQuery == null && TitleLookup.isAmazonId(mediaId)) {
                TitleLookup.lookup(mediaId!!)?.let { f ->
                    if (nowPlayingKey == key) {
                        val q = buildQuery(f.title, null, Settings.current, label, packageName)
                        nowPlayingQuery = q.copy(season = f.season ?: q.season, episode = f.episode ?: q.episode)
                    }
                }
            }
            if (nowPlaying == now) autoForTitle(key, now)
        }
    }

    private fun autoForTitle(key: String, now: NowPlaying) {
        val s = Settings.current
        try {
            if (s.autoLoad) {
                Library.idForTitle(key)?.let { id ->
                    if (item?.id != id) load(id, rememberForTitle = false, onlyFor = now)
                    return
                }
            }
            // A new title with no remembered subtitle: the previous episode's subtitles were
            // already dropped in onNowPlaying unless they were picked for this title.
            if (item != null) return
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
                if (autoDownload(results, q, key, now)) flash("Auto-loaded: ${item?.name}")
                else if (nowPlaying == now) flash("Couldn't download any of ${results.size} subtitles · try on your phone", 5000)
            } else if (results.isNotEmpty()) {
                flash("${results.size} subtitles found · pick one on your phone", 5000)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Auto subtitle failed", e)
            AppState.lastError = "Auto subtitles: ${e.message}"
        }
    }

    private class Candidate(val result: SearchResult, val name: String, val bytes: ByteArray, val score: Richness.Score)

    /** Downloads [r] and scores how much styling its best-matching file actually uses. Null if it fails. */
    private fun fetchCandidate(r: SearchResult, q: SearchQuery): Candidate? = try {
        val (name, bytes) = SearchState.provider(r.source).download(r, Settings.current)
        val entries = TextDecoding.extract(name, bytes)
        val entry = TextDecoding.pickBest(entries, r.season ?: q.season, r.episode ?: q.episode) ?: entries.first()
        val cues = SubtitleParser.parseBytes(entry.bytes, null, SearchState.normaliseLang(r.language)).parsed.cues
        if (cues.size < 5) null else Candidate(r, name, bytes, Richness.score(cues))
    } catch (e: Exception) {
        Log.w(TAG, "Candidate ${r.release} failed", e)
        null
    }

    /**
     * Automatic pick: among the results that are equally good matches (same title, made by a
     * person, same language, right episode), download a few and keep the one that uses the
     * most styling: colours, positions, split lines. SubDL downloads are free so up to four are
     * compared; OpenSubtitles counts against a daily allowance, so at most two. If every
     * download in that group fails, the next results are tried one at a time.
     */
    private fun autoDownload(results: List<SearchResult>, q: SearchQuery, key: String, now: NowPlaying): Boolean {
        val first = results.first()
        val tier = results.filter { SearchState.sameTier(q, first, it) }
        val picks = tier.filter { it.source == SubdlProvider.id }.take(4) + tier.filter { it.source == OpenSubtitlesProvider.id }.take(2)
        val ordered = tier.filter { it in picks }.take(5)
        val got = ArrayList<Candidate>()
        for (r in ordered) {
            if (nowPlaying != now) return false
            fetchCandidate(r, q)?.let { got.add(it) }
        }
        var chosen = got.getOrNull(Richness.pickBest(got.map { it.score }))
        if (chosen == null) {
            for (r in results.filterNot { it in ordered }.take(4)) {
                if (nowPlaying != now) return false
                chosen = fetchCandidate(r, q) ?: continue
                break
            }
        }
        val c = chosen ?: return false
        if (nowPlaying != now) return false
        val provider = SearchState.provider(c.result.source)
        val items = Library.add(
            c.name, c.bytes, source = provider.label, language = SearchState.normaliseLang(c.result.language),
            season = c.result.season ?: q.season, episode = c.result.episode ?: q.episode,
        )
        lastAutoPick = "${c.result.release} · ${c.score.features.joinToString(", ").ifEmpty { "plain text" }}" +
            if (got.size > 1) " (best of ${got.size})" else ""
        return load(items.first().id, onlyFor = now)
    }

    /** Why the last automatic download was chosen, for the phone page's diagnostics. */
    @Volatile var lastAutoPick: String? = null
        private set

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
    fun buildQuery(title: String?, subtitle: String?, s: Settings, appLabel: String? = null, packageName: String? = null): SearchQuery {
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
        return SearchQuery(name, season, episode, s.languages.split(',').map { it.trim() }.filter { it.isNotEmpty() }, SourceTags.forPackage(packageName))
    }

    fun formatOffset(ms: Long): String = (if (ms >= 0) "+" else "−") + "%.1f s".format(kotlin.math.abs(ms) / 1000.0)

    fun statusJson(videoMs: Long?): JSONObject = JSONObject().apply {
        put("item", item?.toJson() ?: JSONObject.NULL)
        put("offsetMs", offsetMs)
        put("timeScale", timeScale)
        put("subtitleTimeMs", videoMs?.let { p -> subtitleTime(p) } ?: JSONObject.NULL)
        put("currentText", videoMs?.let { p -> displayAt(p, Settings.current)?.plainText } ?: JSONObject.NULL)
        put("nowPlayingKey", nowPlayingKey ?: JSONObject.NULL)
        put("lastAutoPick", lastAutoPick ?: JSONObject.NULL)
        put("titleLookup", TitleLookup.lastResult ?: JSONObject.NULL)
        put("suggestedQuery", nowPlayingQuery?.let { q ->
            JSONObject().put("query", q.query).put("season", q.season ?: JSONObject.NULL).put("episode", q.episode ?: JSONObject.NULL)
        } ?: JSONObject.NULL)
    }
}
