package uk.garbledmess.subtitleoverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {
    private fun post(vararg h: Pair<String, String>) = RequestGuard.refusal("POST", mapOf(*h))
    private fun get(vararg h: Pair<String, String>) = RequestGuard.refusal("GET", mapOf(*h))

    @Test fun phonePageRequestsAreAllowed() {
        assertNull(get("host" to "192.168.1.20:8765"))
        assertNull(post("host" to "192.168.1.20:8765", "origin" to "http://192.168.1.20:8765", RequestGuard.HEADER to "1"))
        assertNull(post("host" to "192.168.1.20:8765", RequestGuard.HEADER to "1"))
        assertNull(get("host" to "firetv.local:8765"))
        assertNull(get("host" to "firetv:8765"))
        assertNull(get("host" to "[fe80::1]:8765"))
        assertNull(get())
    }

    @Test fun dnsRebindingIsRefused() {
        assertNotNull(get("host" to "evil.example.com:8765"))
        assertNotNull(get("host" to "192.168.1.20.nip.io:8765"))
        assertNotNull(get("host" to "999.1.1.1:8765"))
    }

    @Test fun crossSitePostsAreRefused() {
        // A form or fetch from another site can't add the custom header without a preflight.
        assertNotNull(post("host" to "192.168.1.20:8765"))
        assertNotNull(post("host" to "192.168.1.20:8765", "origin" to "https://evil.example.com", RequestGuard.HEADER to "1"))
        assertNotNull(post("host" to "192.168.1.20:8765", "origin" to "null", RequestGuard.HEADER to "1"))
        assertNotNull(post("host" to "192.168.1.20:8765", "origin" to "http://192.168.1.20:9999", RequestGuard.HEADER to "1"))
    }

    @Test fun hostParsing() {
        assertEquals("192.168.1.20", RequestGuard.hostOnly("192.168.1.20:8765"))
        assertEquals("fe80::1", RequestGuard.hostOnly("[fe80::1]:8765"))
        assertTrue(RequestGuard.isLocalHost("localhost"))
        assertFalse(RequestGuard.isLocalHost("example.com"))
    }

    @Test fun attachmentNameCannotBreakTheHeader() {
        val v = RequestGuard.attachment("a\"b\r\nSet-Cookie: x=1.srt")
        assertFalse(v.contains('\r') || v.contains('\n'))
        assertTrue(v.startsWith("attachment; filename=\"a_b__Set-Cookie: x=1.srt\""))
    }
}
