package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * A single non-focusable, non-touchable text window drawn over other apps.
 * FLAG_NOT_FOCUSABLE + FLAG_NOT_TOUCHABLE mean the remote keeps controlling Prime Video.
 */
class OverlayWindow(private val context: Context) {

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var view: TextView? = null

    /** Adds the window if overlay permission is granted. Safe to call repeatedly. */
    fun attachIfPossible(): Boolean {
        if (view != null) return true
        val granted = Settings.canDrawOverlays(context)
        AppState.overlayGranted = granted
        if (!granted) return false

        val dp = context.resources.displayMetrics.density
        val tv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(4f * dp, 0f, 0f, Color.BLACK)
            val pad = (12 * dp).toInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(150, 0, 0, 0))
                cornerRadius = 8 * dp
            }
            visibility = View.GONE
        }

        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (60 * dp).toInt()
        }

        return try {
            windowManager.addView(tv, params)
            view = tv
            AppState.overlayAttached = true
            true
        } catch (e: Exception) {
            Log.e("OverlayWindow", "addView failed", e)
            AppState.lastError = "Overlay addView failed: ${e.message}"
            AppState.overlayAttached = false
            false
        }
    }

    /** Shows [text], or hides the window when [text] is null. */
    fun show(text: String?) {
        val tv = view ?: return
        if (text == null) {
            if (tv.visibility != View.GONE) tv.visibility = View.GONE
            return
        }
        if (tv.text != text) tv.text = text
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
    }

    fun detach() {
        view?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
        AppState.overlayAttached = false
    }
}
