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

    fun read(frame: PixelFrame): RecognitionResult? {
        if (frame.width != 1080 || frame.height != 2400) return null
        // the yellow crown is on every game screen and is dimmed or hidden by dialogs
        val crown = frame.pixel(99, 215)
        if (Px.r(crown) < 200 || Px.g(crown) < 140 || Px.b(crown) > 90) return null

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
        // foreground = differs from the row's background and is not just the darker drop shadow
        fun fg(x: Int, y: Int): Boolean {
            val p = f.pixel(x, y)
            val bg = f.pixel(15, y)
            val shadow = Px.r(p) <= Px.r(bg) + 6 && Px.g(p) <= Px.g(bg) + 6 && Px.b(p) <= Px.b(bg) + 6
            return dist(p, bg) > 40 && !shadow
        }
        val xs = (cx - 150)..(cx + 150) step 2
        val ys = 1668..1972 step 2
        val cols = xs.filter { x -> ys.count { y -> fg(x, y) } >= 6 }
        val rows = ys.filter { y -> xs.count { x -> fg(x, y) } >= 6 }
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
