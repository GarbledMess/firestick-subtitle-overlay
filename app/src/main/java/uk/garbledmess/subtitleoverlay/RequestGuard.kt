package uk.garbledmess.subtitleoverlay

import java.net.URI
import java.net.URLEncoder

/**
 * Checks that keep other web pages from driving the phone page's API (pure Kotlin, unit tested).
 *
 * The page has no password, so anyone on the same network can use it. What this stops is a web
 * page on the internet, open in a browser on that network, sending requests to the Stick:
 * - DNS rebinding: the attacker's own host name pointed at the Stick's address. Refused because
 *   the Host header must be an IP address or a local name.
 * - Cross-site requests (CSRF): a POST must carry [HEADER]. Browsers only let another site add a
 *   custom header after a CORS preflight, which this server never approves. A foreign Origin is
 *   refused as well.
 */
object RequestGuard {
    const val HEADER = "x-subtitle-overlay"

    private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private val localSuffixes = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")

    /** Returns why the request is refused, or null to allow it. [headers] keys are lower case. */
    fun refusal(method: String, headers: Map<String, String>): String? {
        val host = headers["host"]
        if (host != null && !isLocalHost(hostOnly(host))) return "Open this page by the Stick's IP address"
        if (method.equals("GET", true) || method.equals("HEAD", true)) return null
        val origin = headers["origin"]
        if (origin != null && (host == null || !sameHost(origin, host))) return "Cross-site request refused"
        if (headers[HEADER] == null) return "Missing $HEADER header"
        return null
    }

    /** "192.168.1.5:8765" -> "192.168.1.5", "[fe80::1]:8765" -> "fe80::1". */
    fun hostOnly(hostHeader: String): String {
        val h = hostHeader.trim().lowercase()
        if (h.startsWith("[")) return h.substringAfter('[').substringBefore(']')
        return if (h.count { it == ':' } == 1) h.substringBefore(':') else h
    }

    fun isLocalHost(host: String): Boolean {
        val h = host.trimEnd('.')
        if (h.isEmpty()) return false
        if (ipv4.matches(h)) return h.split('.').all { it.toInt() <= 255 }
        if (':' in h) return h.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' || it == '%' }
        if (h == "localhost") return true
        // Single-label names (e.g. "firetv") and private suffixes can't be registered publicly.
        if ('.' !in h) return h.all { it.isLetterOrDigit() || it == '-' }
        return localSuffixes.any { h.endsWith(it) }
    }

    private fun sameHost(origin: String, hostHeader: String): Boolean = try {
        val u = URI(origin)
        val port = if (u.port == -1) (if (u.scheme == "https") 443 else 80) else u.port
        val h = hostHeader.trim().lowercase()
        val hostPort = if (h.startsWith("[")) h.substringAfter(']').removePrefix(":") else if (h.count { it == ':' } == 1) h.substringAfter(':') else ""
        val wantPort = hostPort.toIntOrNull() ?: 80
        u.host != null && u.host.trim('[', ']').lowercase() == hostOnly(h) && port == wantPort
    } catch (_: Exception) {
        false
    }

    /** A Content-Disposition value that can't break the header, whatever the file is called. */
    fun attachment(name: String): String {
        val ascii = name.map { if (it.code in 0x20..0x7E && it != '"' && it != '\\') it else '_' }
            .joinToString("").ifBlank { "subtitle" }
        val utf8 = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8"
    }
}
