package uk.garbledmess.subtitleoverlay

import java.text.Normalizer

/** Title helpers for picking the right show from search results. Pure Kotlin, unit-tested. */
object TitleMatch {
    private val stopWords = setOf("the", "a", "an", "and", "of")

    /** Names that video apps put in their metadata instead of the real title. */
    private val genericNames = (KNOWN_APPS.values + listOf(
        "amazon prime video", "prime video", "prime", "amazon", "netflix", "disney plus", "disney+",
        "bbc iplayer", "iplayer", "itvx", "channel 4", "my5", "now", "now tv", "apple tv", "apple tv+",
        "paramount+", "paramount plus", "max", "hbo max", "hulu", "peacock", "youtube", "plex", "kodi",
        "advertisement", "ad", "ads", "sponsored", "trailer", "preview", "loading", "live tv", "live",
    )).map { normalise(it) }.toSet()

    private val genericSquashed by lazy { genericNames.map { it.replace(" ", "") }.toSet() }

    fun normalise(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    fun tokens(s: String): List<String> = normalise(s).split(' ').filter { it.isNotEmpty() && it !in stopWords }

    /** True when a metadata field is just an app or placeholder name, e.g. "Prime Video". */
    fun isGeneric(text: String?, appLabel: String? = null): Boolean {
        if (text.isNullOrBlank()) return true
        val n = normalise(text)
        if (n.isEmpty()) return true
        val squashed = n.replace(" ", "")
        return n in genericNames || squashed in genericSquashed ||
            (appLabel != null && (n == normalise(appLabel) || squashed == normalise(appLabel).replace(" ", "")))
    }

    /**
     * True when every word of [query] appears in [title] (order-free, ignoring "the", punctuation,
     * accents). "Wellington Paranormal" matches "Wellington Paranormal · Cop Ghost" but not
     * "Paranormal Activity".
     */
    fun matches(query: String, title: String): Boolean {
        val q = tokens(query)
        if (q.isEmpty()) return true
        val t = tokens(title).toSet()
        return q.all { it in t }
    }

    /** 0 = exact title, 1 = all words present, 2 = no match. Lower is better. */
    fun rank(query: String, title: String): Int = when {
        tokens(query) == tokens(title) -> 0
        matches(query, title) -> 1
        else -> 2
    }
}
