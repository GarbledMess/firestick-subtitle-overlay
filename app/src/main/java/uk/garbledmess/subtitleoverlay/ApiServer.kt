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
 * Tiny dependency-free HTTP/1.1 server for the phone control page. LAN only, no password
 * (same trust model as the Stick's own network ADB). One request per connection.
 *
 * Because there is no password, it guards against web pages (not people on the LAN) driving it:
 * - the Host header must be an IP address or a local name, which blocks DNS rebinding;
 * - every POST needs the X-Subtitle-Overlay header, which a page on another site can't send
 *   without a CORS preflight (never answered here), and a cross-site Origin is refused.
 *
 * All POST endpoints take and return JSON, except /api/upload which takes the raw file
 * as the request body (file name in ?name=). Routes are listed in route().
 */
class ApiServer(private val context: Context) {

    private val tag = "ApiServer"
    // Browsers open spare connections that may never send a request. A fixed pool of 6 threads
    // could be filled by those for 30 s, which made the phone page lag; use as many as needed.
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var socket: ServerSocket? = null

    private class Request(
        val method: String, val path: String, val query: Map<String, String>, val body: ByteArray,
        val headers: Map<String, String> = emptyMap(),
    ) {
        fun json(): JSONObject = if (body.isEmpty()) JSONObject() else JSONObject(String(body, Charsets.UTF_8))
    }

    private class Response(val code: Int, val type: String, val body: ByteArray, val extraHeaders: Map<String, String> = emptyMap())

    private class ApiError(val code: Int, message: String) : Exception(message)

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
        }, "ApiServer").apply { isDaemon = true }.start()
    }

    fun stop() {
        try { socket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun handle(client: Socket) {
        client.use { s ->
            try {
                s.soTimeout = 5_000 // idle spare connections give up quickly
                s.tcpNoDelay = true
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val (path, rawQuery) = parts[1].split("?", limit = 2).let { it[0] to it.getOrNull(1) }
                val headers = HashMap<String, String>()
                var headerCount = 0
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    if (++headerCount > 100) return
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val out = s.getOutputStream()
                val refusal = RequestGuard.refusal(parts[0], headers)
                if (refusal != null) {
                    write(out, error(403, refusal))
                    return
                }
                if (contentLength < 0 || contentLength > MAX_BODY) {
                    write(out, error(413, "File too large (max ${MAX_BODY / 1_000_000} MB)"))
                    return
                }
                s.soTimeout = 60_000 // uploads can be slow
                val body = if (contentLength > 0) input.readExactly(contentLength) else ByteArray(0)
                val req = Request(parts[0], path, parseQuery(rawQuery), body, headers)
                val resp = try {
                    route(req)
                } catch (e: ApiError) {
                    error(e.code, e.message ?: "Error")
                } catch (e: Exception) {
                    Log.w(tag, "Request ${req.path} failed", e)
                    error(500, e.message ?: e.javaClass.simpleName)
                }
                write(out, resp)
            } catch (e: Exception) {
                Log.w(tag, "Connection failed: ${e.message}")
            }
        }
    }

    private fun live(): Long? = AppState.livePositionMs()

    private fun route(r: Request): Response {
        val key = "${r.method} ${r.path}"
        return when (key) {
            "GET /", "GET /index.html" ->
                Response(200, "text/html; charset=utf-8", context.assets.open("index.html").use { it.readBytes() })

            "GET /api/status" -> ok(statusJson())
            "GET /api/library" -> ok(libraryJson())
            "GET /api/cues" -> ok(JSONObject().put("cues", SubtitleEngine.cuesAround(live() ?: 0L)))
            "GET /api/settings" -> ok(Settings.current.toJson(includeSecrets = false))
            "GET /api/search" -> ok(SearchState.toJson())
            "GET /api/update" -> { Updater.maybeCheck(); ok(Updater.toJson(context)) }
            "POST /api/update/check" -> { Updater.check(); ok(Updater.toJson(context)) }
            "POST /api/update/install" -> { Updater.install(context); ok(Updater.toJson(context)) }
            "GET /api/appicon" -> {
                val pkg = r.query["pkg"] ?: throw ApiError(400, "Missing pkg")
                val png = AppLabels.iconPng(context, pkg) ?: throw ApiError(404, "No icon")
                Response(200, "image/png", png, mapOf("Cache-Control" to "max-age=86400"))
            }

            "POST /api/settings" -> {
                val s = Settings.update { it.merge(r.json()) }
                ok(s.toJson(includeSecrets = false))
            }
            "POST /api/overlay" -> {
                val enabled = r.query["enabled"]?.let { it == "true" || it == "1" } ?: r.json().optBoolean("enabled", true)
                Settings.update { it.copy(enabled = enabled) }
                SubtitleEngine.flash(if (enabled) "Subtitles shown" else "Subtitles hidden")
                ok(statusJson())
            }

            "POST /api/upload" -> {
                val name = r.query["name"]?.takeIf { it.isNotBlank() } ?: "upload.srt"
                if (r.body.isEmpty()) throw ApiError(400, "Empty file")
                val q = SubtitleEngine.nowPlayingQuery
                val items = Library.add(
                    name, r.body, source = "Upload",
                    language = r.query["language"], forcedCharset = r.query["charset"],
                    season = q?.season, episode = q?.episode,
                )
                SubtitleEngine.load(items.first().id)
                ok(JSONObject().put("added", JSONArray(items.map { it.toJson() })))
            }
            "POST /api/fetch" -> {
                val url = r.json().optString("url").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) throw ApiError(400, "Enter an http(s) URL")
                val bytes = Http.request(url)
                val name = url.substringBefore('?').substringAfterLast('/').ifEmpty { "download.srt" }
                val q = SubtitleEngine.nowPlayingQuery
                val items = Library.add(name, bytes, source = "URL", season = q?.season, episode = q?.episode)
                SubtitleEngine.load(items.first().id)
                ok(JSONObject().put("added", JSONArray(items.map { it.toJson() })))
            }

            "POST /api/library/select" -> {
                SubtitleEngine.load(r.json().getString("id"))
                ok(statusJson())
            }
            "POST /api/library/unload" -> { SubtitleEngine.unload(); ok(statusJson()) }
            "POST /api/library/delete" -> {
                val id = r.json().getString("id")
                if (SubtitleEngine.item?.id == id) SubtitleEngine.unload()
                if (Library.get(id) == null) throw ApiError(404, "Not found")
                Library.delete(id)
                ok(libraryJson())
            }
            "POST /api/library/charset" -> {
                val j = r.json()
                val item = Library.setCharset(j.getString("id"), j.optString("charset", "auto"))
                if (SubtitleEngine.item?.id == item.id) SubtitleEngine.load(item.id, rememberForTitle = false)
                ok(item.toJson())
            }

            "POST /api/offset" -> {
                if (SubtitleEngine.item == null) throw ApiError(409, "Load a subtitle first")
                val j = r.json()
                val ms = when {
                    j.has("offsetMs") -> j.getLong("offsetMs")
                    j.has("deltaMs") -> SubtitleEngine.offsetMs + j.getLong("deltaMs")
                    else -> throw ApiError(400, "offsetMs or deltaMs required")
                }
                SubtitleEngine.setOffset(ms)
                ok(statusJson())
            }
            "POST /api/timescale" -> {
                if (SubtitleEngine.item == null) throw ApiError(409, "Load a subtitle first")
                val scale = r.json().getDouble("scale")
                if (scale < 0.8 || scale > 1.25) throw ApiError(400, "Scale out of range")
                SubtitleEngine.setTimeScale(scale, live())
                ok(statusJson())
            }
            "POST /api/sync" -> {
                val pos = live() ?: throw ApiError(409, "Nothing is playing")
                SubtitleEngine.syncCueToNow(r.json().getInt("index"), pos)
                ok(statusJson())
            }

            "POST /api/search" -> {
                val j = r.json()
                val s = Settings.current
                val langs = j.optString("languages").ifBlank { s.languages }
                    .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                val q = SearchQuery(
                    query = j.optString("query").trim(),
                    season = j.optInt("season", 0).takeIf { it > 0 },
                    episode = j.optInt("episode", 0).takeIf { it > 0 },
                    languages = langs,
                    sourceTags = uk.garbledmess.subtitleoverlay.subtitle.SourceTags.forPackage(AppState.mediaPackage),
                )
                if (q.query.isEmpty()) throw ApiError(400, "Enter a title to search for")
                SearchState.search(q, s, "manual")
                ok(SearchState.toJson())
            }
            "POST /api/search/download" -> {
                val idx = r.json().getInt("index")
                val result = SearchState.results.getOrNull(idx) ?: throw ApiError(404, "Search result expired; search again")
                SubtitleEngine.downloadResult(result)
                ok(statusJson())
            }

            else -> if (r.method == "GET" && r.path.startsWith("/api/library/") && r.path.endsWith("/file")) {
                val id = r.path.removePrefix("/api/library/").removeSuffix("/file")
                val item = Library.get(id) ?: throw ApiError(404, "Not found")
                val bytes = Library.rawBytes(id) ?: throw ApiError(404, "Not found")
                Response(200, "application/octet-stream", bytes,
                    mapOf("Content-Disposition" to RequestGuard.attachment(item.name)))
            } else error(404, "Not found")
        }
    }

    private fun libraryJson(): JSONObject = JSONObject().apply {
        put("items", JSONArray(Library.list().map { it.toJson() }))
        put("activeId", SubtitleEngine.item?.id ?: JSONObject.NULL)
    }

    private fun statusJson(): JSONObject {
        val now = SystemClock.elapsedRealtime()
        val ps = AppState.playbackState
        val md = AppState.metadata
        val live = AppState.livePositionMs(now)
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
            })
            put("service", JSONObject().apply {
                put("running", AppState.serviceRunning)
                put("lastError", AppState.lastError ?: JSONObject.NULL)
            })
            put("permissions", JSONObject().apply {
                put("overlay", AppState.overlayGranted)
                put("mediaSessions", AppState.listenerGranted)
                put("grantCommand", SelfGrant.oneLineCommand(context))
                put("computerCommand", SelfGrant.computerCommand(context))
            })
            put("overlay", JSONObject().apply {
                put("enabled", Settings.current.enabled)
                put("attached", AppState.overlayAttached)
            })
            put("media", JSONObject().apply {
                put("present", AppState.mediaPresent)
                put("package", AppState.mediaPackage ?: JSONObject.NULL)
                put("label", AppState.mediaLabel ?: JSONObject.NULL)
                put("stateName", AppState.stateName(ps?.state))
                put("livePositionMs", live ?: JSONObject.NULL)
                put("reportedPositionMs", ps?.position ?: JSONObject.NULL)
                put("msSinceUpdate", ps?.let { now - it.lastPositionUpdateTime } ?: JSONObject.NULL)
                put("speed", ps?.playbackSpeed?.toDouble() ?: JSONObject.NULL)
                put("metadata", md?.let {
                    JSONObject().apply {
                        put("title", it.title ?: JSONObject.NULL)
                        put("subtitle", it.subtitle ?: JSONObject.NULL)
                        put("durationMs", it.durationMs ?: JSONObject.NULL)
                        put("keys", JSONArray(it.keys))
                        put("values", JSONObject(it.values as Map<*, *>))
                    }
                } ?: JSONObject.NULL)
            })
            put("followApp", Settings.current.followApp)
            put("subtitles", SubtitleEngine.statusJson(live))
            put("search", JSONObject().apply {
                put("running", SearchState.running)
                put("count", SearchState.results.size)
                put("trigger", SearchState.trigger)
            })
            put("sources", JSONObject().apply {
                SearchState.providers.forEach { put(it.id, it.isConfigured(Settings.current)) }
            })
            put("sessions", JSONArray().apply {
                AppState.sessions.forEach { si ->
                    put(JSONObject().apply {
                        put("package", si.packageName)
                        put("label", si.label)
                        put("stateName", AppState.stateName(si.state))
                        put("positionMs", si.positionMs ?: JSONObject.NULL)
                        put("title", si.title ?: JSONObject.NULL)
                        put("ignored", si.packageName in Settings.current.ignoredAppList)
                    })
                }
            })
            put("events", JSONArray().apply {
                AppState.recentEvents().take(15).forEach { e ->
                    put(JSONObject().apply {
                        put("wallClockMs", e.wallClockMs)
                        put("elapsedMs", e.elapsedMs)
                        put("app", e.packageName)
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

    private fun ok(j: JSONObject) = Response(200, "application/json; charset=utf-8", j.toString().toByteArray())
    private fun error(code: Int, msg: String) =
        Response(code, "application/json; charset=utf-8", JSONObject().put("error", msg).toString().toByteArray())

    private fun write(out: OutputStream, r: Response) {
        val reason = when (r.code) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; 413 -> "Payload Too Large"; else -> "Error" }
        val sb = StringBuilder()
            .append("HTTP/1.1 ${r.code} $reason\r\n")
            .append("Content-Type: ${r.type}\r\n")
            .append("Content-Length: ${r.body.size}\r\n")
            .append("Connection: close\r\n")
            .append("X-Content-Type-Options: nosniff\r\n")
            .append("X-Frame-Options: DENY\r\n")
            .append("Referrer-Policy: no-referrer\r\n")
        if ("Cache-Control" !in r.extraHeaders) sb.append("Cache-Control: no-store\r\n")
        r.extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.write(r.body)
        out.flush()
    }

    private fun parseQuery(q: String?): Map<String, String> =
        q?.split("&")?.mapNotNull { kv ->
            val i = kv.indexOf('=')
            if (i < 0) null
            else URLDecoder.decode(kv.substring(0, i), "UTF-8") to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
        }?.toMap() ?: emptyMap()

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) throw IllegalStateException("Header line too long")
        }
        return buf.toString("UTF-8")
    }

    private fun InputStream.readExactly(n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = read(out, read, n - read)
            if (r < 0) break
            read += r
        }
        return if (read == n) out else out.copyOf(read)
    }

    companion object {
        private const val MAX_BODY = 80_000_000
    }
}
