package uk.garbledmess.subtitleoverlay.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleParserTest {

    private fun parse(s: String) = SubtitleParser.parse(s)

    /** Compares the plain parts only; styling has its own tests. */
    private fun Cue.basic() = Cue(startMs, endMs, html, top)

    @Test fun srtBasic() {
        val p = parse(
            """
            1
            00:00:01,000 --> 00:00:02,500
            Hello <i>there</i>
            second line

            2
            00:00:03,000 --> 00:00:04,000
            {\an8}Top line & more

            3
            00:01:05,250 --> 00:01:06,000
            42
            """.trimIndent()
        )
        assertEquals(SubtitleFormat.SRT, p.format)
        assertEquals(3, p.cues.size)
        assertEquals(Cue(1000, 2500, "Hello <i>there</i><br>second line"), p.cues[0].basic())
        assertTrue(p.cues[1].top)
        assertEquals("Top line &amp; more", p.cues[1].html)
        assertEquals(65250, p.cues[2].startMs)
        assertEquals("42", p.cues[2].html)
    }

    @Test fun srtWithCrLfBomAndUnclosedTags() {
        val p = parse("﻿1\r\n00:00:01,000 --> 00:00:02,000\r\n<b>bold <i>both\r\n\r\n")
        assertEquals("<b>bold <i>both</i></b>", p.cues[0].html)
    }

    @Test fun srtFontColour() {
        val p = parse("1\n00:00:01,000 --> 00:00:02,000\n<font color=\"yellow\">Hi</font> <script>x</script>\n")
        assertEquals("<font color=\"#ffff00\">Hi</font> x", p.cues[0].html)
    }

    @Test fun vtt() {
        val p = parse(
            """
            WEBVTT

            NOTE this is a comment
            00:00:00.000 --> 00:00:09.000

            STYLE
            ::cue { color: red }

            intro
            00:01.000 --> 00:02.000 line:0 align:center
            <v Bob>Hi <c.loud>there</c> <00:01.500>you

            00:00:03.000 --> 00:00:04.000
            Bottom
            """.trimIndent()
        )
        assertEquals(SubtitleFormat.VTT, p.format)
        assertEquals(2, p.cues.size)
        assertEquals(Cue(1000, 2000, "<font color=\"#ff0000\">Hi there you</font>", top = true), p.cues[0].basic())
        assertFalse(p.cues[1].top)
    }

    @Test fun ass() {
        val p = parse(
            """
            [Script Info]
            ScriptType: v4.00+

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,2,2,10,10,10,1
            Style: Sign,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,-1,0,0,100,100,0,0,1,2,2,8,10,10,10,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,Hello, world\NNext {\i1}line{\i0}
            Dialogue: 1,0:00:01.50,0:00:03.00,Default,,0,0,0,,Hello, world\NNext {\i1}line{\i0}
            Dialogue: 0,0:00:04.00,0:00:05.00,Sign,,0,0,0,,A sign
            Comment: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,ignored
            Dialogue: 0,0:00:06.00,0:00:07.00,Default,,0,0,0,,{\p1}m 0 0 l 100 0 100 100{\p0}
            Dialogue: 0,0:00:08.00,0:00:09.00,Default,,0,0,0,,{\an8\fs20}Top
            """.trimIndent()
        )
        assertEquals(SubtitleFormat.ASS, p.format)
        // The duplicate layer-1 line is dropped; the drawing is kept (drawn as a shape).
        assertEquals(4, p.cues.size)
        assertEquals(Cue(1500, 3000, "Hello, world<br>Next <i>line</i>"), p.cues[0].basic())
        assertEquals(Cue(4000, 5000, "<i>A sign</i>", top = true), p.cues[1].basic())
        assertEquals(1, p.cues[2].rich!!.drawings.size)
        assertTrue(p.cues[3].top)
    }

    @Test fun microDvdWithDeclaredFps() {
        val p = parse("{1}{1}25.000\n{25}{50}Hello|{y:i}World\n{75}{}/Last\n")
        assertEquals(SubtitleFormat.MICRODVD, p.format)
        assertEquals(Cue(1000, 2000, "Hello<br><i>World</i>"), p.cues[0].basic())
        assertEquals(3000, p.cues[1].startMs)
        assertEquals("<i>Last</i>", p.cues[1].html)
    }

    @Test fun mpl2() {
        val p = parse("[10][25]Hi|/there\n[30][40]Bye\n")
        assertEquals(SubtitleFormat.MPL2, p.format)
        assertEquals(Cue(1000, 2500, "Hi<br><i>there</i>"), p.cues[0].basic())
    }

    @Test fun sbv() {
        val p = parse("0:00:01.000,0:00:02.000\nHello\n\n0:00:03.500,0:00:04.000\nWorld\n")
        assertEquals(SubtitleFormat.SUBVIEWER, p.format)
        assertEquals(Cue(3500, 4000, "World"), p.cues[1].basic())
    }

    @Test fun subViewer2() {
        val p = parse("[INFORMATION]\n[TITLE]x\n[END INFORMATION]\n00:00:01.50,00:00:03.00\nOne[br]Two\n")
        assertEquals(Cue(1500, 3000, "One<br>Two"), p.cues[0].basic())
    }

    @Test fun sami() {
        val p = parse(
            """
            <SAMI><HEAD><STYLE>.ENCC {Name: English;}</STYLE></HEAD><BODY>
            <SYNC Start=1000><P Class=ENCC>Hello<br>there
            <SYNC Start=2500><P Class=ENCC>&nbsp;
            <SYNC Start=3000><P Class=ENCC><i>Bye</i>
            <P Class=FRCC>Au revoir
            </BODY></SAMI>
            """.trimIndent()
        )
        assertEquals(SubtitleFormat.SAMI, p.format)
        assertEquals(2, p.cues.size)
        assertEquals(Cue(1000, 2500, "Hello<br>there"), p.cues[0].basic())
        assertEquals("<i>Bye</i>", p.cues[1].html)
    }

    @Test fun ttmlTicksAndClock() {
        val p = parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:tts="http://www.w3.org/ns/ttml#styling"
                xmlns:ttp="http://www.w3.org/ns/ttml#parameter" ttp:tickRate="10000000">
              <head>
                <styling><style xml:id="it" tts:fontStyle="italic"/></styling>
                <layout><region xml:id="top" tts:displayAlign="before"/></layout>
              </head>
              <body><div>
                <p begin="10000000t" end="25000000t">Hello<br/>world</p>
                <p begin="00:00:03.000" end="00:00:04.000" region="top"><span style="it">Up</span> here</p>
                <p begin="5s" dur="1.5s">Dur</p>
              </div></body>
            </tt>
            """.trimIndent()
        )
        assertEquals(SubtitleFormat.TTML, p.format)
        assertEquals(Cue(1000, 2500, "Hello<br>world"), p.cues[0].basic())
        assertEquals(Cue(3000, 4000, "<i>Up</i> here", top = true), p.cues[1].basic())
        assertEquals(Cue(5000, 6500, "Dur"), p.cues[2].basic())
    }

    @Test fun trackLookupWithOverlap() {
        val track = CueTrack(
            listOf(
                Cue(0, 10_000, "long"),
                Cue(1000, 2000, "a"),
                Cue(3000, 4000, "b"),
            )
        )
        assertEquals(listOf("long", "a"), track.activeAt(1500).map { it.html })
        assertEquals(listOf("long"), track.activeAt(2500).map { it.html })
        assertEquals(listOf<String>(), track.activeAt(10_000).map { it.html })
        assertEquals(listOf<String>(), track.activeAt(-1).map { it.html })
    }

    @Test fun hearingImpairedFilter() {
        assertEquals("Hello", CueText.removeHearingImpaired("[door slams]<br>- JOHN: Hello"))
        assertEquals("", CueText.removeHearingImpaired("(laughs)"))
        assertEquals("- Hi<br>- Bye", CueText.removeHearingImpaired("- Hi<br>- Bye ♪ la la ♪"))
        assertEquals("<i>Hey</i>", CueText.removeHearingImpaired("<i>[sighs] Hey</i>"))
    }

    @Test fun encodingDetection() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\nCafé déjà vu\n"
        assertEquals("UTF-8", TextDecoding.decode(text.toByteArray(Charsets.UTF_8)).charset)
        val latin = TextDecoding.decode(text.toByteArray(charset("windows-1252")))
        assertEquals("windows-1252", latin.charset)
        assertTrue(latin.text.contains("Café déjà vu"))
        val bomUtf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, TextDecoding.decode(bomUtf16).text)
        assertEquals(text, TextDecoding.decode(text.toByteArray(Charsets.UTF_16LE)).text)
        val ru = "Привет".toByteArray(charset("windows-1251"))
        assertEquals("Привет", TextDecoding.decode(ru, languageHint = "ru").text)
    }

    @Test fun zipAndGzipExtraction() {
        val zipBytes = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { z ->
                for ((n, c) in listOf("Show.S01E01.srt" to "a", "Show.S01E02.srt" to "b", "readme.nfo" to "x")) {
                    z.putNextEntry(ZipEntry("folder/$n")); z.write(c.toByteArray()); z.closeEntry()
                }
            }
        }.toByteArray()
        val entries = TextDecoding.extract("pack.zip", zipBytes)
        assertEquals(listOf("Show.S01E01.srt", "Show.S01E02.srt"), entries.map { it.name })
        assertEquals("Show.S01E02.srt", TextDecoding.pickBest(entries, 1, 2)?.name)

        val gz = ByteArrayOutputStream().also { bos -> GZIPOutputStream(bos).use { it.write("hi".toByteArray()) } }.toByteArray()
        val g = TextDecoding.extract("x.srt.gz", gz)
        assertEquals("x.srt", g.single().name)
        assertEquals("hi", String(g.single().bytes))
    }

    @Test fun archiveLimitsStopZipBombs() {
        fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
            return bos.toByteArray()
        }
        // Many files whose total unpacked size is over the budget.
        val big = ByteArray(400_000) { 'a'.code.toByte() }
        val bomb = zip((1..5).map { "e$it.srt" to big })
        val tooBig = runCatching { TextDecoding.extract("bomb.zip", bomb, maxBytes = 1_000_000) }
        assertTrue(tooBig.isFailure)
        // Too many entries.
        val many = zip((1..TextDecoding.MAX_ARCHIVE_ENTRIES + 1).map { "e$it.srt" to "x".toByteArray() })
        assertTrue(runCatching { TextDecoding.extract("many.zip", many) }.isFailure)
        // Within limits still works, nested one level.
        val nested = zip(listOf("inner.zip" to zip(listOf("a.srt" to "hi".toByteArray()))))
        assertEquals("a.srt", TextDecoding.extract("n.zip", nested).single().name)
    }
}
