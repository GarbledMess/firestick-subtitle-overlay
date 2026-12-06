package uk.garbledmess.subtitleoverlay

import java.util.concurrent.ConcurrentHashMap

/**
 * Prime Video publishes no title in its media session, only an Amazon video id
 * ("amzn1.dv.gti.…"). This looks the id up on Prime Video's public detail page and reads the
 * page title. Best effort: the page layout is Amazon's and can change without notice.
 */
object TitleLookup {
    data class Found(val title: String, val season: Int?, val episode: Int?, val source: String)

    private val cache = ConcurrentHashMap<String, Found>()
    private val failed = ConcurrentHashMap<String, String>()
    @Volatile var lastResult: String? = null
        private set

    fun isAmazonId(id: String?) = id != null && id.startsWith("amzn1.dv.gti.")

    /** Blocking. Returns null if the id can't be resolved. */
    fun lookup(id: String): Found? {
        cache[id]?.let { return it }
        if (failed.containsKey(id)) return null
        val urls = listOf(
            "https://www.primevideo.com/detail/$id/",
            "https://www.amazon.co.uk/gp/video/detail/$id/",
            "https://www.amazon.com/gp/video/detail/$id/",
        )
        val errors = ArrayList<String>()
        for (u in urls) {
            try {
                val html = String(Http.request(u, headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36",
                    "Accept" to "text/html",
                    "Accept-Language" to "en-GB,en;q=0.9",
                ), maxBytes = 5_000_000))
                val f = parse(html, id, u)
                if (f != null) {
                    cache[id] = f
                    lastResult = "Found \"${f.title}\"" + (f.season?.let { " S$it" } ?: "") + (f.episode?.let { "E$it" } ?: "") + " from ${f.source}"
                    return f
                }
                errors.add("$u: no title in page")
            } catch (e: Exception) {
                errors.add("$u: ${e.message?.take(80)}")
            }
        }
        failed[id] = errors.joinToString("; ")
        lastResult = "Couldn't look up $id (${errors.joinToString("; ")})"
        return null
    }

    private val titleRegexes = listOf(
        Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:title["']""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+name=["']title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE),
    )

    /** Pulls the show name (and season, and the episode if the page lists this id) from a detail page. */
    fun parse(html: String, id: String, source: String): Found? {
        val raw = titleRegexes.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) } ?: return null
        var t = decode(raw).trim()
        // "Watch Wellington Paranormal - Season 1 | Prime Video", "Prime Video: Wellington Paranormal - Season 1",
        // "Amazon.co.uk: Watch Wellington Paranormal - Season 1 | Prime Video"
        t = t.replace(Regex("""^(Amazon\.[a-z.]+|Prime Video)\s*:\s*""", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("""\s*[|\-–]\s*(Prime Video|Amazon\.[a-z.]+|Amazon).*$""", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("""^Watch\s+""", RegexOption.IGNORE_CASE), "")
        var season: Int? = null
        Regex("""\s*[-–:,]?\s*(?:Season|Series|Staffel|Saison|Temporada)\s+(\d{1,2})\s*$""", RegexOption.IGNORE_CASE).find(t)?.let {
            season = it.groupValues[1].toInt(); t = t.removeRange(it.range)
        }
        t = t.trim().trimEnd('-', '–', ':', ',').trim()
        if (t.isEmpty() || TitleMatch.isGeneric(t)) return null
        return Found(t, season, episodeFor(html, id), source.substringAfter("//").substringBefore('/'))
    }

    /** Finds "Episode 3" / "S1 E3" / "episodeNumber":3 shortly after this id in the page, if present. */
    fun episodeFor(html: String, id: String): Int? {
        var from = 0
        while (true) {
            val i = html.indexOf(id, from)
            if (i < 0) return null
            val window = html.substring(i, minOf(html.length, i + 1500))
            Regex(""""episodeNumber"\s*:\s*"?(\d{1,3})""").find(window)?.let { return it.groupValues[1].toInt() }
            Regex("""\bS\d{1,2}\s*E(\d{1,3})\b""").find(window)?.let { return it.groupValues[1].toInt() }
            Regex("""\bEpisode\s+(\d{1,3})\b""", RegexOption.IGNORE_CASE).find(window)?.let { return it.groupValues[1].toInt() }
            from = i + id.length
        }
    }

    private fun decode(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toInt().toChar().toString() }
}
