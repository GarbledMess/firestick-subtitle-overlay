package uk.garbledmess.subtitleoverlay

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Minimal blocking HTTP client (call from a background thread). */
object Http {
    val userAgent: String get() = "SubtitleOverlay v${BuildConfig.VERSION_NAME}"

    class HttpException(val code: Int, message: String) : IOException(message)

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        maxBytes: Int = 80_000_000,
    ): ByteArray {
        var target = URL(url)
        val origin = target
        // Follow redirects manually so http->https hops (common for download links) work.
        repeat(6) {
            // Never hand API keys or login tokens to another host, or send them unencrypted.
            val sendSecrets = target.protocol == "https" && sameOrigin(target, origin)
            val conn = target.openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", userAgent)
            headers.forEach { (k, v) -> if (sendSecrets || !isSecret(k)) conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw HttpException(code, "Redirect without location")
                val next = URL(target, loc)
                if (next.protocol != "https" && next.protocol != "http") throw HttpException(code, "Unsupported redirect")
                target = next
                conn.disconnect()
                return@repeat
            }
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    if (out.size() > maxBytes) throw IOException("Response too large")
                }
                out.toByteArray()
            } ?: ByteArray(0)
            conn.disconnect()
            if (code >= 400) throw HttpException(code, "HTTP $code: ${String(bytes).take(300)}")
            return bytes
        }
        throw IOException("Too many redirects")
    }

    private val secretHeaders = setOf("authorization", "api-key", "cookie")
    private fun isSecret(header: String) = header.lowercase() in secretHeaders
    private fun sameOrigin(a: URL, b: URL) =
        a.protocol == b.protocol && a.host.equals(b.host, true) && (if (a.port == -1) a.defaultPort else a.port) == (if (b.port == -1) b.defaultPort else b.port)

    fun query(params: Map<String, Any?>): String = params
        .filterValues { it != null && it.toString().isNotEmpty() }
        .toSortedMap()
        .entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v.toString())}" }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
