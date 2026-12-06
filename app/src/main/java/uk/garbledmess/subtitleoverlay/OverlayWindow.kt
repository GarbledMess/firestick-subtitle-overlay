package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings as AndroidSettings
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

    private var subtitleView: SubtitleCanvasView? = null
    private var infoView: TextView? = null

    @Suppress("DEPRECATION")
    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else WindowManager.LayoutParams.TYPE_PHONE

    private fun params(width: Int, gravity: Int, height: Int = WindowManager.LayoutParams.WRAP_CONTENT) = WindowManager.LayoutParams(
        width,
        height,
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

        // One full-screen transparent canvas: cues can be anywhere, several at once.
        val sub = SubtitleCanvasView(context).apply { visibility = View.GONE }
        val subParams = params(WindowManager.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.START, WindowManager.LayoutParams.MATCH_PARENT).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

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
            subtitleView = sub; infoView = info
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

    /**
     * Draws [display]'s cues, or hides the subtitle layer when null.
     * Returns true when something animated is on screen, so the caller should redraw quickly.
     */
    fun showSubtitles(display: SubtitleEngine.Display?, s: Settings): Boolean {
        val v = subtitleView ?: return false
        if (display == null) {
            if (v.visibility != View.GONE) { v.show(emptyList(), 0, s); v.visibility = View.GONE }
            return false
        }
        val animated = v.show(display.cues, display.subtitleMs, s)
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        return animated
    }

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
        subtitleView = null; infoView = null
        AppState.overlayAttached = false
    }
}
