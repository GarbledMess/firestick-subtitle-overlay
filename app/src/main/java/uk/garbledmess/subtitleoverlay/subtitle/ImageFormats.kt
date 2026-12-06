package uk.garbledmess.subtitleoverlay.subtitle

import kotlin.math.roundToInt

/**
 * Bitmap subtitle formats: Blu-ray PGS (.sup) and DVD VobSub (.idx + .sub). Pictures are decoded
 * lazily (only when a cue is on screen) from the run-length data kept in memory.
 */
object ImageFormats {

    // ------------------------------------------------------------------ PGS

    fun isPgs(b: ByteArray) = b.size > 13 && b[0] == 'P'.code.toByte() && b[1] == 'G'.code.toByte()

    /** Largest picture side accepted from a PGS or VobSub file, in pixels. */
    const val MAX_PICTURE = 4096

    private class PgsObject(val id: Int, var width: Int = 0, var height: Int = 0, val data: java.io.ByteArrayOutputStream = java.io.ByteArrayOutputStream())
    private class Placed(val objectId: Int, val x: Int, val y: Int, val crop: IntArray?)

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u24(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 16) or u16(b, o + 1)
    private fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()

    /** YCbCr (+alpha) to ARGB. HD streams use BT.709, SD BT.601. */
    private fun ycbcr(y: Int, cr: Int, cb: Int, a: Int, hd: Boolean): Int {
        val yy = 1.164 * (y - 16); val crr = cr - 128.0; val cbb = cb - 128.0
        val (r, g, b) = if (hd) Triple(yy + 1.793 * crr, yy - 0.213 * cbb - 0.533 * crr, yy + 2.112 * cbb)
        else Triple(yy + 1.596 * crr, yy - 0.392 * cbb - 0.813 * crr, yy + 2.017 * cbb)
        fun c(v: Double) = v.roundToInt().coerceIn(0, 255)
        return (a shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    /** PGS run-length decoding to palette-mapped ARGB pixels. */
    private fun pgsRle(data: ByteArray, w: Int, h: Int, palette: IntArray): IntArray {
        val out = IntArray(w * h)
        var i = 0; var x = 0; var y = 0
        fun emit(n: Int, color: Int) {
            val c = palette[color and 0xFF]
            var k = n
            while (k-- > 0 && x < w && y < h) { out[y * w + x] = c; x++ }
        }
        while (i < data.size && y < h) {
            val b = data[i++].toInt() and 0xFF
            if (b != 0) { emit(1, b); continue }
            if (i >= data.size) break
            val f = data[i++].toInt() and 0xFF
            when {
                f == 0 -> { x = 0; y++ }
                (f and 0xC0) == 0x00 -> emit(f and 0x3F, 0)
                (f and 0xC0) == 0x40 -> { if (i >= data.size) break; emit(((f and 0x3F) shl 8) or (data[i++].toInt() and 0xFF), 0) }
                (f and 0xC0) == 0x80 -> { if (i >= data.size) break; emit(f and 0x3F, data[i++].toInt() and 0xFF) }
                else -> { if (i + 1 >= data.size) break; val n = ((f and 0x3F) shl 8) or (data[i++].toInt() and 0xFF); emit(n, data[i++].toInt() and 0xFF) }
            }
        }
        return out
    }

    fun parsePgs(b: ByteArray): List<Cue> {
        val palettes = HashMap<Int, IntArray>()
        val objects = HashMap<Int, PgsObject>()
        var videoW = 1920; var videoH = 1080
        var shownAt: Long? = null
        var shown: List<Placed> = emptyList()
        var shownPalette = 0
        val cues = ArrayList<Cue>()
        var o = 0

        fun closeAt(t: Long) {
            val start = shownAt ?: return
            if (t > start) for (pl in shown) {
                val obj = objects[pl.objectId] ?: continue
                // Real PGS pictures are at most 4K wide; anything bigger is a broken or hostile file.
                if (obj.width <= 0 || obj.height <= 0 || obj.width > MAX_PICTURE || obj.height > MAX_PICTURE) continue
                val data = obj.data.toByteArray()
                val pal = (palettes[shownPalette] ?: IntArray(256)).copyOf()
                val w = obj.width; val h = obj.height
                val img = ImageCue(pl.x.toFloat() / videoW, pl.y.toFloat() / videoH, w.toFloat() / videoW, h.toFloat() / videoH, w, h,
                    decode = { pgsRle(data, w, h, pal) })
                cues.add(Cue(start, t, "", pl.y < videoH / 3, RichCue(emptyList(), Placement(), image = img)))
            }
            shownAt = null; shown = emptyList()
        }

        while (o + 13 <= b.size) {
            if (b[o] != 'P'.code.toByte() || b[o + 1] != 'G'.code.toByte()) { o++; continue }
            val pts = u32(b, o + 2) / 90
            val type = b[o + 10].toInt() and 0xFF
            val size = u16(b, o + 11)
            val p = o + 13
            if (p + size > b.size) break
            when (type) {
                0x14 -> { // palette
                    val id = b[p].toInt() and 0xFF
                    val pal = palettes.getOrPut(id) { IntArray(256) }
                    var k = p + 2
                    while (k + 5 <= p + size) {
                        pal[b[k].toInt() and 0xFF] = ycbcr(b[k + 1].toInt() and 0xFF, b[k + 2].toInt() and 0xFF, b[k + 3].toInt() and 0xFF, b[k + 4].toInt() and 0xFF, videoH > 576)
                        k += 5
                    }
                }
                0x15 -> { // object
                    val id = u16(b, p)
                    val seq = b[p + 3].toInt() and 0xFF
                    if ((seq and 0x80) != 0) {
                        val obj = PgsObject(id, u16(b, p + 7), u16(b, p + 9))
                        objects[id] = obj
                        obj.data.write(b, p + 11, size - 11)
                    } else objects[id]?.data?.write(b, p + 4, size - 4)
                }
                0x16 -> { // presentation composition
                    videoW = u16(b, p).takeIf { it > 0 } ?: videoW
                    videoH = u16(b, p + 2).takeIf { it > 0 } ?: videoH
                    val state = b[p + 7].toInt() and 0xFF
                    val paletteId = b[p + 9].toInt() and 0xFF
                    val n = b[p + 10].toInt() and 0xFF
                    if (state != 0 || n == 0) closeAt(pts)
                    if ((state and 0x80) != 0) objects.clear() // epoch start: new objects follow
                    val placed = ArrayList<Placed>()
                    var k = p + 11
                    repeat(n) {
                        val oid = u16(b, k); val cropped = (b[k + 3].toInt() and 0x80) != 0
                        val x = u16(b, k + 4); val y = u16(b, k + 6)
                        val crop = if (cropped) intArrayOf(u16(b, k + 8), u16(b, k + 10), u16(b, k + 12), u16(b, k + 14)) else null
                        placed.add(Placed(oid, x, y, crop))
                        k += if (cropped) 16 else 8
                    }
                    if (n > 0) { closeAt(pts); shownAt = pts; shown = placed; shownPalette = paletteId }
                }
            }
            o = p + size
        }
        // A last picture with no "clear" gets a few seconds.
        shownAt?.let { closeAt(it + 5000) }
        return cues
    }

    // ------------------------------------------------------------------ VobSub

    /** Magic for an .idx + .sub pair stored as one library file. */
    private val PAIR_MAGIC = "VOBSUBPAIR1\n".toByteArray(Charsets.US_ASCII)

    fun isVobSubPair(b: ByteArray) = b.size > PAIR_MAGIC.size + 4 && b.copyOf(PAIR_MAGIC.size).contentEquals(PAIR_MAGIC)

    fun packVobSub(idx: ByteArray, sub: ByteArray): ByteArray {
        val len = byteArrayOf((idx.size ushr 24).toByte(), (idx.size ushr 16).toByte(), (idx.size ushr 8).toByte(), idx.size.toByte())
        return PAIR_MAGIC + len + idx + sub
    }

    fun parseVobSubPair(b: ByteArray, language: String? = null): List<Cue> {
        val o = PAIR_MAGIC.size
        val len = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
        val idx = String(b, o + 4, len, Charsets.ISO_8859_1)
        return parseVobSub(idx, b.copyOfRange(o + 4 + len, b.size), language)
    }

    /** True for MPEG program stream data (a bare VobSub .sub). */
    fun isMpegPs(b: ByteArray) = b.size > 4 && b[0] == 0.toByte() && b[1] == 0.toByte() && b[2] == 1.toByte() && (b[3].toInt() and 0xFF) == 0xBA

    fun parseVobSub(idx: String, sub: ByteArray, language: String? = null): List<Cue> {
        var w = 720; var h = 576
        val palette = IntArray(16) { 0xFF000000.toInt() or (it * 0x111111) }
        var delay = 0L
        class Track(val lang: String, val index: Int, val stamps: MutableList<Pair<Long, Long>> = ArrayList())
        val tracks = ArrayList<Track>()
        for (raw in idx.lines()) {
            val line = raw.trim()
            if (line.startsWith("#") || line.isEmpty()) continue
            val key = line.substringBefore(':').trim().lowercase(); val v = line.substringAfter(':').trim()
            when (key) {
                "size" -> v.split('x').let { if (it.size == 2) { w = it[0].trim().toIntOrNull() ?: w; h = it[1].trim().toIntOrNull() ?: h } }
                "palette" -> v.split(',').map { it.trim() }.forEachIndexed { i, c -> if (i < 16) c.toIntOrNull(16)?.let { palette[i] = 0xFF000000.toInt() or it } }
                "delay" -> parseVobTime(v)?.let { delay = it }
                "id" -> {
                    val lang = v.substringBefore(',').trim()
                    val index = Regex("""index:\s*(\d+)""").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: tracks.size
                    tracks.add(Track(lang, index))
                }
                "timestamp" -> {
                    val t = parseVobTime(v.substringBefore(',')) ?: continue
                    val pos = Regex("""filepos:\s*([0-9a-fA-F]+)""").find(v)?.groupValues?.get(1)?.toLongOrNull(16) ?: continue
                    if (tracks.isEmpty()) tracks.add(Track("", 0))
                    tracks.last().stamps.add((t + delay) to pos)
                }
            }
        }
        // The track in the wanted language, else the one with the most subtitles.
        val track = tracks.filter { it.stamps.isNotEmpty() }.let { ts ->
            ts.firstOrNull { language != null && it.lang.equals(language.take(2), true) } ?: ts.maxByOrNull { it.stamps.size }
        } ?: return emptyList()
        val cues = ArrayList<Cue>()
        for ((i, s) in track.stamps.withIndex()) {
            val spu = readSpu(sub, s.second.toInt(), track.index) ?: continue
            val nextStart = track.stamps.getOrNull(i + 1)?.first
            decodeSpu(spu, s.first, nextStart, w, h, palette)?.let { cues.add(it) }
        }
        return cues
    }

    private fun parseVobTime(v: String): Long? {
        val m = Regex("""(-)?(\d+):(\d{2}):(\d{2})[:.](\d{3})""").find(v) ?: return null
        val ms = ((m.groupValues[2].toLong() * 3600 + m.groupValues[3].toLong() * 60 + m.groupValues[4].toLong()) * 1000) + m.groupValues[5].toLong()
        return if (m.groupValues[1] == "-") -ms else ms
    }

    /** Reassembles one subpicture unit from the PES packets starting at [pos]. */
    private fun readSpu(b: ByteArray, pos: Int, streamIndex: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var p = pos
        var want = -1
        while (p + 4 < b.size) {
            if (b[p] != 0.toByte() || b[p + 1] != 0.toByte() || b[p + 2] != 1.toByte()) { p++; continue }
            val code = b[p + 3].toInt() and 0xFF
            when {
                code == 0xBA -> { // pack header (MPEG-2: 14 bytes + stuffing)
                    p += if ((b[p + 4].toInt() and 0xC0) == 0x40) 14 + (b[p + 13].toInt() and 0x07) else 12
                }
                code == 0xBD -> {
                    val len = u16(b, p + 4)
                    val hdrLen = b[p + 8].toInt() and 0xFF
                    val payload = p + 9 + hdrLen
                    val sid = b[payload].toInt() and 0xFF
                    val end = p + 6 + len
                    if (sid == 0x20 + streamIndex && end <= b.size) {
                        out.write(b, payload + 1, end - payload - 1)
                        if (want < 0 && out.size() >= 2) want = u16(out.toByteArray(), 0)
                        if (want > 0 && out.size() >= want) return out.toByteArray().copyOf(want)
                    }
                    p = end
                }
                code >= 0xBB -> p += 6 + u16(b, p + 4)
                else -> p += 4
            }
        }
        return if (want > 0 && out.size() >= want) out.toByteArray().copyOf(want) else null
    }

    private fun decodeSpu(s: ByteArray, startMs: Long, nextStart: Long?, w: Int, h: Int, palette: IntArray): Cue? {
        if (s.size < 4) return null
        var ctrl = u16(s, 2)
        var colors = intArrayOf(0, 1, 2, 3); var alphas = intArrayOf(0, 15, 15, 15)
        var x1 = 0; var x2 = 0; var y1 = 0; var y2 = 0
        var top = 0; var bottom = 0
        var on: Long? = null; var off: Long? = null
        var guard = 0
        while (ctrl + 4 <= s.size && guard++ < 64) {
            val t = u16(s, ctrl) * 1024L / 90
            val next = u16(s, ctrl + 2)
            var k = ctrl + 4
            loop@ while (k < s.size) {
                when (s[k].toInt() and 0xFF) {
                    0x00, 0x01 -> { on = on ?: t; k++ }
                    0x02 -> { off = t; k++ }
                    0x03 -> { colors = intArrayOf((s[k + 1].toInt() shr 4) and 0xF, s[k + 1].toInt() and 0xF, (s[k + 2].toInt() shr 4) and 0xF, s[k + 2].toInt() and 0xF).reversedArray(); k += 3 }
                    0x04 -> { alphas = intArrayOf((s[k + 1].toInt() shr 4) and 0xF, s[k + 1].toInt() and 0xF, (s[k + 2].toInt() shr 4) and 0xF, s[k + 2].toInt() and 0xF).reversedArray(); k += 3 }
                    0x05 -> {
                        x1 = ((s[k + 1].toInt() and 0xFF) shl 4) or ((s[k + 2].toInt() and 0xFF) shr 4)
                        x2 = ((s[k + 2].toInt() and 0x0F) shl 8) or (s[k + 3].toInt() and 0xFF)
                        y1 = ((s[k + 4].toInt() and 0xFF) shl 4) or ((s[k + 5].toInt() and 0xFF) shr 4)
                        y2 = ((s[k + 5].toInt() and 0x0F) shl 8) or (s[k + 6].toInt() and 0xFF)
                        k += 7
                    }
                    0x06 -> { top = u16(s, k + 1); bottom = u16(s, k + 3); k += 5 }
                    else -> break@loop
                }
            }
            if (next == ctrl) break
            ctrl = next
        }
        val pw = x2 - x1 + 1; val ph = y2 - y1 + 1
        if (pw <= 0 || ph <= 0 || pw > MAX_PICTURE || ph > MAX_PICTURE) return null
        val start = startMs + (on ?: 0)
        val end = off?.let { startMs + it }?.takeIf { it > start } ?: nextStart?.coerceAtMost(start + 10_000) ?: (start + 5000)
        val argb = IntArray(4) { i -> ((alphas[i] * 17) shl 24) or (palette[colors[i]] and 0xFFFFFF) }
        val data = s.copyOf(); val t0 = top; val b0 = bottom
        val img = ImageCue(x1.toFloat() / w, y1.toFloat() / h, pw.toFloat() / w, ph.toFloat() / h, pw, ph,
            decode = { decodeVobRle(data, t0, b0, pw, ph, argb) })
        return Cue(start, end, "", y1 < h / 3, RichCue(emptyList(), Placement(), image = img))
    }

    /** DVD subpicture RLE: 2-bit pixels, interlaced (even lines from [top], odd from [bottom]). */
    private fun decodeVobRle(s: ByteArray, top: Int, bottom: Int, w: Int, h: Int, argb: IntArray): IntArray {
        val out = IntArray(w * h)
        for (field in 0..1) {
            var nib = (if (field == 0) top else bottom) * 2
            fun next(): Int { val byte = s.getOrNull(nib / 2)?.toInt() ?: return 0; val v = if (nib % 2 == 0) (byte shr 4) and 0xF else byte and 0xF; nib++; return v }
            var y = field
            while (y < h) {
                var x = 0
                while (x < w) {
                    var v = next()
                    if (v < 0x4) { v = (v shl 4) or next(); if (v < 0x10) { v = (v shl 4) or next(); if (v < 0x40) { v = (v shl 4) or next(); if (v < 4) v = v or ((w - x) shl 2) } } }
                    val n = (v shr 2).coerceAtMost(w - x); val c = argb[v and 3]
                    for (k in 0 until n) out[y * w + x + k] = c
                    x += if (n == 0) w else n
                    if (nib / 2 >= s.size) break
                }
                if (nib % 2 == 1) nib++ // lines start on a byte boundary
                y += 2
            }
        }
        return out
    }
}
