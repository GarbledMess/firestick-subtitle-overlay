package uk.garbledmess.subtitleoverlay.subtitle

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

enum class SubtitleFormat(val label: String) {
    SRT("SubRip (.srt)"),
    VTT("WebVTT (.vtt)"),
    ASS("ASS/SSA (.ass/.ssa)"),
    MICRODVD("MicroDVD (.sub)"),
    MPL2("MPL2 (.txt/.mpl)"),
    SUBVIEWER("SubViewer/SBV (.sub/.sbv)"),
    SAMI("SAMI (.smi)"),
    TTML("TTML/DFXP (.ttml/.dfxp/.xml)"),
}

class SubtitleParseException(message: String) : Exception(message)

/**
 * Detects the format from the content (not the file name) and parses it to cues.
 * All parsers are lenient: a malformed cue is skipped rather than failing the file.
 */
object SubtitleParser {

    data class Parsed(val format: SubtitleFormat, val cues: List<Cue>)

    /** Frame rate assumed for MicroDVD files that don't declare one. */
    const val DEFAULT_FPS = 23.976

    fun parse(text: String, fps: Double? = null): Parsed {
        val t = text.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val format = detect(t) ?: throw SubtitleParseException("Unrecognised subtitle format")
        val cues = when (format) {
            SubtitleFormat.SRT -> parseSrtLike(t, vtt = false)
            SubtitleFormat.VTT -> parseSrtLike(t, vtt = true)
            SubtitleFormat.ASS -> parseAss(t)
            SubtitleFormat.MICRODVD -> parseMicroDvd(t, fps)
            SubtitleFormat.MPL2 -> parseMpl2(t)
            SubtitleFormat.SUBVIEWER -> parseSubViewer(t)
            SubtitleFormat.SAMI -> parseSami(t)
            SubtitleFormat.TTML -> parseTtml(t)
        }
        if (cues.isEmpty()) throw SubtitleParseException("No cues found in ${format.label} file")
        return Parsed(format, cues)
    }

    private val microDvdLine = Regex("""^\{\d+\}\{\d*\}""", RegexOption.MULTILINE)
    private val mpl2Line = Regex("""^\[\d+\]\[\d*\]""", RegexOption.MULTILINE)
    private val subViewerTiming = Regex("""^\s*(\d{1,2}:\d{2}:\d{2}[.:,]\d{1,3})\s*,\s*(\d{1,2}:\d{2}:\d{2}[.:,]\d{1,3})\s*$""", RegexOption.MULTILINE)

    fun detect(t: String): SubtitleFormat? {
        val head = t.trimStart().take(4000)
        val lower = head.lowercase()
        return when {
            head.startsWith("WEBVTT") -> SubtitleFormat.VTT
            "[script info]" in lower || "[events]" in lower || "\ndialogue:" in lower -> SubtitleFormat.ASS
            "<sami" in lower -> SubtitleFormat.SAMI
            Regex("""<tt[\s>]""").containsMatchIn(lower) -> SubtitleFormat.TTML
            microDvdLine.containsMatchIn(head) -> SubtitleFormat.MICRODVD
            mpl2Line.containsMatchIn(head) -> SubtitleFormat.MPL2
            "-->" in head -> SubtitleFormat.SRT
            subViewerTiming.containsMatchIn(head) || "[information]" in lower -> SubtitleFormat.SUBVIEWER
            else -> null
        }
    }

    // ---------------------------------------------------------------- SRT / WebVTT

    private val srtTiming = Regex(
        """^\s*((?:\d+:)?\d{1,2}:\d{1,2}(?:[.,]\d{1,3})?)\s*-+>\s*((?:\d+:)?\d{1,2}:\d{1,2}(?:[.,]\d{1,3})?)(.*)$"""
    )
    private val vttLineSetting = Regex("""\bline:\s*(-?\d+(?:\.\d+)?)(%?)""")

    /** Parses h:mm:ss,mmm / mm:ss.mmm / h:mm:ss (fractions optional, any digits). */
    fun parseClock(s: String): Long? {
        val parts = s.trim().replace(',', '.').split(':')
        if (parts.size !in 2..3) return null
        val h = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0L
        val m = parts[parts.size - 2].toLongOrNull() ?: return null
        val secParts = parts.last().split('.')
        val sec = secParts[0].toLongOrNull() ?: return null
        val frac = secParts.getOrNull(1)?.let { f ->
            when (f.length) { 0 -> 0L; 1 -> f.toLong() * 100; 2 -> f.toLong() * 10; else -> f.take(3).toLong() }
        } ?: 0L
        return ((h * 60 + m) * 60 + sec) * 1000 + frac
    }

    private fun parseSrtLike(t: String, vtt: Boolean): List<Cue> {
        val lines = t.split('\n')
        val out = ArrayList<Cue>()
        var i = 0
        var skipBlock = false
        while (i < lines.size) {
            val line = lines[i]
            if (vtt) {
                // Skip NOTE / STYLE / REGION blocks.
                if (line.startsWith("NOTE") || line.startsWith("STYLE") || line.startsWith("REGION")) skipBlock = true
                if (skipBlock) { if (line.isBlank()) skipBlock = false; i++; continue }
            }
            val m = srtTiming.find(line)
            if (m == null) { i++; continue }
            val start = parseClock(m.groupValues[1])
            val end = parseClock(m.groupValues[2])
            val settings = m.groupValues[3]
            i++
            val text = ArrayList<String>()
            while (i < lines.size && srtTiming.find(lines[i]) == null) { text.add(lines[i]); i++ }
            // Drop the trailing blank lines + the next cue's index number / VTT cue id.
            while (text.isNotEmpty() && text.last().isBlank()) text.removeAt(text.size - 1)
            if (i < lines.size && text.size >= 2 && text[text.size - 2].isBlank()) {
                text.removeAt(text.size - 1)
                while (text.isNotEmpty() && text.last().isBlank()) text.removeAt(text.size - 1)
            } else if (i < lines.size && text.size == 1 && (text[0].trim().toIntOrNull() != null)) {
                text.clear()
            }
            if (start == null || end == null) continue
            val res = CueText.fromMarkup(text.joinToString("\n"))
            var top = res.top
            if (vtt) vttLineSetting.find(settings)?.let { lm ->
                val v = lm.groupValues[1].toDoubleOrNull() ?: 0.0
                top = top || if (lm.groupValues[2] == "%") v < 40 else v >= 0 && v < 4
            }
            if (res.html.isNotBlank()) out.add(Cue(start, end, res.html, top))
        }
        return out
    }

    // ---------------------------------------------------------------- ASS / SSA

    private fun parseAssTime(s: String): Long? = parseClock(s)

    private fun parseAss(t: String): List<Cue> {
        var section = ""
        var eventFormat: List<String>? = null
        var styleFormat: List<String>? = null
        val topStyles = HashSet<String>()
        val italicStyles = HashSet<String>()
        var legacyAlign = false
        val out = ArrayList<Cue>()

        for (raw in t.split('\n')) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                if (section == "[v4 styles]") legacyAlign = true
                continue
            }
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trimStart()
            if (section.contains("styles")) {
                if (key == "format") styleFormat = value.split(',').map { it.trim().lowercase() }
                else if (key == "style") {
                    val fmt = styleFormat ?: continue
                    val f = value.split(',').map { it.trim() }
                    val name = f.getOrNull(fmt.indexOf("name")) ?: continue
                    val align = f.getOrNull(fmt.indexOf("alignment"))?.toIntOrNull()
                    if (align != null && (if (legacyAlign) align in 5..7 else align in 7..9)) topStyles.add(name.lowercase())
                    val italic = f.getOrNull(fmt.indexOf("italic"))
                    if (italic == "-1" || italic == "1") italicStyles.add(name.lowercase())
                }
            } else if (section == "[events]") {
                if (key == "format") eventFormat = value.split(',').map { it.trim().lowercase() }
                else if (key == "dialogue") {
                    val fmt = eventFormat ?: listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
                    val f = value.split(',', limit = fmt.size)
                    if (f.size < fmt.size) continue
                    val start = parseAssTime(f[fmt.indexOf("start")]) ?: continue
                    val end = parseAssTime(f[fmt.indexOf("end")]) ?: continue
                    val style = f.getOrNull(fmt.indexOf("style"))?.trim()?.lowercase() ?: ""
                    val rawText = f[fmt.indexOf("text").takeIf { it >= 0 } ?: (fmt.size - 1)]
                    // Skip vector drawings ({\p1}...).
                    if (Regex("""\{[^}]*\\p[1-9]""").containsMatchIn(rawText)) continue
                    val prepared = rawText.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
                    val res = CueText.fromMarkup(prepared)
                    if (res.html.isBlank()) continue
                    var html = res.html
                    if (style in italicStyles && !html.startsWith("<i>")) html = "<i>$html</i>"
                    out.add(Cue(start, end, html, res.top || style in topStyles))
                }
            }
        }
        // Many ASS files repeat the same line on several layers; keep one.
        return out.distinctBy { Triple(it.startMs, it.endMs, it.html) }
    }

    // ---------------------------------------------------------------- MicroDVD

    private val microDvd = Regex("""^\{(\d+)\}\{(\d*)\}(.*)$""")

    private fun parseMicroDvd(t: String, fpsOverride: Double?): List<Cue> {
        var fps = fpsOverride ?: DEFAULT_FPS
        val out = ArrayList<Cue>()
        val pending = ArrayList<Triple<Long, Long?, String>>()
        for (line in t.split('\n')) {
            val m = microDvd.find(line.trim()) ?: continue
            val sf = m.groupValues[1].toLong()
            val ef = m.groupValues[2].toLongOrNull()
            val body = m.groupValues[3]
            // A first line like {1}{1}23.976 declares the frame rate.
            if (sf <= 1 && (ef ?: 0) <= 1 && body.trim().toDoubleOrNull() != null && fpsOverride == null) {
                fps = body.trim().toDouble(); continue
            }
            pending.add(Triple(sf, ef, body))
        }
        pending.forEachIndexed { idx, (sf, ef, body) ->
            val endFrame = ef ?: pending.getOrNull(idx + 1)?.first ?: (sf + (fps * 3).toLong())
            val text = microDvdText(body)
            val res = CueText.fromMarkup(text)
            if (res.html.isNotBlank()) out.add(Cue((sf * 1000 / fps).toLong(), (endFrame * 1000 / fps).toLong(), res.html, res.top))
        }
        return out
    }

    /** Converts MicroDVD control codes: `|` line breaks, {y:i} styles, `/` italic prefix. */
    private fun microDvdText(body: String): String {
        val lines = body.split('|')
        val globalItalic = Regex("""\{Y:[^}]*i""").containsMatchIn(body)
        val conv = lines.map { l ->
            var s = l
            val lineItalic = Regex("""\{y:[^}]*i""").containsMatchIn(s) || s.startsWith("/")
            s = s.removePrefix("/").replace(Regex("""\{[^}]*\}"""), "")
            if (lineItalic && !globalItalic) "<i>$s</i>" else s
        }.joinToString("\n")
        return if (globalItalic) "<i>$conv</i>" else conv
    }

    // ---------------------------------------------------------------- MPL2

    private val mpl2 = Regex("""^\[(\d+)\]\[(\d*)\](.*)$""")

    private fun parseMpl2(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (line in t.split('\n')) {
            val m = mpl2.find(line.trim()) ?: continue
            val s = m.groupValues[1].toLong() * 100
            val e = (m.groupValues[2].toLongOrNull() ?: (m.groupValues[1].toLong() + 30)) * 100
            val text = m.groupValues[3].split('|').joinToString("\n") { l ->
                if (l.startsWith("/")) "<i>${l.removePrefix("/")}</i>" else l
            }
            val res = CueText.fromMarkup(text)
            if (res.html.isNotBlank()) out.add(Cue(s, e, res.html, res.top))
        }
        return out
    }

    // ---------------------------------------------------------------- SubViewer / YouTube SBV

    private fun parseSubViewer(t: String): List<Cue> {
        val lines = t.split('\n')
        val out = ArrayList<Cue>()
        var i = 0
        while (i < lines.size) {
            val m = subViewerTiming.find(lines[i])
            if (m == null) { i++; continue }
            val s = parseClock(fixSubViewerFrac(m.groupValues[1]))
            val e = parseClock(fixSubViewerFrac(m.groupValues[2]))
            i++
            val text = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank() && subViewerTiming.find(lines[i]) == null) { text.add(lines[i]); i++ }
            if (s == null || e == null) continue
            // SubViewer 2 uses [br] for line breaks.
            val res = CueText.fromMarkup(text.joinToString("\n").replace("[br]", "\n", ignoreCase = true))
            if (res.html.isNotBlank()) out.add(Cue(s, e, res.html, res.top))
        }
        return out
    }

    /** SubViewer writes hundredths ("00:00:01.50" = 1.5 s); also accept ':' as separator. */
    private fun fixSubViewerFrac(s: String): String {
        val idx = maxOf(s.lastIndexOf('.'), s.lastIndexOf(','))
        if (idx > 0) return s
        val parts = s.split(':')
        return if (parts.size == 4) "${parts[0]}:${parts[1]}:${parts[2]}.${parts[3]}" else s
    }

    // ---------------------------------------------------------------- SAMI

    private val samiSync = Regex("""<sync\s[^>]*start\s*=\s*["']?(\d+)[^>]*>""", RegexOption.IGNORE_CASE)
    private val samiP = Regex("""<p(\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val samiClass = Regex("""class\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)

    private fun parseSami(t: String): List<Cue> {
        val body = t
        val syncs = samiSync.findAll(body).toList()
        // Multi-language SAMI files have one <P class=...> per language; use the first class seen.
        var wantedClass: String? = null
        val entries = ArrayList<Pair<Long, String>>()
        syncs.forEachIndexed { idx, m ->
            val start = m.groupValues[1].toLong()
            val chunkEnd = syncs.getOrNull(idx + 1)?.range?.first ?: body.length
            val chunk = body.substring(m.range.last + 1, chunkEnd)
            val ps = samiP.findAll(chunk).toList()
            var text = chunk
            if (ps.isNotEmpty()) {
                val pick = ps.firstOrNull { p ->
                    val cls = samiClass.find(p.value)?.groupValues?.get(1)?.lowercase()
                    if (wantedClass == null) { wantedClass = cls; true } else cls == wantedClass
                } ?: ps.first()
                val pEnd = ps.firstOrNull { it.range.first > pick.range.first }?.range?.first ?: chunk.length
                text = chunk.substring(pick.range.last + 1, pEnd)
            }
            text = text.replace(Regex("""</?(p|body|sami|sync)[^>]*>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("""\s*\n\s*"""), "\n")
                .replace(Regex("""[ \t]+"""), " ")
            // Newlines in the source are just formatting; only <br> breaks lines.
            entries.add(start to text)
        }
        val out = ArrayList<Cue>()
        entries.forEachIndexed { idx, (start, text) ->
            val end = entries.getOrNull(idx + 1)?.first ?: (start + 4000)
            val cleaned = text.trim().replace("&nbsp;", " ", ignoreCase = true)
            val res = CueText.fromMarkup(cleaned)
            if (CueText.toPlain(res.html).isNotBlank()) out.add(Cue(start, end, res.html, res.top))
        }
        return out
    }

    // ---------------------------------------------------------------- TTML / DFXP

    private fun parseTtml(t: String): List<Cue> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
        }
        val doc = try {
            factory.newDocumentBuilder().parse(InputSource(StringReader(t)))
        } catch (e: Exception) {
            throw SubtitleParseException("Invalid TTML: ${e.message}")
        }
        val root = doc.documentElement
        val frameRate = attr(root, "frameRate")?.toDoubleOrNull() ?: 30.0
        val multiplier = attr(root, "frameRateMultiplier")?.split(' ')?.mapNotNull { it.toDoubleOrNull() }
            ?.takeIf { it.size == 2 && it[1] != 0.0 }?.let { it[0] / it[1] } ?: 1.0
        val fps = frameRate * multiplier
        val tickRate = attr(root, "tickRate")?.toDoubleOrNull() ?: (frameRate * 1.0)

        // Styles that are italic / top-aligned.
        val italicStyles = HashSet<String>()
        val styles = doc.getElementsByTagNameNS("*", "style")
        for (i in 0 until styles.length) {
            val s = styles.item(i) as Element
            val id = s.getAttribute("xml:id").ifEmpty { s.getAttributeNS("http://www.w3.org/XML/1998/namespace", "id") }
            if (attr(s, "fontStyle") == "italic" && id.isNotEmpty()) italicStyles.add(id)
        }
        val topRegions = HashSet<String>()
        val regions = doc.getElementsByTagNameNS("*", "region")
        for (i in 0 until regions.length) {
            val r = regions.item(i) as Element
            val id = r.getAttribute("xml:id").ifEmpty { r.getAttributeNS("http://www.w3.org/XML/1998/namespace", "id") }
            val origin = attr(r, "origin")
            val y = origin?.split(' ')?.getOrNull(1)?.removeSuffix("%")?.toDoubleOrNull()
            if ((attr(r, "displayAlign") == "before" || (y != null && y < 40)) && id.isNotEmpty()) topRegions.add(id)
        }

        fun time(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            val v = s.trim()
            Regex("""^(\d+):(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?$""").find(v)?.let { m ->
                val (h, mi, se, fr) = m.destructured
                return ((h.toLong() * 3600 + mi.toLong() * 60 + se.toLong()) * 1000 + (fr.toDouble() * 1000 / fps).toLong())
            }
            if (':' in v) return parseClock(v)
            Regex("""^([\d.]+)(h|ms|m|s|f|t)$""").find(v)?.let { m ->
                val n = m.groupValues[1].toDoubleOrNull() ?: return null
                return when (m.groupValues[2]) {
                    "h" -> (n * 3_600_000).toLong()
                    "m" -> (n * 60_000).toLong()
                    "s" -> (n * 1000).toLong()
                    "ms" -> n.toLong()
                    "f" -> (n * 1000 / fps).toLong()
                    "t" -> (n * 1000 / tickRate).toLong()
                    else -> null
                }
            }
            return null
        }

        fun inline(node: Node, sb: StringBuilder) {
            when (node.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE ->
                    sb.append(CueText.escape(node.nodeValue.replace(Regex("""\s+"""), " ")))
                Node.ELEMENT_NODE -> {
                    val el = node as Element
                    val name = el.localName ?: el.nodeName
                    if (name == "br") { sb.append("<br>"); return }
                    val italic = attr(el, "fontStyle") == "italic" || el.getAttribute("style").split(' ').any { it in italicStyles }
                    val bold = attr(el, "fontWeight") == "bold"
                    val underline = attr(el, "textDecoration")?.contains("underline") == true
                    val color = attr(el, "color")?.let(CueText::normaliseColor)?.takeIf { it != "#ffffff" }
                    if (color != null) sb.append("<font color=\"$color\">")
                    if (italic) sb.append("<i>"); if (bold) sb.append("<b>"); if (underline) sb.append("<u>")
                    val kids = el.childNodes
                    for (i in 0 until kids.length) inline(kids.item(i), sb)
                    if (underline) sb.append("</u>"); if (bold) sb.append("</b>"); if (italic) sb.append("</i>")
                    if (color != null) sb.append("</font>")
                }
            }
        }

        val out = ArrayList<Cue>()
        val ps = doc.getElementsByTagNameNS("*", "p")
        for (i in 0 until ps.length) {
            val p = ps.item(i) as Element
            val begin = time(p.getAttribute("begin")) ?: continue
            val end = time(p.getAttribute("end")) ?: time(p.getAttribute("dur"))?.let { begin + it } ?: continue
            val sb = StringBuilder()
            inline(p, sb)
            val html = CueText.trimBreaks(sb.toString().replace(Regex("""\s*<br>\s*"""), "<br>").trim())
            if (CueText.toPlain(html).isBlank()) continue
            val region = p.getAttribute("region").ifEmpty { (p.parentNode as? Element)?.getAttribute("region") ?: "" }
            out.add(Cue(begin, end, html, region in topRegions))
        }
        return out
    }

    /** Reads an attribute by local name in any namespace (tts:, ttp:, or none). */
    private fun attr(el: Element, local: String): String? {
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val name = a.localName ?: a.nodeName.substringAfter(':')
            if (name == local) return a.nodeValue
        }
        return null
    }
}
