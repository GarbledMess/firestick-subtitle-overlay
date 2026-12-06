package uk.garbledmess.subtitleoverlay.subtitle

import java.io.StringReader
import java.nio.charset.Charset
import java.text.Normalizer
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import kotlin.math.roundToLong

/**
 * Less common subtitle formats: Scenarist SCC (CEA-608), EBU STL (binary), YouTube timed text
 * (srv1/srv2/srv3 XML and json3), LRC lyrics (incl. enhanced word timing), RealText, QuickTime
 * text, Spruce STL, TMPlayer/VPlayer and MPSub. Each keeps whatever styling the format carries.
 */
internal object MoreFormats {

    private fun cueOf(start: Long, end: Long, runs: List<Run>, pl: Placement = Placement()): Cue? {
        val rich = RichCue(runs, pl)
        if (!rich.hasVisual || end <= start) return null
        return Cue(start, end, Markup.toHtml(runs), pl.align in 7..9, rich)
    }

    private fun markupCue(start: Long, end: Long, text: String, base: RunStyle = RunStyle(), pl: Placement = Placement()): Cue? {
        val res = Markup.parse(text, Markup.Ctx(base = base, placement = pl))
        return cueOf(start, end, res.runs, res.placement)
    }

    // ------------------------------------------------------------------ SCC

    private val sccLine = Regex("""^(\d{1,2}):(\d{2}):(\d{2})([:;.,])(\d{2})\s+(.+)$""")

    /** SMPTE time code at 29.97 fps (drop-frame when the separator is ; or ,). */
    fun smpte2997(h: Int, m: Int, s: Int, f: Int, drop: Boolean): Long {
        var frames = ((h * 3600L + m * 60L + s) * 30L) + f
        if (drop) { val mins = h * 60L + m; frames -= 2 * (mins - mins / 10) }
        return (frames * 1001.0 / 30.0).roundToLong()
    }

    fun parseScc(t: String): List<Cue> {
        val packets = ArrayList<Cea608.Packet>()
        for (line in t.lines()) {
            val m = sccLine.find(line.trim()) ?: continue
            val (h, mi, s, sep, f) = m.destructured
            val words = m.groupValues[6].trim().split(Regex("""\s+""")).mapNotNull { it.toIntOrNull(16) }
            packets.add(Cea608.Packet(smpte2997(h.toInt(), mi.toInt(), s.toInt(), f.toInt(), sep == ";" || sep == ","), words))
        }
        return Cea608.decode(packets)
    }

    // ------------------------------------------------------------------ EBU STL

    fun isEbuStl(b: ByteArray): Boolean {
        if (b.size < 1024 + 128) return false
        val dfc = String(b, 3, 8, Charsets.ISO_8859_1)
        return dfc.startsWith("STL") && dfc.endsWith(".01")
    }

    private val ISO6937_HI: Map<Int, Char> = mapOf(
        0xA1 to '¡', 0xA2 to '¢', 0xA3 to '£', 0xA4 to '$', 0xA5 to '¥', 0xA6 to '#', 0xA7 to '§', 0xA8 to '¤',
        0xA9 to '‘', 0xAA to '“', 0xAB to '«', 0xAC to '←', 0xAD to '↑', 0xAE to '→', 0xAF to '↓',
        0xB0 to '°', 0xB1 to '±', 0xB2 to '²', 0xB3 to '³', 0xB4 to '×', 0xB5 to 'µ', 0xB6 to '¶', 0xB7 to '·',
        0xB8 to '÷', 0xB9 to '’', 0xBA to '”', 0xBB to '»', 0xBC to '¼', 0xBD to '½', 0xBE to '¾', 0xBF to '¿',
        0xD0 to '―', 0xD1 to '¹', 0xD2 to '®', 0xD3 to '©', 0xD4 to '™', 0xD5 to '♪', 0xD6 to '¬', 0xD7 to '¦',
        0xDC to '⅛', 0xDD to '⅜', 0xDE to '⅝', 0xDF to '⅞',
        0xE0 to 'Ω', 0xE1 to 'Æ', 0xE2 to 'Đ', 0xE3 to 'ª', 0xE4 to 'Ħ', 0xE6 to 'Ĳ', 0xE7 to 'Ŀ', 0xE8 to 'Ł',
        0xE9 to 'Ø', 0xEA to 'Œ', 0xEB to 'º', 0xEC to 'Þ', 0xED to 'Ŧ', 0xEE to 'Ŋ', 0xEF to 'ŉ',
        0xF0 to 'ĸ', 0xF1 to 'æ', 0xF2 to 'đ', 0xF3 to 'ð', 0xF4 to 'ħ', 0xF5 to 'ı', 0xF6 to 'ĳ', 0xF7 to 'ŀ',
        0xF8 to 'ł', 0xF9 to 'ø', 0xFA to 'œ', 0xFB to 'ß', 0xFC to 'þ', 0xFD to 'ŧ', 0xFE to 'ŋ', 0xFF to '­',
    )
    /** ISO 6937 non-spacing diacritics (0xC1-0xCF), written before the letter they go on. */
    private val ISO6937_ACCENT: Map<Int, Char> = mapOf(
        0xC1 to '̀', 0xC2 to '́', 0xC3 to '̂', 0xC4 to '̃', 0xC5 to '̄', 0xC6 to '̆',
        0xC7 to '̇', 0xC8 to '̈', 0xCA to '̊', 0xCB to '̧', 0xCD to '̋', 0xCE to '̨', 0xCF to '̌',
    )
    private val TELETEXT_COLORS = intArrayOf(
        0xFF000000.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFFFF00.toInt(),
        0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFF00FFFF.toInt(), 0xFFFFFFFF.toInt(),
    )

    fun parseEbuStl(b: ByteArray): List<Cue> {
        val gsi = String(b, 0, 1024, Charsets.ISO_8859_1)
        val fps = if (gsi.substring(3, 11).startsWith("STL30")) 30.0 else 25.0
        val cct = gsi.substring(12, 14)
        val altCharset: Charset? = when (cct) {
            "01" -> Charset.forName("ISO-8859-5"); "02" -> Charset.forName("ISO-8859-6")
            "03" -> Charset.forName("ISO-8859-7"); "04" -> Charset.forName("ISO-8859-8"); else -> null
        }
        val teletext = gsi[11] == '1' || gsi[11] == '2'
        val maxRows = gsi.substring(251, 253).trim().toIntOrNull()?.takeIf { it > 0 } ?: if (teletext) 23 else 23
        fun tc(o: Int) = (((b[o].toInt() and 0xFF) * 3600L + (b[o + 1].toInt() and 0xFF) * 60L + (b[o + 2].toInt() and 0xFF)) * 1000L +
            ((b[o + 3].toInt() and 0xFF) * 1000.0 / fps).roundToLong())
        val tcp = gsi.substring(256, 264).takeIf { it.all { c -> c.isDigit() } }?.let {
            ((it.substring(0, 2).toLong() * 3600 + it.substring(2, 4).toLong() * 60 + it.substring(4, 6).toLong()) * 1000) +
                (it.substring(6, 8).toLong() * 1000.0 / fps).roundToLong()
        } ?: 0L

        class Block(val sn: Int, val start: Long, val end: Long, val vp: Int, val jc: Int, val text: ByteArray)
        val blocks = ArrayList<Block>()
        var pending: Block? = null
        var off = 1024
        while (off + 128 <= b.size) {
            val ebn = b[off + 3].toInt() and 0xFF
            val cf = b[off + 15].toInt() and 0xFF
            val sn = (b[off + 1].toInt() and 0xFF) or ((b[off + 2].toInt() and 0xFF) shl 8)
            if (ebn != 0xFE && cf == 0) {
                val tf = b.copyOfRange(off + 16, off + 128)
                val prev = pending
                pending = if (prev != null && prev.sn == sn) Block(sn, prev.start, prev.end, prev.vp, prev.jc, prev.text + tf)
                else Block(sn, tc(off + 5), tc(off + 9), b[off + 13].toInt() and 0xFF, b[off + 14].toInt() and 0xFF, tf)
                if (ebn == 0xFF) { blocks.add(pending); pending = null }
            }
            off += 128
        }
        pending?.let { blocks.add(it) }
        // Programme start offset (often 10:00:00:00) when every cue is after it.
        val shift = if (tcp > 0 && blocks.isNotEmpty() && blocks.all { it.start >= tcp }) tcp else 0L

        val out = ArrayList<Cue>()
        for (bl in blocks) {
            val runs = ArrayList<Run>()
            var style = RunStyle(color = 0xFFFFFFFF.toInt())
            var boxed = false
            var doubleHeight = false
            val sb = StringBuilder()
            var accent: Char? = null
            fun flush() { if (sb.isNotEmpty()) { runs.add(Run(Normalizer.normalize(sb.toString(), Normalizer.Form.NFC), style)); sb.clear() } }
            fun restyle(s: RunStyle) { if (s != style) { flush(); style = s } }
            for (x in bl.text) {
                val c = x.toInt() and 0xFF
                when {
                    c == 0x8F -> {}
                    c in 0x00..0x07 -> { restyle(style.copy(color = TELETEXT_COLORS[c])); if (sb.isNotEmpty() || runs.isNotEmpty()) sb.append(' ') }
                    c == 0x0A || c == 0x84 -> boxed = true
                    c == 0x0B || c == 0x85 -> {}
                    c == 0x0C -> doubleHeight = false
                    c == 0x0D -> doubleHeight = true
                    c == 0x1C -> restyle(style.copy(backColor = 0xFF000000.toInt()))
                    c == 0x1D -> restyle(style.copy(backColor = style.color))
                    c == 0x80 -> restyle(style.copy(italic = true))
                    c == 0x81 -> restyle(style.copy(italic = false))
                    c == 0x82 -> restyle(style.copy(underline = true))
                    c == 0x83 -> restyle(style.copy(underline = false))
                    c == 0x8A -> { if (sb.isNotEmpty() && sb.last() != '\n' || runs.isNotEmpty()) sb.append('\n'); flush(); style = style.copy(color = 0xFFFFFFFF.toInt(), backColor = null) }
                    c < 0x20 || c in 0x86..0x9F -> {}
                    altCharset != null && c >= 0x20 && c != 0x7F -> sb.append(String(byteArrayOf(x), altCharset))
                    c in 0xC1..0xCF -> accent = ISO6937_ACCENT[c]
                    c in 0x20..0x7E -> { sb.append(c.toChar()); accent?.let { sb.append(it); accent = null } }
                    else -> ISO6937_HI[c]?.let { sb.append(it) }
                }
            }
            flush()
            // Trim spaces and blank lines left by the fixed-width text field.
            val cleaned = trimRuns(runs)
            if (cleaned.isEmpty()) continue
            val col = when (bl.jc) { 1 -> 0; 3 -> 2; else -> 1 }
            val pl = if (bl.vp in 1..maxRows) {
                val frac = (bl.vp - 1).toFloat() / maxRows
                if (frac > 0.6f) Placement(align = 1 + col, box = boxed)
                else Placement(align = 7 + col, posX = when (col) { 0 -> 0.1f; 2 -> 0.9f; else -> 0.5f }, posY = 0.05f + frac * 0.9f, box = boxed)
            } else Placement(align = 2 + col - 1, box = boxed)
            val sized = if (doubleHeight) cleaned else cleaned
            out.addIfNotNull(cueOf(bl.start - shift, bl.end - shift, sized, pl.copy(boxColor = if (boxed) 0xFF000000.toInt() else null)))
        }
        return out
    }

    private fun MutableList<Cue>.addIfNotNull(c: Cue?) { if (c != null) add(c) }

    /** Collapses repeated spaces, trims each line and drops empty lines, keeping run styles. */
    private fun trimRuns(runs: List<Run>): List<Run> {
        val joined = runs.joinToString("") { it.text }
        val lines = joined.split('\n').map { it.trim().replace(Regex(" {2,}"), " ") }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        // Rebuild by walking the original runs and keeping characters that survive.
        val target = lines.joinToString("\n")
        val out = ArrayList<Run>()
        var ti = 0
        for (r in runs) {
            val sb = StringBuilder()
            for (ch in r.text) {
                if (ti < target.length && ch == target[ti]) { sb.append(ch); ti++ }
                else if (ti < target.length && target[ti] == '\n' && ch == '\n') { sb.append(ch); ti++ }
            }
            if (sb.isNotEmpty()) out.add(Run(sb.toString(), r.style))
        }
        if (ti < target.length) return listOf(Run(target, runs.first().style))
        return out
    }

    // ------------------------------------------------------------------ YouTube timed text

    private fun xml(t: String): org.w3c.dom.Document {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = false
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
        return f.newDocumentBuilder().parse(InputSource(StringReader(t)))
    }

    private fun Element.children(name: String? = null): List<Element> {
        val out = ArrayList<Element>()
        val n = childNodes
        for (i in 0 until n.length) { val c = n.item(i); if (c is Element && (name == null || c.tagName == name)) out.add(c) }
        return out
    }

    private class YtPen(val style: RunStyle)
    private class YtWin(val align: Int?, val textAlign: Int?, val vertical: Boolean, val fill: Int?)
    private class YtPos(val ap: Int, val ah: Float, val av: Float)

    private fun ytColor(v: String?, alpha: Int?): Int? {
        val c = v?.removePrefix("#")?.toIntOrNull(16) ?: return null
        return ((alpha ?: 255).coerceIn(0, 255) shl 24) or (c and 0xFFFFFF)
    }

    private fun ytFont(fs: Int?): String? = when (fs) {
        1 -> "Courier New"; 2 -> "Times New Roman"; 3 -> "Lucida Console"; 5 -> "Comic Sans MS"; 6 -> "Monotype Corsiva"
        7 -> "sans-serif-smallcaps"; else -> null
    }

    private fun ytPenStyle(b: Boolean, i: Boolean, u: Boolean, fc: Int?, bc: Int?, et: Int?, ec: Int?, fs: Int?, sz: Int?, of: Int?): RunStyle {
        var s = RunStyle(bold = b, italic = i, underline = u, color = fc, backColor = bc, fontFamily = ytFont(fs))
        if (sz != null && sz != 100) s = s.copy(sizeScale = (1f + (sz - 100) / 400f).coerceIn(0.5f, 2.5f))
        when (et) {
            1 -> s = s.copy(shadowX = 0.06f, shadowY = 0.06f, shadowColor = ec, outlineScale = 0f)
            2 -> s = s.copy(shadowX = -0.04f, shadowY = -0.04f, shadowColor = ec, outlineScale = 0f)
            3 -> s = s.copy(outlineColor = ec, outlineScale = 1f)
            4 -> s = s.copy(shadowX = 0.05f, shadowY = 0.05f, shadowColor = ec, blur = 0.06f, outlineScale = 0f)
        }
        when (of) { 0 -> s = s.copy(sizeScale = s.sizeScale * 0.6f, baselineShift = 0.35f); 2 -> s = s.copy(sizeScale = s.sizeScale * 0.6f, baselineShift = -0.35f) }
        return s
    }

    /** YouTube anchor point (0 top-left .. 8 bottom-right, row by row from the top) to numpad. */
    private fun ytAlign(ap: Int) = when (ap) { 0 -> 7; 1 -> 8; 2 -> 9; 3 -> 4; 4 -> 5; 5 -> 6; 6 -> 1; 7 -> 2; 8 -> 3; else -> 2 }

    private fun ytPlacement(pos: YtPos?, win: YtWin?): Placement {
        var p = Placement()
        if (pos != null) {
            // YouTube maps 0-100% onto the 2.5%-97.5% band.
            p = p.copy(align = ytAlign(pos.ap), posX = 0.025f + pos.ah / 100f * 0.95f, posY = 0.025f + pos.av / 100f * 0.95f)
        }
        win?.textAlign?.let { p = p.copy(textAlign = it) }
        if (win?.vertical == true) p = p.copy(vertical = true)
        win?.fill?.let { if ((it ushr 24) > 0) p = p.copy(blockBox = true, blockBoxColor = it) }
        return p
    }

    fun parseYoutubeXml(t: String): List<Cue> {
        val doc = xml(t)
        val root = doc.documentElement
        val out = ArrayList<Cue>()
        if (root.tagName == "transcript") {
            // srv1: <text start="s" dur="s">
            for (e in root.children("text")) {
                val st = (e.getAttribute("start").toDoubleOrNull() ?: continue) * 1000
                val du = (e.getAttribute("dur").toDoubleOrNull() ?: 4.0) * 1000
                out.addIfNotNull(markupCue(st.roundToLong(), (st + du).roundToLong(), e.textContent))
            }
            return out
        }
        val head = root.children("head").firstOrNull()
        val pens = HashMap<String, YtPen>()
        val wins = HashMap<String, YtWin>()
        val poss = HashMap<String, YtPos>()
        head?.children("pen")?.forEach { e ->
            fun a(n: String) = e.getAttribute(n).takeIf { it.isNotEmpty() }
            pens[e.getAttribute("id")] = YtPen(ytPenStyle(a("b") == "1", a("i") == "1", a("u") == "1",
                ytColor(a("fc"), a("fo")?.toIntOrNull()), ytColor(a("bc"), a("bo")?.toIntOrNull()),
                a("et")?.toIntOrNull(), ytColor(a("ec"), null), a("fs")?.toIntOrNull(), a("sz")?.toIntOrNull(), a("of")?.toIntOrNull()))
        }
        head?.children("ws")?.forEach { e ->
            val ju = e.getAttribute("ju").toIntOrNull()
            val pd = e.getAttribute("pd").toIntOrNull()
            wins[e.getAttribute("id")] = YtWin(null, when (ju) { 0 -> 0; 1 -> 2; 2 -> 1; else -> null }, pd == 2 || pd == 3,
                ytColor(e.getAttribute("wfc").takeIf { it.isNotEmpty() }, e.getAttribute("wfo").toIntOrNull()))
        }
        head?.children("wp")?.forEach { e ->
            poss[e.getAttribute("id")] = YtPos(e.getAttribute("ap").toIntOrNull() ?: 7, e.getAttribute("ah").toFloatOrNull() ?: 50f, e.getAttribute("av").toFloatOrNull() ?: 100f)
        }
        val body = root.children("body").firstOrNull() ?: root
        val paras = body.children("p").ifEmpty { body.children("text") }
        for (p in paras) {
            if (p.getAttribute("a") == "1") continue // append events only extend a previous line
            val start = p.getAttribute("t").toLongOrNull() ?: p.getAttribute("start").toDoubleOrNull()?.times(1000)?.roundToLong() ?: continue
            val dur = p.getAttribute("d").toLongOrNull() ?: p.getAttribute("dur").toDoubleOrNull()?.times(1000)?.roundToLong() ?: 4000
            val pPen = pens[p.getAttribute("p")]?.style ?: RunStyle()
            val runs = ArrayList<Run>()
            val n = p.childNodes
            for (i in 0 until n.length) {
                val c = n.item(i)
                when {
                    c.nodeType == Node.TEXT_NODE -> runs.add(Run(c.textContent, pPen))
                    c is Element && c.tagName == "s" -> {
                        var st = pens[c.getAttribute("p")]?.style ?: pPen
                        c.getAttribute("t").toLongOrNull()?.let { if (it > 0) st = st.copy(showFromMs = it) }
                        runs.add(Run(c.textContent, st))
                    }
                    c is Element && c.tagName == "br" -> runs.add(Run("\n", pPen))
                }
            }
            val trimmed = runs.filter { it.text.isNotEmpty() }
            if (trimmed.all { it.text.isBlank() }) continue
            out.addIfNotNull(cueOf(start, start + dur, trimmed, ytPlacement(poss[p.getAttribute("wp")], wins[p.getAttribute("ws")])))
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    fun parseJson3(t: String): List<Cue> {
        val root = MiniJson.parse(t) as? Map<String, Any?> ?: return emptyList()
        fun Map<String, Any?>.i(k: String) = (this[k] as? Double)?.toInt()
        val pens = (root["pens"] as? List<Map<String, Any?>>).orEmpty().map { p ->
            fun col(k: String) = p.i(k)?.let { it and 0xFFFFFF }?.let { "#%06x".format(it) }
            ytPenStyle(p.i("bAttr") == 1, p.i("iAttr") == 1, p.i("uAttr") == 1, ytColor(col("fcForeColor"), p.i("foForeAlpha")),
                ytColor(col("bcBackColor"), p.i("boBackAlpha")), p.i("etEdgeType"), ytColor(col("ecEdgeColor"), null),
                p.i("fsFontStyle"), p.i("szPenSize"), p.i("ofOffset"))
        }
        val wins = (root["wsWinStyles"] as? List<Map<String, Any?>>).orEmpty().map { w ->
            val pd = w.i("pdPrintDir")
            YtWin(null, when (w.i("juJustifCode")) { 0 -> 0; 1 -> 2; 2 -> 1; else -> null }, pd == 2 || pd == 3, null)
        }
        val poss = (root["wpWinPositions"] as? List<Map<String, Any?>>).orEmpty().map { w ->
            YtPos(w.i("apPoint") ?: 7, (w["ahHorPos"] as? Double)?.toFloat() ?: 50f, (w["avVerPos"] as? Double)?.toFloat() ?: 100f)
        }
        val out = ArrayList<Cue>()
        for (ev in (root["events"] as? List<Map<String, Any?>>).orEmpty()) {
            if (ev.i("aAppend") == 1) continue
            val start = (ev["tStartMs"] as? Double)?.toLong() ?: continue
            val dur = (ev["dDurationMs"] as? Double)?.toLong() ?: continue
            val segs = ev["segs"] as? List<Map<String, Any?>> ?: continue
            val evPen = ev.i("pPenId")?.let { pens.getOrNull(it) } ?: RunStyle()
            val runs = segs.mapNotNull { s ->
                val text = s["utf8"] as? String ?: return@mapNotNull null
                var st = s.i("pPenId")?.let { pens.getOrNull(it) } ?: evPen
                s.i("tOffsetMs")?.let { if (it > 0) st = st.copy(showFromMs = it.toLong()) }
                Run(text, st)
            }
            if (runs.all { it.text.isBlank() }) continue
            out.addIfNotNull(cueOf(start, start + dur, runs, ytPlacement(ev.i("wpWinPosId")?.let { poss.getOrNull(it) }, ev.i("wsWinStyleId")?.let { wins.getOrNull(it) })))
        }
        return out
    }

    // ------------------------------------------------------------------ LRC

    private val lrcTime = Regex("""\[(\d+):(\d{1,2}(?:[.:]\d{1,3})?)]""")
    private val lrcWord = Regex("""<(\d+):(\d{1,2}(?:[.:]\d{1,3})?)>""")
    private val lrcTag = Regex("""^\[([a-zA-Z#]+):(.*)]\s*$""")

    private fun lrcMs(m: String, s: String): Long {
        val parts = s.replace(':', '.').split('.')
        val frac = parts.getOrNull(1)?.let { f -> when (f.length) { 1 -> f.toLong() * 100; 2 -> f.toLong() * 10; else -> f.take(3).toLong() } } ?: 0
        return (m.toLong() * 60 + parts[0].toLong()) * 1000 + frac
    }

    fun parseLrc(t: String): List<Cue> {
        var offset = 0L
        val lines = ArrayList<Pair<Long, String>>()
        for (raw in t.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (!lrcTime.containsMatchIn(line.take(12))) {
                lrcTag.find(line)?.let { if (it.groupValues[1].equals("offset", true)) offset = it.groupValues[2].trim().toLongOrNull() ?: 0 }
                continue
            }
            var rest = line; val times = ArrayList<Long>()
            while (true) { val m = lrcTime.find(rest) ?: break; if (m.range.first != 0) break; times.add(lrcMs(m.groupValues[1], m.groupValues[2])); rest = rest.substring(m.range.last + 1) }
            for (tm in times) lines.add(tm to rest)
        }
        lines.sortBy { it.first }
        val out = ArrayList<Cue>()
        // [offset] is positive when lyrics should appear sooner.
        for ((i, l) in lines.withIndex()) {
            val start = l.first - offset
            val next = lines.getOrNull(i + 1)?.first?.minus(offset)
            val end = (next ?: (start + 5000)).coerceAtMost(start + 10_000)
            var text = l.second
            var voice: String? = null
            Regex("""^(M|F|D|v\d+):\s*""").find(text)?.let { voice = it.groupValues[1]; text = text.substring(it.range.last + 1) }
            // Enhanced LRC: <mm:ss.xx> word timings become karaoke highlighting.
            val runs = ArrayList<Run>()
            var pos = 0; var curStart: Long? = null
            for (m in lrcWord.findAll(text)) {
                if (m.range.first > pos) runs.add(Run(text.substring(pos, m.range.first), RunStyle(voice = voice, karaokeStartMs = curStart?.let { it - l.first }, karaokeMode = 'v')))
                curStart = lrcMs(m.groupValues[1], m.groupValues[2]); pos = m.range.last + 1
            }
            if (pos < text.length) runs.add(Run(text.substring(pos), RunStyle(voice = voice, karaokeStartMs = curStart?.let { it - l.first }, karaokeMode = 'v')))
            val fixed = runs.map { r -> if (r.style.karaokeStartMs == null) r.copy(style = r.style.copy(karaokeMode = 'k')) else r.copy(style = r.style.copy(futureAlpha = 0.6f)) }
            out.addIfNotNull(cueOf(start, end, fixed))
        }
        return out
    }

    // ------------------------------------------------------------------ RealText

    private val rtTime = Regex("""<time\s+([^>]*)/?>""", RegexOption.IGNORE_CASE)
    private fun rtAttr(attrs: String, n: String) = Regex("""\b$n\s*=\s*"?([^"\s/>]+)""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1)
    private fun rtClock(v: String?): Long? {
        if (v == null) return null
        val p = v.split(':')
        val secs = p.last().toDoubleOrNull() ?: return null
        var total = secs
        if (p.size >= 2) total += (p[p.size - 2].toDoubleOrNull() ?: 0.0) * 60
        if (p.size >= 3) total += (p[p.size - 3].toDoubleOrNull() ?: 0.0) * 3600
        if (p.size >= 4) total += (p[p.size - 4].toDoubleOrNull() ?: 0.0) * 86400
        return (total * 1000).roundToLong()
    }

    fun parseRealText(t: String): List<Cue> {
        val win = Regex("""<window\b([^>]*)>""", RegexOption.IGNORE_CASE).find(t)
        val winDur = win?.let { rtClock(rtAttr(it.groupValues[1], "duration")) }
        val winColor = win?.let { rtAttr(it.groupValues[1], "color") }
        val bg = win?.let { rtAttr(it.groupValues[1], "bgcolor") }?.let { CssSheet.color(it) }
        val body = t.substring(win?.range?.last?.plus(1) ?: 0).replace(Regex("""</window>.*""", RegexOption.DOT_MATCHES_ALL), "")
        val marks = rtTime.findAll(body).toList()
        val out = ArrayList<Cue>()
        val visible = StringBuilder()
        for ((i, m) in marks.withIndex()) {
            val begin = rtClock(rtAttr(m.groupValues[1], "begin")) ?: continue
            val endAttr = rtClock(rtAttr(m.groupValues[1], "end"))
            var chunk = body.substring(m.range.last + 1, marks.getOrNull(i + 1)?.range?.first ?: body.length)
            if (Regex("""^\s*<clear\s*/?>""", RegexOption.IGNORE_CASE).containsMatchIn(chunk)) { visible.clear(); chunk = chunk.replaceFirst(Regex("""<clear\s*/?>""", RegexOption.IGNORE_CASE), "") }
            visible.append(chunk)
            val nextBegin = marks.getOrNull(i + 1)?.let { rtClock(rtAttr(it.groupValues[1], "begin")) }
            val end = listOfNotNull(endAttr, nextBegin, winDur).minOrNull() ?: (begin + 4000)
            val markup = visible.toString()
                .replace(Regex("""<center>|</center>|<p>|</p>|<pos[^>]*>|<required>|</required>|<ol>|</ol>|<ul>|</ul>|<li>|</li>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*\n\s*"""), " ").replace(Regex("""\s*<br\s*/?>\s*""", RegexOption.IGNORE_CASE), "<br>").trim()
            val base = RunStyle(color = winColor?.let { CssSheet.color(it) })
            out.addIfNotNull(markupCue(begin, end, markup, base, Placement(box = bg != null, boxColor = bg)))
        }
        return out
    }

    // ------------------------------------------------------------------ QuickTime text

    fun parseQtText(t: String): List<Cue> {
        var timeScale = 600.0
        Regex("""\{timeScale:\s*(\d+)\}""", RegexOption.IGNORE_CASE).find(t)?.let { timeScale = it.groupValues[1].toDouble() }
        fun qtColor(v: String): Int? {
            val p = v.split(',').mapNotNull { it.trim().toIntOrNull() }
            if (p.size != 3) return null
            return (0xFF shl 24) or ((p[0] shr 8) shl 16) or ((p[1] shr 8) shl 8) or (p[2] shr 8)
        }
        var base = RunStyle()
        var align = 2
        val header = t.substringBefore('[')
        Regex("""\{textColor:\s*([^}]*)\}""", RegexOption.IGNORE_CASE).find(header)?.let { m -> qtColor(m.groupValues[1])?.let { base = base.copy(color = it) } }
        Regex("""\{font:\s*([^}]*)\}""", RegexOption.IGNORE_CASE).find(header)?.let { base = base.copy(fontFamily = it.groupValues[1].trim()) }
        val backColor = Regex("""\{backColor:\s*([^}]*)\}""", RegexOption.IGNORE_CASE).find(header)?.let { qtColor(it.groupValues[1]) }
        Regex("""\{justify:\s*(\w+)\}""", RegexOption.IGNORE_CASE).find(header)?.let { align = when (it.groupValues[1].lowercase()) { "left" -> 1; "right" -> 3; else -> 2 } }
        val stamp = Regex("""\[(\d+):(\d{2}):(\d{2})(?:\.(\d+))?]""")
        val marks = stamp.findAll(t).toList()
        val out = ArrayList<Cue>()
        for ((i, m) in marks.withIndex()) {
            val (h, mi, s) = m.destructured
            val frac = m.groupValues[4].takeIf { it.isNotEmpty() }?.toDouble()?.div(timeScale) ?: 0.0
            val start = ((h.toLong() * 3600 + mi.toLong() * 60 + s.toLong()) * 1000 + frac * 1000).roundToLong()
            val next = marks.getOrNull(i + 1) ?: break
            val (h2, mi2, s2) = next.destructured
            val frac2 = next.groupValues[4].takeIf { it.isNotEmpty() }?.toDouble()?.div(timeScale) ?: 0.0
            val end = ((h2.toLong() * 3600 + mi2.toLong() * 60 + s2.toLong()) * 1000 + frac2 * 1000).roundToLong()
            val text = t.substring(m.range.last + 1, next.range.first).trim('\n', '\r')
            // Inline {bold} {italic} {underline} {plain} {textColor:r,g,b} become markup.
            val markup = Regex("""\{(\w+)(?::\s*([^}]*))?\}""").replace(text) { mm ->
                when (mm.groupValues[1].lowercase()) {
                    "bold" -> "<b>"; "italic" -> "<i>"; "underline" -> "<u>"; "plain" -> "</b></i></u>"
                    "textcolor" -> qtColor(mm.groupValues[2])?.let { "<font color=\"#%06x\">".format(it and 0xFFFFFF) } ?: ""
                    else -> ""
                }
            }
            out.addIfNotNull(markupCue(start, end, markup.trim(), base, Placement(align = align, box = backColor != null && backColor != 0xFF000000.toInt() || false, boxColor = backColor)))
        }
        return out
    }

    // ------------------------------------------------------------------ Spruce STL (DVD Studio Pro)

    private val spruceLine = Regex("""^\s*(\d{2}):(\d{2}):(\d{2})[:;](\d{2})\s*,\s*(\d{2}):(\d{2}):(\d{2})[:;](\d{2})\s*,\s?(.*)$""")

    fun parseSpruce(t: String): List<Cue> {
        val lines = t.lines()
        val maxFrame = lines.mapNotNull { spruceLine.find(it) }.maxOfOrNull { maxOf(it.groupValues[4].toInt(), it.groupValues[8].toInt()) } ?: 0
        val fps = if (maxFrame >= 25) 30.0 else 25.0
        var base = RunStyle()
        var align = 2
        val out = ArrayList<Cue>()
        for (line in lines) {
            val dir = Regex("""^\s*\$(\w+)\s*=\s*(.*)$""").find(line)
            if (dir != null) {
                val v = dir.groupValues[2].trim()
                when (dir.groupValues[1].lowercase()) {
                    "fontname" -> base = base.copy(fontFamily = v)
                    "bold" -> base = base.copy(bold = v.equals("true", true))
                    "italic" -> base = base.copy(italic = v.equals("true", true))
                    "underlined" -> base = base.copy(underline = v.equals("true", true))
                    "vertalign" -> align = when (v.lowercase()) { "top" -> 8; "center" -> 5; else -> 2 } - 1 + (align - 1) % 3
                    "horzalign" -> align = ((align - 1) / 3) * 3 + when (v.lowercase()) { "left" -> 1; "right" -> 3; else -> 2 }
                }
                continue
            }
            val m = spruceLine.find(line) ?: continue
            val g = m.groupValues
            fun tc(o: Int) = ((g[o].toLong() * 3600 + g[o + 1].toLong() * 60 + g[o + 2].toLong()) * 1000) + (g[o + 3].toLong() * 1000 / fps).roundToLong()
            // ^B ^I ^U toggle bold/italic/underline; | is a line break.
            var b = false; var i = false; var u = false
            val sb = StringBuilder()
            var k = 0
            val txt = g[9]
            while (k < txt.length) {
                if (txt[k] == '^' && k + 1 < txt.length && txt[k + 1].uppercaseChar() in "BIU") {
                    when (txt[k + 1].uppercaseChar()) {
                        'B' -> { sb.append(if (b) "</b>" else "<b>"); b = !b }
                        'I' -> { sb.append(if (i) "</i>" else "<i>"); i = !i }
                        'U' -> { sb.append(if (u) "</u>" else "<u>"); u = !u }
                    }
                    k += 2; continue
                }
                sb.append(if (txt[k] == '|') "\n" else txt[k].toString()); k++
            }
            out.addIfNotNull(markupCue(tc(1), tc(5), sb.toString(), base, Placement(align = align)))
        }
        return out
    }

    // ------------------------------------------------------------------ TMPlayer / VPlayer, MPSub

    private val tmLine = Regex("""^\s*(\d{1,2}):(\d{2}):(\d{2})(?:\.\d+)?(?:,\d)?\s*[:=]\s?(.*)$""")

    fun parseTmPlayer(t: String): List<Cue> {
        val rows = t.lines().mapNotNull { tmLine.find(it) }.map { m ->
            ((m.groupValues[1].toLong() * 3600 + m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong()) * 1000) to m.groupValues[4]
        }
        val out = ArrayList<Cue>()
        for ((i, r) in rows.withIndex()) {
            if (r.second.isBlank()) continue
            val words = r.second.split(Regex("""\s+""")).size
            val natural = (1500 + words * 300L).coerceAtMost(7000)
            val end = rows.getOrNull(i + 1)?.first?.let { minOf(it, r.first + natural.coerceAtLeast(2000)) } ?: (r.first + natural)
            // TMPlayer uses | for line breaks and MPL2-style / for italics.
            val text = r.second.split('|').joinToString("\n") { l -> if (l.startsWith("/")) "<i>${l.drop(1)}</i>" else l }
            out.addIfNotNull(markupCue(r.first, maxOf(end, r.first + 500), text))
        }
        return out
    }

    fun parseMpSub(t: String): List<Cue> {
        val fmt = Regex("""FORMAT\s*=\s*(\S+)""", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1) ?: "TIME"
        val fps = fmt.toDoubleOrNull()
        val unit = if (fps != null) 1000.0 / fps else 1000.0
        var clock = 0.0
        val out = ArrayList<Cue>()
        val blocks = t.split(Regex("""\n\s*\n"""))
        for (b in blocks) {
            val lines = b.trim().lines()
            val m = Regex("""^\s*(-?[\d.]+)\s+([\d.]+)\s*$""").find(lines.firstOrNull() ?: continue) ?: continue
            val wait = m.groupValues[1].toDouble(); val dur = m.groupValues[2].toDouble()
            val start = clock + wait * unit
            val end = start + dur * unit
            clock = end
            out.addIfNotNull(markupCue(start.roundToLong(), end.roundToLong(), lines.drop(1).joinToString("\n")))
        }
        return out
    }
}
