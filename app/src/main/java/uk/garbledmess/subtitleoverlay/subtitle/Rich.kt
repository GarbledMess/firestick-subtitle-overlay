package uk.garbledmess.subtitleoverlay.subtitle

/**
 * Format-neutral description of how a cue should look, filled in by the parsers and drawn by
 * the overlay renderer. Everything is optional: a null means "use the viewer's own setting"
 * (text colour, outline, size, position), so plain files still follow the phone-page settings.
 *
 * Sizes are relative: [RunStyle.sizeScale] 1.0 = the viewer's chosen text size. Positions and
 * margins are fractions of the screen (0..1), so files authored for any resolution scale to the TV.
 * Colours are ARGB ints.
 */
data class RunStyle(
    val color: Int? = null,
    /** Karaoke "not yet sung" colour (ASS SecondaryColour). */
    val secondaryColor: Int? = null,
    val outlineColor: Int? = null,
    val shadowColor: Int? = null,
    /** Background behind this text only (WebVTT/TTML span background, YouTube pen background). */
    val backColor: Int? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val overline: Boolean = false,
    val fontFamily: String? = null,
    val sizeScale: Float = 1f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    /** Extra letter spacing, in em. */
    val spacing: Float = 0f,
    /** Outline width relative to the default outline (null = default). 0 = no outline. */
    val outlineScale: Float? = null,
    /** Shadow distance as a fraction of the text size (null = default soft shadow). */
    val shadowX: Float? = null,
    val shadowY: Float? = null,
    /** Blur radius as a fraction of the text size (ASS \blur / \be). */
    val blur: Float = 0f,
    /** Horizontal shear (ASS \fax, TTML shear). */
    val shearX: Float = 0f,
    /** Vertical baseline shift as a fraction of the text size (ASS \pbo, super/subscript). */
    val baselineShift: Float = 0f,
    /** Opacity of the whole run, 0..1. */
    val alpha: Float = 1f,
    /** Karaoke timing relative to cue start: before [karaokeStartMs] the run uses secondaryColor. */
    val karaokeStartMs: Long? = null,
    val karaokeEndMs: Long? = null,
    /** 'k' = switch at start, 'f' = sweep across the run, 'o' = like k but the outline also waits. */
    val karaokeMode: Char = 'k',
    /** Shown only from this time (relative to cue start): WebVTT timestamps, TTML span timing, paint-on. */
    val showFromMs: Long? = null,
    val showUntilMs: Long? = null,
    /** Style for WebVTT :future text (text after an inline timestamp that hasn't been reached yet). */
    val futureColor: Int? = null,
    val futureAlpha: Float? = null,
    /** Ruby annotation text drawn above this run (Japanese furigana etc.). */
    val ruby: String? = null,
    /** Text direction hint. */
    val rtl: Boolean = false,
    val hidden: Boolean = false,
    /** Speaker name (WebVTT voice, ASS actor) for automatic speaker colours. */
    val voice: String? = null,
    /** ASS \t animations that apply to this run. */
    val anims: List<Anim> = emptyList(),
)

/** ASS \t(t1,t2,accel,tags): animates the listed properties from t1 to t2 (ms from cue start). */
data class Anim(
    val t1: Long,
    val t2: Long?,
    val accel: Float,
    val color: Int? = null,
    val secondaryColor: Int? = null,
    val outlineColor: Int? = null,
    val shadowColor: Int? = null,
    val alpha: Float? = null,
    val sizeScale: Float? = null,
    val scaleX: Float? = null,
    val scaleY: Float? = null,
    val spacing: Float? = null,
    val outlineScale: Float? = null,
    val shadowX: Float? = null,
    val shadowY: Float? = null,
    val blur: Float? = null,
    val rotZ: Float? = null,
    val rotX: Float? = null,
    val rotY: Float? = null,
    val shearX: Float? = null,
    val clip: Clip? = null,
)

data class Run(val text: String, val style: RunStyle)

/** A rectangle or path clip, in screen fractions. */
data class Clip(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val inverse: Boolean = false,
    /** Vector clip (ASS \clip(drawing)) in screen fractions, overrides the rectangle. */
    val path: List<DrawCmd>? = null,
)

/** One vector drawing command (ASS \p), coordinates in screen fractions. */
data class DrawCmd(val op: Char, val pts: FloatArray)

data class Placement(
    /** Numpad alignment of the block: 1-3 bottom, 4-6 middle, 7-9 top; left/centre/right. */
    val align: Int = 2,
    /** Explicit anchor point (screen fractions). With an anchor, [align] says which point of the block it is. */
    val posX: Float? = null,
    val posY: Float? = null,
    /** ASS \move: anchor travels from pos to (moveX, moveY) between moveT1 and moveT2. */
    val moveX: Float? = null,
    val moveY: Float? = null,
    val moveT1: Long = 0,
    val moveT2: Long = 0,
    /** Margins as screen fractions (null = viewer default). */
    val marginL: Float? = null,
    val marginR: Float? = null,
    /** Bottom margin for bottom-aligned cues, top margin for top-aligned. */
    val marginV: Float? = null,
    /** Separate top margin when it differs (TTML regions, ASS per-event MarginT). */
    val marginT: Float? = null,
    /** Width of the text box (WebVTT size, TTML extent). */
    val width: Float? = null,
    /** Text alignment inside the block, when it differs from [align]'s column: 0 left, 1 centre, 2 right. */
    val textAlign: Int? = null,
    /** Draw an opaque box behind each line (ASS BorderStyle 3, TTML/608/EBU boxes). */
    val box: Boolean = false,
    val boxColor: Int? = null,
    /** Box behind the whole block instead of each line (TTML region background, YouTube window). */
    val blockBox: Boolean = false,
    val blockBoxColor: Int? = null,
    /** Z rotation in degrees (counter-clockwise), plus X/Y for 3D tilt. */
    val rotZ: Float = 0f,
    val rotX: Float = 0f,
    val rotY: Float = 0f,
    /** Rotation origin (screen fractions); null = the anchor point. */
    val originX: Float? = null,
    val originY: Float? = null,
    /** Simple fade in/out (ms). */
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
    /** ASS \fade(a1,a2,a3,t1,t2,t3,t4): opacity 0..1 at the three stages. */
    val complexFade: FloatArray? = null,
    val complexFadeTimes: LongArray? = null,
    val clip: Clip? = null,
    /** Higher layers draw on top. */
    val layer: Int = 0,
    /** Vertical writing (WebVTT vertical, TTML tbrl/tblr). */
    val vertical: Boolean = false,
    val verticalLr: Boolean = false,
    /** 0 smart wrap, 1 end-of-line wrap, 2 no wrap, 3 smart wrap with wider lower line. */
    val wrap: Int = 0,
    /** WebVTT snap-to-lines: line number from the top (positive) or bottom (negative). */
    val lineNumber: Int? = null,
    /** WebVTT line %: where the block sits; lineAlign 0 start/top, 1 centre, 2 end/bottom. */
    val linePercent: Float? = null,
    val lineAlign: Int = 0,
    /** ASS Effect: Banner / Scroll up / Scroll down. */
    val effect: Effect? = null,
    /** Collision group: cues with the same key stack instead of overlapping (null = alignment row). */
    val stackKey: String? = null,
    /** Opacity of the whole cue (TTML opacity). */
    val opacity: Float = 1f,
    /** Inner padding of boxes as a fraction of text size. */
    val padding: Float? = null,
    /** True when the file sized this cue relative to its own resolution (ASS); sizes scale with the screen. */
    val scaledToScreen: Boolean = false,
    /** Absolute text size in screen-height fractions (ASS sizes), overriding the viewer's size. */
    val absoluteSize: Float? = null,
)

data class Effect(val kind: String, val delayMs: Float, val leftToRight: Boolean = false, val y1: Float = 0f, val y2: Float = 1f)

/** A bitmap subtitle (PGS/VobSub): decoded on demand by [decode]. */
class ImageCue(
    /** Where the image goes, in screen fractions. */
    val x: Float, val y: Float, val w: Float, val h: Float,
    val pixelWidth: Int, val pixelHeight: Int,
    /** Raw ARGB pixels, decoded on demand (PGS/VobSub). */
    val decode: (() -> IntArray?)? = null,
    /** Or an encoded image (PNG/JPEG from TTML/IMSC), decoded by the renderer. */
    val encoded: ByteArray? = null,
)

data class RichCue(
    val runs: List<Run>,
    val placement: Placement = Placement(),
    /** Vector drawings (ASS \p) to draw at the placement anchor. */
    val drawings: List<Drawing> = emptyList(),
    val image: ImageCue? = null,
) {
    val plainText: String get() = runs.filterNot { it.style.hidden }.joinToString("") { it.text }
    val hasVisual: Boolean get() = plainText.isNotBlank() || drawings.isNotEmpty() || image != null
}

data class Drawing(val cmds: List<DrawCmd>, val style: RunStyle)

/** Filters that work on styled runs, keeping each surviving character's style. */
object RichFilter {
    private val hiBrackets = Regex("""\[[^\]]*]|\([^)]*\)|♪[^♪\n]*♪|♪""")
    private val speakerLabel = Regex("""^(\s*-?\s*)([A-Z][A-Z0-9 .'\-]{1,30}:\s*)""")
    private val dashOnly = Regex("""^\s*-?\s*$""")

    /** Same rules as [CueText.removeHearingImpaired], applied to runs. Null if nothing is left. */
    fun removeHearingImpaired(r: RichCue): RichCue? {
        val visible = r.runs.filterNot { it.style.hidden }
        val sb = StringBuilder(); val owner = ArrayList<Int>()
        visible.forEachIndexed { i, run -> sb.append(run.text); repeat(run.text.length) { owner.add(i) } }
        val text = sb.toString()
        val keep = BooleanArray(text.length) { true }
        for (m in hiBrackets.findAll(text)) for (i in m.range) keep[i] = false
        // Process line by line: speaker labels, blank/dash-only lines, double spaces.
        var lineStart = 0
        val lines = ArrayList<IntRange>()
        for (i in 0..text.length) if (i == text.length || text[i] == '\n') { lines.add(lineStart until i); lineStart = i + 1 }
        val survivors = ArrayList<IntRange>()
        for (ln in lines) {
            val kept = ln.filter { keep[it] }.joinToString("") { text[it].toString() }
            speakerLabel.find(kept)?.let { m ->
                // Map the label back to original indices and drop it.
                var seen = 0; val drop = m.groups[2]!!.range
                for (i in ln) if (keep[i]) { if (seen in drop) keep[i] = false; seen++ }
            }
            val after = ln.filter { keep[it] }.joinToString("") { text[it].toString() }
            if (after.isBlank() || dashOnly.matches(after)) ln.forEach { keep[it] = false } else survivors.add(ln)
        }
        if (survivors.isEmpty()) return if (r.drawings.isNotEmpty() || r.image != null) r.copy(runs = emptyList()) else null
        // Tidy spaces: collapse runs of spaces, trim each line; drop a lone dialogue dash.
        for (ln in survivors) {
            var prevSpace = true
            for (i in ln) if (keep[i]) {
                val sp = text[i] == ' ' || text[i] == '\t'
                if (sp && prevSpace) keep[i] = false
                prevSpace = sp
            }
            ln.lastOrNull { keep[it] }?.let { if (text[it] == ' ') keep[it] = false }
            if (survivors.size == 1) {
                val first = ln.firstOrNull { keep[it] }
                if (first != null && text[first] == '-') {
                    keep[first] = false
                    ln.firstOrNull { keep[it] }?.let { if (text[it] == ' ') keep[it] = false }
                }
            }
        }
        val out = ArrayList<Run>()
        var lastLine = -1
        val cur = StringBuilder(); var curOwner = -1
        fun flush() { if (cur.isNotEmpty()) { out.add(Run(cur.toString(), visible[curOwner].style)); cur.clear() } }
        survivors.forEachIndexed { li, ln ->
            for (i in ln) if (keep[i]) {
                if (owner[i] != curOwner) { flush(); curOwner = owner[i] }
                if (lastLine != li && li > 0 && lastLine >= 0) { cur.append('\n') }
                lastLine = li
                cur.append(text[i])
            }
        }
        flush()
        return r.copy(runs = out)
    }
}
