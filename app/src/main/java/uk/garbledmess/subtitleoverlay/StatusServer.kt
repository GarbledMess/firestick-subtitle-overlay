package uk.garbledmess.subtitleoverlay

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Tiny dependency-free HTTP/1.1 server for the phone control page. LAN only, no auth
 * (same trust model as the Stick's own ADB-over-network). Handles one request per connection.
 *
 * Routes:
 *   GET  /              -> control page (assets/index.html)
 *   GET  /api/status    -> JSON status
 *   POST /api/overlay?enabled=true|false -> toggle the overlay
 */
class StatusServer(private val context: Context) {

    private val tag = "StatusServer"
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var socket: ServerSocket? = null

    fun start() {
        Thread({
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(HTTP_PORT))
                }
                socket = ss
                Log.i(tag, "Listening on port $HTTP_PORT")
                while (!ss.isClosed) {
                    val client = ss.accept()
                    pool.execute { handle(client) }
                }
            } catch (e: SocketException) {
                // Closed by stop().
            } catch (e: Exception) {
                Log.e(tag, "Server failed", e)
                AppState.lastError = "Web server failed: ${e.message}"
            }
        }, "StatusServer").apply { isDaemon = true }.start()
    }

    fun stop() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        pool.shutdownNow()
    }

    private fun handle(client: Socket) {
        client.use { s ->
            try {
                s.soTimeout = 10_000
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val (path, query) = parts[1].split("?", limit = 2).let { it[0] to it.getOrNull(1) }
                var contentLength = 0
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", true)) {
                        contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                    }
                }
                // Drain any body (not used yet; SRT upload will use it).
                if (contentLength > 0) input.readNBytesCompat(contentLength.coerceAtMost(5_000_000))

                route(method, path, parseQuery(query), s.getOutputStream())
            } catch (e: Exception) {
                Log.w(tag, "Request failed: ${e.message}")
            }
        }
    }

    private fun route(method: String, path: String, query: Map<String, String>, out: OutputStream) {
        when {
            method == "GET" && (path == "/" || path == "/index.html") -> {
                val html = context.assets.open("index.html").use { it.readBytes() }
                respond(out, 200, "text/html; charset=utf-8", html)
            }
            method == "GET" && path == "/api/status" ->
                respond(out, 200, "application/json", statusJson().toString().toByteArray())
            method == "POST" && path == "/api/overlay" -> {
                query["enabled"]?.let { AppState.overlayEnabled = it == "true" || it == "1" }
                respond(out, 200, "application/json", statusJson().toString().toByteArray())
            }
            else -> respond(out, 404, "text/plain", "Not found".toByteArray())
        }
    }

    private fun statusJson(): JSONObject {
        val now = SystemClock.elapsedRealtime()
        val ps = AppState.playbackState
        val md = AppState.metadata
        return JSONObject().apply {
            put("app", JSONObject().apply {
                put("package", context.packageName)
                put("versionName", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
            })
            put("device", JSONObject().apply {
                put("model", Build.MODEL)
                put("manufacturer", Build.MANUFACTURER)
                put("sdk", Build.VERSION.SDK_INT)
                put("release", Build.VERSION.RELEASE)
                put("elapsedRealtimeMs", now)
            })
            put("service", JSONObject().apply {
                put("running", AppState.serviceRunning)
                put("lastError", AppState.lastError ?: JSONObject.NULL)
            })
            put("permissions", JSONObject().apply {
                put("overlay", AppState.overlayGranted)
                put("mediaSessions", AppState.listenerGranted)
            })
            put("overlay", JSONObject().apply {
                put("enabled", AppState.overlayEnabled)
                put("attached", AppState.overlayAttached)
            })
            put("prime", JSONObject().apply {
                put("present", AppState.primePresent)
                put("state", ps?.state ?: JSONObject.NULL)
                put("stateName", AppState.stateName(ps?.state))
                put("livePositionMs", AppState.livePositionMs(now) ?: JSONObject.NULL)
                put("reportedPositionMs", ps?.position ?: JSONObject.NULL)
                put("lastPositionUpdateMs", ps?.lastPositionUpdateTime ?: JSONObject.NULL)
                put("msSinceUpdate", ps?.let { now - it.lastPositionUpdateTime } ?: JSONObject.NULL)
                put("speed", ps?.playbackSpeed?.toDouble() ?: JSONObject.NULL)
                put("actions", ps?.actions ?: JSONObject.NULL)
                put("metadata", md?.let {
                    JSONObject().apply {
                        put("title", it.title ?: JSONObject.NULL)
                        put("subtitle", it.subtitle ?: JSONObject.NULL)
                        put("durationMs", it.durationMs ?: JSONObject.NULL)
                        put("keys", JSONArray(it.keys))
                    }
                } ?: JSONObject.NULL)
            })
            put("activeSessions", JSONArray(AppState.activeSessions))
            put("events", JSONArray().apply {
                AppState.recentEvents().forEach { e ->
                    put(JSONObject().apply {
                        put("wallClockMs", e.wallClockMs)
                        put("elapsedMs", e.elapsedMs)
                        put("state", AppState.stateName(e.state))
                        put("positionMs", e.positionMs)
                        put("updateTimeMs", e.updateTimeMs)
                        put("speed", e.speed.toDouble())
                        put("predictedMs", e.predictedMs ?: JSONObject.NULL)
                    })
                }
            })
            put("controlUrl", NetUtils.controlUrl())
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Error" }
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun parseQuery(q: String?): Map<String, String> =
        q?.split("&")?.mapNotNull { kv ->
            val i = kv.indexOf('=')
            if (i < 0) null
            else URLDecoder.decode(kv.substring(0, i), "UTF-8") to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
        }?.toMap() ?: emptyMap()

    /** Reads a CRLF- or LF-terminated header line as ISO-8859-1. */
    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) throw IllegalStateException("Header line too long")
        }
        return buf.toString("ISO-8859-1")
    }

    /** InputStream.readNBytes needs API 33; this works on every API level. */
    private fun InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = read(out, read, n - read)
            if (r < 0) break
            read += r
        }
        return if (read == n) out else out.copyOf(read)
    }
}
