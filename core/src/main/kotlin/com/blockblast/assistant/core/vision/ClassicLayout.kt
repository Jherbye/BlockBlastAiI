package com.blockblast.assistant.core.vision

import com.blockblast.assistant.core.model.Cell
import com.blockblast.assistant.core.model.Piece
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Exact reader for the classic Block Blast screen at 1080x2400: board and tray sit at fixed pixels.
 * Returns null when this is not that screen (other size, dialog, menu), so the generic reader can try.
 * A recognised screen that is mid-animation returns a not-ok result (wait), never a guess.
 */
object ClassicLayout {
    private const val LEFT = 63f
    private const val TOP = 582f
    private const val CELL = 119.25f
    private const val TRAY_CELL = 53.7
    private const val TRAY_Y = 1819
    private val SLOT_X = intArrayOf(225, 540, 855)

    // rows just above and below the tray that no piece reaches: the real background behind each column
    private val BG_ABOVE = intArrayOf(1636, 1642, 1648, 1654, 1660)
    private val BG_BELOW = intArrayOf(1988, 1994, 2000, 2006, 2012)

    fun read(frame: PixelFrame): RecognitionResult? {
        if (frame.width != 1080 || frame.height != 2400) return null
        // the light gear button is on every game screen, is dimmed by dialogs and is not under the assistant panel
        if (Px.luma(frame.pixel(976, 183)) < 170) return null

        val colors = IntArray(64) { mean(frame, px(it % 8 + 0.5f), py(it / 8 + 0.5f), 18) }
        val empty = colors.minByOrNull { Px.luma(it) } ?: return null
        if (Px.luma(empty) > 110) return null
        var bits = 0L
        val conf = DoubleArray(64) { 1.0 }
        for (i in 0 until 64) {
            val d = dist(colors[i], empty)
            if (d <= 24) continue
            val x = px(i % 8 + 0.5f)
            // a block has a light top bevel and a dark bottom bevel
            val bevel = Px.luma(mean(frame, x, py((i / 8).toFloat()) + 9, 4)) -
                Px.luma(mean(frame, x, py(i / 8 + 1f) - 9, 4))
            if (d >= 50 && bevel > 18) bits = bits or (1L shl i) else conf[i] = 0.0
        }
        val boardOk = conf.all { it > 0.5 }
        val board = BoardReading(bits, conf, if (boardOk) 1.0 else 0.0, emptyList())

        val pieces = ArrayList<DetectedPiece>()
        val doubtful = ArrayList<Int>()
        for (slot in 0 until 3) readSlot(frame, slot, pieces, doubtful)
        val piecesOk = pieces.isNotEmpty() && doubtful.isEmpty()
        val reading = PiecesReading(pieces, TRAY_CELL, if (piecesOk) 1.0 else 0.0, emptyList(), doubtful)
        val ok = boardOk && piecesOk
        val notes = if (ok) listOf("classic 1080x2400 layout") else listOf("waiting for the screen to settle")
        return RecognitionResult(
            BoardGeometry(LEFT, TOP, CELL), GeometrySource.AUTO, 1.0, board, reading,
            if (ok) 1.0 else 0.0, ok, boardOk, piecesOk, doubtful, false, notes,
        )
    }

    private fun readSlot(f: PixelFrame, slot: Int, out: MutableList<DetectedPiece>, doubtful: MutableList<Int>) {
        val cx = SLOT_X[slot]
        // Background is sampled per column, not from the screen edge: the combo-streak side glow changes colour and
        // strength across the screen, so the edge says nothing about what is behind a piece.
        fun sample(x: Int, rows: IntArray): Int {
            fun median(channel: (Int) -> Int) = rows.map { channel(f.pixel(x, it)) }.sorted()[rows.size / 2]
            return Px.rgb(median { Px.r(it) }, median { Px.g(it) }, median { Px.b(it) })
        }
        val left = cx - 150
        val above = IntArray(301) { sample(left + it, BG_ABOVE) }
        val below = IntArray(301) { sample(left + it, BG_BELOW) }

        // foreground = differs from the background and is not just the darker drop shadow
        fun fg(x: Int, y: Int): Boolean {
            val p = f.pixel(x, y)
            val a = above[x - left]
            val b = below[x - left]
            val t = ((y - BG_ABOVE[2]).toFloat() / (BG_BELOW[2] - BG_ABOVE[2])).coerceIn(0f, 1f)
            fun mix(u: Int, v: Int) = (u + (v - u) * t).toInt()
            val bg = Px.rgb(mix(Px.r(a), Px.r(b)), mix(Px.g(a), Px.g(b)), mix(Px.b(a), Px.b(b)))
            // a shadow is only slightly darker than the background; the dark edges of green or blue blocks are far darker
            fun shaded(u: Int, v: Int) = u <= v + 6 && u >= v * 6 / 10
            val shadow = shaded(Px.r(p), Px.r(bg)) && shaded(Px.g(p), Px.g(bg)) && shaded(Px.b(p), Px.b(bg))
            return dist(p, bg) > 40 && !shadow
        }
        val xs = (cx - 150)..(cx + 150) step 2
        val ys = 1668..1972 step 2
        val cols = longestRun(xs.filter { x -> ys.count { y -> fg(x, y) } >= 6 })
        val rows = longestRun(ys.filter { y -> xs.count { x -> fg(x, y) } >= 6 })
        if (cols.isEmpty() || rows.isEmpty()) return // used slot
        val w = cols.last() - cols.first() + 2
        val h = rows.last() - rows.first() + 2
        val nx = (w / TRAY_CELL).roundToInt()
        val ny = (h / TRAY_CELL).roundToInt()
        // pieces are centred in their slot; anything else is an animation or a piece being dragged
        if (nx !in 1..5 || ny !in 1..5 || abs(w - nx * TRAY_CELL) > 16 || abs(h - ny * TRAY_CELL) > 16 ||
            abs((cols.first() + cols.last()) / 2 - cx) > 14 || abs((rows.first() + rows.last()) / 2 - TRAY_Y) > 14
        ) {
            doubtful.add(slot)
            return
        }
        fun sx(i: Int) = (cx + (i - (nx - 1) / 2.0) * TRAY_CELL).roundToInt()
        fun sy(j: Int) = (TRAY_Y + (j - (ny - 1) / 2.0) * TRAY_CELL).roundToInt()
        val cells = ArrayList<Cell>()
        for (j in 0 until ny) for (i in 0 until nx) {
            var on = 0
            var total = 0
            for (dx in -12..12 step 3) for (dy in -12..12 step 3) {
                total++
                if (fg(sx(i) + dx, sy(j) + dy)) on++
            }
            val frac = on.toDouble() / total
            if (frac > 0.6) cells.add(Cell(i, j)) else if (frac >= 0.2) { doubtful.add(slot); return }
        }
        if (cells.isEmpty()) { doubtful.add(slot); return }
        val g = cells.minByOrNull { abs(sx(it.x) - cx) + abs(sy(it.y) - TRAY_Y) }!!
        val color = mean(f, sx(g.x), sy(g.y), 12)
        out.add(
            DetectedPiece(
                slot, Piece(cells), cx.toFloat(), 1.0,
                doubleArrayOf(Px.r(color).toDouble(), Px.g(color).toDouble(), Px.b(color).toDouble()),
                PieceGrab(g.x, g.y, sx(g.x).toFloat(), sy(g.y).toFloat()),
            ),
        )
    }

    /** Longest stretch of samples, allowing gaps up to 8px (the seams between blocks). Drops sparkles; anything under 30px is too small to be a piece. */
    private fun longestRun(v: List<Int>): List<Int> {
        var best = emptyList<Int>()
        var start = 0
        for (i in v.indices) {
            if (i > 0 && v[i] - v[i - 1] > 8) start = i
            if (i - start + 1 > best.size) best = v.subList(start, i + 1)
        }
        return if (best.size * 2 >= 30) best else emptyList()
    }

    private fun px(cells: Float): Int = (LEFT + cells * CELL).toInt()
    private fun py(cells: Float): Int = (TOP + cells * CELL).toInt()

    private fun dist(a: Int, b: Int): Int = abs(Px.r(a) - Px.r(b)) + abs(Px.g(a) - Px.g(b)) + abs(Px.b(a) - Px.b(b))

    private fun mean(f: PixelFrame, x: Int, y: Int, radius: Int): Int {
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        for (j in y - radius..y + radius step 3) for (i in x - radius..x + radius step 3) {
            val p = f.pixel(i, j)
            r += Px.r(p); g += Px.g(p); b += Px.b(p); n++
        }
        return Px.rgb(r / n, g / n, b / n)
    }
}
