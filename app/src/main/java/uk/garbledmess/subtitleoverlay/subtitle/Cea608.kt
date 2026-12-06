package uk.garbledmess.subtitleoverlay.subtitle

/**
 * CEA-608 (line 21) caption decoder for Scenarist SCC files: pop-on, roll-up (2-4 rows) and
 * paint-on captions, preamble address codes (row, indent, colour, italics, underline), mid-row
 * codes, background colours, tab offsets, special and extended characters, delete-to-end-of-row,
 * backspace. Channel CC1 is decoded (CC2 is used only if the file has no CC1 data).
 *
 * The output keeps the 32x15 caption grid: every displayed row becomes its own cue, placed where
 * the decoder would put it, with the black box captions are drawn on.
 */
object Cea608 {
    private const val ROWS = 15
    private const val COLS = 32

    private data class Cell(val ch: Char, val color: Int, val italic: Boolean, val underline: Boolean, val bg: Int)

    private val COLORS = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF00FFFF.toInt(),
        0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFFFF00FF.toInt(),
    )
    private const val BLACK = 0xFF000000.toInt()

    private val SPECIAL = "®°½¿™¢£♪à èâêîôû"
    private val EXT1 = "ÁÉÓÚÜü‘¡*'—©℠•“”ÀÂÇÈÊËëÎÏïÔÙùÛ«»" // 0x12 0x20-0x3f
    private val EXT2 = "ÃãÍÌìÒòÕõ{}\\^_|~ÄäÖöß¥¤│ÅåØø┌┐└┘" // 0x13 0x20-0x3f

    private fun basicChar(b: Int): Char = when (b) {
        0x2a -> 'á'; 0x5c -> 'é'; 0x5e -> 'í'; 0x5f -> 'ó'; 0x60 -> 'ú'
        0x7b -> 'ç'; 0x7c -> '÷'; 0x7d -> 'Ñ'; 0x7e -> 'ñ'; 0x7f -> '█'
        else -> b.toChar()
    }

    /** PAC row for (first byte & 0x07, second byte bit 0x20). */
    private fun pacRow(b1: Int, b2: Int): Int? {
        val hi = (b2 and 0x20) != 0
        return when (b1 and 0x07) {
            1 -> if (hi) 2 else 1
            2 -> if (hi) 4 else 3
            5 -> if (hi) 6 else 5
            6 -> if (hi) 8 else 7
            7 -> if (hi) 10 else 9
            0 -> if (hi) null else 11
            3 -> if (hi) 13 else 12
            4 -> if (hi) 15 else 14
            else -> null
        }
    }

    private class Screen {
        val rows = Array(ROWS) { arrayOfNulls<Cell>(COLS) }
        fun clear() { for (r in rows) r.fill(null) }
        fun copy(): Screen { val s = Screen(); for (i in 0 until ROWS) rows[i].copyInto(s.rows[i]); return s }
        fun isEmpty() = rows.all { r -> r.all { it == null } }
        fun signature(): String = rows.joinToString("|") { r -> r.joinToString("") { it?.let { c -> "${c.ch}${c.color}${c.italic}${c.underline}${c.bg}" } ?: "." } }
    }

    /** One timed group of 608 byte pairs (one SCC line). */
    class Packet(val timeMs: Long, val words: List<Int>)

    fun decode(packets: List<Packet>, frameMs: Double = 1001.0 / 30.0): List<Cue> {
        // Use CC1 (first byte 0x10-0x17); fall back to CC2 (0x18-0x1f) when there's no CC1.
        val hasCc1 = packets.any { p -> p.words.any { w -> ((w shr 8) and 0x7f) in 0x10..0x17 } }
        val chanMask = if (hasCc1) 0x10 else 0x18

        var displayed = Screen()
        var hidden = Screen()
        var mode = 'p' // p pop-on, r roll-up, d paint-on
        var rollRows = 2
        var row = ROWS - 1; var col = 0
        var color = COLORS[0]; var italic = false; var underline = false; var bg = BLACK
        var lastCtrl = -1
        var lastChannelIsOurs = true

        val snapshots = ArrayList<Pair<Long, Screen>>()
        var lastSig = displayed.signature()

        fun target() = if (mode == 'p') hidden else displayed
        fun put(ch: Char) {
            val t = target()
            if (col >= COLS) col = COLS - 1
            t.rows[row][col] = Cell(ch, color, italic, underline, bg)
            col++
        }
        fun rollUp() {
            val top = (row - rollRows + 1).coerceAtLeast(0)
            for (r in top until row) displayed.rows[r + 1].copyInto(displayed.rows[r])
            displayed.rows[row].fill(null)
            for (r in 0 until top) displayed.rows[r].fill(null)
            for (r in row + 1 until ROWS) displayed.rows[r].fill(null)
        }

        for (p in packets) {
            p.words.forEachIndexed { wi, w ->
                val b1 = (w shr 8) and 0x7f
                val b2 = w and 0x7f
                val t = p.timeMs + (wi * frameMs).toLong()
                if (b1 == 0 && b2 == 0) { lastCtrl = -1; return@forEachIndexed }
                if (b1 in 0x10..0x1f) {
                    lastChannelIsOurs = (b1 and 0x18) == chanMask
                    if (!lastChannelIsOurs) { lastCtrl = -1; return@forEachIndexed }
                    // Control codes are sent twice; act on the first.
                    if ((w and 0x7f7f) == lastCtrl) { lastCtrl = -1; return@forEachIndexed }
                    lastCtrl = w and 0x7f7f
                    val c1 = b1 and 0x17
                    when {
                        (c1 == 0x14 || c1 == 0x15) && b2 in 0x20..0x2f -> when (b2) {
                            0x20 -> mode = 'p'
                            0x21 -> { if (col > 0) { col--; target().rows[row][col] = null } }
                            0x24 -> { for (c in col until COLS) target().rows[row][c] = null }
                            0x25, 0x26, 0x27 -> {
                                if (mode != 'r') { displayed.clear() }
                                mode = 'r'; rollRows = b2 - 0x23; row = ROWS - 1; col = 0
                            }
                            0x29 -> mode = 'd'
                            0x2c -> displayed.clear()
                            0x2d -> if (mode == 'r') { rollUp(); col = 0 } else { if (row < ROWS - 1) row++; col = 0 }
                            0x2e -> hidden.clear()
                            0x2f -> { val tmp = displayed; displayed = hidden; hidden = tmp; mode = 'p' }
                            else -> {}
                        }
                        c1 == 0x17 && b2 in 0x21..0x23 -> col = (col + (b2 - 0x20)).coerceAtMost(COLS - 1)
                        c1 == 0x17 && b2 == 0x2d -> bg = 0
                        c1 == 0x17 && (b2 == 0x2e || b2 == 0x2f) -> { color = BLACK; underline = b2 == 0x2f }
                        c1 == 0x10 && b2 in 0x20..0x2f -> {
                            val base = intArrayOf(0xFFFFFF, 0x00FF00, 0x0000FF, 0x00FFFF, 0xFF0000, 0xFFFF00, 0xFF00FF, 0x000000)[(b2 - 0x20) / 2]
                            bg = (if ((b2 and 1) == 1) 0x80 shl 24 else 0xFF shl 24) or base
                        }
                        c1 == 0x11 && b2 in 0x20..0x2f -> {
                            // Mid-row code: colour or italics, plus underline; shows as a space.
                            val a = (b2 - 0x20) / 2
                            if (a == 7) italic = true else { color = COLORS[a]; italic = false }
                            underline = (b2 and 1) == 1
                            put(' ')
                        }
                        c1 == 0x11 && b2 in 0x30..0x3f -> put(SPECIAL[b2 - 0x30])
                        (c1 == 0x12 || c1 == 0x13) && b2 in 0x20..0x3f -> {
                            // Extended character replaces the standard fallback sent just before it.
                            if (col > 0) col--
                            put((if (c1 == 0x12) EXT1 else EXT2)[b2 - 0x20])
                        }
                        b2 in 0x40..0x7f -> {
                            val r = pacRow(c1, b2) ?: return@forEachIndexed
                            val newRow = r - 1
                            if (mode == 'r' && newRow != row) {
                                // Moving the roll-up base row moves the whole window.
                                val shift = newRow - row
                                val moved = Screen()
                                for (rr in 0 until ROWS) { val src = rr - shift; if (src in 0 until ROWS) displayed.rows[src].copyInto(moved.rows[rr]) }
                                displayed = moved
                            }
                            row = newRow
                            val attr = b2 and 0x1f
                            underline = (attr and 1) == 1
                            val a = attr shr 1
                            when {
                                a < 7 -> { color = COLORS[a]; italic = false; col = 0 }
                                a == 7 -> { color = COLORS[0]; italic = true; col = 0 }
                                else -> { color = COLORS[0]; italic = false; col = (a - 8) * 4 }
                            }
                            bg = BLACK
                        }
                    }
                } else {
                    lastCtrl = -1
                    if (!lastChannelIsOurs) return@forEachIndexed
                    if (b1 >= 0x20) put(basicChar(b1))
                    if (b2 >= 0x20) put(basicChar(b2))
                }
                val sig = displayed.signature()
                if (sig != lastSig) { lastSig = sig; snapshots.add(t to displayed.copy()) }
            }
        }

        // Each snapshot shows until the next one.
        val cues = ArrayList<Cue>()
        for (i in snapshots.indices) {
            val (start, screen) = snapshots[i]
            val end = snapshots.getOrNull(i + 1)?.first ?: (start + 4000)
            if (screen.isEmpty() || end <= start) continue
            for (r in 0 until ROWS) {
                val cells = screen.rows[r]
                val first = cells.indexOfFirst { it != null }
                if (first < 0) continue
                val runs = ArrayList<Run>()
                var c = first
                while (c < COLS) {
                    val cell = cells[c]
                    if (cell == null) { if (cells.drop(c).all { it == null }) break; runs.add(Run(" ", RunStyle(backColor = BLACK))); c++; continue }
                    val st = RunStyle(color = cell.color, italic = cell.italic, underline = cell.underline, backColor = cell.bg,
                        fontFamily = "monospace", outlineScale = 0f)
                    val last = runs.lastOrNull()
                    if (last != null && last.style == st) runs[runs.size - 1] = Run(last.text + cell.ch, st) else runs.add(Run(cell.ch.toString(), st))
                    c++
                }
                if (runs.all { it.text.isBlank() }) continue
                // The caption grid covers the central 80% of the screen.
                val pl = Placement(align = 7, posX = 0.1f + first * 0.8f / COLS, posY = 0.1f + r * 0.8f / ROWS,
                    absoluteSize = 0.8f / ROWS * 0.78f, marginR = 0.05f)
                val res = Markup.Result(runs, pl, emptyList())
                cues.add(Cue(start, end, res.html, r < ROWS / 2, RichCue(runs, pl)))
            }
        }
        return cues
    }
}
