package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.widget.TextView

/**
 * TextView that can draw a black outline behind its glyphs (classic subtitle look).
 * It draws the text layout once with a stroke, then lets TextView draw the normal fill on top.
 * Coloured spans (<font color>) also colour their outline; that's acceptable for subtitles.
 */
class OutlineTextView(context: Context) : TextView(context) {
    var outlineWidthPx: Float = 0f
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (outlineWidthPx > 0f && l != null) {
            val p = paint
            val oldStyle = p.style
            val oldColor = p.color
            val oldWidth = p.strokeWidth
            val oldShadow = p.shadowLayerRadius
            p.clearShadowLayer()
            p.style = Paint.Style.STROKE
            p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = outlineWidthPx
            p.color = Color.BLACK
            canvas.save()
            canvas.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
            l.draw(canvas)
            canvas.restore()
            p.style = oldStyle
            p.strokeWidth = oldWidth
            p.color = oldColor
            if (oldShadow > 0f) p.setShadowLayer(shadowRadius, shadowDx, shadowDy, shadowColor)
        }
        super.onDraw(canvas)
    }
}
