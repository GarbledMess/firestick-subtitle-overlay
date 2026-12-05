package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.text.Html
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * Two non-focusable, non-touchable windows drawn over other apps:
 *  - the subtitle window (full width, bottom or top),
 *  - a small info window (top-right) for the debug clock and short status messages.
 * FLAG_NOT_FOCUSABLE + FLAG_NOT_TOUCHABLE mean the remote keeps controlling the video app.
 */
class OverlayWindow(private val context: Context) {

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val dp = context.resources.displayMetrics.density
    private val screenHeight = context.resources.displayMetrics.heightPixels

    private var subtitleView: OutlineTextView? = null
    private var subtitleParams: WindowManager.LayoutParams? = null
    private var infoView: TextView? = null

    private var lastHtml: String? = null
    private var lastTop = false
    private var styledVersion = -1

    @Suppress("DEPRECATION")
    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else WindowManager.LayoutParams.TYPE_PHONE

    private fun params(width: Int, gravity: Int) = WindowManager.LayoutParams(
        width,
        WindowManager.LayoutParams.WRAP_CONTENT,
        windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { this.gravity = gravity }

    /** Adds the windows if overlay permission is granted. Safe to call repeatedly. */
    fun attachIfPossible(): Boolean {
        if (subtitleView != null) return true
        val granted = AndroidSettings.canDrawOverlays(context)
        AppState.overlayGranted = granted
        if (!granted) return false

        val sub = OutlineTextView(context).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.05f)
            visibility = View.GONE
        }
        val subParams = params(WindowManager.LayoutParams.MATCH_PARENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

        val info = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            val pad = (8 * dp).toInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(170, 0, 0, 0)); cornerRadius = 8 * dp
            }
            visibility = View.GONE
        }
        val infoParams = params(WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            x = (32 * dp).toInt(); y = (24 * dp).toInt()
        }

        return try {
            windowManager.addView(sub, subParams)
            windowManager.addView(info, infoParams)
            subtitleView = sub; subtitleParams = subParams; infoView = info
            AppState.overlayAttached = true
            true
        } catch (e: Exception) {
            Log.e("OverlayWindow", "addView failed", e)
            AppState.lastError = "Overlay addView failed: ${e.message}"
            AppState.overlayAttached = false
            try { windowManager.removeView(sub) } catch (_: Exception) {}
            false
        }
    }

    private fun applyStyle(s: Settings) {
        val tv = subtitleView ?: return
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.textSizeSp.toFloat())
        tv.setTextColor(try { Color.parseColor(s.textColor) } catch (_: Exception) { Color.WHITE })
        tv.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        tv.outlineWidthPx = if (s.outline) s.textSizeSp * dp * 0.12f else 0f
        tv.setShadowLayer(3 * dp, 0f, 1 * dp, Color.argb(200, 0, 0, 0))
        val alpha = (s.backgroundOpacity * 255 / 100).coerceIn(0, 255)
        // With a box, showSubtitle() switches the window to wrap-content width so the box
        // hugs the text instead of becoming a full-width bar.
        val pad = (s.textSizeSp * dp * 0.35f).toInt()
        tv.setPadding(pad * 2, pad / 2, pad * 2, pad / 2)
        tv.background = if (alpha > 0) GradientDrawable().apply {
            setColor(Color.argb(alpha, 0, 0, 0)); cornerRadius = 6 * dp
        } else null
        styledVersion = Settings.version
        lastHtml = null // force re-render
    }

    /** Shows subtitle [html] (safe subset, see Cue) or hides it when null. */
    fun showSubtitle(html: String?, top: Boolean, s: Settings) {
        val tv = subtitleView ?: return
        if (styledVersion != Settings.version) applyStyle(s)
        if (html == null) {
            if (tv.visibility != View.GONE) tv.visibility = View.GONE
            lastHtml = null
            return
        }
        val p = subtitleParams
        if (p != null && (top != lastTop || p.y != marginPx(s))) {
            p.gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            p.y = marginPx(s)
            lastTop = top
            try { windowManager.updateViewLayout(tv, p) } catch (_: Exception) {}
        }
        if (html != lastHtml) {
            tv.text = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
            lastHtml = html
            // With a box, size the window to the text so the box isn't full width.
            if (p != null) {
                val want = if (s.backgroundOpacity > 0) WindowManager.LayoutParams.WRAP_CONTENT else WindowManager.LayoutParams.MATCH_PARENT
                if (p.width != want) { p.width = want; try { windowManager.updateViewLayout(tv, p) } catch (_: Exception) {} }
            }
        }
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
    }

    private fun marginPx(s: Settings) = screenHeight * s.marginPercent / 100

    /** Shows [text] in the small top-right window, or hides it when null. */
    fun showInfo(text: String?) {
        val tv = infoView ?: return
        if (text == null) {
            if (tv.visibility != View.GONE) tv.visibility = View.GONE
            return
        }
        if (tv.text.toString() != text) tv.text = text
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
    }

    fun detach() {
        for (v in listOfNotNull(subtitleView, infoView)) {
            try { windowManager.removeView(v) } catch (_: Exception) {}
        }
        subtitleView = null; infoView = null; subtitleParams = null
        AppState.overlayAttached = false
    }
}
