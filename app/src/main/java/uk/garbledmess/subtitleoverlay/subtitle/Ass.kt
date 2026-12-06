package uk.garbledmess.subtitleoverlay.subtitle

import kotlin.math.pow

/** One `Style:` line of an ASS/SSA script, in script units. */
data class AssStyle(
    val name: String,
    val fontName: String = "Arial",
    val fontSize: Float = 20f,
    val primary: Int = 0xFFFFFFFF.toInt(),
    val secondary: Int = 0xFFFF0000.toInt(),
    val outline: Int = 0xFF000000.toInt(),
    val back: Int = 0x80000000.toInt(),
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val scaleX: Float = 100f,
    val scaleY: Float = 100f,
    val spacing: Float = 0f,
    val angle: Float = 0f,
    val borderStyle: Int = 1,
    val outlineWidth: Float = 2f,
    val shadow: Float = 2f,
    /** Numpad alignment (SSA legacy values already converted). */
    val alignment: Int = 2,
    val marginL: Float = 10f,
    val marginR: Float = 10f,
    val marginV: Float = 10f,
)

/** Script-wide settings plus the style table. */
class AssScript(
    val playResX: Float,
    val playResY: Float,
    val wrapStyle: Int,
    val scaledBorder: Boolean,
    val styles: Map<String, AssStyle>,
    /** Size that maps to the viewer's chosen text size (the Default style, or the commonest). */
    val refSize: Float,
) {
    fun style(name: String?): AssStyle =
        styles[name?.trim()?.lowercase()?.removePrefix("*")] ?: styles["default"] ?: styles.values.firstOrNull() ?: AssStyle("Default")

    fun fx(x: Float) = x / playResX
    fun fy(y: Float) = y / playResY

    /** Base run style for an ASS style, in viewer-relative units. */
    fun runStyle(st: AssStyle, voice: String? = null): RunStyle {
        val fs = st.fontSize.coerceAtLeast(1f)
        val box = st.borderStyle == 3 || st.borderStyle == 4
        return RunStyle(
            color = st.primary,
            secondaryColor = st.secondary,
            outlineColor = st.outline,
            shadowColor = st.back,
            bold = st.bold,
            italic = st.italic,
            underline = st.underline,
            strike = st.strike,
            fontFamily = st.fontName,
            sizeScale = fs / refSize,
            scaleX = st.scaleX / 100f,
            scaleY = st.scaleY / 100f,
            spacing = st.spacing / fs,
            outlineScale = if (box) 0f else outlineScaleFor(st.outlineWidth, fs),
            shadowX = st.shadow / fs,
            shadowY = st.shadow / fs,
            voice = voice,
        )
    }

    fun outlineScaleFor(bord: Float, fs: Float) = (2f * bord / fs.coerceAtLeast(1f)) / OUTLINE_RATIO

    fun placement(st: AssStyle, layer: Int, ml: Float?, mr: Float?, mv: Float?): Placement = Placement(
        align = st.alignment,
        marginL = fx(ml ?: st.marginL),
        marginR = fx(mr ?: st.marginR),
        marginV = fy(mv ?: st.marginV),
        box = st.borderStyle == 3 || st.borderStyle == 4,
        boxColor = if (st.borderStyle == 3) st.outline else st.back,
        padding = if (st.borderStyle == 3) st.outlineWidth / st.fontSize.coerceAtLeast(1f) else null,
        rotZ = st.angle,
        layer = layer,
        wrap = wrapStyle,
        scaledToScreen = true,
        absoluteSize = refSize / playResY,
    )

    companion object {
        /** Default outline stroke as a fraction of text size; [RunStyle.outlineScale] multiplies it. */
        const val OUTLINE_RATIO = 0.12f

        /** `&HAABBGGRR&`, `&HBBGGRR`, or SSA decimal BGR, to ARGB (ASS alpha 00 = opaque). */
        fun color(raw: String?): Int? {
            if (raw == null) return null
            var v = raw.trim().trimEnd('&')
            val value: Long = if (v.startsWith("&H", true) || v.startsWith("H", true) || v.startsWith("0x", true)) {
                v = v.removePrefix("&").removePrefix("H").removePrefix("h").removePrefix("0x").removePrefix("0X")
                v.toLongOrNull(16) ?: return null
            } else v.toLongOrNull() ?: return null
            val a = 255 - ((value shr 24) and 0xFF).toInt()
            val b = ((value shr 16) and 0xFF).toInt()
            val g = ((value shr 8) and 0xFF).toInt()
            val r = (value and 0xFF).toInt()
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** `&H80&` to opacity 0..1. */
        fun alpha(raw: String?): Float? {
            val v = raw?.trim()?.trim('&')?.removePrefix("H")?.removePrefix("h") ?: return null
            val n = v.toIntOrNull(16) ?: return null
            return 1f - (n.coerceIn(0, 255) / 255f)
        }

        fun withAlpha(c: Int, a: Float) = (((a.coerceIn(0f, 1f) * 255).toInt()) shl 24) or (c and 0xFFFFFF)

        /** SSA v4 legacy alignment (1-3 bottom, 5-7 top, 9-11 middle) to numpad. */
        fun legacyAlign(a: Int): Int {
            val h = (a and 3).let { if (it == 0) 2 else it }
            return when {
                a and 4 != 0 -> h + 6
                a and 8 != 0 -> h + 3
                else -> h
            }
        }

        /** Parses an ASS vector drawing ("m 0 0 l 100 0 100 100") in script pixels, scaled by \p level. */
        fun drawing(text: String, level: Int, script: AssScript): List<DrawCmd> {
            val scale = 2f.pow(level - 1)
            val toks = text.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            val out = ArrayList<DrawCmd>()
            var op = 'm'
            val nums = ArrayList<Float>()
            fun flush() {
                if (nums.isEmpty() && op != 'c') return
                val per = when (op) { 'b' -> 6; 's' -> 2; 'p' -> 2; else -> 2 }
                if (op == 'c') { out.add(DrawCmd('c', FloatArray(0))); nums.clear(); return }
                var i = 0
                while (i + per <= nums.size) {
                    val arr = FloatArray(per) { k -> if (k % 2 == 0) script.fx(nums[i + k] / scale) else script.fy(nums[i + k] / scale) }
                    out.add(DrawCmd(if (op == 's' || op == 'p') 'l' else op, arr))
                    i += per
                    if (op == 'm' || op == 'n') op = 'l' // extra pairs after a move are lines
                }
                nums.clear()
            }
            for (t in toks) {
                val c = t.lowercase()
                if (c.length == 1 && c[0] in "mnlbspc") { flush(); op = c[0]; if (op == 'c') flush() }
                else t.toFloatOrNull()?.let { nums.add(it) }
            }
            flush()
            return out
        }
    }
}

/**
 * Applies ASS override blocks (`{\i1\c&H00FFFF&\pos(10,20)}`) to the current run style and the
 * cue placement. Covers the full VSFilter/libass tag set except \org-independent 3D clipping:
 * text style, colours and alpha per component, borders, shadows, blur, scaling, spacing,
 * rotation in 3D, shear, fonts, alignment, wrap style, reset, karaoke, position, movement,
 * fades, rectangular and vector clips, drawings, and \t animations of all animatable tags.
 */
class AssOverrideState(
    val script: AssScript?,
    var style: RunStyle,
    var placement: Placement,
    val baseStyle: AssStyle?,
    val voice: String? = null,
) {
    /** \p drawing level (0 = text). */
    var drawLevel = 0
    var karaokeCursor = 0L
    var placedByTag = false
    /** Like libass, only the first \an/\a in a line counts. */
    var alignedByTag = false
    private var currentFs: Float = baseStyle?.fontSize ?: 20f
    private var currentBord: Float? = null

    private fun fx(v: Float) = script?.fx(v) ?: (v / 384f)
    private fun fy(v: Float) = script?.fy(v) ?: (v / 288f)
    private val refSize get() = script?.refSize ?: 20f

    /** Splits a block's contents into (name, argument) pairs, respecting parentheses. */
    fun tags(block: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var i = block.indexOf('\\')
        while (i >= 0 && i < block.length) {
            var j = i + 1
            val nameStart = j
            if (j < block.length && block[j].isDigit()) j++
            while (j < block.length && block[j].isLetter()) j++
            var name = block.substring(nameStart, j)
            val arg: String
            if (j < block.length && block[j] == '(') {
                var depth = 0
                var k = j
                while (k < block.length) {
                    if (block[k] == '(') depth++
                    if (block[k] == ')') { depth--; if (depth == 0) break }
                    k++
                }
                arg = block.substring(j, minOf(k + 1, block.length))
                i = block.indexOf('\\', k + 1).let { if (it < 0) -1 else it }
            } else {
                val next = block.indexOf('\\', j)
                arg = block.substring(j, if (next < 0) block.length else next)
                i = next
            }
            // Names glued to text arguments (\fnArial, \rStyle) are split here.
            for (p in listOf("fn", "r")) if (name.length > p.length && name.startsWith(p) && name !in KNOWN) {
                out.add(p to (name.substring(p.length) + arg)); name = ""
                break
            }
            if (name.isNotEmpty()) out.add(name to arg)
        }
        return out
    }

    private fun args(a: String): List<String> =
        a.trim().removePrefix("(").removeSuffix(")").split(',').map { it.trim() }

    /** Applies one override block. */
    fun apply(block: String) {
        for ((name, arg) in tags(block)) applyTag(name, arg)
    }

    private fun num(a: String) = a.trim().toFloatOrNull()

    private fun applyTag(rawName: String, arg: String) {
        val name = rawName
        val s = style
        when (name) {
            "i" -> style = s.copy(italic = (num(arg) ?: 0f) != 0f)
            "b" -> style = s.copy(bold = (num(arg) ?: 0f).let { it == 1f || it >= 600f })
            "u" -> style = s.copy(underline = (num(arg) ?: 0f) != 0f)
            "s" -> style = s.copy(strike = (num(arg) ?: 0f) != 0f)
            "bord" -> num(arg)?.let { currentBord = it; style = s.copy(outlineScale = AssScriptHelper.outline(it, currentFs)) }
            "xbord", "ybord" -> num(arg)?.let { style = s.copy(outlineScale = AssScriptHelper.outline(it, currentFs)) }
            "shad" -> num(arg)?.let { style = s.copy(shadowX = it / currentFs, shadowY = it / currentFs) }
            "xshad" -> num(arg)?.let { style = s.copy(shadowX = it / currentFs) }
            "yshad" -> num(arg)?.let { style = s.copy(shadowY = it / currentFs) }
            "be" -> num(arg)?.let { style = s.copy(blur = it * 0.5f / currentFs) }
            "blur" -> num(arg)?.let { style = s.copy(blur = it / currentFs) }
            "fn" -> style = s.copy(fontFamily = arg.trim().ifEmpty { baseStyle?.fontName })
            "fs" -> {
                val a = arg.trim()
                val v = when {
                    a.startsWith("+") || a.startsWith("-") -> a.toFloatOrNull()?.let { currentFs * (1 + it / 10f) }
                    else -> a.toFloatOrNull()
                }?.takeIf { it > 0 } ?: baseStyle?.fontSize
                if (v != null) { currentFs = v; style = s.copy(sizeScale = v / refSize) }
            }
            "fscx" -> style = s.copy(scaleX = (num(arg) ?: baseStyle?.scaleX ?: 100f) / 100f)
            "fscy" -> style = s.copy(scaleY = (num(arg) ?: baseStyle?.scaleY ?: 100f) / 100f)
            "fsc" -> style = s.copy(scaleX = (baseStyle?.scaleX ?: 100f) / 100f, scaleY = (baseStyle?.scaleY ?: 100f) / 100f)
            "fsp" -> num(arg)?.let { style = s.copy(spacing = it / currentFs) }
            "fr", "frz" -> num(arg)?.let { placement = placement.copy(rotZ = it) }
            "frx" -> num(arg)?.let { placement = placement.copy(rotX = it) }
            "fry" -> num(arg)?.let { placement = placement.copy(rotY = it) }
            "fax" -> num(arg)?.let { style = s.copy(shearX = it) }
            "fay" -> {} // vertical shear: not supported by Android text drawing
            "fe" -> {} // font encoding: text is already Unicode
            "c", "1c" -> AssScript.color(arg)?.let { style = s.copy(color = keepAlpha(it, s.color)) }
            "2c" -> AssScript.color(arg)?.let { style = s.copy(secondaryColor = keepAlpha(it, s.secondaryColor)) }
            "3c" -> AssScript.color(arg)?.let { style = s.copy(outlineColor = keepAlpha(it, s.outlineColor)) }
            "4c" -> AssScript.color(arg)?.let { style = s.copy(shadowColor = keepAlpha(it, s.shadowColor)) }
            "alpha" -> AssScript.alpha(arg)?.let { a ->
                style = s.copy(
                    color = s.color?.let { AssScript.withAlpha(it, a) }, secondaryColor = s.secondaryColor?.let { AssScript.withAlpha(it, a) },
                    outlineColor = s.outlineColor?.let { AssScript.withAlpha(it, a) }, shadowColor = s.shadowColor?.let { AssScript.withAlpha(it, a) },
                )
            }
            "1a" -> AssScript.alpha(arg)?.let { a -> style = s.copy(color = AssScript.withAlpha(s.color ?: -1, a)) }
            "2a" -> AssScript.alpha(arg)?.let { a -> style = s.copy(secondaryColor = AssScript.withAlpha(s.secondaryColor ?: -1, a)) }
            "3a" -> AssScript.alpha(arg)?.let { a -> style = s.copy(outlineColor = AssScript.withAlpha(s.outlineColor ?: 0xFF000000.toInt(), a)) }
            "4a" -> AssScript.alpha(arg)?.let { a -> style = s.copy(shadowColor = AssScript.withAlpha(s.shadowColor ?: 0xFF000000.toInt(), a)) }
            "an" -> num(arg)?.toInt()?.takeIf { it in 1..9 }?.let { if (!alignedByTag) { placement = placement.copy(align = it); alignedByTag = true } }
            "a" -> num(arg)?.toInt()?.let { if (!alignedByTag) { placement = placement.copy(align = AssScript.legacyAlign(it)); alignedByTag = true } }
            "q" -> num(arg)?.toInt()?.let { placement = placement.copy(wrap = it) }
            "r" -> {
                val st = if (arg.isBlank()) baseStyle else script?.style(arg)
                if (st != null && script != null) {
                    style = script.runStyle(st, voice)
                    currentFs = st.fontSize
                }
            }
            "k", "kf", "K", "ko" -> num(arg)?.let { cs ->
                val dur = (cs * 10).toLong()
                style = s.copy(karaokeStartMs = karaokeCursor, karaokeEndMs = karaokeCursor + dur,
                    karaokeMode = when (name) { "kf", "K" -> 'f'; "ko" -> 'o'; else -> 'k' })
                karaokeCursor += dur
            }
            "kt" -> num(arg)?.let { karaokeCursor = (it * 10).toLong() }
            "pos" -> args(arg).let { a ->
                val x = a.getOrNull(0)?.toFloatOrNull(); val y = a.getOrNull(1)?.toFloatOrNull()
                if (x != null && y != null && !placedByTag) { placement = placement.copy(posX = fx(x), posY = fy(y)); placedByTag = true }
            }
            "move" -> args(arg).mapNotNull { it.toFloatOrNull() }.let { a ->
                if (a.size >= 4 && !placedByTag) {
                    placement = placement.copy(
                        posX = fx(a[0]), posY = fy(a[1]), moveX = fx(a[2]), moveY = fy(a[3]),
                        moveT1 = a.getOrNull(4)?.toLong() ?: 0, moveT2 = a.getOrNull(5)?.toLong() ?: 0,
                    )
                    placedByTag = true
                }
            }
            "org" -> args(arg).mapNotNull { it.toFloatOrNull() }.let { a ->
                if (a.size >= 2) placement = placement.copy(originX = fx(a[0]), originY = fy(a[1]))
            }
            "fad" -> args(arg).mapNotNull { it.toLongOrNull() }.let { a ->
                if (a.size >= 2) placement = placement.copy(fadeInMs = a[0], fadeOutMs = a[1])
            }
            "fade" -> args(arg).mapNotNull { it.toFloatOrNull() }.let { a ->
                if (a.size >= 7) placement = placement.copy(
                    complexFade = floatArrayOf(1 - a[0] / 255f, 1 - a[1] / 255f, 1 - a[2] / 255f),
                    complexFadeTimes = longArrayOf(a[3].toLong(), a[4].toLong(), a[5].toLong(), a[6].toLong()),
                )
            }
            "clip", "iclip" -> clip(arg, name == "iclip")?.let { placement = placement.copy(clip = it) }
            "p" -> drawLevel = num(arg)?.toInt()?.coerceAtLeast(0) ?: 0
            "pbo" -> num(arg)?.let { style = s.copy(baselineShift = fy(it)) }
            "t" -> animation(arg)?.let { style = s.copy(anims = s.anims + it) }
        }
    }

    /** \c keeps the component's existing alpha (alpha is set separately with \1a etc.). */
    private fun keepAlpha(c: Int, old: Int?) = (c and 0xFFFFFF) or ((old ?: -1) and 0xFF000000.toInt())

    private fun clip(arg: String, inverse: Boolean): Clip? {
        val a = args(arg)
        val nums = a.mapNotNull { it.toFloatOrNull() }
        if (a.size == 4 && nums.size == 4) {
            return Clip(fx(nums[0]), fy(nums[1]), fx(nums[2]), fy(nums[3]), inverse)
        }
        // Vector clip: \clip([scale,] drawing)
        val inner = arg.trim().removePrefix("(").removeSuffix(")")
        val parts = inner.split(',', limit = 2)
        val (level, drawing) = if (parts.size == 2 && parts[0].trim().toIntOrNull() != null) parts[0].trim().toInt() to parts[1] else 1 to inner
        val sc = script ?: return null
        val cmds = AssScript.drawing(drawing, level, sc)
        if (cmds.isEmpty()) return null
        return Clip(0f, 0f, 1f, 1f, inverse, path = cmds)
    }

    /** Parses \t([t1,t2,][accel,]tags) into an [Anim] holding the target values. */
    private fun animation(arg: String): Anim? {
        val inner = arg.trim().removePrefix("(").removeSuffix(")")
        val firstTag = inner.indexOf('\\')
        if (firstTag < 0) return null
        val nums = inner.substring(0, firstTag).split(',').mapNotNull { it.trim().toFloatOrNull() }
        val tagsText = inner.substring(firstTag)
        val (t1, t2, accel) = when (nums.size) {
            3 -> Triple(nums[0].toLong(), nums[1].toLong(), nums[2])
            2 -> Triple(nums[0].toLong(), nums[1].toLong(), 1f)
            1 -> Triple(0L, null, nums[0])
            else -> Triple(0L, null, 1f)
        }
        val probe = AssOverrideState(script, style.copy(anims = emptyList()), placement, baseStyle, voice)
        probe.currentFs = currentFs
        probe.apply(tagsText)
        val a = probe.style
        val p = probe.placement
        val o = style
        fun <T> d(new: T, old: T): T? = if (new != old) new else null
        return Anim(
            t1 = t1, t2 = t2, accel = accel,
            color = d(a.color, o.color), secondaryColor = d(a.secondaryColor, o.secondaryColor),
            outlineColor = d(a.outlineColor, o.outlineColor), shadowColor = d(a.shadowColor, o.shadowColor),
            sizeScale = d(a.sizeScale, o.sizeScale), scaleX = d(a.scaleX, o.scaleX), scaleY = d(a.scaleY, o.scaleY),
            spacing = d(a.spacing, o.spacing), outlineScale = d(a.outlineScale, o.outlineScale),
            shadowX = d(a.shadowX, o.shadowX), shadowY = d(a.shadowY, o.shadowY), blur = d(a.blur, o.blur),
            rotZ = d(p.rotZ, placement.rotZ), rotX = d(p.rotX, placement.rotX), rotY = d(p.rotY, placement.rotY),
            shearX = d(a.shearX, o.shearX), clip = d(p.clip, placement.clip),
        )
    }

    companion object {
        val KNOWN = setOf(
            "i", "b", "u", "s", "bord", "xbord", "ybord", "shad", "xshad", "yshad", "be", "blur", "fn", "fs", "fscx", "fscy",
            "fsc", "fsp", "fr", "frz", "frx", "fry", "fax", "fay", "fe", "c", "1c", "2c", "3c", "4c", "alpha", "1a", "2a", "3a",
            "4a", "an", "a", "q", "r", "k", "kf", "K", "ko", "kt", "pos", "move", "org", "fad", "fade", "clip", "iclip", "p", "pbo", "t",
        )
    }
}

internal object AssScriptHelper {
    fun outline(bord: Float, fs: Float) = (2f * bord / fs.coerceAtLeast(1f)) / AssScript.OUTLINE_RATIO
}
