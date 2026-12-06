package uk.garbledmess.subtitleoverlay.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImageFormatsTest {

    private fun ByteArrayOutputStream.u16(v: Int) { write(v shr 8); write(v and 0xFF) }
    private fun ByteArrayOutputStream.u32(v: Long) { u16((v shr 16).toInt() and 0xFFFF); u16((v and 0xFFFF).toInt()) }

    private fun pgsSegment(out: ByteArrayOutputStream, ptsMs: Long, type: Int, body: ByteArray) {
        out.write('P'.code); out.write('G'.code); out.u32(ptsMs * 90); out.u32(0); out.write(type); out.u16(body.size); out.write(body)
    }

    private fun pgs(): ByteArray {
        val o = ByteArrayOutputStream()
        // Display set 1 at 1.0 s: one 4x2 white object at (100, 900).
        pgsSegment(o, 1000, 0x16, ByteArrayOutputStream().apply {
            u16(1920); u16(1080); write(0x10); u16(0); write(0x80); write(0); write(0); write(1)
            u16(0); write(0); write(0); u16(100); u16(900)
        }.toByteArray())
        pgsSegment(o, 1000, 0x14, byteArrayOf(0, 0, 1, 235.toByte(), 128.toByte(), 128.toByte(), 255.toByte()))
        val rle = byteArrayOf(0, 0x84.toByte(), 1, 0, 0, 0, 0x84.toByte(), 1, 0, 0)
        pgsSegment(o, 1000, 0x15, ByteArrayOutputStream().apply {
            u16(0); write(0); write(0xC0); write(0); u16(rle.size + 4); u16(4); u16(2); write(rle)
        }.toByteArray())
        pgsSegment(o, 1000, 0x80, ByteArray(0))
        // Display set 2 at 3.0 s clears the screen.
        pgsSegment(o, 3000, 0x16, ByteArrayOutputStream().apply {
            u16(1920); u16(1080); write(0x10); u16(1); write(0); write(0); write(0); write(0)
        }.toByteArray())
        pgsSegment(o, 3000, 0x80, ByteArray(0))
        return o.toByteArray()
    }

    @Test fun pgsDecodes() {
        val f = SubtitleParser.parseBytes(pgs())
        assertEquals(SubtitleFormat.PGS, f.parsed.format)
        val c = f.parsed.cues.single()
        assertEquals(1000L, c.startMs); assertEquals(3000L, c.endMs)
        val img = c.rich!!.image!!
        assertEquals(4, img.pixelWidth); assertEquals(2, img.pixelHeight)
        assertEquals(100f / 1920f, img.x, 0.0001f)
        val px = img.decode!!.invoke()!!
        assertEquals(8, px.size)
        assertTrue(px.all { (it ushr 24) == 255 && ((it shr 16) and 0xFF) > 240 })
    }

    private fun spu(): ByteArray {
        val rle = byteArrayOf(0x11, 0x11) // one line each field: 4 pixels of colour 1
        val ctrl1 = 4 + rle.size
        val seq1 = ByteArrayOutputStream()
        val seq1Len = 4 + 7 + 5 + 3 + 3 + 1 + 1
        val ctrl2 = ctrl1 + seq1Len
        seq1.u16(0); seq1.u16(ctrl2)
        seq1.write(0x05); seq1.write(byteArrayOf(0x06, 0x40, 0x67, 0x19, 0x01, 0x91.toByte())) // x 100..103, y 400..401
        seq1.write(0x06); seq1.u16(4); seq1.u16(5)
        seq1.write(0x03); seq1.write(0x32); seq1.write(0x10)
        seq1.write(0x04); seq1.write(0xFF); seq1.write(0xF0)
        seq1.write(0x01); seq1.write(0xFF)
        val seq2 = ByteArrayOutputStream()
        seq2.u16(2000 * 90 / 1024); seq2.u16(ctrl2); seq2.write(0x02); seq2.write(0xFF)
        val total = ctrl2 + seq2.size()
        return ByteArrayOutputStream().apply { u16(total); u16(ctrl1); write(rle); write(seq1.toByteArray()); write(seq2.toByteArray()) }.toByteArray()
    }

    private fun vobSub(): Pair<ByteArray, ByteArray> {
        val s = spu()
        val pes = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 1, 0xBA.toByte(), 0x44, 0, 4, 0, 4, 1, 1, 0x89.toByte(), 0xC3.toByte(), 0xF8.toByte()))
            write(byteArrayOf(0, 0, 1, 0xBD.toByte())); u16(3 + 5 + 1 + s.size)
            write(0x81); write(0x80); write(5); write(byteArrayOf(0x21, 0, 1, 0, 1)); write(0x20); write(s)
        }.toByteArray()
        val idx = "# VobSub index file, v7 (do not modify this line!)\nsize: 720x480\npalette: 000000, ffffff, 808080, ff0000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0\n\nid: en, index: 0\ntimestamp: 00:00:05:000, filepos: 000000000\n"
        return idx.toByteArray() to pes
    }

    @Test fun vobSubFromZip() {
        val (idx, sub) = vobSub()
        val zip = ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z ->
                z.putNextEntry(ZipEntry("Movie.idx")); z.write(idx); z.closeEntry()
                z.putNextEntry(ZipEntry("Movie.sub")); z.write(sub); z.closeEntry()
            }
        }.toByteArray()
        val entries = TextDecoding.extract("movie.zip", zip)
        assertEquals(1, entries.size)
        val f = SubtitleParser.parseBytes(entries[0].bytes, language = "en")
        assertEquals(SubtitleFormat.VOBSUB, f.parsed.format)
        val c = f.parsed.cues.single()
        assertEquals(5000L, c.startMs)
        assertTrue(c.endMs in 6900..7100)
        val img = c.rich!!.image!!
        assertEquals(4, img.pixelWidth); assertEquals(2, img.pixelHeight)
        assertEquals(400f / 480f, img.y, 0.001f)
        val px = img.decode!!.invoke()!!
        // Colour 1 -> palette entry 1 (white), opaque.
        assertTrue(px.all { it == 0xFFFFFFFF.toInt() })
    }

    @Test fun loneVobSubPartsExplainThemselves() {
        val (idx, sub) = vobSub()
        val e1 = runCatching { SubtitleParser.parseBytes(sub) }.exceptionOrNull()
        assertNotNull(e1); assertTrue(e1!!.message!!.contains(".idx"))
        val e2 = runCatching { SubtitleParser.parseBytes(idx) }.exceptionOrNull()
        assertTrue(e2!!.message!!.contains(".sub"))
    }
}
