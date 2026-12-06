package uk.garbledmess.subtitleoverlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uk.garbledmess.subtitleoverlay.subtitle.SubtitleParser
import java.io.File

/**
 * Draws sample cues (at the Fire TV's 1080p xhdpi density) with the real TV renderer into 1920x1080 images (app/build/render-previews),
 * so styling changes can be looked at without a Fire TV. CI uploads them as an artifact.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-xhdpi")
class RenderPreviewTest {

    private val out = File("build/render-previews").apply { mkdirs() }

    private fun render(name: String, text: String, atMs: Long, s: Settings = Settings()): Bitmap {
        val cues = SubtitleParser.parse(text).cues.filter { atMs >= it.startMs && atMs < it.endMs }
        val view = SubtitleCanvasView(RuntimeEnvironment.getApplication())
        view.show(cues, atMs, s)
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // A stand-in video frame so outlines, shadows and boxes are visible.
        c.drawRect(0f, 0f, 1920f, 1080f, Paint().apply {
            shader = LinearGradient(0f, 0f, 1920f, 1080f, Color.rgb(40, 70, 110), Color.rgb(150, 120, 80), Shader.TileMode.CLAMP)
        })
        view.draw(c)
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    private val assHead = """
        [Script Info]
        ScriptType: v4.00+
        PlayResX: 1920
        PlayResY: 1080

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
        Style: Default,Arial,64,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,-1,0,0,0,100,100,0,0,1,3,2,2,60,60,60,1
        Style: Alice,Arial,64,&H0066FFFF,&H000000FF,&H00000000,&H80000000,-1,0,0,0,100,100,0,0,1,3,2,1,80,60,60,1
        Style: Bob,Arial,64,&H00FFCC88,&H000000FF,&H00000000,&H80000000,-1,0,0,0,100,100,0,0,1,3,2,3,60,80,60,1
        Style: Sign,Georgia,52,&H00203040,&H000000FF,&H00E0F0FF,&H80000000,0,0,0,0,100,100,2,0,3,6,0,8,60,60,60,1

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    """.trimIndent()

    @Test fun twoSpeakersAndASign() {
        val bmp = render("ass-speakers-and-sign", assHead + """

            Dialogue: 0,0:00:01.00,0:00:05.00,Alice,Alice,0,0,0,,Did you hear that?
            Dialogue: 0,0:00:01.00,0:00:05.00,Bob,Bob,0,0,0,,{\i1}Hear what?{\i0}
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,- [door creaks]\N- Shh, listen.
            Dialogue: 1,0:00:01.00,0:00:05.00,Sign,,0,0,0,,{\pos(1400,260)\frz8}PARANORMAL\NUNIT
        """.trimIndent(), 2000)
        assertTrue(bmp.getPixel(0, 0) != 0)
    }

    @Test fun karaokeFadeClipAndDrawing() {
        render("ass-karaoke-effects", assHead + """

            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\an8\kf80}Sing {\kf80}along {\kf80}with {\kf80}me
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\pos(960,600)\fs90\c&H3399FF&\3c&H000033&\bord6\shad4\blur2\t(0,4000,\frz-20\c&HFF99CC&)}Animated
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\pos(300,400)\c&H00FF00&\p1}m 0 0 l 120 0 120 120 0 120{\p0}
            Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,{\clip(0,850,1100,1080)}Clipped on the right side of this long line
        """.trimIndent(), 2200)
    }

    @Test fun webVttColoursPositionsAndSpeakers() {
        render("vtt-styles", """
            WEBVTT

            STYLE
            ::cue(.narrator) { color: #ffd166; font-style: italic; }
            ::cue(v[voice="Jackie"]) { color: #7fdbff; }

            00:00:01.000 --> 00:00:05.000 line:5% position:5% align:start
            <c.narrator>Previously...</c>

            00:00:01.000 --> 00:00:05.000
            <v Jackie>Is that a ghost?</v>
            <v Sam>Only one way to find out.</v>

            00:00:01.000 --> 00:00:05.000 line:40% position:80% size:25%
            <c.bg_black.white>Boxed text in the middle right</c>
        """.trimIndent(), 2000, Settings(speakerColors = true))
    }

    @Test fun plainSrtWithViewerSettings() {
        render("srt-plain-defaults", "1\n00:00:01,000 --> 00:00:04,000\nThis is how a plain SRT looks,\nwith <i>italics</i> and the default outline.\n", 2000)
        render("srt-plain-box", "1\n00:00:01,000 --> 00:00:04,000\nSame line with the viewer's background box\nand yellow text.\n", 2000,
            Settings(backgroundOpacity = 60, textColor = "#ffff66", outline = false))
    }

    @Test fun ttmlRegions() {
        render("ttml-regions", """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:tts="http://www.w3.org/ns/ttml#styling">
              <head><layout>
                <region xml:id="top" tts:origin="10% 5%" tts:extent="80% 15%" tts:displayAlign="before" tts:textAlign="center"/>
                <region xml:id="bottom" tts:origin="10% 75%" tts:extent="80% 18%" tts:displayAlign="after" tts:textAlign="center" tts:backgroundColor="#00000099"/>
              </layout></head>
              <body><div>
                <p begin="1s" end="5s" region="top"><span tts:color="cyan" tts:fontStyle="italic">(on TV) Breaking news</span></p>
                <p begin="1s" end="5s" region="bottom"><span tts:color="yellow">Who's there?</span><br/><span tts:color="white" tts:backgroundColor="#80000080">It's only me.</span></p>
              </div></body>
            </tt>
        """.trimIndent(), 2000)
    }

    @Test fun closedCaptionsScc() {
        // Pop-on caption: row 14 white, row 15 with a yellow mid-row colour change.
        render("scc-608-captions", """
            Scenarist_SCC V1.0

            00:00:01:00	9420 9420 94d0 94d0 c8e5 ecec ef2c 2080 9470 9470 d4e8 e973 2080 912a 912a f3e9 e7ee 942f 942f

            00:00:05:00	942c 942c
        """.trimIndent(), 2500)
    }

    @Test fun youtubeSrv3() {
        render("youtube-srv3", """
            <?xml version="1.0" encoding="utf-8" ?><timedtext format="3">
            <head>
              <pen id="1" fc="#FFE066" fo="255" b="1" et="3" ec="#000000"/>
              <pen id="2" fc="#FFFFFF" bc="#000000" bo="160"/>
              <wp id="1" ap="0" ah="8" av="8"/>
              <wp id="2" ap="7" ah="50" av="92"/>
            </head>
            <body>
              <p t="1000" d="4000" wp="1" p="1">[TOP-LEFT NOTE]</p>
              <p t="1000" d="4000" wp="2" p="2">Live captions with a translucent box</p>
            </body></timedtext>
        """.trimIndent(), 2000)
    }
}
