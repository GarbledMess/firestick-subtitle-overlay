package uk.garbledmess.subtitleoverlay.subtitle

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import java.util.Base64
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
    TTML("TTML/DFXP/IMSC (.ttml/.dfxp/.xml)"),
    SCC("Scenarist closed captions (.scc)"),
    EBU_STL("EBU STL (.stl)"),
    YOUTUBE("YouTube timed text (.srv1/.srv2/.srv3/.xml)"),
    YOUTUBE_JSON("YouTube json3 (.json3)"),
    LRC("LRC lyrics (.lrc)"),
    REALTEXT("RealText (.rt)"),
    QTTEXT("QuickTime text (.qt.txt)"),
    SPRUCE("Spruce STL (.stl)"),
    TMPLAYER("TMPlayer/VPlayer (.txt)"),
    PGS("Blu-ray PGS (.sup)"),
    VOBSUB("DVD VobSub (.idx/.sub)"),
    MPSUB("MPSub (.sub)"),
}

class SubtitleParseException(message: String) : Exception(message)

/**
 * Detects the format from the content (not the file name) and parses it to cues, keeping all the
 * styling and positioning each format can carry (see [RichCue]).
 * All parsers are lenient: a malformed cue is skipped rather than failing the file.
 */
object SubtitleParser {

    data class Parsed(val format: SubtitleFormat, val cues: List<Cue>)

    /** Frame rate assumed for MicroDVD files that don't declare one. */
    const val DEFAULT_FPS = 23.976

    fun parse(text: String, fps: Double? = null, language: String? = null): Parsed {
        val t = text.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val format = detect(t) ?: throw SubtitleParseException("Unrecognised subtitle format")
        val cues = when (format) {
            SubtitleFormat.SRT -> parseSrt(t)
            SubtitleFormat.VTT -> parseVtt(t)
            SubtitleFormat.ASS -> parseAss(t)
            SubtitleFormat.MICRODVD -> parseMicroDvd(t, fps)
            SubtitleFormat.MPL2 -> parseMpl2(t)
            SubtitleFormat.SUBVIEWER -> parseSubViewer(t)
            SubtitleFormat.SAMI -> parseSami(t, language)
            SubtitleFormat.TTML -> parseTtml(t)
            SubtitleFormat.SCC -> MoreFormats.parseScc(t)
            SubtitleFormat.YOUTUBE -> MoreFormats.parseYoutubeXml(t)
            SubtitleFormat.YOUTUBE_JSON -> MoreFormats.parseJson3(t)
            SubtitleFormat.LRC -> MoreFormats.parseLrc(t)
            SubtitleFormat.REALTEXT -> MoreFormats.parseRealText(t)
            SubtitleFormat.QTTEXT -> MoreFormats.parseQtText(t)
            SubtitleFormat.SPRUCE -> MoreFormats.parseSpruce(t)
            SubtitleFormat.TMPLAYER -> MoreFormats.parseTmPlayer(t)
            SubtitleFormat.MPSUB -> MoreFormats.parseMpSub(t)
            SubtitleFormat.EBU_STL, SubtitleFormat.PGS, SubtitleFormat.VOBSUB -> throw SubtitleParseException("${format.label} is binary; use parseBytes")
        }
        if (cues.isEmpty()) throw SubtitleParseException("No cues found in ${format.label} file")
        return Parsed(format, cues)
    }

    /** Result of [parseBytes]: the cues plus the text encoding used (null for binary formats). */
    data class ParsedFile(val parsed: Parsed, val charset: String?)

    /**
     * Parses a subtitle file from its bytes: binary formats (EBU STL) are recognised first,
     * everything else is decoded to text ([TextDecoding.decode]) and parsed with [parse].
     */
    fun parseBytes(bytes: ByteArray, forcedCharset: String? = null, language: String? = null): ParsedFile {
        val binary = when {
            MoreFormats.isEbuStl(bytes) -> SubtitleFormat.EBU_STL to { MoreFormats.parseEbuStl(bytes) }
            ImageFormats.isPgs(bytes) -> SubtitleFormat.PGS to { ImageFormats.parsePgs(bytes) }
            ImageFormats.isVobSubPair(bytes) -> SubtitleFormat.VOBSUB to { ImageFormats.parseVobSubPair(bytes, language) }
            ImageFormats.isMpegPs(bytes) -> throw SubtitleParseException("This is a VobSub .sub picture file. It needs its .idx file too: put both in a .zip and upload that.")
            else -> null
        }
        if (binary != null) {
            val cues = binary.second()
            if (cues.isEmpty()) throw SubtitleParseException("No subtitles found in ${binary.first.label} file")
            return ParsedFile(Parsed(binary.first, cues), null)
        }
        val decoded = TextDecoding.decode(bytes, forcedCharset, language)
        if (decoded.text.trimStart().startsWith("# VobSub index file"))
            throw SubtitleParseException("This is a VobSub .idx index. It needs its .sub file too: put both in a .zip and upload that.")
        return ParsedFile(parse(decoded.text, language = language), decoded.charset)
    }

    private val sccHeader = Regex("""^Scenarist_SCC""", RegexOption.IGNORE_CASE)
    private val lrcLine = Regex("""^\[\d+:\d{1,2}(?:[.:]\d{1,3})?]""", RegexOption.MULTILINE)
    private val spruceTiming = Regex("""^\s*\d{2}:\d{2}:\d{2}[:;]\d{2}\s*,\s*\d{2}:\d{2}:\d{2}[:;]\d{2}\s*,""", RegexOption.MULTILINE)
    private val tmPlayerLine = Regex("""^\s*\d{1,2}:\d{2}:\d{2}(?:\.\d+)?(?:,\d)?\s*[:=]""", RegexOption.MULTILINE)

    private val microDvdLine = Regex("""^\{\d+\}\{\d*\}""", RegexOption.MULTILINE)
    private val mpl2Line = Regex("""^\[\d+\]\[\d*\]""", RegexOption.MULTILINE)
    private val subViewerTiming = Regex("""^\s*(\d{1,2}:\d{2}:\d{2}[.:,]\d{1,3})\s*,\s*(\d{1,2}:\d{2}:\d{2}[.:,]\d{1,3})\s*$""", RegexOption.MULTILINE)

    fun detect(t: String): SubtitleFormat? {
        val head = t.trimStart().take(4000)
        val lower = head.lowercase()
        return when {
            head.startsWith("WEBVTT") -> SubtitleFormat.VTT
            sccHeader.containsMatchIn(head) -> SubtitleFormat.SCC
            lower.startsWith("{qttext}") -> SubtitleFormat.QTTEXT
            lower.startsWith("{") && "\"events\"" in lower -> SubtitleFormat.YOUTUBE_JSON
            "<transcript" in lower || "<timedtext" in lower -> SubtitleFormat.YOUTUBE
            "<window" in lower && "<time" in lower -> SubtitleFormat.REALTEXT
            "[script info]" in lower || "[events]" in lower || "\ndialogue:" in lower || lower.startsWith("dialogue:") -> SubtitleFormat.ASS
            "<sami" in lower -> SubtitleFormat.SAMI
            Regex("""<(\w+:)?tt[\s>]""").containsMatchIn(lower) -> SubtitleFormat.TTML
            microDvdLine.containsMatchIn(head) -> SubtitleFormat.MICRODVD
            mpl2Line.containsMatchIn(head) -> SubtitleFormat.MPL2
            "-->" in head -> SubtitleFormat.SRT
            lrcLine.findAll(head).count() >= 2 -> SubtitleFormat.LRC
            spruceTiming.containsMatchIn(head) -> SubtitleFormat.SPRUCE
            Regex("""^\s*FORMAT\s*=\s*(TIME|[\d.]+)\s*$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).containsMatchIn(head) -> SubtitleFormat.MPSUB
            subViewerTiming.containsMatchIn(head) || "[information]" in lower -> SubtitleFormat.SUBVIEWER
            tmPlayerLine.findAll(head).count() >= 2 -> SubtitleFormat.TMPLAYER
            else -> null
        }
    }

    /** Builds a cue from parsed markup; null if there's nothing to show. */
    private fun cue(start: Long, end: Long, res: Markup.Result, placement: Placement = res.placement, top: Boolean? = null): Cue? {
        val rich = RichCue(res.runs, placement, res.drawings)
        if (!rich.hasVisual) return null
        val isTop = top ?: (placement.align in 7..9)
        return Cue(start, end, res.html, isTop, rich)
    }

    // ---------------------------------------------------------------- shared clock parsing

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

    private val srtTiming = Regex(
        """^\s*((?:\d+:)?\d{1,2}:\d{1,2}(?:[.,]\d{1,3})?)\s*-+>\s*((?:\d+:)?\d{1,2}:\d{1,2}(?:[.,]\d{1,3})?)(.*)$"""
    )

    /** Splits SRT/VTT text into (start, end, settings, id, text) blocks. */
    private fun timedBlocks(t: String, vtt: Boolean, onHeaderBlock: (String, List<String>) -> Unit = { _, _ -> }): List<Array<Any?>> {
        val lines = t.split('\n')
        val out = ArrayList<Array<Any?>>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (vtt && (line.startsWith("NOTE") || line.startsWith("STYLE") || line.startsWith("REGION"))) {
                val kind = line.substringBefore(' ').trim()
                val body = ArrayList<String>()
                i++
                while (i < lines.size && lines[i].isNotBlank()) { body.add(lines[i]); i++ }
                onHeaderBlock(kind, body)
                continue
            }
            val m = srtTiming.find(line)
            if (m == null) { i++; continue }
            val id = lines.getOrNull(i - 1)?.takeIf { it.isNotBlank() && srtTiming.find(it) == null }?.trim()
            val start = parseClock(m.groupValues[1])
            val end = parseClock(m.groupValues[2])
            val settings = m.groupValues[3]
            i++
            val text = ArrayList<String>()
            while (i < lines.size && srtTiming.find(lines[i]) == null) { text.add(lines[i]); i++ }
            // Drop trailing blank lines + the next cue's index number / VTT cue id.
            while (text.isNotEmpty() && text.last().isBlank()) text.removeAt(text.size - 1)
            if (i < lines.size && text.size >= 2 && text[text.size - 2].isBlank()) {
                text.removeAt(text.size - 1)
                while (text.isNotEmpty() && text.last().isBlank()) text.removeAt(text.size - 1)
            } else if (i < lines.size && text.size == 1 && (text[0].trim().toIntOrNull() != null)) {
                text.clear()
            }
            if (start == null || end == null) continue
            out.add(arrayOf(start, end, settings, id, text.joinToString("\n")))
        }
        return out
    }

    // ---------------------------------------------------------------- SRT

    /** SRT "X1:100 X2:500 Y1:400 Y2:450" display coordinates (pixels of a 640x480 frame by convention). */
    private val srtCoords = Regex("""X1:\s*(\d+)\s+X2:\s*(\d+)\s+Y1:\s*(\d+)\s+Y2:\s*(\d+)""", RegexOption.IGNORE_CASE)

    private fun parseSrt(t: String): List<Cue> = timedBlocks(t, vtt = false).mapNotNull { b ->
        val res = Markup.parse(b[4] as String, Markup.Ctx())
        var pl = res.placement
        srtCoords.find(b[2] as String)?.let { m ->
            val (x1, x2, y1, _) = m.destructured
            pl = pl.copy(posX = x1.toFloat() / 640f, posY = y1.toFloat() / 480f, align = 7, width = (x2.toFloat() - x1.toFloat()) / 640f)
        }
        cue(b[0] as Long, b[1] as Long, res, pl)
    }

    // ---------------------------------------------------------------- WebVTT

    private class VttRegion(val width: Float, val lines: Int, val anchorX: Float, val anchorY: Float, val viewX: Float, val viewY: Float, val scroll: Boolean)

    private fun pct(s: String?): Float? = s?.trim()?.removeSuffix("%")?.toFloatOrNull()?.div(100f)

    private fun parseVtt(t: String): List<Cue> {
        val cssText = StringBuilder()
        val regions = HashMap<String, VttRegion>()
        val blocks = timedBlocks(t, vtt = true) { kind, body ->
            when (kind) {
                "STYLE" -> cssText.append(body.joinToString("\n")).append('\n')
                "REGION" -> {
                    val kv = body.joinToString(" ").split(Regex("""\s+""")).mapNotNull { p ->
                        val i = p.indexOf(':'); if (i <= 0) null else p.substring(0, i).lowercase() to p.substring(i + 1)
                    }.toMap()
                    val id = kv["id"] ?: return@timedBlocks
                    fun pair(v: String?, dx: Float, dy: Float) = v?.split(',')?.let { (pct(it.getOrNull(0)) ?: dx) to (pct(it.getOrNull(1)) ?: dy) } ?: (dx to dy)
                    val ra = pair(kv["regionanchor"], 0f, 1f)
                    val va = pair(kv["viewportanchor"], 0f, 1f)
                    regions[id] = VttRegion(pct(kv["width"]) ?: 1f, kv["lines"]?.toIntOrNull() ?: 3, ra.first, ra.second, va.first, va.second, kv["scroll"] == "up")
                }
            }
        }
        val css = if (cssText.isNotEmpty()) CssSheet.parse(cssText.toString()) else null
        // ::cue rules with no argument apply to every cue.
        var base = RunStyle()
        css?.rules?.filter { it.sel.any }?.forEach { base = CssSheet.applyDecls(base, it.decls) }
        val cueWrap = if (css?.rules?.any { it.sel.any && it.decls["white-space"]?.startsWith("pre") == true } == true) 2 else 0

        val out = ArrayList<Cue>()
        for (b in blocks) {
            val start = b[0] as Long
            val settings = (b[2] as String).trim().split(Regex("""\s+""")).mapNotNull { p ->
                val i = p.indexOf(':'); if (i <= 0) null else p.substring(0, i).lowercase() to p.substring(i + 1)
            }.toMap()
            val id = b[3] as String?
            var cueBase = base
            if (css != null && id != null) css.rules.filter { it.sel.id == id && it.sel.tag == null && it.sel.classes.isEmpty() }.forEach { cueBase = CssSheet.applyDecls(cueBase, it.decls) }
            val pl = vttPlacement(settings, regions).copy(wrap = cueWrap)
            val res = Markup.parse(b[4] as String, Markup.Ctx(base = cueBase, placement = pl, css = css, cueId = id, vtt = true, cueStartMs = start))
            val top = pl.align in 7..9 || (pl.lineNumber != null && pl.lineNumber >= 0 && pl.lineNumber < 4) ||
                (pl.linePercent != null && pl.linePercent < 0.4f)
            cue(start, b[1] as Long, res, pl, top)?.let { out.add(it) }
        }
        return out
    }

    /** Converts WebVTT cue settings (and a region) to a placement. */
    private fun vttPlacement(st: Map<String, String>, regions: Map<String, VttRegion>): Placement {
        var p = Placement(align = 2)
        // align: start|center|end|left|right -> text alignment and default position alignment.
        val align = st["align"]?.lowercase()
        val col = when (align) { "start", "left" -> 1; "end", "right" -> 3; else -> 2 }
        p = p.copy(textAlign = col - 1, align = col)
        st["vertical"]?.let { v -> p = p.copy(vertical = true, verticalLr = v == "lr") }
        st["size"]?.let { pct(it) }?.let { p = p.copy(width = it) }
        st["position"]?.let { raw ->
            val parts = raw.split(',')
            pct(parts[0])?.let { x ->
                val pa = parts.getOrNull(1)?.lowercase()
                val anchorCol = when (pa) { "line-left" -> 1; "line-right" -> 3; "center" -> 2; else -> col }
                p = p.copy(posX = x, align = anchorCol)
            }
        }
        st["line"]?.let { raw ->
            val parts = raw.split(',')
            val v = parts[0]
            val la = when (parts.getOrNull(1)?.lowercase()) { "center" -> 1; "end" -> 2; else -> 0 }
            if (v.endsWith("%")) pct(v)?.let { p = p.copy(linePercent = it, lineAlign = la) }
            else v.toFloatOrNull()?.toInt()?.let { n -> p = p.copy(lineNumber = n) }
        }
        st["region"]?.let { regions[it] }?.let { r ->
            if (p.lineNumber == null && p.linePercent == null) {
                // A region is a box of `lines` lines anchored at viewportanchor; cues fill it from the bottom.
                p = p.copy(width = p.width ?: r.width, posX = r.viewX - r.anchorX * r.width + (p.width ?: r.width) * when (p.align % 3) { 1 -> 0f; 0 -> 1f; else -> 0.5f },
                    linePercent = r.viewY, lineAlign = if (r.anchorY >= 0.67f) 2 else if (r.anchorY >= 0.33f) 1 else 0,
                    stackKey = "region:${st["region"]}")
            }
        }
        // Row for stacking: bottom unless the line setting says otherwise.
        val row = when {
            p.lineNumber != null -> if (p.lineNumber!! >= 0) 7 else 1
            p.linePercent != null -> if (p.linePercent!! < 0.5f) 7 else 1
            else -> 1
        }
        return p.copy(align = (p.align - 1) % 3 + row)
    }

    // ---------------------------------------------------------------- ASS / SSA

    private fun parseAss(t: String): List<Cue> {
        var section = ""
        var eventFormat: List<String>? = null
        var styleFormat: List<String>? = null
        var legacy = false
        val info = HashMap<String, String>()
        val styleLines = ArrayList<List<String>>()
        val events = ArrayList<Pair<List<String>, List<String>>>()

        for (raw in t.split('\n')) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                if (section == "[v4 styles]") legacy = true
                continue
            }
            if (line.startsWith(";") || line.startsWith("!:")) continue
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trimStart()
            when {
                section == "[script info]" -> info[key] = value.trim()
                section.contains("styles") -> {
                    if (key == "format") styleFormat = value.split(',').map { it.trim().lowercase() }
                    else if (key == "style") styleFormat?.let { fmt -> styleLines.add(fmt); styleLines.add(value.split(',').map { it.trim() }) }
                }
                section == "[events]" || section.isEmpty() -> {
                    if (key == "format") eventFormat = value.split(',').map { it.trim().lowercase() }
                    else if (key == "dialogue") {
                        val fmt = eventFormat ?: listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
                        events.add(fmt to value.split(',', limit = fmt.size))
                    }
                    // Comment:, Picture:, Sound:, Movie:, Command: lines are not displayed.
                }
            }
        }

        // Styles
        val styles = LinkedHashMap<String, AssStyle>()
        var i = 0
        while (i + 1 < styleLines.size) {
            val fmt = styleLines[i]; val f = styleLines[i + 1]; i += 2
            fun g(k: String) = fmt.indexOf(k).let { if (it >= 0) f.getOrNull(it) else null }
            fun flag(k: String) = g(k)?.trim()?.let { it == "-1" || it == "1" } ?: false
            val name = g("name") ?: continue
            val alignRaw = g("alignment")?.toIntOrNull() ?: 2
            val st = AssStyle(
                name = name,
                fontName = g("fontname") ?: "Arial",
                fontSize = g("fontsize")?.toFloatOrNull() ?: 20f,
                primary = AssScript.color(g("primarycolour") ?: g("primarycolor")) ?: -1,
                secondary = AssScript.color(g("secondarycolour") ?: g("secondarycolor")) ?: 0xFFFF0000.toInt(),
                outline = AssScript.color(g("outlinecolour") ?: g("outlinecolor") ?: g("tertiarycolour")) ?: 0xFF000000.toInt(),
                back = AssScript.color(g("backcolour") ?: g("backcolor")) ?: 0x80000000.toInt(),
                bold = g("bold")?.trim()?.let { it == "-1" || it == "1" || (it.toIntOrNull() ?: 0) >= 600 } ?: false,
                italic = flag("italic"), underline = flag("underline"), strike = flag("strikeout"),
                scaleX = g("scalex")?.toFloatOrNull() ?: 100f, scaleY = g("scaley")?.toFloatOrNull() ?: 100f,
                spacing = g("spacing")?.toFloatOrNull() ?: 0f, angle = g("angle")?.toFloatOrNull() ?: 0f,
                borderStyle = g("borderstyle")?.toIntOrNull() ?: 1,
                outlineWidth = g("outline")?.toFloatOrNull() ?: 2f, shadow = g("shadow")?.toFloatOrNull() ?: 2f,
                alignment = if (legacy) AssScript.legacyAlign(alignRaw) else alignRaw.coerceIn(1, 9),
                marginL = g("marginl")?.toFloatOrNull() ?: 10f, marginR = g("marginr")?.toFloatOrNull() ?: 10f,
                marginV = g("marginv")?.toFloatOrNull() ?: 10f,
            ).let { s ->
                // SSA v4 AlphaLevel applies to all colours.
                val al = g("alphalevel")?.toIntOrNull()
                if (legacy && al != null && al > 0) s.copy(primary = AssScript.withAlpha(s.primary, 1 - al / 255f)) else s
            }
            styles[name.trim().lowercase().removePrefix("*")] = st
        }
        var playResX = info["playresx"]?.toFloatOrNull()
        var playResY = info["playresy"]?.toFloatOrNull()
        // libass/VSFilter defaults: one missing dimension is derived from the other (4:3), both missing = 384x288.
        if (playResX == null && playResY == null) { playResX = 384f; playResY = 288f }
        else if (playResX == null) playResX = if (playResY == 1024f) 1280f else playResY!! * 4f / 3f
        else if (playResY == null) playResY = if (playResX == 1280f) 1024f else playResX * 3f / 4f
        val counts = HashMap<String, Int>()
        for ((fmt, f) in events) f.getOrNull(fmt.indexOf("style"))?.trim()?.lowercase()?.let { counts[it] = (counts[it] ?: 0) + 1 }
        val refStyle = styles["default"] ?: counts.maxByOrNull { it.value }?.key?.let { styles[it] } ?: styles.values.firstOrNull()
        val script = AssScript(
            playResX = playResX!!, playResY = playResY!!,
            wrapStyle = info["wrapstyle"]?.toIntOrNull() ?: 0,
            scaledBorder = info["scaledborderandshadow"]?.lowercase() != "no",
            styles = styles,
            refSize = refStyle?.fontSize ?: 20f,
        )

        val out = ArrayList<Cue>()
        val seen = HashSet<Any>()
        for ((fmt, f) in events) {
            if (f.size < fmt.size) continue
            fun g(k: String) = fmt.indexOf(k).let { if (it >= 0) f.getOrNull(it) else null }
            val start = g("start")?.let(::parseClock) ?: continue
            val end = g("end")?.let(::parseClock) ?: continue
            val st = script.style(g("style"))
            val actor = g("name")?.trim()?.ifEmpty { null }
            val layer = g("layer")?.trim()?.toIntOrNull() ?: 0
            fun margin(k: String) = g(k)?.trim()?.toFloatOrNull()?.takeIf { it != 0f }
            var pl = script.placement(st, layer, margin("marginl"), margin("marginr"), margin("marginv") ?: margin("margint"))
            g("effect")?.let { e -> effect(e, script)?.let { pl = pl.copy(effect = it) } }
            val rawText = f[fmt.indexOf("text").takeIf { it >= 0 } ?: (fmt.size - 1)]
            val res = Markup.parse(rawText, Markup.Ctx(base = script.runStyle(st, actor), placement = pl, ass = script, assStyle = st, voice = actor))
            val c = cue(start, end, res) ?: continue
            // Identical lines repeated on several layers (a common mistake) are shown once.
            val key = listOf(start, end, c.rich?.let { it.copy(placement = it.placement.copy(layer = 0)) })
            if (!seen.add(key)) continue
            out.add(c)
        }
        return out
    }

    /** ASS Effect field: "Banner;delay[;lefttoright[;fadeawaywidth]]", "Scroll up;y1;y2;delay[;fadeawayheight]". */
    private fun effect(e: String, script: AssScript): Effect? {
        val p = e.split(';').map { it.trim() }
        return when (p[0].lowercase()) {
            "banner" -> Effect("banner", p.getOrNull(1)?.toFloatOrNull()?.coerceAtLeast(1f) ?: 1f, leftToRight = p.getOrNull(2) == "1")
            "scroll up", "scroll down" -> {
                val y1 = p.getOrNull(1)?.toFloatOrNull() ?: 0f
                val y2 = p.getOrNull(2)?.toFloatOrNull() ?: script.playResY
                Effect(if (p[0].lowercase() == "scroll up") "up" else "down", p.getOrNull(3)?.toFloatOrNull()?.coerceAtLeast(1f) ?: 1f,
                    y1 = script.fy(minOf(y1, y2)), y2 = script.fy(maxOf(y1, y2)))
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- MicroDVD

    private val microDvd = Regex("""^\{(\d+)\}\{(\d*)\}(.*)$""")
    private val microCode = Regex("""\{([yYcCfFsSpPoOhH]):([^}]*)\}""")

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
            val (markup, top) = microDvdMarkup(body)
            val res = Markup.parse(markup, Markup.Ctx())
            cue((sf * 1000 / fps).toLong(), (endFrame * 1000 / fps).toLong(), res, res.placement.copy(align = if (top) 8 else 2), top)?.let { out.add(it) }
        }
        return out
    }

    /**
     * MicroDVD control codes to inline markup. Lower-case codes apply to one line, upper-case to
     * the whole subtitle: {y:ibus} style, {c:$BBGGRR} colour, {f:Font} face, {s:N} size,
     * {P:1} top position, {o:x,y} (ignored: depends on the video size), `|` line break, `/` italic.
     */
    private fun microDvdMarkup(body: String): Pair<String, Boolean> {
        var top = false
        val global = StringBuilder()
        val globalClose = ArrayList<String>()
        fun wrapCode(code: Char, v: String, open: StringBuilder, close: MutableList<String>) {
            when (code.lowercaseChar()) {
                'y' -> for (ch in v.lowercase()) when (ch) {
                    'i' -> { open.append("<i>"); close.add(0, "</i>") }
                    'b' -> { open.append("<b>"); close.add(0, "</b>") }
                    'u' -> { open.append("<u>"); close.add(0, "</u>") }
                    's' -> { open.append("<s>"); close.add(0, "</s>") }
                }
                'c' -> {
                    val hex = v.trim().removePrefix("$").removePrefix("#")
                    if (hex.length == 6) { open.append("<font color=\"#${hex.substring(4, 6)}${hex.substring(2, 4)}${hex.substring(0, 2)}\">"); close.add(0, "</font>") }
                }
                'f' -> { open.append("<font face=\"${v.trim()}\">"); close.add(0, "</font>") }
                's' -> v.trim().toIntOrNull()?.let { open.append("<font size=\"$it\">"); close.add(0, "</font>") }
                'p' -> if (v.trim() == "1") top = true
            }
        }
        val lines = body.split('|').map { l ->
            var s = l
            val open = StringBuilder()
            val close = ArrayList<String>()
            if (s.startsWith("/")) { s = s.substring(1); open.append("<i>"); close.add(0, "</i>") }
            s = microCode.replace(s) { m ->
                val code = m.groupValues[1][0]
                if (code.isUpperCase()) wrapCode(code, m.groupValues[2], global, globalClose) else wrapCode(code, m.groupValues[2], open, close)
                ""
            }
            open.toString() + s + close.joinToString("")
        }
        return (global.toString() + lines.joinToString("\n") + globalClose.joinToString("")) to top
    }

    // ---------------------------------------------------------------- MPL2

    private val mpl2 = Regex("""^\[(\d+)\]\[(\d*)\](.*)$""")

    private fun parseMpl2(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (line in t.split('\n')) {
            val m = mpl2.find(line.trim()) ?: continue
            val s = m.groupValues[1].toLong() * 100
            val e = (m.groupValues[2].toLongOrNull() ?: (m.groupValues[1].toLong() + 30)) * 100
            // Line prefixes: / italic, \ bold, _ underline (combinable).
            val text = m.groupValues[3].split('|').joinToString("\n") { l0 ->
                var l = l0
                val open = StringBuilder(); val close = StringBuilder()
                while (l.isNotEmpty() && l[0] in "/\\_") {
                    when (l[0]) {
                        '/' -> { open.append("<i>"); close.insert(0, "</i>") }
                        '\\' -> { open.append("<b>"); close.insert(0, "</b>") }
                        '_' -> { open.append("<u>"); close.insert(0, "</u>") }
                    }
                    l = l.substring(1)
                }
                "$open$l$close"
            }
            cue(s, e, Markup.parse(text.replace("{", "&#123;").replace("\\", "&#92;"), Markup.Ctx()))?.let { out.add(it) }
        }
        return out
    }

    // ---------------------------------------------------------------- SubViewer / YouTube SBV

    private fun parseSubViewer(t: String): List<Cue> {
        val lines = t.split('\n')
        val out = ArrayList<Cue>()
        // SubViewer 2 header: [COLF]&HBBGGRR, [STYLE]bd/it/ud/st, [SIZE]n, [FONT]name apply to every cue.
        var base = RunStyle()
        Regex("""\[COLF\]\s*&?H?([0-9A-Fa-f]{6})""").find(t)?.let { m -> AssScript.color("&H" + m.groupValues[1])?.let { base = base.copy(color = it) } }
        Regex("""\[STYLE\]\s*([^\[\n]*)""").find(t)?.groupValues?.get(1)?.lowercase()?.let { s ->
            base = base.copy(bold = "bd" in s, italic = "it" in s, underline = "ud" in s, strike = "st" in s)
        }
        Regex("""\[SIZE\]\s*(\d+)""").find(t)?.groupValues?.get(1)?.toFloatOrNull()?.let { base = base.copy(sizeScale = (it / 24f).coerceIn(0.5f, 2.5f)) }
        Regex("""\[FONT\]\s*([^\[\n]+)""").find(t)?.groupValues?.get(1)?.trim()?.let { base = base.copy(fontFamily = it) }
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
            val res = Markup.parse(text.joinToString("\n").replace("[br]", "\n", ignoreCase = true), Markup.Ctx(base = base))
            cue(s, e, res)?.let { out.add(it) }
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
    private val samiId = Regex("""\bid\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)
    private val samiStyle = Regex("""<style[^>]*>(.*?)</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private fun parseSami(t: String, language: String?): List<Cue> {
        val css = samiStyle.find(t)?.groupValues?.get(1)?.let { CssSheet.parse(it) }
        // Pick the language class: one whose `lang:` matches the preferred language, else the first used.
        val classes = samiP.findAll(t).mapNotNull { samiClass.find(it.value)?.groupValues?.get(1) }.distinct().toList()
        val wantedClass = classes.firstOrNull { c ->
            val lang = css?.classRule(c)?.get("lang")?.lowercase()
            language != null && lang != null && lang.startsWith(language.lowercase())
        } ?: classes.firstOrNull()
        // P {} and .Class {} rules give the base style; text-align/margins move the block.
        var base = RunStyle()
        var place = Placement()
        if (css != null) {
            for (r in css.rules) {
                val applies = (r.sel.tag == "p" && r.sel.classes.isEmpty()) || (wantedClass != null && wantedClass.lowercase() in r.sel.classes)
                if (!applies) continue
                base = CssSheet.applyDecls(base, r.decls)
                r.decls["text-align"]?.lowercase()?.let { a -> place = place.copy(textAlign = when (a) { "left" -> 0; "right" -> 2; else -> 1 }, align = when (a) { "left" -> 1; "right" -> 3; else -> 2 }) }
                r.decls["background-color"]?.let { CssSheet.color(it) }?.takeIf { (it ushr 24) > 0 }?.let { place = place.copy(box = true, boxColor = it) }
            }
            base = base.copy(backColor = null)
        }
        val syncs = samiSync.findAll(t).toList()
        val entries = ArrayList<Pair<Long, String>>()
        syncs.forEachIndexed { idx, m ->
            val start = m.groupValues[1].toLong()
            val chunkEnd = syncs.getOrNull(idx + 1)?.range?.first ?: t.length
            val chunk = t.substring(m.range.last + 1, chunkEnd)
            val ps = samiP.findAll(chunk).toList()
            var text = chunk
            var pId: String? = null
            if (ps.isNotEmpty()) {
                val pick = ps.firstOrNull { p -> samiClass.find(p.value)?.groupValues?.get(1)?.equals(wantedClass, true) ?: (wantedClass == null) } ?: ps.first()
                pId = samiId.find(pick.value)?.groupValues?.get(1)
                val pEnd = ps.firstOrNull { it.range.first > pick.range.first }?.range?.first ?: chunk.length
                text = chunk.substring(pick.range.last + 1, pEnd)
            }
            text = text.replace(Regex("""</?(p|body|sami|sync)[^>]*>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("""\s*\n\s*"""), "\n")
                .replace(Regex("""[ \t]+"""), " ")
            entries.add(start to ((pId?.let { "\u0002$it\u0002" } ?: "") + text))
        }
        val out = ArrayList<Cue>()
        entries.forEachIndexed { idx, (start, raw) ->
            val end = entries.getOrNull(idx + 1)?.first ?: (start + 4000)
            var text = raw
            var id: String? = null
            if (text.startsWith("\u0002")) { id = text.substring(1, text.indexOf('\u0002', 1)); text = text.substring(text.indexOf('\u0002', 1) + 1) }
            val cleaned = text.trim().replace("&nbsp;", " ", ignoreCase = true)
            var b = base
            if (css != null && id != null) css.rules.filter { it.sel.id.equals(id, true) }.forEach { b = CssSheet.applyDecls(b, it.decls) }
            val res = Markup.parse(cleaned, Markup.Ctx(base = b, placement = place, css = css))
            if (CueText.toPlain(res.html).isNotBlank()) cue(start, end, res)?.let { out.add(it) }
        }
        return out
    }

    // ---------------------------------------------------------------- TTML / DFXP / IMSC

    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    private fun xmlId(e: Element) = e.getAttributeNS(XML_NS, "id").ifEmpty { e.getAttribute("xml:id") }.ifEmpty { e.getAttribute("id") }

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

    private val TTS_PROPS = setOf(
        "color", "backgroundColor", "fontFamily", "fontSize", "fontStyle", "fontWeight", "textDecoration", "textOutline",
        "textShadow", "opacity", "textAlign", "displayAlign", "origin", "extent", "position", "padding", "writingMode", "direction",
        "wrapOption", "visibility", "display", "showBackground", "ruby", "fontVariant", "shear", "lineHeight", "multiRowAlign",
        "linePadding", "textCombine", "textEmphasis", "unicodeBidi", "zIndex", "luminanceGain", "fontKerning", "letterSpacing",
    )

    private class TtmlEnv(
        val styles: Map<String, Element>,
        val regions: Map<String, Element>,
        val fps: Double, val tickRate: Double, val subFrameRate: Double,
        val extentW: Float?, val extentH: Float?, val cellCols: Float, val cellRows: Float,
        val images: Map<String, ByteArray>,
        val timeBase: String,
    )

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
        val cell = attr(root, "cellResolution")?.split(Regex("""\s+"""))?.mapNotNull { it.toFloatOrNull() }
        val ext = attr(root, "extent")?.split(Regex("""\s+"""))?.mapNotNull { it.removeSuffix("px").toFloatOrNull() }
        val styles = HashMap<String, Element>()
        val regions = HashMap<String, Element>()
        val images = HashMap<String, ByteArray>()
        fun collect(tag: String, into: MutableMap<String, Element>) {
            val nl = doc.getElementsByTagNameNS("*", tag)
            for (i in 0 until nl.length) { val e = nl.item(i) as Element; xmlId(e).takeIf { it.isNotEmpty() }?.let { into[it] = e } }
        }
        collect("style", styles); collect("region", regions)
        // IMSC image profile: <smpte:image xml:id=".." encoding="Base64">...</smpte:image>
        val imgs = doc.getElementsByTagNameNS("*", "image")
        for (i in 0 until imgs.length) {
            val e = imgs.item(i) as Element
            val id = xmlId(e)
            if (id.isNotEmpty()) try { images[id] = Base64.getMimeDecoder().decode(e.textContent.trim()) } catch (_: Exception) {}
        }
        val env = TtmlEnv(
            styles, regions, fps, attr(root, "tickRate")?.toDoubleOrNull() ?: (fps), attr(root, "subFrameRate")?.toDoubleOrNull() ?: 1.0,
            ext?.getOrNull(0), ext?.getOrNull(1), cell?.getOrNull(0) ?: 32f, cell?.getOrNull(1) ?: 15f, images,
            attr(root, "timeBase") ?: "media",
        )
        val body = doc.getElementsByTagNameNS("*", "body").item(0) as? Element ?: return emptyList()
        val out = ArrayList<Cue>()
        walkTtml(body, env, 0L, null, emptyMap(), null, out)
        return out.sortedBy { it.startMs }
    }

    private fun ttmlTime(s: String?, env: TtmlEnv): Long? {
        if (s.isNullOrBlank()) return null
        val v = s.trim()
        Regex("""^(\d+):(\d{2}):(\d{2})[:;](\d{2})(?:\.(\d+))?$""").find(v)?.let { m ->
            val (h, mi, se, fr) = m.destructured
            val sub = m.groupValues[5].toDoubleOrNull() ?: 0.0
            return ((h.toLong() * 3600 + mi.toLong() * 60 + se.toLong()) * 1000 + ((fr.toDouble() + sub / env.subFrameRate) * 1000 / env.fps).toLong())
        }
        if (':' in v) return parseClock(v)
        Regex("""^([\d.]+)(h|ms|m|s|f|t)$""").find(v)?.let { m ->
            val n = m.groupValues[1].toDoubleOrNull() ?: return null
            return when (m.groupValues[2]) {
                "h" -> (n * 3_600_000).toLong()
                "m" -> (n * 60_000).toLong()
                "s" -> (n * 1000).toLong()
                "ms" -> n.toLong()
                "f" -> (n * 1000 / env.fps).toLong()
                "t" -> (n * 1000 / env.tickRate).toLong()
                else -> null
            }
        }
        return v.toDoubleOrNull()?.let { (it * 1000).toLong() }
    }

    /** Collects tts:* attributes from referential styles (recursively), then the element itself. */
    private fun ttmlOwnStyle(el: Element, env: TtmlEnv, depth: Int = 0): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        if (depth > 8) return m
        el.getAttribute("style").split(Regex("""\s+""")).filter { it.isNotEmpty() }.forEach { id ->
            env.styles[id]?.let { m.putAll(ttmlOwnStyle(it, env, depth + 1)) }
        }
        // Nested <style> children (inline in regions) and <set> are handled elsewhere.
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val name = a.localName ?: a.nodeName.substringAfter(':')
            if (name in TTS_PROPS && (a.namespaceURI?.contains("styling") == true || a.nodeName.startsWith("tts:"))) m[name] = a.nodeValue
        }
        return m
    }

    private fun regionStyle(region: Element?, env: TtmlEnv): Map<String, String> {
        if (region == null) return emptyMap()
        val m = LinkedHashMap<String, String>()
        val kids = region.childNodes
        for (i in 0 until kids.length) (kids.item(i) as? Element)?.takeIf { (it.localName ?: it.nodeName) == "style" }?.let { m.putAll(ttmlOwnStyle(it, env)) }
        m.putAll(ttmlOwnStyle(region, env))
        return m
    }

    /** Non-inherited properties that must not flow from parent to child. */
    private val NON_INHERITED = setOf("backgroundColor", "origin", "extent", "position", "padding", "displayAlign", "showBackground", "opacity", "display", "writingMode", "zIndex")

    private fun walkTtml(el: Element, env: TtmlEnv, parentBegin: Long, parentEnd: Long?, inherited: Map<String, String>, region: String?, out: MutableList<Cue>) {
        val name = el.localName ?: el.nodeName
        val reg = el.getAttribute("region").ifEmpty { null } ?: region
        val begin = parentBegin + (ttmlTime(el.getAttribute("begin"), env) ?: 0L)
        var end = ttmlTime(el.getAttribute("end"), env)?.let { parentBegin + it }
            ?: ttmlTime(el.getAttribute("dur"), env)?.let { begin + it } ?: parentEnd
        if (parentEnd != null && end != null) end = minOf(end, parentEnd)
        val own = ttmlOwnStyle(el, env)
        val computed = LinkedHashMap(inherited.filterKeys { it !in NON_INHERITED }).apply { putAll(own) }
        if (computed["display"] == "none") return
        if (name == "p") {
            val regionEl = reg?.let { env.regions[it] }
            val rs = regionStyle(regionEl, env)
            val pStyle = LinkedHashMap<String, String>().apply {
                putAll(rs.filterKeys { it !in NON_INHERITED }); putAll(inherited.filterKeys { it !in NON_INHERITED }); putAll(own)
            }
            emitTtmlParagraph(el, env, begin, end, pStyle, rs, own, out)
            return
        }
        // IMSC image profile: div with smpte:backgroundImage.
        if (name == "div") {
            val bg = attr(el, "backgroundImage")
            if (bg != null && end != null) {
                val bytes = env.images[bg.removePrefix("#")] ?: (if (bg.startsWith("data:")) try { Base64.getDecoder().decode(bg.substringAfter(",")) } catch (_: Exception) { null } else null)
                if (bytes != null) {
                    val regionEl = reg?.let { env.regions[it] }
                    val rs = regionStyle(regionEl, env)
                    val (ox, oy) = ttmlPair(rs["origin"] ?: own["origin"], env) ?: (0f to 0f)
                    val (w, h) = ttmlPair(rs["extent"] ?: own["extent"], env) ?: (1f to 1f)
                    out.add(Cue(begin, end, "", false, RichCue(emptyList(), Placement(layer = 0), image = ImageCue(ox, oy, w, h, 0, 0, encoded = bytes))))
                    return
                }
            }
        }
        val kids = el.childNodes
        var seqBegin = begin
        val seq = el.getAttribute("timeContainer") == "seq"
        for (i in 0 until kids.length) {
            val k = kids.item(i) as? Element ?: continue
            val kn = k.localName ?: k.nodeName
            if (kn == "set" || kn == "metadata") continue
            walkTtml(k, env, if (seq) seqBegin else begin, end, computed, reg, out)
            if (seq) {
                val kb = ttmlTime(k.getAttribute("begin"), env) ?: 0L
                val kd = ttmlTime(k.getAttribute("dur"), env) ?: ttmlTime(k.getAttribute("end"), env)?.minus(kb)
                if (kd != null) seqBegin += kb + kd
            }
        }
    }

    /** "10% 80%", "100px 50px", "2c 1c" to screen fractions. */
    private fun ttmlPair(v: String?, env: TtmlEnv): Pair<Float, Float>? {
        val p = v?.trim()?.split(Regex("""\s+""")) ?: return null
        if (p.size < 2) return null
        fun one(s: String, horizontal: Boolean): Float? = when {
            s.endsWith("%") -> s.dropLast(1).toFloatOrNull()?.div(100f)
            s.endsWith("px") -> s.dropLast(2).toFloatOrNull()?.let { n -> (if (horizontal) env.extentW else env.extentH)?.let { n / it } ?: n / (if (horizontal) 1920f else 1080f) }
            s.endsWith("c") -> s.dropLast(1).toFloatOrNull()?.div(if (horizontal) env.cellCols else env.cellRows)
            s.endsWith("rw") -> s.dropLast(2).toFloatOrNull()?.div(100f)
            s.endsWith("rh") -> s.dropLast(2).toFloatOrNull()?.div(100f)
            else -> null
        }
        val a = one(p[0], true) ?: return null
        val b = one(p[1], false) ?: return null
        return a to b
    }

    /** tts:fontSize to a multiple of the default (1c). Percent is relative to [parentScale]. */
    private fun ttmlFontScale(v: String?, env: TtmlEnv, parentScale: Float): Float {
        val p = v?.trim()?.split(Regex("""\s+""")) ?: return parentScale
        val s = p.last()
        return when {
            s.endsWith("%") -> s.dropLast(1).toFloatOrNull()?.let { parentScale * it / 100f }
            s.endsWith("c") -> s.dropLast(1).toFloatOrNull()
            s.endsWith("px") -> s.dropLast(2).toFloatOrNull()?.let { n -> n / ((env.extentH ?: 1080f) / env.cellRows) }
            s.endsWith("em") -> s.dropLast(2).toFloatOrNull()?.let { parentScale * it }
            s.endsWith("rh") -> s.dropLast(2).toFloatOrNull()?.let { it / 100f * env.cellRows }
            else -> null
        } ?: parentScale
    }

    private fun ttmlFont(v: String): String = when (v.split(',').first().trim().trim('"', '\'')) {
        "monospace", "monospaceSansSerif", "monospaceSerif" -> "monospace"
        "serif", "proportionalSerif" -> "serif"
        "sansSerif", "proportionalSansSerif", "default", "sansSerifSmallcaps" -> "sans-serif"
        "smallCaps" -> "sans-serif-smallcaps"
        else -> v.split(',').first().trim().trim('"', '\'')
    }

    private fun applyTtml(s0: RunStyle, st: Map<String, String>, env: TtmlEnv, parentScale: Float): RunStyle {
        var s = s0
        st["color"]?.let { CssSheet.color(it) }?.let { s = s.copy(color = it) }
        st["fontFamily"]?.let { s = s.copy(fontFamily = ttmlFont(it)) }
        if (st.containsKey("fontSize")) s = s.copy(sizeScale = ttmlFontScale(st["fontSize"], env, parentScale))
        st["fontStyle"]?.let { s = s.copy(italic = it == "italic" || it == "oblique") }
        st["fontWeight"]?.let { s = s.copy(bold = it == "bold") }
        st["textDecoration"]?.let { d ->
            s = s.copy(
                underline = if ("noUnderline" in d) false else if ("underline" in d) true else s.underline,
                strike = if ("noLineThrough" in d) false else if ("lineThrough" in d) true else s.strike,
                overline = if ("noOverline" in d) false else if ("overline" in d) true else s.overline,
            )
        }
        st["textOutline"]?.let { o ->
            if (o.trim() == "none") s = s.copy(outlineScale = 0f) else {
                val parts = o.trim().split(Regex("""\s+"""))
                val c = parts.firstNotNullOfOrNull { CssSheet.color(it) }
                val w = parts.firstNotNullOfOrNull { p ->
                    when {
                        p.endsWith("%") -> p.dropLast(1).toFloatOrNull()?.div(100f)
                        p.endsWith("px") -> p.dropLast(2).toFloatOrNull()?.let { it / ((env.extentH ?: 1080f) / env.cellRows) }
                        p.endsWith("c") -> p.dropLast(1).toFloatOrNull()
                        else -> null
                    }
                }
                s = s.copy(outlineColor = c ?: s.outlineColor, outlineScale = w?.let { 2 * it / AssScript.OUTLINE_RATIO } ?: s.outlineScale)
            }
        }
        st["textShadow"]?.let { v -> s = CssSheet.applyDecls(s, mapOf("text-shadow" to v)) }
        st["backgroundColor"]?.let { CssSheet.color(it) }?.let { s = s.copy(backColor = it.takeIf { c -> (c ushr 24) > 0 }) }
        st["visibility"]?.let { s = s.copy(hidden = it == "hidden") }
        st["direction"]?.let { s = s.copy(rtl = it == "rtl") }
        st["shear"]?.removeSuffix("%")?.toFloatOrNull()?.let { s = s.copy(shearX = -it * 0.9f) }
        st["fontVariant"]?.let { v ->
            if ("super" in v) s = s.copy(sizeScale = s.sizeScale * 0.7f, baselineShift = -0.35f)
            if ("sub" in v) s = s.copy(sizeScale = s.sizeScale * 0.7f, baselineShift = 0.2f)
        }
        st["opacity"]?.toFloatOrNull()?.let { s = s.copy(alpha = it) }
        st["letterSpacing"]?.let { CssSheet.lengthEm(it) }?.let { s = s.copy(spacing = it) }
        return s
    }

    private class TtmlSpan(val text: String, val style: RunStyle, val begin: Long, val end: Long?, val ruby: String? = null)

    private fun emitTtmlParagraph(
        p: Element, env: TtmlEnv, begin: Long, end: Long?, pStyle: Map<String, String>, rs: Map<String, String>, own: Map<String, String>,
        out: MutableList<Cue>,
    ) {
        val baseScale = ttmlFontScale(pStyle["fontSize"], env, 1f)
        val pRun = applyTtml(RunStyle(), pStyle, env, 1f).copy(sizeScale = baseScale, backColor = own["backgroundColor"]?.let { CssSheet.color(it) })
        val spans = ArrayList<TtmlSpan>()
        // <set> animations on the p and its spans become extra timed style changes.
        fun collect(node: Node, style: RunStyle, inh: Map<String, String>, sBegin: Long, sEnd: Long?) {
            when (node.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val txt = node.nodeValue.replace(Regex("""[ \t\n]+"""), " ")
                    if (txt.isNotEmpty()) spans.add(TtmlSpan(txt, style, sBegin, sEnd))
                }
                Node.ELEMENT_NODE -> {
                    val e = node as Element
                    val n = e.localName ?: e.nodeName
                    if (n == "br") { spans.add(TtmlSpan("\n", style, sBegin, sEnd)); return }
                    if (n == "set" || n == "metadata") return
                    val b = sBegin + (ttmlTime(e.getAttribute("begin"), env) ?: 0L)
                    var en = ttmlTime(e.getAttribute("end"), env)?.let { sBegin + it } ?: ttmlTime(e.getAttribute("dur"), env)?.let { b + it } ?: sEnd
                    if (sEnd != null && en != null) en = minOf(en, sEnd)
                    val ownS = ttmlOwnStyle(e, env)
                    val merged = LinkedHashMap(inh).apply { putAll(ownS) }
                    var st = applyTtml(style.copy(backColor = null), ownS, env, style.sizeScale)
                    if (!ownS.containsKey("backgroundColor")) st = st.copy(backColor = null)
                    // Ruby: container > base + text (TTML2 tts:ruby).
                    if (ownS["ruby"] == "container") {
                        val kids = e.childNodes
                        var baseText = StringBuilder(); var rubyText = StringBuilder()
                        for (i in 0 until kids.length) (kids.item(i) as? Element)?.let { k ->
                            when (ttmlOwnStyle(k, env)["ruby"]) {
                                "base", "baseContainer" -> baseText.append(k.textContent)
                                "text", "textContainer" -> rubyText.append(k.textContent)
                            }
                        }
                        spans.add(TtmlSpan(baseText.toString(), st.copy(ruby = rubyText.toString().trim().ifEmpty { null }), b, en))
                        return
                    }
                    val kids = e.childNodes
                    for (i in 0 until kids.length) collect(kids.item(i), st, merged, b, en)
                    // <set begin end tts:prop="..."/> children
                    for (i in 0 until kids.length) (kids.item(i) as? Element)?.takeIf { (it.localName ?: it.nodeName) == "set" }?.let { set ->
                        val sb = b + (ttmlTime(set.getAttribute("begin"), env) ?: 0L)
                        val se = ttmlTime(set.getAttribute("end"), env)?.let { b + it } ?: ttmlTime(set.getAttribute("dur"), env)?.let { sb + it } ?: en
                        val setStyle = applyTtml(st, ttmlOwnStyle(set, env), env, st.sizeScale)
                        // Duplicate this element's text with the animated style for the <set> interval.
                        val start = spans.size
                        val tmp = ArrayList<TtmlSpan>()
                        for (j in 0 until kids.length) { val k = kids.item(j); if (k.nodeType == Node.TEXT_NODE) tmp.add(TtmlSpan(k.nodeValue.replace(Regex("""\s+"""), " "), setStyle, sb, se)) }
                        if (tmp.isNotEmpty()) {
                            // Hide the plain version while the set is active by splitting its timing.
                            for (k in 0 until start) {
                                val sp = spans[k]
                                if (sp.style == st && (sp.end == null || sp.end > sb) && sp.begin < (se ?: Long.MAX_VALUE)) {
                                    spans[k] = TtmlSpan(sp.text, sp.style, sp.begin, sb)
                                    se?.let { spans.add(TtmlSpan(sp.text, sp.style, it, sp.end)) }
                                }
                            }
                            spans.addAll(tmp)
                        }
                    }
                }
            }
        }
        val kids = p.childNodes
        for (i in 0 until kids.length) collect(kids.item(i), pRun, pStyle, begin, end)
        if (spans.isEmpty()) return

        // Placement from the region (origin/extent/displayAlign/textAlign/padding/writingMode/background).
        var pl = Placement()
        val origin = ttmlPair(rs["origin"] ?: own["origin"], env)
        val extent = ttmlPair(rs["extent"] ?: own["extent"], env)
        val da = rs["displayAlign"] ?: own["displayAlign"] ?: "before"
        // Spec default is "start", but files without any alignment are meant to be centred subtitles.
        val ta = (own["textAlign"] ?: pStyle["textAlign"] ?: rs["textAlign"] ?: "center").let {
            when (it) { "left", "start" -> 0; "right", "end" -> 2; else -> 1 }
        }
        val rtl = pRun.rtl
        val textAlign = if (rtl && ta != 1) 2 - ta else ta
        val pad = (rs["padding"] ?: own["padding"])?.split(Regex("""\s+"""))?.firstOrNull()?.let { ttmlPair("$it $it", env)?.second }
        if (origin != null && extent != null) {
            val row = when (da) { "after" -> 0; "center" -> 3; else -> 6 }
            val anchorY = when (da) { "after" -> origin.second + extent.second; "center" -> origin.second + extent.second / 2; else -> origin.second }
            val anchorX = origin.first + extent.first * when (textAlign) { 0 -> 0f; 2 -> 1f; else -> 0.5f }
            pl = pl.copy(align = row + textAlign + 1, posX = anchorX, posY = anchorY, width = extent.first, textAlign = textAlign,
                stackKey = "region:" + (p.getAttribute("region").ifEmpty { "x" } + origin + extent))
        } else {
            pl = pl.copy(align = when (da) { "before" -> if (rs.isEmpty() && own["displayAlign"] == null) 2 else 8; "center" -> 5; else -> 2 } - 1 + textAlign, textAlign = textAlign)
            pl = pl.copy(align = ((pl.align - 1) / 3) * 3 + textAlign + 1)
        }
        val wm = rs["writingMode"] ?: own["writingMode"]
        if (wm != null && wm.startsWith("tb")) pl = pl.copy(vertical = true, verticalLr = wm == "tblr")
        if ((rs["wrapOption"] ?: pStyle["wrapOption"]) == "noWrap") pl = pl.copy(wrap = 2)
        val regionBg = rs["backgroundColor"]?.let { CssSheet.color(it) }?.takeIf { (it ushr 24) > 0 }
        if (regionBg != null) pl = pl.copy(blockBox = true, blockBoxColor = regionBg)
        val pBg = own["backgroundColor"]?.let { CssSheet.color(it) }?.takeIf { (it ushr 24) > 0 }
        if (pBg != null) pl = pl.copy(box = true, boxColor = pBg)
        if (pad != null) pl = pl.copy(padding = pad * env.cellRows)
        (rs["opacity"] ?: own["opacity"])?.toFloatOrNull()?.let { pl = pl.copy(opacity = it) }

        // Split into segments wherever a span starts or stops (paint-on, karaoke, <set>).
        val pEnd = end ?: (begin + 4000)
        val points = sortedSetOf(begin, pEnd)
        for (s in spans) { if (s.begin in begin..pEnd) points.add(s.begin); s.end?.takeIf { it in begin..pEnd }?.let { points.add(it) } }
        val list = points.toList()
        for (k in 0 until list.size - 1) {
            val a = list[k]; val b = list[k + 1]
            if (b <= a) continue
            val active = spans.filter { it.begin <= a && (it.end ?: Long.MAX_VALUE) >= b }
            if (active.isEmpty()) continue
            val runs = ArrayList<Run>()
            for (s in active) {
                val last = runs.lastOrNull()
                if (last != null && last.style == s.style) runs[runs.size - 1] = Run(last.text + s.text, s.style) else runs.add(Run(s.text, s.style))
            }
            // Collapse whitespace around line breaks, like TTML's default xml:space.
            val cleaned = runs.mapIndexed { idx, r ->
                var tx = r.text.replace(Regex(""" *\n *"""), "\n")
                if (idx == 0) tx = tx.trimStart()
                if (idx == runs.lastIndex) tx = tx.trimEnd()
                Run(tx, r.style)
            }.filter { it.text.isNotEmpty() }
            val rich = RichCue(cleaned, pl)
            if (!rich.hasVisual) continue
            out.add(Cue(a, b, Markup.toHtml(cleaned), pl.align in 7..9, rich))
        }
    }
}
