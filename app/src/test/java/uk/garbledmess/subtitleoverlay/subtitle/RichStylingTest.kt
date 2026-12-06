package uk.garbledmess.subtitleoverlay.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichStylingTest {

    private fun parse(s: String) = SubtitleParser.parse(s).cues
    private fun Cue.r() = rich!!
    private fun near(expected: Float, actual: Float?, tol: Float = 0.01f) {
        assertNotNull(actual)
        assertTrue("expected $expected but was $actual", kotlin.math.abs(expected - actual!!) <= tol)
    }

    private val assHeader = """
        [Script Info]
        ScriptType: v4.00+
        PlayResX: 1920
        PlayResY: 1080

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
        Style: Default,Arial,60,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,3,2,2,40,40,50,1
        Style: Alice,Georgia,60,&H0000FFFF,&H000000FF,&H00402000,&H80000000,-1,0,0,0,100,100,0,0,1,3,2,2,40,40,50,1
        Style: Box,Arial,60,&H00FFFFFF,&H000000FF,&H00336699,&H80000000,0,0,0,0,100,100,0,0,3,3,0,8,40,40,50,1

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    """.trimIndent()

    @Test fun assStyleColoursFontsAndBoxes() {
        val c = parse(assHeader + "\nDialogue: 0,0:00:01.00,0:00:03.00,Alice,Alice,0,0,0,,Hello\nDialogue: 0,0:00:01.00,0:00:03.00,Box,,0,0,0,,Sign\n")
        val alice = c[0].r()
        val st = alice.runs[0].style
        assertEquals(0xFFFFFF00.toInt(), st.color) // &H0000FFFF is BGR: yellow
        assertEquals(0xFF002040.toInt(), st.outlineColor)
        assertEquals("Georgia", st.fontFamily)
        assertTrue(st.bold)
        assertEquals("alice", st.voice?.lowercase())
        near(60f / 1080f, alice.placement.absoluteSize)
        near(50f / 1080f, alice.placement.marginV)
        val box = c[1].r().placement
        assertTrue(box.box)
        assertEquals(0xFF996633.toInt(), box.boxColor)
        assertEquals(8, box.align)
    }

    @Test fun assOverrideTags() {
        val c = parse(assHeader + """

            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\pos(960,540)\an5\c&H0000FF&\1a&H80&\fs30\frz45\fad(200,300)\bord0}Red {\r\i1}reset
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\move(100,100,500,500,0,1000)\org(10,20)\clip(0,0,960,540)}Move
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\k50}Ka{\kf100}ra{\ko50}oke
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\t(0,1000,\c&HFF0000&\fscx150)}Anim
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\iclip(m 0 0 l 100 0 100 100)\fade(255,0,255,0,500,1000,1500)\fnCourier New\fsp5}Clip
        """.trimIndent())
        val a = c[0].r()
        near(0.5f, a.placement.posX); near(0.5f, a.placement.posY)
        assertEquals(5, a.placement.align)
        val red = a.runs[0].style
        assertEquals(0xFF, (red.color!! shr 16) and 0xFF)
        assertEquals(0, red.color!! and 0xFF)
        near(0.5f, ((red.color!! ushr 24) / 255f), 0.02f)
        near(0.5f, red.sizeScale) // 30 vs style 60
        assertEquals(0f, red.outlineScale)
        near(45f, a.placement.rotZ)
        assertEquals(200L, a.placement.fadeInMs); assertEquals(300L, a.placement.fadeOutMs)
        val reset = a.runs[1].style
        assertTrue(reset.italic)
        assertEquals(0xFFFFFFFF.toInt(), reset.color)

        val m = c[1].r().placement
        near(100f / 1920f, m.posX); near(500f / 1080f, m.moveY)
        assertEquals(1000L, m.moveT2)
        near(10f / 1920f, m.originX)
        near(0.5f, m.clip!!.right); assertFalse(m.clip!!.inverse)

        val k = c[2].r().runs
        assertEquals(listOf("Ka", "ra", "oke"), k.map { it.text })
        assertEquals(0L, k[0].style.karaokeStartMs); assertEquals(500L, k[0].style.karaokeEndMs)
        assertEquals('f', k[1].style.karaokeMode); assertEquals(500L, k[1].style.karaokeStartMs); assertEquals(1500L, k[1].style.karaokeEndMs)
        assertEquals('o', k[2].style.karaokeMode)

        val anim = c[3].r().runs[0].style.anims.single()
        assertEquals(0L, anim.t1); assertEquals(1000L, anim.t2)
        assertEquals(0xFF0000FF.toInt(), anim.color)
        near(1.5f, anim.scaleX)

        val cl = c[4].r()
        assertTrue(cl.placement.clip!!.inverse)
        assertNotNull(cl.placement.clip!!.path)
        assertEquals(4, cl.placement.complexFadeTimes!!.size)
        assertEquals("Courier New", cl.runs[0].style.fontFamily)
        assertTrue(cl.runs[0].style.spacing > 0f)
    }

    @Test fun assSimultaneousSpeakersStayApart() {
        val c = parse(assHeader + "\nDialogue: 0,0:00:01.00,0:00:03.00,Default,Bob,0,0,0,,Hi Alice\nDialogue: 0,0:00:01.00,0:00:03.00,Alice,Alice,0,0,0,,Hi Bob\n")
        assertEquals(2, c.size)
        assertEquals(listOf("bob", "alice"), c.map { it.r().runs[0].style.voice?.lowercase() })
    }

    @Test fun assLegacySsaAlignmentAndColours() {
        val c = parse("""
            [Script Info]
            ScriptType: v4.00

            [V4 Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, TertiaryColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, AlphaLevel, Encoding
            Style: Default,Arial,20,65535,255,0,0,0,0,1,2,2,6,10,10,10,0,0

            [Events]
            Format: Marked, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: Marked=0,0:00:01.00,0:00:02.00,Default,,0000,0000,0000,,Top
        """.trimIndent())
        assertEquals(0xFFFFFF00.toInt(), c[0].r().runs[0].style.color) // 65535 = BGR 00FFFF = yellow
        assertEquals(8, c[0].r().placement.align) // SSA 6 = top centre
        assertTrue(c[0].top)
    }

    @Test fun vttStylesRegionsAndPositions() {
        val c = parse("""
            WEBVTT

            STYLE
            ::cue(.yellow) { color: yellow; }
            ::cue(v[voice="Bob"]) { color: #00ff00; font-style: italic; }
            ::cue(#loud) { font-weight: bold; background-color: rgba(0,0,0,0.5) }

            REGION
            id:left
            width:40%
            regionanchor:0%,100%
            viewportanchor:10%,90%

            loud
            00:00:01.000 --> 00:00:03.000 position:20% align:start size:30% line:10%
            <c.yellow>Yellow</c> <v Bob>Green</v> <c.red.bg_blue>red</c> <b>b</b> <u>u</u> <ruby>漢<rt>kan</rt></ruby>

            00:00:01.000 --> 00:00:03.000 region:left
            In region

            00:00:01.000 --> 00:00:03.000 vertical:rl line:-2
            Down
        """.trimIndent())
        val a = c[0].r()
        val byText = a.runs.associateBy { it.text.trim() }
        assertEquals(0xFFFFFF00.toInt(), byText["Yellow"]!!.style.color)
        assertEquals(0xFF00FF00.toInt(), byText["Green"]!!.style.color)
        assertTrue(byText["Green"]!!.style.italic)
        assertEquals("Bob", byText["Green"]!!.style.voice)
        assertEquals(0xFFFF0000.toInt(), byText["red"]!!.style.color)
        assertEquals(0xFF0000FF.toInt(), byText["red"]!!.style.backColor)
        assertTrue(a.runs.all { it.style.bold || it.text.isBlank() })
        assertTrue(byText["u"]!!.style.underline)
        assertEquals("kan", byText["漢"]!!.style.ruby)
        near(0.2f, a.placement.posX); near(0.3f, a.placement.width); near(0.1f, a.placement.linePercent)
        assertEquals(0, a.placement.textAlign ?: (a.placement.align - 1) % 3) // align:start = left

        val reg = c[1].r().placement
        near(0.4f, reg.width)
        assertEquals("region:left", reg.stackKey)
        near(0.3f, reg.posX) // region spans 10%..50%, text centred in it

        val v = c[2].r().placement
        assertTrue(v.vertical)
        assertEquals(-2, v.lineNumber)
    }

    @Test fun vttKaraokeTimestamps() {
        val c = parse("WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nOne <00:00:02.000>two <00:00:03.000>three\n")
        val runs = c[0].r().runs
        assertEquals(listOf(null, 1000L, 2000L), runs.map { it.style.karaokeStartMs })
        assertTrue(runs.drop(1).all { it.style.karaokeMode == 'v' })
    }

    @Test fun ttmlStylingRegionsAndInheritance() {
        val c = parse("""
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:tts="http://www.w3.org/ns/ttml#styling" xmlns:ttp="http://www.w3.org/ns/ttml#parameter" ttp:cellResolution="32 15" xml:lang="en">
              <head>
                <styling>
                  <style xml:id="base" tts:color="white" tts:fontFamily="proportionalSansSerif" tts:fontSize="100%"/>
                  <style xml:id="cyan" style="base" tts:color="#00FFFF" tts:textOutline="black 2px"/>
                </styling>
                <layout>
                  <region xml:id="r1" tts:origin="10% 80%" tts:extent="80% 10%" tts:displayAlign="after" tts:textAlign="left" tts:backgroundColor="#00000080"/>
                </layout>
              </head>
              <body style="base"><div>
                <p begin="1s" end="3s" region="r1" style="cyan">Cyan <span tts:fontStyle="italic" tts:color="yellow" tts:backgroundColor="black">yellow</span> <span tts:fontWeight="bold" tts:textDecoration="underline">bold</span></p>
                <p begin="4s" end="6s"><span begin="0s">Paint </span><span begin="1s">on</span></p>
              </div></body>
            </tt>
        """.trimIndent())
        val first = c.first { it.startMs == 1000L }.r()
        val byText = first.runs.associateBy { it.text.trim() }
        assertEquals(0xFF00FFFF.toInt(), byText["Cyan"]!!.style.color)
        assertEquals(0xFFFFFF00.toInt(), byText["yellow"]!!.style.color)
        assertTrue(byText["yellow"]!!.style.italic)
        assertEquals(0xFF000000.toInt(), byText["yellow"]!!.style.backColor)
        assertTrue(byText["bold"]!!.style.bold && byText["bold"]!!.style.underline)
        assertEquals(0xFF000000.toInt(), byText["Cyan"]!!.style.outlineColor)
        val p = first.placement
        near(0.1f, p.posX); near(0.9f, p.posY); near(0.8f, p.width)
        assertEquals(0, p.textAlign)
        assertTrue(p.blockBox)
        // Paint-on: "on" appears a second later.
        val paint = c.filter { it.startMs >= 4000L }
        assertTrue(paint.size >= 2)
        assertEquals("Paint", paint.first().plainText.trim())
        assertEquals("Paint on", paint.last().plainText.trim())
    }

    @Test fun samiClassesAndColours() {
        val c = parse("""
            <SAMI><HEAD><STYLE><!--
            P { color: white; font-family: Arial }
            .ENCC { Name: English; lang: en-US; }
            #Speaker { color: #ff8000; }
            --></STYLE></HEAD><BODY>
            <SYNC Start=1000><P Class=ENCC ID=Speaker>Orange <font color="#00ff00">green</font>
            <SYNC Start=2000><P Class=ENCC>&nbsp;
            </BODY></SAMI>
        """.trimIndent())
        val runs = c[0].r().runs.associateBy { it.text.trim() }
        assertEquals(0xFFFF8000.toInt(), runs["Orange"]!!.style.color)
        assertEquals(0xFF00FF00.toInt(), runs["green"]!!.style.color)
    }

    @Test fun microDvdColoursAndPosition() {
        val c = parse("{10}{50}{c:\$0000FF}Red|{y:b}Bold\n{60}{90}{P:1}Top\n")
        val runs = c[0].r().runs
        assertEquals(0xFFFF0000.toInt(), runs[0].style.color)
        assertTrue(c[1].top)
    }

    @Test fun srtFontAndPosition() {
        val c = parse("1\n00:00:01,000 --> 00:00:02,000 X1:100 X2:300 Y1:50 Y2:80\n<font color=\"#00ffff\" face=\"Courier\">Cy</font> <s>gone</s>\n")
        val r = c[0].r()
        assertEquals(0xFF00FFFF.toInt(), r.runs[0].style.color)
        assertEquals("Courier", r.runs[0].style.fontFamily)
        assertTrue(r.runs.first { it.text.contains("gone") }.style.strike)
        assertNotNull(r.placement.posX)
    }

    @Test fun cssParsing() {
        val sheet = CssSheet.parse("::cue(.a) { color: rgba(255, 0, 0, 0.5); font-size: 150%; text-shadow: 2px 2px 4px #000 } ::cue(:past) { color: grey }")
        assertEquals(2, sheet.rules.size)
        val st = CssSheet.applyDecls(RunStyle(), sheet.rules[0].decls)
        assertEquals(0x80, (st.color!! ushr 24) and 0xFF)
        near(1.5f, st.sizeScale)
        assertNotNull(st.shadowX)
        assertEquals(0xFF112233.toInt(), CssSheet.color("#123"))
        assertEquals(0, CssSheet.color("transparent"))
    }

    @Test fun hearingImpairedFilterKeepsStyles() {
        val c = parse(assHeader + "\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\\c&H00FFFF&}[door slams]\\N- JOHN: {\\c&HFF00FF&}Hello (laughs) there\\N- ♪ la la ♪\n")
        val filtered = RichFilter.removeHearingImpaired(c[0].r())!!
        assertEquals("Hello there", filtered.plainText)
        assertEquals(0xFFFF00FF.toInt(), filtered.runs.first { it.text.contains("Hello") }.style.color)
        val onlyHi = parse(assHeader + "\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,[music]\n")
        assertNull(RichFilter.removeHearingImpaired(onlyHi[0].r()))
    }

    @Test fun richnessPrefersFilesThatUseStyling() {
        val plain = parse((1..20).joinToString("\n\n") { "$it\n00:00:${"%02d".format(it)},000 --> 00:00:${"%02d".format(it)},900\nLine $it" })
        val coloured = parse(assHeader + "\n" + (1..20).joinToString("\n") {
            val st = if (it % 2 == 0) "Alice" else "Default"
            "Dialogue: 0,0:00:${"%02d".format(it)}.00,0:00:${"%02d".format(it)}.90,$st,${if (it % 2 == 0) "Alice" else "Bob"},0,0,0,,Line $it"
        })
        val a = Richness.score(plain); val b = Richness.score(coloured)
        assertTrue("plain ${a.points} vs coloured ${b.points}", b.points > a.points)
        assertTrue(b.features.any { it.contains("speakers") })
        // An incomplete file can't win on styling alone.
        val partial = Richness.score(coloured.take(5))
        assertEquals(0, Richness.pickBest(listOf(a, partial)))
        assertEquals(1, Richness.pickBest(listOf(a, b)))
    }

    @Test fun sourceTagsAndMachineDetection() {
        assertTrue(SourceTags.matches("Show.S01E01.1080p.AMZN.WEB-DL.DDP5.1", SourceTags.forPackage("com.amazon.firebat")))
        assertFalse(SourceTags.matches("Show.S01E01.1080p.NF.WEB-DL", SourceTags.forPackage("com.amazon.firebat")))
        assertFalse(SourceTags.matches("Camzna", listOf("AMZN")))
        val prime = SourceTags.forPackage("com.amazon.firebat")
        assertEquals(0, SourceTags.releaseKind("Wellington.Paranormal.S01E03.1080p.AMZN.WEB-DL", prime))
        assertEquals(1, SourceTags.releaseKind("Wellington.Paranormal.S01E03.720p.WEBRip.x264", prime))
        assertEquals(1, SourceTags.releaseKind("Wellington.Paranormal.S01E03.1080p.NF.WEB-DL", prime))
        assertEquals(2, SourceTags.releaseKind("Wellington.Paranormal.S01E03.720p.HDTV.DD5.1.x264-TOPKEK", prime))
        assertEquals(2, SourceTags.releaseKind("Webster.S01E01.DVDRip", prime))
        assertTrue(SourceTags.looksMachine("Machine translated from English"))
        assertFalse(SourceTags.looksMachine("Show.S01E01.WEB"))
    }
}
