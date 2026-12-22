package com.blockblast.assistant.core.solver

import com.blockblast.assistant.core.model.Board
import com.blockblast.assistant.core.model.Piece

/**
 * Looks past the visible tray: for the shapes that could come next, how many could break a line on this board,
 * and how many could be placed at all. The shape list and its equal weighting are assumptions, not the game's odds.
 */
internal object ComboOutlook {
    private val shapes: List<LongArray> = listOf(
        "##", "#/#", "###", "#/#/#", "####", "#/#/#/#", "#####", "#/#/#/#/#",
        "##/##", "###/###", "##/##/##", "###/###/###",
        "##/#.", "##/.#", "#./##", ".#/##",
        "###/#../#..", "###/..#/..#", "#../#../###", "..#/..#/###",
        "#./#./##", ".#/.#/##", "##/#./#.", "##/.#/.#", "###/#..", "###/..#", "#../###", "..#/###",
        "###/.#.", ".#./###", "#./##/#.", ".#/##/.#",
        "##./.##", ".##/##.", "#./##/.#", ".#/##/#.",
    ).map { text ->
        val piece = Piece.parse(*text.split("/").toTypedArray())
        val masks = ArrayList<Long>()
        for (y in 0 until Board.SIZE) for (x in 0 until Board.SIZE) {
            val m = piece.maskAt(x, y)
            if (m != 0L) masks.add(m)
        }
        masks.toLongArray()
    }

    private val lines: LongArray = Board.ROW_MASKS + Board.COL_MASKS

    class Outlook(
        /** Share of shapes that could break a line right away. */
        val clearing: Double,
        /** Share of shapes that could be placed somewhere. */
        val fitting: Double,
    )

    fun of(board: Board): Outlook {
        val bits = board.bits
        // Cells still missing from each line that a single piece (at most 5 long) could finish.
        val gaps = LongArray(lines.size)
        var n = 0
        for (line in lines) {
            val missing = line and bits.inv()
            if (java.lang.Long.bitCount(missing) <= 5) gaps[n++] = missing
        }
        var clearing = 0
        var fitting = 0
        for (masks in shapes) {
            var fits = false
            var clears = false
            for (m in masks) {
                if ((m and bits) != 0L) continue
                fits = true
                for (i in 0 until n) {
                    if ((m and gaps[i]) == gaps[i]) { clears = true; break }
                }
                if (clears) break
            }
            if (fits) fitting++
            if (clears) clearing++
        }
        return Outlook(clearing.toDouble() / shapes.size, fitting.toDouble() / shapes.size)
    }
}
