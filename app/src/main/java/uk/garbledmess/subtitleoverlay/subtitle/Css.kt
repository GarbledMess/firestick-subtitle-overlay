package uk.garbledmess.subtitleoverlay.subtitle

/**
 * A small CSS reader for the style sheets inside WebVTT (`STYLE` blocks with `::cue(...)`) and
 * SAMI (`<STYLE>` with `P {}`, `.CLASS {}`, `#ID {}`). Only what subtitles use is supported:
 * type, class, id, voice and language selectors, `:past`/`:future`, and the text properties.
 */
class CssSheet(val rules: List<Rule>) {

    /** One compound selector (all parts must match one element). */
    data class Sel(
        val tag: String? = null,
        val classes: Set<String> = emptySet(),
        val id: String? = null,
        val voice: String? = null,
        val lang: String? = null,
        val pseudo: String? = null,
        /** WebVTT bare `::cue` (matches every cue). */
        val any: Boolean = false,
    )

    data class Rule(val sel: Sel, val decls: Map<String, String>)

    /** An open element while walking cue text. */
    data class El(val tag: String, val classes: Set<String> = emptySet(), val id: String? = null, val voice: String? = null, val lang: String? = null)

    fun matches(sel: Sel, stack: List<El>, cueId: String?): Boolean {
        if (sel.any) return sel.pseudo == null
        if (sel.pseudo != null) return false // :past/:future are applied separately
        if (sel.id != null && sel.tag == null && sel.classes.isEmpty() && stack.none { it.id == sel.id }) return cueId == sel.id
        return stack.any { el ->
            (sel.tag == null || sel.tag == el.tag) &&
                sel.classes.all { it in el.classes } &&
                (sel.id == null || sel.id == el.id) &&
                (sel.voice == null || sel.voice == el.voice) &&
                (sel.lang == null || el.lang?.startsWith(sel.lang) == true)
        }
    }

    /** Applies every matching rule, in order, to [base]. */
    fun styleFor(stack: List<El>, cueId: String?, base: RunStyle): RunStyle {
        var s = base
        for (r in rules) if (matches(r.sel, stack, cueId)) s = applyDecls(s, r.decls)
        return s
    }

    /** Declarations from `::cue(:future)` rules, if any (used for karaoke-style WebVTT). */
    fun futureDecls(): Map<String, String> = rules.filter { it.sel.pseudo == "future" }.fold(emptyMap()) { a, r -> a + r.decls }
    fun pastDecls(): Map<String, String> = rules.filter { it.sel.pseudo == "past" }.fold(emptyMap()) { a, r -> a + r.decls }

    /** Rules whose selector names a SAMI P class (used to pick a language). */
    fun classRule(cls: String): Map<String, String>? =
        rules.filter { it.sel.classes.any { c -> c.equals(cls, true) } }.takeIf { it.isNotEmpty() }?.fold(emptyMap()) { a, r -> a + r.decls }

    companion object {
        private val ruleRe = Regex("""([^{}]+)\{([^}]*)\}""")

        fun parse(css: String): CssSheet {
            val clean = css.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
                .replace("<!--", "").replace("-->", "")
            val rules = ArrayList<Rule>()
            for (m in ruleRe.findAll(clean)) {
                val decls = parseDecls(m.groupValues[2])
                if (decls.isEmpty()) continue
                for (selText in m.groupValues[1].split(',')) parseSelector(selText.trim())?.let { rules.add(Rule(it, decls)) }
            }
            return CssSheet(rules)
        }

        fun parseDecls(s: String): Map<String, String> = s.split(';').mapNotNull { d ->
            val i = d.indexOf(':')
            if (i <= 0) null else d.substring(0, i).trim().lowercase() to d.substring(i + 1).replace("!important", "").trim()
        }.filter { it.second.isNotEmpty() }.toMap()

        fun parseSelector(raw: String): Sel? {
            var s = raw.trim()
            if (s.isEmpty()) return null
            if (s.startsWith("::cue")) {
                s = s.removePrefix("::cue").trim()
                if (s.isEmpty()) return Sel(any = true)
                if (s.startsWith("(") && s.endsWith(")")) s = s.substring(1, s.length - 1).trim() else if (s.startsWith(":")) {
                    // ::cue:past is not valid VTT but appears in the wild.
                } else return null
                if (s.isEmpty()) return Sel(any = true)
            }
            var pseudo: String? = null
            Regex(""":(past|future)""").find(s)?.let { pseudo = it.groupValues[1]; s = s.removeRange(it.range).trim() }
            var lang: String? = null
            Regex(""":lang\(([^)]+)\)""").find(s)?.let { lang = it.groupValues[1].trim().lowercase(); s = s.removeRange(it.range).trim() }
            var voice: String? = null
            Regex("""\[voice\s*=\s*["']?([^"'\]]+)["']?]""").find(s)?.let { voice = it.groupValues[1]; s = s.removeRange(it.range).trim() }
            Regex("""\[lang\s*=\s*["']?([^"'\]]+)["']?]""").find(s)?.let { lang = it.groupValues[1].lowercase(); s = s.removeRange(it.range).trim() }
            // Descendant selectors: keep the last compound only.
            s = s.split(Regex("""\s+|>""")).lastOrNull { it.isNotBlank() } ?: ""
            var id: String? = null
            Regex("""#([\w\-\\]+)""").find(s)?.let { id = it.groupValues[1].replace("\\", ""); s = s.removeRange(it.range) }
            val classes = Regex("""\.([\w\-]+)""").findAll(s).map { it.groupValues[1].lowercase() }.toSet()
            s = s.replace(Regex("""\.[\w\-]+"""), "")
            val tag = s.trim().lowercase().takeIf { it.isNotEmpty() && it != "*" }
            if (pseudo != null && tag == null && classes.isEmpty() && id == null && voice == null && lang == null) return Sel(pseudo = pseudo)
            return Sel(tag = tag, classes = classes, id = id, voice = voice, lang = lang, pseudo = pseudo)
        }

        private val named = mapOf(
            "white" to 0xFFFFFF, "black" to 0x000000, "red" to 0xFF0000, "lime" to 0x00FF00, "green" to 0x008000,
            "blue" to 0x0000FF, "yellow" to 0xFFFF00, "cyan" to 0x00FFFF, "aqua" to 0x00FFFF, "magenta" to 0xFF00FF,
            "fuchsia" to 0xFF00FF, "silver" to 0xC0C0C0, "gray" to 0x808080, "grey" to 0x808080, "maroon" to 0x800000,
            "olive" to 0x808000, "purple" to 0x800080, "teal" to 0x008080, "navy" to 0x000080, "orange" to 0xFFA500,
            "pink" to 0xFFC0CB, "brown" to 0xA52A2A, "gold" to 0xFFD700, "violet" to 0xEE82EE, "indigo" to 0x4B0082,
            "lightblue" to 0xADD8E6, "lightgreen" to 0x90EE90, "lightgray" to 0xD3D3D3, "lightgrey" to 0xD3D3D3,
            "darkgray" to 0xA9A9A9, "darkgrey" to 0xA9A9A9, "darkred" to 0x8B0000, "darkgreen" to 0x006400,
            "darkblue" to 0x00008B, "lightyellow" to 0xFFFFE0, "orangered" to 0xFF4500, "skyblue" to 0x87CEEB,
            "tomato" to 0xFF6347, "coral" to 0xFF7F50, "salmon" to 0xFA8072, "khaki" to 0xF0E68C, "turquoise" to 0x40E0D0,
        )

        /** Parses CSS/HTML/TTML colour syntax to ARGB, or null. Handles #rgb, #rgba, #rrggbb, #rrggbbaa, rgb(), rgba(), names. */
        fun color(raw: String?): Int? {
            if (raw == null) return null
            val v = raw.trim().lowercase()
            if (v.isEmpty() || v == "none" || v == "inherit") return null
            if (v == "transparent") return 0
            named[v]?.let { return (0xFF shl 24) or it }
            Regex("""^rgba?\(\s*([\d.]+%?)\s*[, ]\s*([\d.]+%?)\s*[, ]\s*([\d.]+%?)\s*(?:[,/]\s*([\d.]+%?))?\s*\)$""").find(v)?.let { m ->
                fun ch(s: String) = if (s.endsWith("%")) Math.round(s.dropLast(1).toFloat() * 2.55f) else Math.round(s.toFloat())
                val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.let { s ->
                    if (s.endsWith("%")) Math.round(s.dropLast(1).toFloat() * 2.55f)
                    else { val f = s.toFloat(); if (f <= 1f) Math.round(f * 255) else Math.round(f) }
                } ?: 255
                return (a.coerceIn(0, 255) shl 24) or (ch(m.groupValues[1]).coerceIn(0, 255) shl 16) or
                    (ch(m.groupValues[2]).coerceIn(0, 255) shl 8) or ch(m.groupValues[3]).coerceIn(0, 255)
            }
            val hex = v.removePrefix("#")
            if (!hex.all { it.isDigit() || it in 'a'..'f' }) return null
            return when (hex.length) {
                3 -> (0xFF shl 24) or hex.map { "$it$it" }.joinToString("").toInt(16)
                4 -> { val e = hex.map { "$it$it" }.joinToString(""); (e.substring(6, 8).toInt(16) shl 24) or e.substring(0, 6).toInt(16) }
                6 -> (0xFF shl 24) or hex.toInt(16)
                8 -> (hex.substring(6, 8).toInt(16) shl 24) or hex.substring(0, 6).toInt(16)
                else -> null
            }
        }

        /** Parses a CSS length into em units relative to the current text size (px assume 16px = 1em). */
        fun lengthEm(raw: String, percentBase: Float = 1f): Float? {
            val v = raw.trim().lowercase()
            Regex("""^(-?[\d.]+)\s*(em|%|px|pt|rem|vh|vw|c)?$""").find(v)?.let { m ->
                val n = m.groupValues[1].toFloatOrNull() ?: return null
                return when (m.groupValues[2]) {
                    "%" -> n / 100f * percentBase
                    "px" -> n / 16f
                    "pt" -> n / 12f
                    "vh" -> n / 5.33f // 5.33vh is the WebVTT default cue size
                    "vw" -> n / 3f
                    "c" -> n
                    else -> n
                }
            }
            return when (v) {
                "small", "smaller" -> 0.8f
                "x-small" -> 0.65f
                "large", "larger" -> 1.2f
                "x-large" -> 1.45f
                "medium", "normal" -> 1f
                else -> null
            }
        }

        /** Applies CSS declarations to a run style. */
        fun applyDecls(s0: RunStyle, d: Map<String, String>): RunStyle {
            var s = s0
            for ((k, v) in d) {
                val lv = v.lowercase()
                s = when (k) {
                    "color" -> color(v)?.let { s.copy(color = it) } ?: s
                    "background-color", "background" -> s.copy(backColor = color(v.split(' ').firstOrNull { color(it) != null } ?: v))
                    "opacity" -> v.toFloatOrNull()?.let { s.copy(alpha = it.coerceIn(0f, 1f)) } ?: s
                    "font-family" -> s.copy(fontFamily = v.split(',').first().trim().trim('"', '\''))
                    "font-size" -> lengthEm(v)?.let { s.copy(sizeScale = s.sizeScale * it) } ?: s
                    "font-weight" -> s.copy(bold = lv == "bold" || lv == "bolder" || (lv.toIntOrNull() ?: 400) >= 600)
                    "font-style" -> s.copy(italic = lv == "italic" || lv == "oblique")
                    "font" -> s.copy(bold = s.bold || "bold" in lv, italic = s.italic || "italic" in lv)
                    "text-decoration", "text-decoration-line" -> s.copy(
                        underline = "underline" in lv, strike = "line-through" in lv, overline = "overline" in lv,
                    )
                    "text-shadow" -> textShadow(s, v)
                    "-webkit-text-stroke", "text-stroke", "outline" -> stroke(s, v)
                    "-webkit-text-stroke-color", "outline-color" -> s.copy(outlineColor = color(v))
                    "visibility" -> s.copy(hidden = lv == "hidden")
                    "display" -> if (lv == "none") s.copy(hidden = true) else s
                    "letter-spacing" -> lengthEm(v)?.let { s.copy(spacing = it) } ?: s
                    "direction" -> s.copy(rtl = lv == "rtl")
                    else -> s
                }
            }
            return s
        }

        private fun textShadow(s: RunStyle, v: String): RunStyle {
            if (v.trim().lowercase() == "none") return s.copy(shadowX = 0f, shadowY = 0f, outlineScale = s.outlineScale)
            val first = v.split(Regex(""",(?![^(]*\))""")).first()
            val parts = first.trim().split(Regex("""\s+(?![^(]*\))"""))
            val c = parts.firstNotNullOfOrNull { color(it) }
            val lens = parts.mapNotNull { lengthEm(it) }
            return s.copy(shadowColor = c ?: s.shadowColor, shadowX = lens.getOrNull(0) ?: s.shadowX, shadowY = lens.getOrNull(1) ?: s.shadowY,
                blur = lens.getOrNull(2)?.let { it / 2 } ?: s.blur)
        }

        private fun stroke(s: RunStyle, v: String): RunStyle {
            val parts = v.trim().split(Regex("""\s+(?![^(]*\))"""))
            val c = parts.firstNotNullOfOrNull { color(it) }
            val w = parts.firstNotNullOfOrNull { lengthEm(it) }
            return s.copy(outlineColor = c ?: s.outlineColor, outlineScale = w?.let { it * 2 / 0.12f } ?: s.outlineScale)
        }
    }
}
