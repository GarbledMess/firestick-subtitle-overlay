package uk.garbledmess.subtitleoverlay.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreFormatsTest {

    private fun parse(s: String) = SubtitleParser.parse(s)

    @Test fun sccPopOnWithColour() {
        val p = parse("""
            Scenarist_SCC V1.0

            00:00:01:00	9420 9420 94d0 94d0 c8e5 ecec ef80 942f 942f

            00:00:03:00	942c 942c

            00:00:04:00	9420 9420 9152 9152 91a8 91a8 d2e5 6480 942f 942f

            00:00:06:00	942c 942c
        """.trimIndent())
        assertEquals(SubtitleFormat.SCC, p.format)
        val hello = p.cues[0]
        assertEquals("Hello", hello.plainText.trim())
        assertTrue(hello.startMs in 1000..1400)
        assertTrue(hello.endMs in 3000..3100)
        val r = hello.rich!!
        assertEquals("monospace", r.runs[0].style.fontFamily)
        assertEquals(0xFF000000.toInt(), r.runs[0].style.backColor)
        assertTrue(r.placement.posY!! > 0.75f) // row 15
        // Row 1 (top), red mid-row code before "Red".
        val red = p.cues[1].rich!!
        assertTrue(red.placement.posY!! < 0.2f)
        assertEquals(0xFFFF0000.toInt(), red.runs.last().style.color)
        assertEquals("Red", red.plainText.trim())
    }

    @Test fun sccRollUp() {
        val p = parse("""
            Scenarist_SCC V1.0

            00:00:01:00	9425 9425 94ad 94ad 9470 9470 4f6e e580

            00:00:02:00	9425 9425 94ad 94ad 9470 9470 54f7 ef80
        """.trimIndent())
        val last = p.cues.filter { it.startMs >= 2000 }
        // After the second CR, "One" has rolled up a row and "Two" is on the base row.
        assertTrue(last.any { it.plainText.trim() == "One" })
        assertTrue(last.any { it.plainText.trim() == "Two" })
    }

    private fun stl(): ByteArray {
        val gsi = ByteArray(1024) { ' '.code.toByte() }
        fun put(o: Int, s: String) = s.toByteArray(Charsets.ISO_8859_1).copyInto(gsi, o)
        put(0, "850"); put(3, "STL25.01"); put(11, "1"); put(12, "00"); put(251, "23"); put(256, "10000000")
        val tti = ByteArray(128) { 0x8F.toByte() }
        tti[0] = 0; tti[1] = 1; tti[2] = 0; tti[3] = 0xFF.toByte(); tti[4] = 0
        byteArrayOf(10, 0, 1, 0).copyInto(tti, 5)   // 10:00:01:00
        byteArrayOf(10, 0, 3, 12).copyInto(tti, 9)  // 10:00:03:12
        tti[13] = 20; tti[14] = 2; tti[15] = 0
        val text = byteArrayOf(0x0D, 0x0B, 0x0B, 0x03, 'H'.code.toByte(), 'i'.code.toByte(), 0x0A, 0x0A, 0x8A.toByte(), 0x8A.toByte(),
            0x0D, 0x0B, 0x0B, 0x80.toByte(), 'T'.code.toByte(), 'h'.code.toByte(), 0xC2.toByte(), 'e'.code.toByte(), 0x81.toByte())
        text.copyInto(tti, 16)
        return gsi + tti
    }

    @Test fun ebuStlBinary() {
        val f = SubtitleParser.parseBytes(stl())
        assertEquals(SubtitleFormat.EBU_STL, f.parsed.format)
        val c = f.parsed.cues.single()
        assertEquals(1000L, c.startMs) // programme start 10:00:00:00 removed
        assertEquals(3480L, c.endMs)
        assertEquals("Hi\nThé", c.plainText)
        val runs = c.rich!!.runs
        assertEquals(0xFFFFFF00.toInt(), runs.first { it.text.contains("Hi") }.style.color)
        assertTrue(runs.first { it.text.contains("Th") }.style.italic)
        assertTrue(c.rich!!.placement.box)
    }

    @Test fun youtubeSrv3() {
        val p = parse("""
            <?xml version="1.0" encoding="utf-8" ?><timedtext format="3">
            <head>
              <pen id="1" fc="#FFFF00" fo="255" b="1"/>
              <pen id="2" fc="#00FFFF" i="1" et="3" ec="#000000"/>
              <ws id="1" ju="0"/>
              <wp id="1" ap="0" ah="10" av="10"/>
            </head>
            <body>
              <p t="1000" d="2000" wp="1" ws="1"><s p="1">Yellow </s><s p="2" t="500">cyan</s></p>
              <p t="4000" d="1000">Plain &amp; simple</p>
            </body></timedtext>
        """.trimIndent())
        assertEquals(SubtitleFormat.YOUTUBE, p.format)
        val r = p.cues[0].rich!!
        assertEquals(0xFFFFFF00.toInt(), r.runs[0].style.color)
        assertTrue(r.runs[0].style.bold)
        assertTrue(r.runs[1].style.italic)
        assertEquals(500L, r.runs[1].style.showFromMs)
        assertEquals(7, r.placement.align)
        assertEquals(0, r.placement.textAlign)
        assertTrue(r.placement.posX!! < 0.15f)
        assertEquals("Plain & simple", p.cues[1].plainText)
    }

    @Test fun youtubeSrv1() {
        val p = parse("<?xml version=\"1.0\"?><transcript><text start=\"1.5\" dur=\"2\">Hello &amp;#39;there&amp;#39;</text></transcript>")
        assertEquals(1500L, p.cues[0].startMs); assertEquals(3500L, p.cues[0].endMs)
    }

    @Test fun youtubeJson3() {
        val p = parse("""{"wireMagic":"pb3","pens":[{},{"fcForeColor":16711680,"bAttr":1}],"wsWinStyles":[{},{"juJustifCode":2}],
            "wpWinPositions":[{},{"apPoint":1,"ahHorPos":50,"avVerPos":5}],
            "events":[{"tStartMs":1000,"dDurationMs":2000,"wpWinPosId":1,"wsWinStyleId":1,"segs":[{"utf8":"Red","pPenId":1},{"utf8":" text","tOffsetMs":400}]},
            {"tStartMs":1000,"dDurationMs":2000,"aAppend":1,"segs":[{"utf8":"\n"}]}]}""")
        assertEquals(SubtitleFormat.YOUTUBE_JSON, p.format)
        val c = p.cues.single()
        assertEquals("Red text", c.plainText)
        assertEquals(0xFFFF0000.toInt(), c.rich!!.runs[0].style.color)
        assertEquals(8, c.rich!!.placement.align)
        assertEquals(400L, c.rich!!.runs[1].style.showFromMs)
    }

    @Test fun lrcWithWordTiming() {
        val p = parse("[ar:Someone]\n[ti:Song]\n[00:01.00]Hello\n[00:03.50]<00:03.50>Word <00:04.00>two\n[00:06.00][00:08.00]Repeat\n")
        assertEquals(SubtitleFormat.LRC, p.format)
        assertEquals(listOf(1000L, 3500L, 6000L, 8000L), p.cues.map { it.startMs })
        assertEquals(3500L, p.cues[0].endMs)
        val runs = p.cues[1].rich!!.runs
        assertEquals(listOf(0L, 500L), runs.map { it.style.karaokeStartMs })
    }

    @Test fun realText() {
        val p = parse("""<window type="generic" duration="00:00:10" bgcolor="black" color="yellow">
            <time begin="1"/><clear/>First <b>line</b>
            <time begin="3"/><br/>added
            <time begin="5"/><clear/>Second
            </window>""")
        assertEquals(SubtitleFormat.REALTEXT, p.format)
        assertEquals(3, p.cues.size)
        assertEquals("First line\nadded", p.cues[1].plainText.trim())
        assertEquals("Second", p.cues[2].plainText.trim())
        assertEquals(10_000L, p.cues[2].endMs)
        assertEquals(0xFFFFFF00.toInt(), p.cues[0].rich!!.runs[0].style.color)
    }

    @Test fun quickTimeText() {
        val p = parse("{QTtext}{font:Geneva}{plain}{size:12}{textColor: 65535, 0, 0}{justify:left}{timeScale:1000}\n[00:00:01.500]\nHello {bold}world\n[00:00:03.000]\n\n[00:00:04.000]\n")
        assertEquals(SubtitleFormat.QTTEXT, p.format)
        val c = p.cues[0]
        assertEquals(1500L, c.startMs); assertEquals(3000L, c.endMs)
        assertEquals(0xFFFF0000.toInt(), c.rich!!.runs[0].style.color)
        assertTrue(c.rich!!.runs.last().style.bold)
        assertEquals(1, c.rich!!.placement.align)
    }

    @Test fun spruceStl() {
        val p = parse("\$FontName = Arial\n\$VertAlign = Top\n00:00:01:00 , 00:00:02:12 , Hello ^Iworld^I|Next\n")
        assertEquals(SubtitleFormat.SPRUCE, p.format)
        val c = p.cues.single()
        assertEquals(1000L, c.startMs); assertEquals(2480L, c.endMs)
        assertEquals("Hello world\nNext", c.plainText)
        assertTrue(c.rich!!.runs.first { it.text.contains("world") }.style.italic)
        assertTrue(c.top)
    }

    @Test fun tmPlayerAndMpSub() {
        val tm = parse("00:00:01:Hello|/there\n00:00:04:Next line\n")
        assertEquals(SubtitleFormat.TMPLAYER, tm.format)
        assertEquals("Hello\nthere", tm.cues[0].plainText)
        assertEquals(1000L, tm.cues[0].startMs)
        val mp = parse("TITLE=x\nFORMAT=TIME\n\n1 2.5\nFirst\n\n0.5 1\nSecond\n")
        assertEquals(SubtitleFormat.MPSUB, mp.format)
        assertEquals(listOf(1000L, 4000L), mp.cues.map { it.startMs })
        assertEquals(5000L, mp.cues[1].endMs)
    }

    @Test fun miniJson() {
        @Suppress("UNCHECKED_CAST")
        val m = MiniJson.parse("""{"a":[1,2.5,-3e2],"b":{"c":"x\"yé"},"d":true,"e":null}""") as Map<String, Any?>
        assertEquals(listOf(1.0, 2.5, -300.0), m["a"])
        assertEquals("x\"yé", (m["b"] as Map<*, *>)["c"])
        assertEquals(true, m["d"]); assertNotNull(m.containsKey("e"))
    }
}
