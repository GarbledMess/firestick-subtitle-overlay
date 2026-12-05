package uk.garbledmess.subtitleoverlay

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Status screen shown when the app is opened on the Stick. It starts the service and shows
 * whether the two permissions are granted, plus the exact adb commands to grant them.
 */
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (32 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.rgb(0x1B, 0x2A, 0x41))
        }
        root.addView(TextView(this).apply {
            text = "${getString(R.string.app_name)}  v${BuildConfig.VERSION_NAME}"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
        })
        status = TextView(this).apply {
            setTextColor(Color.rgb(0xE0, 0xE6, 0xF0))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.MONOSPACE
            setPadding(0, (16 * dp).toInt(), 0, (16 * dp).toInt())
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "Grant permissions automatically"
            setOnClickListener { startSelfGrant() }
        })
        root.addView(Button(this).apply {
            text = "Restart service"
            setOnClickListener {
                stopService(android.content.Intent(this@MainActivity, OverlayService::class.java))
                OverlayService.start(this@MainActivity)
            }
        })

        setContentView(ScrollView(this).apply { addView(root) })
        OverlayService.start(this)
        // First run: try to grant the permissions straight away.
        if (!SelfGrant.allGranted(this)) startSelfGrant()
    }

    private fun startSelfGrant() {
        if (SelfGrant.running) return
        val app = applicationContext
        Thread({ SelfGrant.run(app) }, "SelfGrant").start()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    private fun refresh() {
        val overlayOk = SelfGrant.overlayGranted(this)
        val listenerOk = SelfGrant.listenerGranted(this)
        val listener = ComponentName(this, MediaListenerService::class.java)
        fun mark(ok: Boolean) = if (ok) "✔ granted" else "✘ NOT granted"

        val sb = StringBuilder()
        sb.append("Phone control page:  ${NetUtils.controlUrl()}\n\n")
        sb.append("Overlay permission:     ${mark(overlayOk)}\n")
        sb.append("Media session access:   ${mark(listenerOk)}\n")
        sb.append("Service running:        ${if (AppState.serviceRunning) "yes" else "no"}\n")
        sb.append("Following:              ${if (AppState.mediaPresent) "${AppState.mediaLabel} (${AppState.stateName(AppState.playbackState?.state)})" else "nothing playing"}\n")
        AppState.lastError?.let { sb.append("Last error:             $it\n") }

        SelfGrant.lastResult?.let { if (!overlayOk || !listenerOk || SelfGrant.running) sb.append("\n$it\n") }
        if (!overlayOk || !listenerOk) {
            sb.append("\nIf the automatic grant doesn't work, run these with adb\n(e.g. Home Assistant → androidtv.adb_command):\n")
            if (!overlayOk) sb.append("  appops set $packageName SYSTEM_ALERT_WINDOW allow\n")
            if (!listenerOk) sb.append("  cmd notification allow_listener ${listener.flattenToString()}\n")
            sb.append("Then press Restart service (or reopen the app).\n")
        } else {
            sb.append("\nAll set. Open the control page on your phone to load subtitles, then play something in any video app.\n")
        }
        status.text = sb.toString()
    }
}
