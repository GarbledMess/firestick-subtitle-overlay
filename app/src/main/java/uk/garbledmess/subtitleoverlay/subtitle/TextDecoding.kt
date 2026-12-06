package uk.garbledmess.subtitleoverlay.subtitle

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** Turns raw downloaded bytes into text, and unpacks .zip / .gz archives. */
object TextDecoding {

    data class Decoded(val text: String, val charset: String)

    /** Extensions we treat as subtitle files inside archives. */
    val SUBTITLE_EXTENSIONS = setOf(
        "srt", "vtt", "webvtt", "ass", "ssa", "sub", "sbv", "smi", "sami", "ttml", "dfxp", "xml", "txt", "mpl", "mpl2",
        "scc", "stl", "sup", "idx", "srv1", "srv2", "srv3", "json3", "json", "lrc", "rt", "imsc", "itt",
    )

    /** Fallback 8-bit charsets by subtitle language (ISO 639-1), used when the text isn't valid UTF-8. */
    private val languageCharsets = mapOf(
        "ru" to "windows-1251", "uk" to "windows-1251", "bg" to "windows-1251", "sr" to "windows-1251",
        "mk" to "windows-1251", "be" to "windows-1251",
        "pl" to "windows-1250", "cs" to "windows-1250", "sk" to "windows-1250", "hu" to "windows-1250",
        "hr" to "windows-1250", "sl" to "windows-1250", "ro" to "windows-1250", "bs" to "windows-1250",
        "el" to "windows-1253", "tr" to "windows-1254", "he" to "windows-1255", "ar" to "windows-1256",
        "fa" to "windows-1256", "et" to "windows-1257", "lv" to "windows-1257", "lt" to "windows-1257",
        "vi" to "windows-1258", "th" to "windows-874", "zh" to "GBK", "ja" to "Shift_JIS", "ko" to "EUC-KR",
    )

    /**
     * Decodes [bytes]. Order: explicit [forceCharset] → BOM → UTF-16 without BOM (lots of NULs)
     * → strict UTF-8 → language-based 8-bit fallback → Windows-1252.
     */
    fun decode(bytes: ByteArray, forceCharset: String? = null, languageHint: String? = null): Decoded {
        if (!forceCharset.isNullOrBlank() && forceCharset != "auto") {
            val cs = Charset.forName(forceCharset)
            return Decoded(stripBom(String(bytes, cs)), cs.name())
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            return Decoded(String(bytes, 3, bytes.size - 3, Charsets.UTF_8), "UTF-8")
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE), "UTF-16LE")
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE), "UTF-16BE")

        // UTF-16 without BOM: ASCII-heavy text has a NUL in every other byte.
        val sample = minOf(bytes.size, 4000)
        if (sample >= 4) {
            var evenNul = 0; var oddNul = 0
            for (i in 0 until sample) if (bytes[i] == 0.toByte()) { if (i % 2 == 0) evenNul++ else oddNul++ }
            if (oddNul > sample / 4 && evenNul < sample / 50) return Decoded(String(bytes, Charsets.UTF_16LE), "UTF-16LE")
            if (evenNul > sample / 4 && oddNul < sample / 50) return Decoded(String(bytes, Charsets.UTF_16BE), "UTF-16BE")
        }

        try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            return Decoded(text, "UTF-8")
        } catch (_: CharacterCodingException) {
        }

        val fallback = languageHint?.lowercase()?.take(2)?.let { languageCharsets[it] } ?: "windows-1252"
        val cs = try { Charset.forName(fallback) } catch (_: Exception) { Charset.forName("windows-1252") }
        return Decoded(String(bytes, cs), cs.name())
    }

    private fun stripBom(s: String) = if (s.startsWith("﻿")) s.substring(1) else s

    data class Entry(val name: String, val bytes: ByteArray)

    fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2] == 3.toByte() && b[3] == 4.toByte()
    fun isGzip(b: ByteArray) = b.size >= 2 && b[0] == 0x1F.toByte() && b[1] == 0x8B.toByte()

    /**
     * Returns the subtitle file(s) inside [bytes]. Plain files come back as-is.
     * Zip archives return every entry with a subtitle extension (season packs can hold many).
     * Archives nested one level deep are also unpacked.
     */
    fun extract(name: String, bytes: ByteArray, maxBytes: Int = 80_000_000, depth: Int = 0): List<Entry> {
        if (depth > 3) return emptyList()
        if (isGzip(bytes)) {
            val inner = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBounded(maxBytes) }
            return extract(name.removeSuffix(".gz").removeSuffix(".GZ"), inner, maxBytes, depth + 1)
        }
        if (!isZip(bytes)) return listOf(Entry(name, bytes))
        return pairVobSub(unzip(bytes, maxBytes, depth))
    }

    /** Joins each VobSub .idx with its .sub (same base name) into one entry; drops the bare .sub. */
    fun pairVobSub(entries: List<Entry>): List<Entry> {
        val subs = entries.filter { it.name.endsWith(".sub", true) && ImageFormats.isMpegPs(it.bytes) }
        if (subs.isEmpty()) return entries
        val out = ArrayList<Entry>()
        for (e in entries) {
            if (e in subs) continue
            if (e.name.endsWith(".idx", true)) {
                val base = e.name.dropLast(4)
                val sub = subs.firstOrNull { it.name.dropLast(4).equals(base, true) } ?: subs.singleOrNull()
                if (sub != null) { out.add(Entry(e.name, ImageFormats.packVobSub(e.bytes, sub.bytes))); continue }
            }
            out.add(e)
        }
        return out
    }

    /** Limits for one archive, so a zip bomb can't run the Stick out of memory. */
    const val MAX_ARCHIVE_ENTRIES = 300

    private fun unzip(bytes: ByteArray, maxBytes: Int, depth: Int): List<Entry> {
        val out = ArrayList<Entry>()
        var total = 0L
        var count = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (++count > MAX_ARCHIVE_ENTRIES) throw IllegalArgumentException("Archive has too many files")
                if (e.isDirectory) continue
                val entryName = e.name.substringAfterLast('/')
                if (entryName.startsWith(".") || e.name.contains("__MACOSX")) continue
                val ext = entryName.substringAfterLast('.', "").lowercase()
                if (ext in SUBTITLE_EXTENSIONS || ext == "zip" || ext == "gz") {
                    // [maxBytes] is the budget for everything unpacked from this archive, nested ones included.
                    val data = zip.readBounded((maxBytes - total).toInt())
                    if (ext == "zip" || ext == "gz") {
                        val inner = extract(entryName, data, (maxBytes - total).toInt(), depth + 1)
                        total += inner.sumOf { it.bytes.size.toLong() }
                        out.addAll(inner)
                    } else {
                        total += data.size
                        out.add(Entry(entryName, data))
                    }
                    if (total > maxBytes) throw IllegalArgumentException("Archive too large")
                }
            }
        }
        return out
    }

    private fun java.io.InputStream.readBounded(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val r = read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() > max) throw IllegalArgumentException("File too large")
        }
        return out.toByteArray()
    }

    private val episodePatterns = listOf(
        Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})"""),
        Regex("""(\d{1,2})x(\d{1,3})"""),
        Regex("""[Ss]eason[ ._-]?(\d{1,2}).*?[Ee]pisode[ ._-]?(\d{1,3})"""),
    )

    /** Parses season/episode from names like `Show.S01E03.srt` or `1x03`. */
    fun seasonEpisode(name: String): Pair<Int, Int>? {
        for (p in episodePatterns) p.find(name)?.let {
            return it.groupValues[1].toInt() to it.groupValues[2].toInt()
        }
        return null
    }

    /** Picks the entry matching [season]/[episode] if given, otherwise the first one. */
    fun pickBest(entries: List<Entry>, season: Int?, episode: Int?): Entry? {
        if (entries.isEmpty()) return null
        if (episode != null) {
            entries.firstOrNull { e ->
                val se = seasonEpisode(e.name)
                se != null && se.second == episode && (season == null || se.first == season)
            }?.let { return it }
        }
        return entries.first()
    }
}
