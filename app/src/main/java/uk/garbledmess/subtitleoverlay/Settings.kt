package uk.garbledmess.subtitleoverlay

import android.content.Context
import org.json.JSONObject

/** User settings, stored as one JSON string in SharedPreferences. */
data class Settings(
    // Display
    val enabled: Boolean = true,
    val textSizeSp: Int = 30,
    /** Distance of the subtitle block from the bottom (or top) edge, % of screen height. */
    val marginPercent: Int = 7,
    /** 0 = no box (outline only), 100 = solid black box. */
    val backgroundOpacity: Int = 0,
    val outline: Boolean = true,
    val textColor: String = "#ffffff",
    val showClock: Boolean = false,
    val hideHearingImpaired: Boolean = false,
    /** Use the colours, positions, fonts and effects in the subtitle file (off = plain text in your style). */
    val useFileStyles: Boolean = true,
    /** Give each speaker their own colour when the file names speakers but doesn't colour them. */
    val speakerColors: Boolean = false,
    // Which app to follow
    /** "auto" = whichever app is playing, or a package name to follow only that app. */
    val followApp: String = "auto",
    /** Comma-separated packages that "auto" never follows (music apps by default). */
    val ignoredApps: String = DEFAULT_IGNORED,
    // Automation
    /** Load the subtitle you used last time for the same episode in the same app. */
    val autoLoad: Boolean = true,
    /** What to do when a title starts with nothing loaded: off | search | download. */
    val autoSearch: String = "download",
    /** Comma-separated ISO 639-1 codes, first is preferred. */
    val languages: String = "en",
    val preferHearingImpaired: Boolean = false,
    // Online sources (secrets: never sent back to the browser)
    val openSubtitlesApiKey: String = "",
    val openSubtitlesUsername: String = "",
    val openSubtitlesPassword: String = "",
    val subdlApiKey: String = "",
) {
    val ignoredAppList: Set<String> get() = ignoredApps.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    val primaryLanguage: String get() = languages.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "en"

    fun toJson(includeSecrets: Boolean): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("textSizeSp", textSizeSp)
        put("marginPercent", marginPercent)
        put("backgroundOpacity", backgroundOpacity)
        put("outline", outline)
        put("textColor", textColor)
        put("showClock", showClock)
        put("followApp", followApp)
        put("ignoredApps", ignoredApps)
        put("hideHearingImpaired", hideHearingImpaired)
        put("useFileStyles", useFileStyles)
        put("speakerColors", speakerColors)
        put("autoLoad", autoLoad)
        put("autoSearch", autoSearch)
        put("languages", languages)
        put("preferHearingImpaired", preferHearingImpaired)
        put("openSubtitlesUsername", openSubtitlesUsername)
        if (includeSecrets) {
            put("openSubtitlesApiKey", openSubtitlesApiKey)
            put("openSubtitlesPassword", openSubtitlesPassword)
            put("subdlApiKey", subdlApiKey)
        } else {
            put("openSubtitlesApiKeySet", openSubtitlesApiKey.isNotEmpty())
            put("openSubtitlesPasswordSet", openSubtitlesPassword.isNotEmpty())
            put("subdlApiKeySet", subdlApiKey.isNotEmpty())
        }
    }

    /** Returns a copy with any fields present in [j] replaced (partial update). */
    fun merge(j: JSONObject): Settings = copy(
        enabled = if (j.has("enabled")) j.getBoolean("enabled") else enabled,
        textSizeSp = if (j.has("textSizeSp")) j.getInt("textSizeSp").coerceIn(12, 80) else textSizeSp,
        marginPercent = if (j.has("marginPercent")) j.getInt("marginPercent").coerceIn(0, 45) else marginPercent,
        backgroundOpacity = if (j.has("backgroundOpacity")) j.getInt("backgroundOpacity").coerceIn(0, 100) else backgroundOpacity,
        outline = if (j.has("outline")) j.getBoolean("outline") else outline,
        textColor = if (j.has("textColor")) j.getString("textColor") else textColor,
        showClock = if (j.has("showClock")) j.getBoolean("showClock") else showClock,
        hideHearingImpaired = if (j.has("hideHearingImpaired")) j.getBoolean("hideHearingImpaired") else hideHearingImpaired,
        useFileStyles = if (j.has("useFileStyles")) j.getBoolean("useFileStyles") else useFileStyles,
        speakerColors = if (j.has("speakerColors")) j.getBoolean("speakerColors") else speakerColors,
        followApp = if (j.has("followApp")) j.getString("followApp").trim().ifEmpty { "auto" } else followApp,
        ignoredApps = if (j.has("ignoredApps")) j.getString("ignoredApps").replace(" ", "") else ignoredApps,
        autoLoad = if (j.has("autoLoad")) j.getBoolean("autoLoad") else autoLoad,
        autoSearch = if (j.has("autoSearch")) j.getString("autoSearch").takeIf { it in setOf("off", "search", "download") } ?: autoSearch else autoSearch,
        languages = if (j.has("languages")) j.getString("languages").lowercase().replace(" ", "") else languages,
        preferHearingImpaired = if (j.has("preferHearingImpaired")) j.getBoolean("preferHearingImpaired") else preferHearingImpaired,
        openSubtitlesApiKey = if (j.has("openSubtitlesApiKey")) j.getString("openSubtitlesApiKey").trim() else openSubtitlesApiKey,
        openSubtitlesUsername = if (j.has("openSubtitlesUsername")) j.getString("openSubtitlesUsername").trim() else openSubtitlesUsername,
        openSubtitlesPassword = if (j.has("openSubtitlesPassword")) j.getString("openSubtitlesPassword") else openSubtitlesPassword,
        subdlApiKey = if (j.has("subdlApiKey")) j.getString("subdlApiKey").trim() else subdlApiKey,
    )

    companion object {
        const val DEFAULT_IGNORED = "com.spotify.tv.android,com.amazon.alexamediaplayer.runtime.ftv,com.amazon.mp3"
        private const val PREFS = "settings"
        private const val KEY = "json"

        @Volatile var current = Settings()
            private set

        /** Bumped on every change so the overlay knows to restyle. */
        @Volatile var version = 0
            private set

        private lateinit var appContext: Context

        fun init(context: Context) {
            appContext = context.applicationContext
            val raw = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            current = try { raw?.let { Settings().merge(JSONObject(it)) } ?: Settings() } catch (_: Exception) { Settings() }
            version++
        }

        @Synchronized fun update(change: (Settings) -> Settings): Settings {
            val next = change(current)
            current = next
            version++
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY, next.toJson(includeSecrets = true).toString()).apply()
            return next
        }
    }
}
