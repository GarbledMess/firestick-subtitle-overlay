package uk.garbledmess.subtitleoverlay.subtitle

/**
 * Normalises cue text from any format into the safe HTML subset described on [Cue], and
 * provides helpers for plain text and hearing-impaired filtering.
 */
object CueText {

    data class Result(val html: String, val top: Boolean)

    private val token = Regex("""<[^<>]*>|\{[^{}]*\}|[^<{]+|[<{]""")
    private val colorAttr = Regex("""color\s*=\s*["']?(#?[0-9a-zA-Z]+)""", RegexOption.IGNORE_CASE)

    private val namedColors = mapOf(
        "white" to "#ffffff", "yellow" to "#ffff00", "red" to "#ff0000", "green" to "#00ff00",
        "lime" to "#00ff00", "blue" to "#0000ff", "cyan" to "#00ffff", "aqua" to "#00ffff",
        "magenta" to "#ff00ff", "fuchsia" to "#ff00ff", "black" to "#000000", "gray" to "#808080",
        "grey" to "#808080", "silver" to "#c0c0c0", "orange" to "#ffa500",
    )

    fun escape(s: String): String = buildString(s.length) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> append(ch)
        }
    }

    fun normaliseColor(raw: String): String? {
        val v = raw.trim().lowercase()
        namedColors[v]?.let { return it }
        val hex = v.removePrefix("#")
        return when {
            hex.length == 6 && hex.all { it.isDigit() || it in 'a'..'f' } -> "#$hex"
            hex.length == 3 && hex.all { it.isDigit() || it in 'a'..'f' } ->
                "#" + hex.map { "$it$it" }.joinToString("")
            else -> null
        }
    }

    /**
     * Converts SRT/VTT-style markup (HTML-ish tags plus stray ASS override blocks like
     * `{\an8}` or `{\i1}`) to the safe subset. Newlines become `<br>`.
     */
    fun fromMarkup(raw: String): Result {
        val sb = StringBuilder()
        val open = ArrayList<String>()
        var top = false

        fun openTag(name: String, html: String) { sb.append(html); open.add(name) }
        fun closeTag(name: String) {
            val idx = open.lastIndexOf(name)
            if (idx < 0) return
            // Close everything above it, then reopen those (keeps output well-formed).
            val above = open.subList(idx + 1, open.size).toList()
            for (t in above.asReversed()) sb.append("</").append(t).append('>')
            sb.append("</").append(name).append('>')
            open.removeAt(idx)
            repeat(above.size) { open.removeAt(open.size - 1) }
            for (t in above) { sb.append("<").append(t).append('>'); open.add(t) }
        }

        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        for (m in token.findAll(text)) {
            val t = m.value
            when {
                t.startsWith("<") && t.endsWith(">") && t.length > 2 -> {
                    val inner = t.substring(1, t.length - 1).trim()
                    val closing = inner.startsWith("/")
                    val name = inner.removePrefix("/").trim().split(Regex("""[\s./]""")).firstOrNull()?.lowercase() ?: ""
                    when (name) {
                        "i", "em" -> if (closing) closeTag("i") else openTag("i", "<i>")
                        "b", "strong" -> if (closing) closeTag("b") else openTag("b", "<b>")
                        "u" -> if (closing) closeTag("u") else openTag("u", "<u>")
                        "font" -> if (closing) closeTag("font") else {
                            val c = colorAttr.find(inner)?.groupValues?.get(1)?.let(::normaliseColor)
                            if (c != null) openTag("font", "<font color=\"$c\">")
                        }
                        "br" -> sb.append("<br>")
                        // Everything else (<v Speaker>, <c.class>, <ruby>, timestamps, <p>...) is dropped.
                    }
                }
                t.startsWith("{") && t.endsWith("}") && t.length > 1 -> {
                    val inner = t.substring(1, t.length - 1)
                    if (inner.startsWith("\\")) {
                        val ass = AssOverrides.parse(inner)
                        if (ass.top) top = true
                        ass.italic?.let { if (it) openTag("i", "<i>") else closeTag("i") }
                        ass.bold?.let { if (it) openTag("b", "<b>") else closeTag("b") }
                        ass.underline?.let { if (it) openTag("u", "<u>") else closeTag("u") }
                    } else if (inner.matches(Regex("""[yY]:[ibu]+"""))) {
                        // MicroDVD-style {y:i} inside text.
                        if ('i' in inner) openTag("i", "<i>")
                        if ('b' in inner) openTag("b", "<b>")
                        if ('u' in inner) openTag("u", "<u>")
                    } else {
                        sb.append(escape(t))
                    }
                }
                else -> sb.append(escape(decodeEntities(t)).replace("\n", "<br>"))
            }
        }
        for (tag in open.asReversed()) sb.append("</").append(tag).append('>')
        return Result(trimBreaks(sb.toString()), top)
    }

    /** Minimal entity decoding for text that may contain &amp; &lt; &nbsp; &#39; etc. */
    fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        return Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""").replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                else -> when (e.lowercase()) {
                    "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                    "nbsp" -> "\u00A0"; "hellip" -> "…"; "mdash" -> "—"; "ndash" -> "–"
                    "lrm", "rlm" -> ""
                    else -> m.value
                }
            }
        }
    }

    private val leadingBr = Regex("""^(\s|<br>)+""")
    private val trailingBr = Regex("""(\s|<br>)+$""")
    fun trimBreaks(html: String): String = html.replace(leadingBr, "").replace(trailingBr, "")

    /** Strips tags and decodes entities; `<br>` becomes a newline. */
    fun toPlain(html: String): String =
        decodeEntities(html.replace("<br>", "\n").replace(Regex("<[^>]*>"), ""))

    private val hiBrackets = Regex("""\[[^\]]*]|\([^)]*\)|♪[^♪]*♪|♪""")
    private val speakerLabel = Regex("""^(\s*(?:<[^>]+>)*\s*-?\s*)[A-Z][A-Z0-9 .'\-]{1,30}:\s*""")
    private val dashOnly = Regex("""^\s*(?:<[^>]+>)*\s*-?\s*(?:</[^>]+>)*\s*$""")

    /**
     * Removes hearing-impaired annotations: [door slams], (laughs), ♪ lyrics ♪ and
     * UPPERCASE speaker labels. Returns blank if nothing is left.
     */
    fun removeHearingImpaired(html: String): String {
        val lines = html.split("<br>").map { line ->
            line.replace(hiBrackets, "").replace(speakerLabel, "$1").replace(Regex("""\s{2,}"""), " ")
                .replace(Regex("""^((?:<[^/>][^>]*>)*)\s+"""), "$1")
                .replace(Regex("""\s+((?:</[^>]+>)*)$"""), "$1")
                .trim()
        }.filterNot { it.isBlank() || dashOnly.matches(it) || toPlain(it).isBlank() }
        // A single remaining dialogue line doesn't need its leading dash.
        val cleaned = if (lines.size == 1) listOf(lines[0].replaceFirst(Regex("""^(\s*(?:<[^>]+>)*)\s*-\s*"""), "$1")) else lines
        return cleaned.joinToString("<br>").trim()
    }
}

/** Subset of ASS override tags that affect plain subtitle display. */
object AssOverrides {
    data class Result(
        val italic: Boolean? = null,
        val bold: Boolean? = null,
        val underline: Boolean? = null,
        val top: Boolean = false,
        val drawing: Boolean = false,
    )

    private val tag = Regex("""\\(an|a|i|b|u|p)(-?\d+)""")

    fun parse(block: String): Result {
        var r = Result()
        for (m in tag.findAll(block)) {
            val v = m.groupValues[2].toIntOrNull() ?: continue
            r = when (m.groupValues[1]) {
                "an" -> r.copy(top = v in 7..9)
                "a" -> r.copy(top = v in 5..7) // legacy SSA alignment: 5-7 = top
                "i" -> r.copy(italic = v != 0)
                "b" -> r.copy(bold = v != 0)
                "u" -> r.copy(underline = v != 0)
                "p" -> r.copy(drawing = v != 0)
                else -> r
            }
        }
        return r
    }
}
