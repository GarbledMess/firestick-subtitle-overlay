package uk.garbledmess.subtitleoverlay

import org.json.JSONArray
import org.json.JSONObject
import uk.garbledmess.subtitleoverlay.subtitle.SourceTags

/** One search hit from an online subtitle source. */
data class SearchResult(
    val source: String,
    /** Source-specific id used to download (OpenSubtitles file_id, SubDL url path). */
    val ref: String,
    val title: String,
    /** The show or film name alone, used to check the result is for the right title. */
    val showTitle: String = title,
    val release: String,
    val language: String,
    val season: Int?,
    val episode: Int?,
    val hearingImpaired: Boolean,
    val downloads: Int,
    /** Machine or AI translated: used only when nothing else fits. */
    val machine: Boolean = false,
    /** OpenSubtitles "trusted" uploader. */
    val trusted: Boolean = false,
    /** User rating 0..10 and how many votes it has. */
    val rating: Double = 0.0,
    val votes: Int = 0,
) {
    fun toJson() = JSONObject().apply {
        put("source", source); put("title", title); put("release", release); put("language", language)
        put("season", season ?: JSONObject.NULL); put("episode", episode ?: JSONObject.NULL)
        put("hearingImpaired", hearingImpaired); put("downloads", downloads)
        put("machine", machine); put("trusted", trusted)
    }
}

data class SearchQuery(
    val query: String,
    val season: Int?,
    val episode: Int?,
    val languages: List<String>,
    /** Release tags of the app that's playing (AMZN for Prime...), preferred because they sync. */
    val sourceTags: List<String> = emptyList(),
)

interface SubtitleProvider {
    val id: String
    val label: String
    fun isConfigured(s: Settings): Boolean
    fun search(q: SearchQuery, s: Settings): List<SearchResult>
    /** Returns (file name, bytes). Bytes may be a zip. */
    fun download(r: SearchResult, s: Settings): Pair<String, ByteArray>
}

/**
 * OpenSubtitles.com REST API (https://api.opensubtitles.com/api/v1).
 * Needs a free API key ("consumer") from opensubtitles.com. Search works with the key alone;
 * downloads count against a daily quota, which is higher when logged in with a free account.
 */
object OpenSubtitlesProvider : SubtitleProvider {
    override val id = "opensubtitles"
    override val label = "OpenSubtitles.com"
    private const val API = "https://api.opensubtitles.com/api/v1"

    @Volatile private var token: String? = null
    @Volatile private var tokenFor: String? = null
    @Volatile private var baseUrl: String = API
    @Volatile var remainingDownloads: Int? = null
        private set

    override fun isConfigured(s: Settings) = s.openSubtitlesApiKey.isNotEmpty()

    private fun headers(s: Settings, auth: Boolean) = buildMap {
        put("Api-Key", s.openSubtitlesApiKey)
        put("Accept", "application/json")
        if (auth) token?.let { put("Authorization", "Bearer $it") }
    }

    private fun ensureLogin(s: Settings) {
        if (s.openSubtitlesUsername.isEmpty() || s.openSubtitlesPassword.isEmpty()) { token = null; return }
        val who = s.openSubtitlesUsername + ":" + s.openSubtitlesPassword.hashCode()
        if (token != null && tokenFor == who) return
        val body = JSONObject().put("username", s.openSubtitlesUsername).put("password", s.openSubtitlesPassword)
        val resp = JSONObject(String(Http.request(
            "$API/login", "POST", headers(s, false) + ("Content-Type" to "application/json"),
            body.toString().toByteArray(),
        )))
        token = resp.optString("token").takeIf { it.isNotEmpty() }
        tokenFor = who
        resp.optString("base_url").takeIf { it.isNotEmpty() }?.let { baseUrl = "https://$it/api/v1" }
    }

    /** A show or film in OpenSubtitles' catalogue. */
    private data class Feature(val title: String, val type: String, val imdbId: Long?, val year: Int?)

    /**
     * Looks the title up in the catalogue first (GET /features), so the subtitle search can ask
     * for that exact show by IMDb id instead of a loose text match.
     */
    private fun findFeature(q: SearchQuery, s: Settings): Feature? {
        val url = "$API/features?" + Http.query(mapOf("query" to q.query.lowercase()))
        val data = JSONObject(String(Http.request(url, headers = headers(s, false)))).optJSONArray("data") ?: return null
        val found = ArrayList<Feature>()
        for (i in 0 until data.length()) {
            val a = data.getJSONObject(i).optJSONObject("attributes") ?: continue
            val type = a.optString("feature_type").lowercase()
            if (type == "episode") continue
            found.add(Feature(
                title = a.optString("title"),
                type = type,
                imdbId = a.optString("imdb_id").toLongOrNull()?.takeIf { it > 0 },
                year = a.optString("year").toIntOrNull(),
            ))
        }
        val wantShow = q.season != null
        return found
            .filter { it.imdbId != null && TitleMatch.rank(q.query, it.title) < 2 }
            .minWithOrNull(compareBy(
                { TitleMatch.rank(q.query, it.title) },
                { if ((it.type == "tvshow") == wantShow) 0 else 1 },
            ))
    }

    override fun search(q: SearchQuery, s: Settings): List<SearchResult> {
        val feature = try { findFeature(q, s) } catch (_: Exception) { null }
        val params = linkedMapOf<String, Any?>(
            "season_number" to q.season,
            "episode_number" to q.episode,
            "languages" to q.languages.joinToString(",").lowercase(),
            // Ask for machine/AI translations too; they're ranked last, so they're only used
            // when nothing made by a person exists.
            "ai_translated" to "include",
            "machine_translated" to "include",
        )
        when {
            feature?.type == "tvshow" -> params["parent_imdb_id"] = feature.imdbId
            feature != null -> params["imdb_id"] = feature.imdbId
            else -> params["query"] = q.query.lowercase()
        }
        val url = "$API/subtitles?" + Http.query(params.toSortedMap())
        val json = JSONObject(String(Http.request(url, headers = headers(s, false))))
        val data = json.optJSONArray("data") ?: JSONArray()
        val out = ArrayList<SearchResult>()
        for (i in 0 until data.length()) {
            val a = data.getJSONObject(i).optJSONObject("attributes") ?: continue
            val file = a.optJSONArray("files")?.optJSONObject(0) ?: continue
            val fd = a.optJSONObject("feature_details")
            val parent = fd?.optString("parent_title")?.takeIf { it.isNotEmpty() && it != "null" }
            val ft = fd?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" }
            val show = feature?.title ?: parent ?: ft ?: a.optString("release")
            out.add(SearchResult(
                source = id,
                ref = file.optLong("file_id").toString(),
                title = listOfNotNull(parent, ft).distinct().joinToString(" · ").ifEmpty { a.optString("release") },
                showTitle = show,
                release = a.optString("release").ifEmpty { file.optString("file_name") },
                language = a.optString("language"),
                season = fd?.optInt("season_number")?.takeIf { it > 0 },
                episode = fd?.optInt("episode_number")?.takeIf { it > 0 },
                hearingImpaired = a.optBoolean("hearing_impaired"),
                downloads = a.optInt("download_count"),
                machine = a.optBoolean("ai_translated") || a.optBoolean("machine_translated") ||
                    SourceTags.looksMachine(a.optString("release") + " " + a.optString("comments")),
                trusted = a.optBoolean("from_trusted"),
                rating = a.optDouble("ratings", 0.0).takeUnless { it.isNaN() } ?: 0.0,
                votes = a.optInt("votes"),
            ))
        }
        return out
    }

    override fun download(r: SearchResult, s: Settings): Pair<String, ByteArray> {
        ensureLogin(s)
        val body = JSONObject().put("file_id", r.ref.toLong())
        val resp = JSONObject(String(Http.request(
            "$baseUrl/download", "POST", headers(s, true) + ("Content-Type" to "application/json"),
            body.toString().toByteArray(),
        )))
        if (resp.has("remaining")) remainingDownloads = resp.optInt("remaining")
        val link = resp.optString("link").takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException(resp.optString("message", "No download link returned"))
        val name = resp.optString("file_name").ifEmpty { "${r.release}.srt" }
        return name to Http.request(link)
    }
}

/**
 * SubDL (https://subdl.com). Needs a free API key from your subdl.com account.
 * Downloads are zip files from dl.subdl.com. The response field names used here come from
 * SubDL's API page and community clients; they haven't been checked against a live response.
 */
object SubdlProvider : SubtitleProvider {
    override val id = "subdl"
    override val label = "SubDL"
    private const val API = "https://api.subdl.com/api/v1/subtitles"
    private const val DL = "https://dl.subdl.com"

    override fun isConfigured(s: Settings) = s.subdlApiKey.isNotEmpty()

    override fun search(q: SearchQuery, s: Settings): List<SearchResult> {
        val url = API + "?" + Http.query(mapOf(
            "api_key" to s.subdlApiKey,
            "film_name" to q.query,
            "type" to if (q.season != null) "tv" else null,
            "season_number" to q.season,
            "episode_number" to q.episode,
            "languages" to q.languages.joinToString(",").uppercase(),
            "subs_per_page" to 30,
        ))
        val json = JSONObject(String(Http.request(url, headers = mapOf("Accept" to "application/json"))))
        if (!json.optBoolean("status", true)) throw IllegalStateException(json.optString("error", "SubDL error"))
        val subs = json.optJSONArray("subtitles") ?: JSONArray()
        val title = json.optJSONArray("results")?.optJSONObject(0)?.optString("name") ?: q.query
        val out = ArrayList<SearchResult>()
        for (i in 0 until subs.length()) {
            val o = subs.getJSONObject(i)
            val path = o.optString("url").takeIf { it.isNotEmpty() } ?: continue
            out.add(SearchResult(
                source = id,
                ref = path,
                title = title,
                showTitle = title,
                release = o.optString("release_name").ifEmpty { o.optString("name") },
                language = o.optString("lang").ifEmpty { o.optString("language") },
                season = o.optInt("season", 0).takeIf { it > 0 },
                episode = o.optInt("episode", 0).takeIf { it > 0 },
                hearingImpaired = o.optBoolean("hi", false),
                downloads = o.optInt("downloads", 0),
                machine = SourceTags.looksMachine(o.optString("release_name") + " " + o.optString("comment")),
            ))
        }
        return out
    }

    override fun download(r: SearchResult, s: Settings): Pair<String, ByteArray> {
        val url = if (r.ref.startsWith("http")) r.ref else DL + (if (r.ref.startsWith("/")) "" else "/") + r.ref
        return (r.release.ifEmpty { "subdl" } + ".zip") to Http.request(url)
    }
}

/** Runs searches across configured providers and keeps the latest results for the phone page. */
object SearchState {
    val providers: List<SubtitleProvider> = listOf(OpenSubtitlesProvider, SubdlProvider)

    @Volatile var running = false
        private set
    @Volatile var lastQuery: SearchQuery? = null
        private set
    @Volatile var results: List<SearchResult> = emptyList()
        private set
    @Volatile var errors: List<String> = emptyList()
        private set
    @Volatile var trigger: String = ""
        private set

    /**
     * Blocking search. Results are ranked: right title, made by a person (machine translations
     * last), preferred language, right episode, same streaming source, HI preference, trusted
     * uploader, rating, then downloads.
     */
    fun search(q: SearchQuery, s: Settings, why: String): List<SearchResult> {
        val configured = providers.filter { it.isConfigured(s) }
        if (configured.isEmpty()) {
            errors = listOf("No online source configured. Add an OpenSubtitles or SubDL API key in Settings.")
            results = emptyList(); lastQuery = q; trigger = why
            return emptyList()
        }
        running = true; lastQuery = q; trigger = why
        val all = ArrayList<SearchResult>()
        val errs = ArrayList<String>()
        try {
            for (p in configured) {
                try { all.addAll(p.search(q, s)) } catch (e: Exception) { errs.add("${p.label}: ${e.message}") }
            }
        } finally {
            running = false
        }
        // Drop hits for other titles ("Paranormal Activity" for "Wellington Paranormal"). If
        // nothing matches, a manual search still shows everything; automatic downloads never do.
        val matching = all.filter { TitleMatch.matches(q.query, it.showTitle) || TitleMatch.matches(q.query, it.title) }
        val pool = if (matching.isNotEmpty() || why == "auto") matching else all
        if (matching.isEmpty() && all.isNotEmpty()) errs.add("None of the results are titled \"${q.query}\". Showing them anyway.".takeIf { why != "auto" } ?: "No results for \"${q.query}\" (others ignored).")
        val ranked = pool.sortedWith(
            compareBy<SearchResult>(
                *tierKeys(q),
                { if (it.hearingImpaired == s.preferHearingImpaired) 0 else 1 },
                { if (it.trusted) 0 else 1 },
                // Only trust a rating with a few votes behind it.
                { if (it.votes >= 3) -it.rating else 0.0 },
                { -it.downloads },
            )
        )
        results = ranked; errors = errs
        return ranked
    }

    /**
     * The ranking keys that make one result clearly better than another. Results that tie on
     * all of these are equally good matches, so auto-download compares their actual styling.
     */
    fun tierKeys(q: SearchQuery): Array<(SearchResult) -> Comparable<*>?> {
        val langs = q.languages.map { it.lowercase() }
        return arrayOf(
            { TitleMatch.rank(q.query, it.showTitle) },
            { if (it.machine) 1 else 0 },
            { langs.indexOf(normaliseLang(it.language)).let { i -> if (i < 0) 99 else i } },
            { if (q.episode != null && it.episode != null && it.episode != q.episode) 1 else 0 },
            // Same cut as the stream before styling: a rich file that drifts is worse than a plain one that doesn't.
            { SourceTags.releaseKind(it.release, q.sourceTags) },
        )
    }

    fun sameTier(q: SearchQuery, a: SearchResult, b: SearchResult) = tierKeys(q).all { k -> k(a) == k(b) }

    fun provider(id: String) = providers.first { it.id == id }

    /** SubDL returns names like "English"; map the common ones to ISO codes. */
    fun normaliseLang(l: String): String {
        val v = l.lowercase().trim()
        if (v.length == 2) return v
        return mapOf(
            "english" to "en", "french" to "fr", "german" to "de", "spanish" to "es", "italian" to "it",
            "portuguese" to "pt", "dutch" to "nl", "polish" to "pl", "russian" to "ru", "swedish" to "sv",
            "norwegian" to "no", "danish" to "da", "finnish" to "fi", "greek" to "el", "turkish" to "tr",
            "arabic" to "ar", "hebrew" to "he", "japanese" to "ja", "korean" to "ko", "chinese" to "zh",
            "czech" to "cs", "hungarian" to "hu", "romanian" to "ro", "ukrainian" to "uk",
        )[v] ?: v
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("running", running)
        put("trigger", trigger)
        put("query", lastQuery?.let {
            JSONObject().put("query", it.query).put("season", it.season ?: JSONObject.NULL)
                .put("episode", it.episode ?: JSONObject.NULL).put("languages", JSONArray(it.languages))
        } ?: JSONObject.NULL)
        put("results", JSONArray().apply { results.take(40).forEach { put(it.toJson()) } })
        put("errors", JSONArray(errors))
        put("openSubtitlesRemaining", OpenSubtitlesProvider.remainingDownloads ?: JSONObject.NULL)
    }
}
