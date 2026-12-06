package uk.garbledmess.subtitleoverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleLookupTest {
    private val id = "amzn1.dv.gti.c5e98e21-09bb-43b4-88d6-c98d5a1d2147"

    @Test fun parsesOgTitleWithSeason() {
        val html = """<html><head><meta property="og:title" content="Watch Wellington Paranormal - Season 1 | Prime Video"></head>
            <body><div data-id="$id">S1 E3 - Cop Ghost</div></body></html>"""
        val f = TitleLookup.parse(html, id, "https://www.primevideo.com/detail/x")!!
        assertEquals("Wellington Paranormal", f.title)
        assertEquals(1, f.season)
        assertEquals(3, f.episode)
        assertEquals("www.primevideo.com", f.source)
    }

    @Test fun parsesAmazonTitleTag() {
        val html = "<title>Amazon.co.uk: Watch The Boys - Season 4 | Prime Video</title>"
        val f = TitleLookup.parse(html, id, "https://www.amazon.co.uk/gp/video/detail/x")!!
        assertEquals("The Boys", f.title)
        assertEquals(4, f.season)
        assertNull(f.episode)
    }

    @Test fun filmWithoutSeason() {
        val f = TitleLookup.parse("<title>Prime Video: Saltburn</title>", id, "https://www.primevideo.com/")!!
        assertEquals("Saltburn", f.title)
        assertNull(f.season)
    }

    @Test fun genericPageGivesNothing() {
        assertNull(TitleLookup.parse("<title>Prime Video</title>", id, "https://www.primevideo.com/"))
        assertNull(TitleLookup.parse("<html></html>", id, "https://www.primevideo.com/"))
    }

    @Test fun episodeFromJson() {
        assertEquals(5, TitleLookup.episodeFor("""{"titleID":"$id","seasonNumber":2,"episodeNumber":5}""", id))
    }
}
