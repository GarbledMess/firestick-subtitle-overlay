package uk.garbledmess.subtitleoverlay

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import uk.garbledmess.subtitleoverlay.subtitle.CueTrack
import uk.garbledmess.subtitleoverlay.subtitle.SubtitleParser
import uk.garbledmess.subtitleoverlay.subtitle.TextDecoding
import java.io.File
import java.util.UUID

/**
 * Subtitle files stored on the Stick (app-private storage), with per-file offset / time scale
 * and an "episode (per app) → subtitle" map for auto-loading. All methods are thread-safe.
 */
object Library {

    data class Item(
        val id: String,
        val name: String,
        val format: String,
        val charset: String,
        /** Charset chosen by the user, or null for auto-detect. */
        val forcedCharset: String?,
        val cueCount: Int,
        val durationMs: Long,
        val addedAt: Long,
        val offsetMs: Long,
        val timeScale: Double,
        val source: String,
        val language: String?,
    ) {
        fun toJson() = JSONObject().apply {
            put("id", id); put("name", name); put("format", format); put("charset", charset)
            put("forcedCharset", forcedCharset ?: JSONObject.NULL)
            put("cueCount", cueCount); put("durationMs", durationMs); put("addedAt", addedAt)
            put("offsetMs", offsetMs); put("timeScale", timeScale); put("source", source)
            put("language", language ?: JSONObject.NULL)
        }

        companion object {
            fun fromJson(j: JSONObject) = Item(
                id = j.getString("id"), name = j.getString("name"), format = j.optString("format"),
                charset = j.optString("charset"),
                forcedCharset = j.optString("forcedCharset").takeIf { it.isNotEmpty() && it != "null" },
                cueCount = j.optInt("cueCount"), durationMs = j.optLong("durationMs"),
                addedAt = j.optLong("addedAt"), offsetMs = j.optLong("offsetMs"),
                timeScale = j.optDouble("timeScale", 1.0), source = j.optString("source"),
                language = j.optString("language").takeIf { it.isNotEmpty() && it != "null" },
            )
        }
    }

    private lateinit var dir: File
    private val items = LinkedHashMap<String, Item>()
    /** Now-playing key (see SubtitleEngine.titleKey) → item id. */
    private val titleMap = HashMap<String, String>()
    private const val MAX_ITEMS = 200

    @Synchronized fun init(context: Context) {
        dir = File(context.filesDir, "subs").apply { mkdirs() }
        items.clear(); titleMap.clear()
        val index = File(dir, "index.json")
        if (!index.exists()) return
        try {
            val j = JSONObject(index.readText())
            val arr = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) Item.fromJson(arr.getJSONObject(i)).let { items[it.id] = it }
            j.optJSONObject("titles")?.let { t -> t.keys().forEach { k -> titleMap[k] = t.getString(k) } }
        } catch (_: Exception) {
        }
    }

    private fun save() {
        val j = JSONObject()
        j.put("items", JSONArray().apply { items.values.forEach { put(it.toJson()) } })
        j.put("titles", JSONObject().apply { titleMap.forEach { (k, v) -> put(k, v) } })
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(j.toString())
        tmp.renameTo(File(dir, "index.json"))
    }

    @Synchronized fun list(): List<Item> = items.values.sortedByDescending { it.addedAt }
    @Synchronized fun get(id: String): Item? = items[id]

    /**
     * Stores the subtitle file(s) in [bytes] (archives are unpacked). Returns the items added,
     * with the one best matching [season]/[episode] first. Throws if nothing parses.
     */
    @Synchronized fun add(
        name: String, bytes: ByteArray, source: String,
        language: String? = null, forcedCharset: String? = null,
        season: Int? = null, episode: Int? = null,
    ): List<Item> {
        val entries = TextDecoding.extract(name, bytes)
        if (entries.isEmpty()) throw IllegalArgumentException("No subtitle files found in $name")
        val best = TextDecoding.pickBest(entries, season, episode)
        val ordered = listOfNotNull(best) + entries.filter { it !== best }
        val added = ArrayList<Item>()
        var lastError: Exception? = null
        val now = System.currentTimeMillis()
        ordered.forEachIndexed { i, e ->
            try {
                val file = SubtitleParser.parseBytes(e.bytes, forcedCharset, language)
                val parsed = file.parsed
                val track = CueTrack(parsed.cues)
                val id = UUID.randomUUID().toString().take(8)
                File(dir, "$id.bin").writeBytes(e.bytes)
                val item = Item(
                    id = id, name = e.name, format = parsed.format.label, charset = file.charset ?: "binary",
                    forcedCharset = forcedCharset?.takeIf { it != "auto" && it.isNotBlank() },
                    cueCount = track.size, durationMs = track.durationMs,
                    // Keep the archive order stable in the "newest first" list.
                    addedAt = now - i, offsetMs = 0, timeScale = 1.0, source = source, language = language,
                )
                items[id] = item
                added.add(item)
            } catch (ex: Exception) {
                lastError = ex
            }
        }
        if (added.isEmpty()) throw IllegalArgumentException("Couldn't read $name: ${lastError?.message}")
        trim()
        save()
        return added
    }

    private fun trim() {
        val excess = items.size - MAX_ITEMS
        if (excess <= 0) return
        items.values.sortedBy { it.addedAt }.take(excess).forEach { removeInternal(it.id) }
    }

    private fun removeInternal(id: String) {
        items.remove(id)
        File(dir, "$id.bin").delete()
        titleMap.entries.removeAll { it.value == id }
    }

    // Only ids the library created: an id is also part of a file name.
    @Synchronized fun delete(id: String) { if (items.containsKey(id)) { removeInternal(id); save() } }

    @Synchronized fun loadTrack(id: String): CueTrack {
        val item = items[id] ?: throw IllegalArgumentException("Unknown subtitle $id")
        val bytes = File(dir, "$id.bin").readBytes()
        return CueTrack(SubtitleParser.parseBytes(bytes, item.forcedCharset, item.language).parsed.cues)
    }

    /** Re-decodes with another charset ("auto" to detect again). */
    @Synchronized fun setCharset(id: String, charset: String): Item {
        val item = items[id] ?: throw IllegalArgumentException("Unknown subtitle $id")
        val forced = charset.takeIf { it != "auto" && it.isNotBlank() }
        val decoded = TextDecoding.decode(File(dir, "$id.bin").readBytes(), forced, item.language)
        val updated = item.copy(forcedCharset = forced, charset = decoded.charset)
        items[id] = updated
        save()
        return updated
    }

    @Synchronized fun update(id: String, change: (Item) -> Item): Item? {
        val item = items[id] ?: return null
        val updated = change(item)
        items[id] = updated
        save()
        return updated
    }

    @Synchronized fun idForTitle(key: String): String? = titleMap[key]?.takeIf { items.containsKey(it) }

    @Synchronized fun mapTitle(key: String, id: String) {
        if (titleMap[key] == id) return
        titleMap[key] = id
        save()
    }

    /** Raw text of a stored subtitle (for the download button on the phone page). */
    @Synchronized fun rawBytes(id: String): ByteArray? =
        if (!items.containsKey(id)) null else File(dir, "$id.bin").takeIf { it.exists() }?.readBytes()
}
