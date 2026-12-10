package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import android.util.LruCache
import android.view.View
import uk.garbledmess.subtitleoverlay.subtitle.Anim
import uk.garbledmess.subtitleoverlay.subtitle.AssScript
import uk.garbledmess.subtitleoverlay.subtitle.Clip
import uk.garbledmess.subtitleoverlay.subtitle.Cue
import uk.garbledmess.subtitleoverlay.subtitle.DrawCmd
import uk.garbledmess.subtitleoverlay.subtitle.Markup
import uk.garbledmess.subtitleoverlay.subtitle.Placement
import uk.garbledmess.subtitleoverlay.subtitle.RichCue
import uk.garbledmess.subtitleoverlay.subtitle.Run
import uk.garbledmess.subtitleoverlay.subtitle.RunStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Full-screen, transparent view that draws every active cue the way its file describes it:
 * per-run colours, outlines, shadows, boxes and backgrounds, fonts, sizes, scaling, spacing,
 * underline/strike, positions and alignment, margins, simultaneous cues stacked without
 * overlapping, fades, movement, 2D/3D rotation, shear, clipping, karaoke (switch and sweep),
 * \t animations, banner/scroll effects, vector drawings, ruby, vertical text and bitmap cues.
 */
class SubtitleCanvasView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.scaledDensity

    private var cues: List<Cue> = emptyList()
    private var timeMs: Long = 0
    private var settings: Settings = Settings()
    private val speakerColors = HashMap<String, Int>()
    private val bitmaps = LruCache<Any, Bitmap>(6)
    private val badImages = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Any, Boolean>())

    /** Decodes a PNG/JPEG from a subtitle file, shrinking anything larger than 4K first. */
    private fun decodeEncoded(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Which pass the shared spans are drawing. */
    private object Pass {
        const val SHADOW = 0
        const val OUTLINE = 1
        const val FILL = 2
        const val SWEEP = 3
        var mode = FILL
        var sweepTarget: RunSpan? = null
    }

    /** Sets what to draw. Returns true if anything time-dependent is on screen (needs fast redraws). */
    fun show(active: List<Cue>, subtitleTimeMs: Long, s: Settings): Boolean {
        val changed = active != cues || s !== settings
        val animated = active.any { isAnimated(it) }
        cues = active; timeMs = subtitleTimeMs; settings = s
        if (changed || animated) invalidate()
        return animated
    }

    private fun isAnimated(c: Cue): Boolean {
        val r = c.rich ?: return false
        val p = r.placement
        return p.fadeInMs > 0 || p.fadeOutMs > 0 || p.complexFade != null || p.moveX != null || p.effect != null ||
            r.runs.any { it.style.karaokeStartMs != null || it.style.anims.isNotEmpty() || it.style.showFromMs != null }
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        if (cues.isEmpty()) return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val s = settings
        val stack = HashMap<String, Float>()
        val ordered = cues.withIndex().sortedWith(compareBy<IndexedValue<Cue>>({ it.value.rich?.placement?.layer ?: 0 }, { it.value.startMs }, { it.index })).map { it.value }
        for (c in ordered) {
            try { drawCue(canvas, c, w, h, s, stack) } catch (e: Exception) { android.util.Log.w("SubtitleCanvas", "draw failed", e) }
        }
    }

    private fun richOf(c: Cue, s: Settings): RichCue {
        val r = c.rich ?: Markup.parse(c.html.replace("<br>", "\n"), Markup.Ctx()).rich.copy(placement = Placement(align = if (c.top) 8 else 2))
        if (s.useFileStyles) return r
        // Plain mode: keep the words, italics/bold/underline, and top/bottom only.
        return RichCue(
            r.runs.map { Run(it.text, RunStyle(bold = it.style.bold, italic = it.style.italic, underline = it.style.underline, hidden = it.style.hidden)) },
            Placement(align = if (r.placement.align in 7..9 || c.top) 8 else 2),
            image = r.image,
        )
    }

    private fun drawCue(canvas: Canvas, c: Cue, w: Float, h: Float, s: Settings, stack: MutableMap<String, Float>) {
        val rich = richOf(c, s)
        val p = rich.placement
        val t = timeMs - c.startMs
        val dur = c.endMs - c.startMs

        rich.image?.let { drawImage(canvas, it, w, h, fadeAlpha(p, t, dur)); return }

        val userSize = s.textSizeSp * density
        val baseSize = p.absoluteSize?.let { it * h * (s.textSizeSp / 30f) } ?: userSize
        val alpha = fadeAlpha(p, t, dur) * p.opacity
        if (alpha <= 0.003f) return

        // Resolve per-run styles at this moment (animations, karaoke, timed visibility).
        val runs = rich.runs.mapNotNull { r ->
            val st = resolve(r.style, t, dur)
            if (st.hidden) null
            else if (st.showFromMs != null && t < st.showFromMs) null
            else if (st.showUntilMs != null && t >= st.showUntilMs) null
            else Run(r.text, st)
        }
        if (runs.isEmpty() && rich.drawings.isEmpty()) return

        // Event-level animated placement values.
        val anims = rich.runs.firstOrNull()?.style?.anims.orEmpty()
        var rotZ = p.rotZ; var rotX = p.rotX; var rotY = p.rotY
        var clip = p.clip
        for (a in anims) {
            val k = animProgress(a, t, dur)
            a.rotZ?.let { rotZ = lerp(rotZ, it, k) }
            a.rotX?.let { rotX = lerp(rotX, it, k) }
            a.rotY?.let { rotY = lerp(rotY, it, k) }
            a.clip?.let { to -> clip = clip?.let { from -> Clip(lerp(from.left, to.left, k), lerp(from.top, to.top, k), lerp(from.right, to.right, k), lerp(from.bottom, to.bottom, k), to.inverse, to.path) } ?: to }
        }

        // Build the styled text.
        val text = SpannableStringBuilder()
        val spans = ArrayList<Triple<RunSpan, Int, Int>>()
        for (r in runs) {
            val start = text.length
            text.append(r.text)
            val span = RunSpan(r.style, baseSize, t, s)
            text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spans.add(Triple(span, start, text.length))
            r.style.ruby?.let { ruby ->
                val rs = text.length
                text.append(ruby)
                text.setSpan(RunSpan(r.style.copy(ruby = null, sizeScale = r.style.sizeScale * 0.5f), baseSize, t, s), rs, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(SuperscriptSpan(), rs, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (p.vertical) {
            // Upright characters stacked top to bottom, one column per line.
            var i = text.length - 1
            while (i > 0) { if (text[i] != '\n' && text[i - 1] != '\n') text.insert(i, "\n"); i-- }
        }

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = baseSize
            color = parseColor(s.textColor)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val ml = (p.marginL ?: 0.05f) * w
        val mr = (p.marginR ?: 0.05f) * w
        var maxW = p.width?.let { it * w } ?: (w - ml - mr)
        if (p.wrap == 2 || p.effect?.kind == "banner") maxW = w * 8
        maxW = max(maxW, baseSize * 2)
        val col = (p.align - 1) % 3 // 0 left, 1 centre, 2 right
        val ta = p.textAlign ?: col
        val layoutAlign = when (ta) { 0 -> Layout.Alignment.ALIGN_NORMAL; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_CENTER }
        val layout = if (text.isNotEmpty()) StaticLayout.Builder.obtain(text, 0, text.length, paint, maxW.toInt())
            .setAlignment(layoutAlign)
            .setIncludePad(false)
            .setBreakStrategy(if (p.wrap == 1) Layout.BREAK_STRATEGY_SIMPLE else Layout.BREAK_STRATEGY_BALANCED)
            .build() else null

        // Size of the visible block.
        var lineMin = Float.MAX_VALUE; var lineMax = 0f
        if (layout != null) for (i in 0 until layout.lineCount) { lineMin = min(lineMin, layout.getLineLeft(i)); lineMax = max(lineMax, layout.getLineRight(i)) }
        val drawingPath = drawingsPath(rich, w, h)
        val dBounds = RectF().also { drawingPath?.computeBounds(it, true) }
        val blockW = if (layout != null) lineMax - lineMin else dBounds.width()
        val blockH = layout?.height?.toFloat() ?: dBounds.height()
        val layoutW = if (layout != null) maxW else blockW
        // Where the layout box's left edge goes so the visible block lands right.
        val row = (p.align - 1) / 3 // 0 bottom, 1 middle, 2 top
        var left: Float
        var top: Float
        var anchorX: Float
        var anchorY: Float
        val mv = (p.marginV ?: (s.marginPercent / 100f)) * h
        if (p.posX != null && p.posY != null || p.posX != null && (p.linePercent != null || p.lineNumber != null)) {
            var ax = p.posX!! * w
            var ay = (p.posY ?: 0f) * h
            if (p.moveX != null && p.moveY != null) {
                val t1 = p.moveT1; val t2 = if (p.moveT2 > 0) p.moveT2 else dur
                val k = if (t2 <= t1) 1f else ((t - t1).toFloat() / (t2 - t1)).coerceIn(0f, 1f)
                ax = lerp(ax, p.moveX * w, k); ay = lerp(ay, p.moveY * h, k)
            }
            anchorX = ax; anchorY = ay
            left = when (col) { 0 -> ax; 2 -> ax - blockW; else -> ax - blockW / 2 } - (if (layout != null) lineMin else dBounds.left)
            top = when (row) { 0 -> ay - blockH; 1 -> ay - blockH / 2; else -> ay }
            if (p.posY == null) top = lineTop(p, blockH, layout, h)
            // Several paragraphs in one region (TTML) stack instead of overlapping.
            if (p.stackKey != null && p.moveX == null) {
                val used = stack[p.stackKey] ?: 0f
                top = when (row) { 0 -> top - used; 2 -> top + used; else -> top + used / 2 }
                stack[p.stackKey] = used + blockH
            }
        } else {
            left = when (col) {
                0 -> ml
                2 -> w - mr - blockW
                else -> ml + (w - ml - mr - blockW) / 2
            } - (if (layout != null) lineMin else dBounds.left)
            if (p.lineNumber != null || p.linePercent != null) {
                top = lineTop(p, blockH, layout, h)
                // Cues sharing a region (WebVTT REGION) stack inside it instead of overlapping.
                p.stackKey?.let { key ->
                    val used = stack[key] ?: 0f
                    top = if (p.lineAlign == 2) top - used else top + used
                    stack[key] = used + blockH
                }
            } else {
                val key = p.stackKey ?: "row$row"
                val used = stack[key] ?: 0f
                top = when (row) {
                    0 -> h - mv - blockH - used
                    2 -> (p.marginT?.let { it * h } ?: mv) + used
                    else -> (h - blockH) / 2 + used
                }
                stack[key] = used + blockH + baseSize * 0.15f
            }
            anchorX = when (col) { 0 -> ml; 2 -> w - mr; else -> ml + (w - ml - mr) / 2 }
            anchorY = when (row) { 0 -> top + blockH; 1 -> top + blockH / 2; else -> top }
        }
        // Effects: Banner scrolls sideways, Scroll up/down moves vertically within a band.
        p.effect?.let { e ->
            val pxPerMs = 1f / e.delayMs.coerceAtLeast(1f) * (w / 384f).coerceAtLeast(1f)
            when (e.kind) {
                "banner" -> left = if (e.leftToRight) -blockW + t * pxPerMs - lineMin else w - t * pxPerMs - lineMin
                "up" -> top = e.y2 * h - t * pxPerMs
                "down" -> top = e.y1 * h - blockH + t * pxPerMs
            }
            if (e.kind != "banner") clip = Clip(0f, e.y1, 1f, e.y2)
        }
        // Keep plain bottom/top subtitles on screen.
        if (p.posX == null && p.effect == null) {
            left = left.coerceIn(-lineMin, max(-lineMin, w - lineMax))
            top = top.coerceIn(0f, max(0f, h - blockH))
        }

        canvas.save()
        clip?.let { applyClip(canvas, it, w, h) }
        val layerSaved = if (alpha < 0.999f) canvas.saveLayerAlpha(0f, 0f, w, h, (alpha * 255).toInt()) else -1
        // Transforms around the origin (\org, else the anchor point).
        val ox = p.originX?.let { it * w } ?: anchorX
        val oy = p.originY?.let { it * h } ?: anchorY
        if (rotX != 0f || rotY != 0f) {
            val cam = Camera(); val m = Matrix()
            cam.save(); cam.rotateX(-rotX); cam.rotateY(rotY); cam.getMatrix(m); cam.restore()
            m.preTranslate(-ox, -oy); m.postTranslate(ox, oy)
            canvas.concat(m)
        }
        if (rotZ != 0f) canvas.rotate(-rotZ, ox, oy)
        val sy = runs.firstOrNull()?.style?.scaleY ?: 1f
        if (abs(sy - 1f) > 0.01f) canvas.scale(1f, sy, ox, oy)

        canvas.translate(left, top)
        // Boxes: whole block, then per line, then per run backgrounds.
        val padY = (p.padding ?: 0.12f) * baseSize
        val padX = max(padY, baseSize * 0.25f)
        if (p.blockBox && layout != null) {
            boxPaint.color = p.blockBoxColor ?: Color.argb(160, 0, 0, 0)
            canvas.drawRect(lineMin - padX, -padY, lineMax + padX, blockH + padY, boxPaint)
        }
        val userBox = s.backgroundOpacity > 0 && !p.box
        if ((p.box || userBox) && layout != null) {
            boxPaint.color = if (p.box) (p.boxColor ?: Color.argb(200, 0, 0, 0)) else Color.argb((s.backgroundOpacity * 255 / 100).coerceIn(0, 255), 0, 0, 0)
            for (i in 0 until layout.lineCount) {
                if (layout.getLineRight(i) - layout.getLineLeft(i) < 1f) continue
                canvas.drawRoundRect(layout.getLineLeft(i) - padX, layout.getLineTop(i) - padY / 2, layout.getLineRight(i) + padX,
                    layout.getLineBottom(i) + padY / 2, baseSize * 0.08f, baseSize * 0.08f, boxPaint)
            }
        }
        if (layout != null) for ((span, a, b) in spans) {
            val bg = span.style.backColor ?: continue
            if ((bg ushr 24) == 0) continue
            boxPaint.color = bg
            val l1 = layout.getLineForOffset(a); val l2 = layout.getLineForOffset(max(a, b - 1))
            for (ln in l1..l2) {
                val x1 = if (ln == l1) layout.getPrimaryHorizontal(a) else layout.getLineLeft(ln)
                val x2 = if (ln == l2) layout.getPrimaryHorizontal(b).let { if (it == 0f && b > 0) layout.getLineRight(ln) else it } else layout.getLineRight(ln)
                canvas.drawRect(min(x1, x2) - baseSize * 0.1f, layout.getLineTop(ln).toFloat(), max(x1, x2) + baseSize * 0.1f, layout.getLineBottom(ln).toFloat(), boxPaint)
            }
        }

        // Vector drawings (ASS \p).
        if (drawingPath != null) {
            val ds = rich.drawings.first().style
            canvas.save(); canvas.translate(-dBounds.left + (if (layout == null) 0f else lineMin), -dBounds.top)
            val outlineW = (ds.outlineScale ?: 0f) * AssScript.OUTLINE_RATIO * baseSize * ds.sizeScale
            if (outlineW > 0) { shapePaint.style = Paint.Style.STROKE; shapePaint.strokeWidth = outlineW; shapePaint.color = ds.outlineColor ?: Color.BLACK; canvas.drawPath(drawingPath, shapePaint) }
            shapePaint.style = Paint.Style.FILL; shapePaint.color = ds.color ?: Color.WHITE
            canvas.drawPath(drawingPath, shapePaint)
            canvas.restore()
        }

        if (layout != null) {
            // Shadow (offset copy, including the outline), outline, fill, then karaoke sweeps.
            val first = runs.first().style
            val shX = first.shadowX; val shY = first.shadowY
            if (shX != null && shY != null && (shX != 0f || shY != 0f) && s.useFileStyles) {
                canvas.save(); canvas.translate(shX * baseSize * first.sizeScale, shY * baseSize * first.sizeScale)
                Pass.mode = Pass.SHADOW; layout.draw(canvas); canvas.restore()
            }
            Pass.mode = Pass.OUTLINE; layout.draw(canvas)
            Pass.mode = Pass.FILL; layout.draw(canvas)
            for ((span, a, b) in spans) {
                val st = span.style
                if (st.karaokeMode != 'f' || st.karaokeStartMs == null || st.karaokeEndMs == null) continue
                if (t < st.karaokeStartMs || t >= st.karaokeEndMs) continue
                val k = (t - st.karaokeStartMs).toFloat() / (st.karaokeEndMs - st.karaokeStartMs)
                val ln = layout.getLineForOffset(a)
                val x1 = layout.getPrimaryHorizontal(a); val x2 = layout.getPrimaryHorizontal(b).let { if (it <= x1) layout.getLineRight(ln) else it }
                canvas.save()
                canvas.clipRect(x1, layout.getLineTop(ln).toFloat(), x1 + (x2 - x1) * k, layout.getLineBottom(ln).toFloat())
                Pass.mode = Pass.SWEEP; Pass.sweepTarget = span
                layout.draw(canvas)
                canvas.restore()
            }
            Pass.mode = Pass.FILL; Pass.sweepTarget = null
        }
        if (layerSaved >= 0) canvas.restoreToCount(layerSaved)
        canvas.restore()
    }

    private fun lineTop(p: Placement, blockH: Float, layout: StaticLayout?, h: Float): Float {
        val lh = if (layout != null && layout.lineCount > 0) (layout.getLineBottom(0) - layout.getLineTop(0)).toFloat() else blockH
        p.lineNumber?.let { n ->
            return if (n >= 0) h * 0.02f + n * lh else h - h * 0.02f - (-n - 1) * lh - blockH
        }
        val y = (p.linePercent ?: 0.9f) * h
        return when (p.lineAlign) { 1 -> y - blockH / 2; 2 -> y - blockH; else -> y }
    }

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private fun applyClip(canvas: Canvas, c: Clip, w: Float, h: Float) {
        val path = c.path?.let { cmdsToPath(it, w, h) }
        if (path != null) {
            if (c.inverse) { if (Build.VERSION.SDK_INT >= 26) canvas.clipOutPath(path) else @Suppress("DEPRECATION") canvas.clipPath(path, Region.Op.DIFFERENCE) }
            else canvas.clipPath(path)
            return
        }
        val r = RectF(c.left * w, c.top * h, c.right * w, c.bottom * h)
        if (c.inverse) { if (Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(r) else @Suppress("DEPRECATION") canvas.clipRect(r, Region.Op.DIFFERENCE) }
        else canvas.clipRect(r)
    }

    private fun drawingsPath(r: RichCue, w: Float, h: Float): Path? {
        if (r.drawings.isEmpty()) return null
        val path = Path()
        for (d in r.drawings) path.addPath(cmdsToPath(d.cmds, w, h))
        return path
    }

    private fun cmdsToPath(cmds: List<DrawCmd>, w: Float, h: Float): Path {
        val path = Path()
        for (c in cmds) {
            val a = c.pts
            when (c.op) {
                'm' -> if (a.size >= 2) path.moveTo(a[0] * w, a[1] * h)
                'n' -> if (a.size >= 2) path.moveTo(a[0] * w, a[1] * h)
                'l' -> if (a.size >= 2) path.lineTo(a[0] * w, a[1] * h)
                'b' -> if (a.size >= 6) path.cubicTo(a[0] * w, a[1] * h, a[2] * w, a[3] * h, a[4] * w, a[5] * h)
                'c' -> path.close()
            }
        }
        return path
    }

    private fun drawImage(canvas: Canvas, img: uk.garbledmess.subtitleoverlay.subtitle.ImageCue, w: Float, h: Float, alpha: Float) {
        if (img in badImages) return
        val bmp = bitmaps.get(img) ?: run {
            val b = try {
                img.encoded?.let { decodeEncoded(it) }
                    ?: img.decode?.invoke()?.let { px -> Bitmap.createBitmap(px, img.pixelWidth, img.pixelHeight, Bitmap.Config.ARGB_8888) }
            } catch (e: Throwable) {
                // A broken or hostile picture (even one too big for memory) must not take the overlay down.
                android.util.Log.w("SubtitleCanvas", "picture failed", e)
                null
            }
            if (b == null) badImages.add(img)
            b?.also { bitmaps.put(img, it) }
        } ?: return
        imagePaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        val dst = RectF(img.x * w, img.y * h, (img.x + img.w) * w, (img.y + img.h) * h)
        canvas.drawBitmap(bmp, null, dst, imagePaint)
    }

    // ------------------------------------------------------------------ timing helpers

    private fun fadeAlpha(p: Placement, t: Long, dur: Long): Float {
        var a = 1f
        if (p.fadeInMs > 0 && t < p.fadeInMs) a = min(a, t.toFloat() / p.fadeInMs)
        if (p.fadeOutMs > 0 && dur - t < p.fadeOutMs) a = min(a, (dur - t).toFloat() / p.fadeOutMs)
        val f = p.complexFade; val ft = p.complexFadeTimes
        if (f != null && ft != null && f.size == 3 && ft.size == 4) {
            a = when {
                t < ft[0] -> f[0]
                t < ft[1] -> lerp(f[0], f[1], (t - ft[0]).toFloat() / max(1, ft[1] - ft[0]))
                t < ft[2] -> f[1]
                t < ft[3] -> lerp(f[1], f[2], (t - ft[2]).toFloat() / max(1, ft[3] - ft[2]))
                else -> f[2]
            }
        }
        return a.coerceIn(0f, 1f)
    }

    private fun animProgress(a: Anim, t: Long, dur: Long): Float {
        val t2 = a.t2 ?: dur
        if (t <= a.t1) return 0f
        if (t >= t2 || t2 <= a.t1) return 1f
        val k = (t - a.t1).toFloat() / (t2 - a.t1)
        return k.toDouble().pow(a.accel.toDouble()).toFloat()
    }

    private fun resolve(s0: RunStyle, t: Long, dur: Long): RunStyle {
        if (s0.anims.isEmpty()) return s0
        var s = s0
        for (a in s0.anims) {
            val k = animProgress(a, t, dur)
            s = s.copy(
                color = a.color?.let { lerpColor(s.color ?: Color.WHITE, it, k) } ?: s.color,
                secondaryColor = a.secondaryColor?.let { lerpColor(s.secondaryColor ?: Color.RED, it, k) } ?: s.secondaryColor,
                outlineColor = a.outlineColor?.let { lerpColor(s.outlineColor ?: Color.BLACK, it, k) } ?: s.outlineColor,
                shadowColor = a.shadowColor?.let { lerpColor(s.shadowColor ?: Color.BLACK, it, k) } ?: s.shadowColor,
                sizeScale = a.sizeScale?.let { lerp(s.sizeScale, it, k) } ?: s.sizeScale,
                scaleX = a.scaleX?.let { lerp(s.scaleX, it, k) } ?: s.scaleX,
                scaleY = a.scaleY?.let { lerp(s.scaleY, it, k) } ?: s.scaleY,
                spacing = a.spacing?.let { lerp(s.spacing, it, k) } ?: s.spacing,
                outlineScale = a.outlineScale?.let { lerp(s.outlineScale ?: 1f, it, k) } ?: s.outlineScale,
                shadowX = a.shadowX?.let { lerp(s.shadowX ?: 0f, it, k) } ?: s.shadowX,
                shadowY = a.shadowY?.let { lerp(s.shadowY ?: 0f, it, k) } ?: s.shadowY,
                blur = a.blur?.let { lerp(s.blur, it, k) } ?: s.blur,
                shearX = a.shearX?.let { lerp(s.shearX, it, k) } ?: s.shearX,
                alpha = a.alpha?.let { lerp(s.alpha, it, k) } ?: s.alpha,
            )
        }
        return s
    }

    private fun lerp(a: Float, b: Float, k: Float) = a + (b - a) * k

    private fun lerpColor(a: Int, b: Int, k: Float): Int {
        fun ch(sh: Int) = (((a ushr sh) and 0xFF) + (((b ushr sh) and 0xFF) - ((a ushr sh) and 0xFF)) * k).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun parseColor(c: String) = try { Color.parseColor(c) } catch (_: Exception) { Color.WHITE }

    private val palette = intArrayOf(
        0xFFFFFF55.toInt(), 0xFF7FDBFF.toInt(), 0xFF8CFF8C.toInt(), 0xFFFFA0E0.toInt(), 0xFFFFB347.toInt(),
        0xFFB0A0FF.toInt(), 0xFF7FFFD4.toInt(), 0xFFFF8080.toInt(),
    )

    private fun speakerColor(voice: String): Int = speakerColors.getOrPut(voice.lowercase()) { palette[speakerColors.size % palette.size] }

    // ------------------------------------------------------------------ the span that styles each run

    private val typefaces = HashMap<String, Typeface>()

    private fun typeface(family: String?, bold: Boolean, italic: Boolean): Typeface {
        val fam = when (family?.lowercase()?.trim()) {
            null, "", "arial", "helvetica", "verdana", "tahoma", "segoe ui", "sans-serif", "sans", "trebuchet ms", "calibri", "open sans", "roboto" -> "sans-serif"
            "times new roman", "times", "georgia", "garamond", "cambria", "serif", "book antiqua", "palatino linotype" -> "serif"
            "courier new", "courier", "consolas", "lucida console", "monospace", "monaco" -> "monospace"
            "comic sans ms", "casual" -> "casual"
            "monotype corsiva", "script", "cursive", "brush script mt", "segoe script" -> "cursive"
            "arial narrow", "sans-serif-condensed", "roboto condensed" -> "sans-serif-condensed"
            "sans-serif-smallcaps" -> "sans-serif-smallcaps"
            else -> { val f = family ?: ""; if (f.contains("mono", true)) "monospace" else if (f.contains("serif", true) && !f.contains("sans", true)) "serif" else "sans-serif" }
        }
        val style = (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
        return typefaces.getOrPut("$fam/$style") { Typeface.create(fam, style) }
    }

    private inner class RunSpan(val style: RunStyle, private val base: Float, private val t: Long, private val s: Settings) : MetricAffectingSpan() {
        private val size get() = base * style.sizeScale

        override fun updateMeasureState(tp: TextPaint) = metrics(tp)

        private fun metrics(tp: TextPaint) {
            // Subtitles default to bold sans, like the old overlay. Only files that pick their own
            // font (ASS styles, TTML/CSS font-family) get their own weight, so colouring a line
            // never changes how heavy it looks.
            val bold = style.bold || style.fontFamily == null || !s.useFileStyles
            tp.typeface = typeface(style.fontFamily, bold, style.italic)
            tp.textSize = size
            tp.textScaleX = style.scaleX.coerceIn(0.05f, 10f)
            tp.letterSpacing = style.spacing
            tp.textSkewX = -style.shearX.coerceIn(-2f, 2f) * 0.5f + (if (style.italic && !tp.typeface.isItalic) -0.25f else 0f)
            if (style.baselineShift != 0f) tp.baselineShift += (style.baselineShift * size).toInt()
        }

        private fun outlineWidth(): Float {
            val scale = style.outlineScale ?: if (s.outline) 1f else 0f
            return size * AssScript.OUTLINE_RATIO * scale
        }

        override fun updateDrawState(tp: TextPaint) {
            metrics(tp)
            tp.isUnderlineText = style.underline
            tp.isStrikeThruText = style.strike
            val sung = style.karaokeStartMs == null || t >= style.karaokeStartMs
            val baseFill = style.color ?: (style.voice?.takeIf { s.speakerColors }?.let { speakerColor(it) }) ?: parseColor(s.textColor)
            var fill = when {
                style.karaokeMode == 'v' -> if (sung) baseFill else (style.futureColor ?: baseFill)
                !sung || style.karaokeMode == 'f' && style.karaokeEndMs != null && t < style.karaokeEndMs -> style.secondaryColor ?: baseFill
                else -> baseFill
            }
            if (style.karaokeMode == 'v' && !sung && style.futureAlpha != null) fill = AssScript.withAlpha(fill, ((fill ushr 24) / 255f) * style.futureAlpha)
            val runAlpha = style.alpha
            fun a(c: Int) = if (runAlpha >= 0.999f) c else AssScript.withAlpha(c, ((c ushr 24) / 255f) * runAlpha)
            tp.maskFilter = null
            tp.clearShadowLayer()
            when (Pass.mode) {
                Pass.SHADOW -> {
                    tp.style = Paint.Style.FILL_AND_STROKE
                    tp.strokeWidth = outlineWidth()
                    tp.strokeJoin = Paint.Join.ROUND
                    tp.color = a(style.shadowColor ?: Color.argb(128, 0, 0, 0))
                    tp.isUnderlineText = false
                    if (style.blur > 0f) tp.maskFilter = BlurMaskFilter(style.blur * size + 0.5f, BlurMaskFilter.Blur.NORMAL)
                }
                Pass.OUTLINE -> {
                    val ow = outlineWidth()
                    tp.style = Paint.Style.STROKE
                    tp.strokeJoin = Paint.Join.ROUND
                    tp.strokeWidth = ow
                    val hideOutline = style.karaokeMode == 'o' && !sung
                    tp.color = if (ow <= 0f || hideOutline) Color.TRANSPARENT else a(style.outlineColor ?: Color.BLACK)
                    if (style.blur > 0f) tp.maskFilter = BlurMaskFilter(style.blur * size + 0.5f, BlurMaskFilter.Blur.NORMAL)
                    // Soft default shadow under plain subtitles (the file didn't ask for one).
                    if (style.shadowX == null && ow > 0f) tp.setShadowLayer(size * 0.08f, 0f, size * 0.03f, Color.argb(200, 0, 0, 0))
                }
                Pass.FILL -> {
                    tp.style = Paint.Style.FILL
                    tp.color = a(fill)
                    if (style.blur > 0f && (style.outlineScale ?: 1f) <= 0f) tp.maskFilter = BlurMaskFilter(style.blur * size + 0.5f, BlurMaskFilter.Blur.NORMAL)
                    if (style.shadowX == null && outlineWidth() <= 0f) tp.setShadowLayer(size * 0.08f, 0f, size * 0.03f, Color.argb(220, 0, 0, 0))
                }
                Pass.SWEEP -> {
                    tp.style = Paint.Style.FILL
                    tp.color = if (Pass.sweepTarget === this) a(baseFill) else Color.TRANSPARENT
                    tp.isUnderlineText = false
                }
            }
        }
    }
}
