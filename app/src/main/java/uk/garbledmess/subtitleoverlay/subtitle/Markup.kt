package uk.garbledmess.subtitleoverlay.subtitle

/**
 * Turns cue text with inline markup into styled [Run]s. One reader handles every text format's
 * inline syntax, because files mix them freely:
 *  - HTML-style tags: i/em, b/strong, u/ins, s/strike/del, font (color, face, size), span (style,
 *    class), big/small, sub/sup, tt/code, br, p (SAMI), center
 *  - WebVTT: c.classes, v voice, lang, ruby/rt, inline timestamps (karaoke/paint-on), entities
 *  - ASS override blocks in braces (also found inside SRT files): see [AssOverrideState]
 *  - CSS from WebVTT STYLE / SAMI STYLE blocks and inline style="" attributes
 */
object Markup {

    class Ctx(
        val base: RunStyle = RunStyle(),
        val placement: Placement = Placement(),
        val css: CssSheet? = null,
        val ass: AssScript? = null,
        val assStyle: AssStyle? = null,
        val cueId: String? = null,
        /** WebVTT: classes and voice spans are meaningful, timestamps are karaoke. */
        val vtt: Boolean = false,
        val cueStartMs: Long = 0,
        val voice: String? = null,
    )

    class Result(val runs: List<Run>, val placement: Placement, val drawings: List<Drawing>) {
        val rich get() = RichCue(runs, placement, drawings)
        val html get() = toHtml(runs)
    }

    private val token = Regex("""<[^<>]*>|\{[^{}]*\}|[^<{]+|[<{]""")
    private val vttTimestamp = Regex("""^(?:(\d+):)?(\d{1,2}):(\d{2})\.(\d{1,3})$""")
    private val attrRe = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")

    private val htmlSizes = mapOf(1 to 0.63f, 2 to 0.82f, 3 to 1f, 4 to 1.13f, 5 to 1.5f, 6 to 2f, 7 to 3f)

    /** Built-in WebVTT colour classes (and bg_ variants). */
    private val vttColors = mapOf(
        "white" to 0xFFFFFFFF.toInt(), "lime" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
        "red" to 0xFFFF0000.toInt(), "yellow" to 0xFFFFFF00.toInt(), "magenta" to 0xFFFF00FF.toInt(),
        "blue" to 0xFF0000FF.toInt(), "black" to 0xFF000000.toInt(),
    )

    private data class Frame(val tag: String, val before: RunStyle, val el: CssSheet.El?)

    fun parse(raw: String, ctx: Ctx): Result {
        val runs = ArrayList<Run>()
        val drawings = ArrayList<Drawing>()
        val frames = ArrayList<Frame>()
        val assState = AssOverrideState(ctx.ass, ctx.base, ctx.placement, ctx.assStyle, ctx.voice)
        var style = ctx.base.copy(voice = ctx.base.voice ?: ctx.voice)
        var inRt = false
        val rtText = StringBuilder()
        var rubyStartRun = -1
        val future = ctx.css?.futureDecls().orEmpty()
        val futureColor = future["color"]?.let { CssSheet.color(it) }
        val futureAlpha = future["opacity"]?.toFloatOrNull() ?: if (future["visibility"] == "hidden") 0f else null

        fun openEl(tag: String, newStyle: RunStyle, el: CssSheet.El? = null) {
            frames.add(Frame(tag, style, el))
            var s = newStyle
            if (el != null && ctx.css != null) {
                for (r in ctx.css.rules) if (r.sel.pseudo == null && !r.sel.any && ctx.css.matches(r.sel, listOf(el), null)) {
                    s = CssSheet.applyDecls(s, r.decls)
                }
            }
            style = s
        }

        fun closeEl(tag: String) {
            val idx = frames.indexOfLast { it.tag == tag }
            if (idx < 0) return
            style = frames[idx].before
            while (frames.size > idx) frames.removeAt(frames.size - 1)
        }

        fun addText(t: String) {
            if (t.isEmpty()) return
            if (inRt) { rtText.append(t); return }
            if (assState.drawLevel > 0 && ctx.ass != null) {
                val cmds = AssScript.drawing(t, assState.drawLevel, ctx.ass)
                if (cmds.isNotEmpty()) drawings.add(Drawing(cmds, assState.style))
                return
            }
            val last = runs.lastOrNull()
            if (last != null && last.style == style) runs[runs.size - 1] = Run(last.text + t, style)
            else runs.add(Run(t, style))
        }

        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        for (m in token.findAll(text)) {
            val t = m.value
            when {
                t.startsWith("<") && t.endsWith(">") && t.length > 2 -> {
                    val inner = t.substring(1, t.length - 1).trim()
                    val closing = inner.startsWith("/")
                    val body = inner.removePrefix("/").trim()
                    // WebVTT inline timestamp: <00:00:05.000>
                    vttTimestamp.find(body)?.let { ts ->
                        val (h, mi, se, fr) = ts.destructured
                        val ms = ((h.ifEmpty { "0" }.toLong() * 60 + mi.toLong()) * 60 + se.toLong()) * 1000 + fr.padEnd(3, '0').toLong()
                        style = style.copy(karaokeStartMs = ms - ctx.cueStartMs, karaokeMode = 'v', futureColor = futureColor, futureAlpha = futureAlpha)
                        return@let
                    }
                    if (vttTimestamp.matches(body)) continue
                    val nameAndClasses = body.split(Regex("""[\s/]"""), limit = 2)[0]
                    val parts = nameAndClasses.split('.')
                    val name = parts[0].lowercase()
                    val classes = parts.drop(1).map { it.lowercase() }.toSet()
                    val attrs = attrRe.findAll(body).associate { a -> a.groupValues[1].lowercase() to (a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } }) }
                    if (closing) {
                        when (name) {
                            "rt" -> {
                                inRt = false
                                val target = if (rubyStartRun in runs.indices) rubyStartRun else runs.lastIndex
                                if (target >= 0 && rtText.isNotBlank()) {
                                    // Attach the reading to the whole ruby base.
                                    val merged = runs.subList(target, runs.size).joinToString("") { it.text }
                                    val st = runs[target].style.copy(ruby = rtText.toString().trim())
                                    while (runs.size > target) runs.removeAt(runs.size - 1)
                                    runs.add(Run(merged, st))
                                }
                                rtText.clear()
                            }
                            "ruby" -> rubyStartRun = -1
                            "em" -> closeEl("i")
                            "strong" -> closeEl("b")
                            "ins" -> closeEl("u")
                            "strike", "del" -> closeEl("s")
                            else -> closeEl(name)
                        }
                        continue
                    }
                    val inlineCss = attrs["style"]?.let { CssSheet.parseDecls(it) }
                    fun withInline(s: RunStyle) = if (inlineCss != null) CssSheet.applyDecls(s, inlineCss) else s
                    when (name) {
                        "i", "em" -> openEl("i", withInline(style.copy(italic = true)), CssSheet.El("i", classes))
                        "b", "strong" -> openEl("b", withInline(style.copy(bold = true)), CssSheet.El("b", classes))
                        "u", "ins" -> openEl("u", withInline(style.copy(underline = true)), CssSheet.El("u", classes))
                        "s", "strike", "del" -> openEl("s", withInline(style.copy(strike = true)), CssSheet.El("s", classes))
                        "big" -> openEl("big", style.copy(sizeScale = style.sizeScale * 1.2f))
                        "small" -> openEl("small", style.copy(sizeScale = style.sizeScale * 0.83f))
                        "sup" -> openEl("sup", style.copy(sizeScale = style.sizeScale * 0.7f, baselineShift = -0.35f))
                        "sub" -> openEl("sub", style.copy(sizeScale = style.sizeScale * 0.7f, baselineShift = 0.2f))
                        "tt", "code" -> openEl(name, style.copy(fontFamily = "monospace"))
                        "font" -> {
                            var s = style
                            attrs["color"]?.let { CssSheet.color(it) }?.let { s = s.copy(color = it) }
                            attrs["face"]?.let { s = s.copy(fontFamily = it.split(',').first().trim()) }
                            attrs["size"]?.let { sz ->
                                val n = sz.trim()
                                val v = when {
                                    n.startsWith("+") || n.startsWith("-") -> n.toIntOrNull()?.let { htmlSizes[(3 + it).coerceIn(1, 7)] }
                                    n.toIntOrNull()?.let { it in 1..7 } == true -> htmlSizes[n.toInt()]
                                    // Some SRT files use point sizes (e.g. size="24"): relative to 22pt.
                                    else -> n.toFloatOrNull()?.let { (it / 22f).coerceIn(0.4f, 3f) }
                                }
                                if (v != null) s = s.copy(sizeScale = style.sizeScale * v)
                            }
                            openEl("font", withInline(s))
                        }
                        "span", "p", "div" -> openEl(name, withInline(style), CssSheet.El(name, classes + (attrs["class"]?.lowercase()?.split(' ')?.toSet() ?: emptySet()), attrs["id"]))
                        "c" -> {
                            var s = style
                            for (c in classes) {
                                vttColors[c]?.let { s = s.copy(color = it) }
                                if (c.startsWith("bg_")) vttColors[c.removePrefix("bg_")]?.let { s = s.copy(backColor = it) }
                            }
                            openEl("c", s, CssSheet.El("c", classes))
                        }
                        "v" -> {
                            val voice = body.split(Regex("""\s+"""), limit = 2).getOrNull(1)?.trim()?.ifEmpty { null }
                            openEl("v", style.copy(voice = voice ?: style.voice), CssSheet.El("v", classes, voice = voice))
                        }
                        "lang" -> openEl("lang", style, CssSheet.El("lang", classes, lang = body.split(Regex("""\s+"""), limit = 2).getOrNull(1)?.lowercase()))
                        "ruby" -> { rubyStartRun = runs.size; openEl("ruby", style, CssSheet.El("ruby", classes)) }
                        "rt" -> { inRt = true; rtText.clear() }
                        "rp" -> inRt = true // fallback brackets: drop
                        "br" -> addText("\n")
                        // Unknown tags (script, center, timestamps we couldn't read...) are dropped.
                    }
                }
                t.startsWith("{") && t.endsWith("}") && t.length > 1 -> {
                    val inner = t.substring(1, t.length - 1)
                    if (inner.contains('\\')) {
                        assState.style = style
                        assState.apply(inner)
                        style = assState.style
                    } else if (inner.isBlank()) {
                        // ASS comment blocks are allowed to be empty.
                    } else if (ctx.ass != null) {
                        // In ASS, braces without tags are comments.
                    } else addText(t)
                }
                else -> {
                    var s = CueText.decodeEntities(t)
                    if (ctx.ass != null || s.contains("\\N") || s.contains("\\h")) {
                        s = s.replace("\\N", "\n").replace("\\h", " ")
                        s = s.replace("\\n", if (assState.placement.wrap == 2) "\n" else " ")
                    }
                    addText(s)
                }
            }
        }
        // Trim leading/trailing blank lines.
        while (runs.isNotEmpty() && runs.first().text.isBlank() && runs.first().style.backColor == null) runs.removeAt(0)
        while (runs.isNotEmpty() && runs.last().text.isBlank() && runs.last().style.backColor == null) runs.removeAt(runs.size - 1)
        if (runs.isNotEmpty()) {
            runs[0] = runs[0].copy(text = runs[0].text.trimStart('\n', ' '))
            runs[runs.size - 1] = runs.last().copy(text = runs.last().text.trimEnd('\n', ' '))
        }
        return Result(runs.filter { it.text.isNotEmpty() }, assState.placement, drawings)
    }

    /**
     * The simple HTML form (i, b, u, font color, br) used by the phone page, the hearing-impaired
     * filter and tests. White text and file-wide defaults are left out.
     */
    fun toHtml(runs: List<Run>): String {
        val sb = StringBuilder()
        val open = ArrayList<String>()
        fun tagsFor(s: RunStyle): List<String> = buildList {
            val c = s.color
            if (c != null && (c and 0xFFFFFF) != 0xFFFFFF && (c ushr 24) > 0) add("font color=\"#%06x\"".format(c and 0xFFFFFF))
            if (s.bold) add("b")
            if (s.italic) add("i")
            if (s.underline) add("u")
        }
        for (r in runs) {
            if (r.style.hidden) continue
            val want = tagsFor(r.style)
            // Keep the longest prefix of open tags that is still wanted, close the rest.
            var keep = 0
            while (keep < open.size && keep < want.size && open[keep] == want[keep]) keep++
            while (open.size > keep) { sb.append("</").append(open.removeAt(open.size - 1).substringBefore(' ')).append('>') }
            for (t in want.drop(keep)) { sb.append('<').append(t).append('>'); open.add(t) }
            sb.append(CueText.escape(r.text).replace("\n", "<br>"))
        }
        while (open.isNotEmpty()) sb.append("</").append(open.removeAt(open.size - 1).substringBefore(' ')).append('>')
        return CueText.trimBreaks(sb.toString())
    }
}
