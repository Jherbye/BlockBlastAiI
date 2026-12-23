package com.blockblast.assistant.core.autoplay

import com.blockblast.assistant.core.model.Piece
import com.blockblast.assistant.core.vision.PixelFrame
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the piece that is being dragged (finger still down) by comparing the screen BEFORE the drag with the screen
 * NOW. Many games draw the dragged piece well above the finger, so the finger position says little about where the
 * piece will land; this measures where it really is.
 *
 * A candidate is a changed-pixel blob whose size is a whole piece at one of the given cell sizes (board cell size, tray
 * cell size) and whose individual cells match the piece shape exactly. Candidates at the spot the piece was picked up
 * from (it has vanished from the tray) or far from the finger are ignored. Returns null when nothing plausible is found:
 * the caller must then cancel the drag rather than guess. Known limit: a piece hovering over blocks of its own colour
 * produces no change there and may not be found (-> cancel).
 */
object DraggedPieceLocator {
    class Found(val left: Float, val top: Float, val right: Float, val bottom: Float, val cellPx: Double) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    private const val CHANGE_THRESHOLD = 70

    /**
     * Finds the dragged piece by the look of its blocks (piece colour, light top bevel, darker lower part (the drag glow lightens the bottom edge)) at board cell
     * size [s]. Every cell must also differ from [before], which rules out blocks already on the board. Unlike [locate]
     * it still works when the piece touches same-coloured blocks or an animation. [rgb] is the tray piece's colour.
     */
    fun locateBlocks(before: PixelFrame, now: PixelFrame, piece: Piece, s: Double, rgb: DoubleArray,
        expectedX: Float, expectedY: Float, maxDistance: Float,
    ): Found? {
        if (before.width != now.width || before.height != now.height) return null
        fun diff(a: Int, r: Int, g: Int, b: Int) = abs(((a shr 16) and 0xFF) - r) + abs(((a shr 8) and 0xFF) - g) + abs((a and 0xFF) - b)
        fun dist(a: Int, b: Int) = diff(a, (b shr 16) and 0xFF, (b shr 8) and 0xFF, b and 0xFF)
        val edge = (0.44 * s).toInt()
        val bevel = (0.42 * s).toInt()
        // groups of neighbouring matches: [sum of left, sum of top, count, first left, first top]
        val groups = ArrayList<IntArray>()
        // only scan where an accepted match could start (same 4 px grid as a full-screen scan)
        val halfW = piece.width * s / 2
        val halfH = piece.height * s / 2
        fun grid(v: Double) = (v.toInt() / 4 * 4).coerceAtLeast(0)
        val pad = maxDistance + 0.3 * s
        val lastTop = min(now.height - 1, (expectedY - halfH + pad).toInt())
        val lastLeft = min(now.width - 1, (expectedX - halfW + pad).toInt())
        for (top in grid(expectedY - halfH - pad)..lastTop step 4) for (left in grid(expectedX - halfW - pad)..lastLeft step 4) {
            var good = true
            for (c in piece.cells) {
                val x = (left + (c.x + 0.5) * s).toInt()
                val y = (top + (c.y + 0.5) * s).toInt()
                if (x - edge < 0 || x + edge >= now.width || y - bevel < 0 || y + bevel >= now.height) { good = false; break }
                val mid = now.pixel(x, y)
                if (diff(mid, rgb[0].toInt(), rgb[1].toInt(), rgb[2].toInt()) >= 90) { good = false; break }
                val m = now.luma(x, y)
                val t = now.luma(x, y - bevel)
                val b = now.luma(x, y + bevel)
                if (t - b <= 30 || t <= m + 3 ||
                    dist(now.pixel(x - edge, y), mid) >= 200 || dist(now.pixel(x + edge, y), mid) >= 200
                ) { good = false; break }
                var changed = 0
                for (dx in intArrayOf(-edge, 0, edge)) for (dy in intArrayOf(-bevel, 0, bevel)) {
                    if (dist(before.pixel(x + dx, y + dy), now.pixel(x + dx, y + dy)) > 60) changed++
                }
                // most samples, not just one: a line-clear preview repaints neighbouring board blocks in the piece colour
                if (changed < 5) { good = false; break }
            }
            if (!good) continue
            val group = groups.firstOrNull { abs(it[3] - left) < 0.3 * s && abs(it[4] - top) < 0.3 * s }
            if (group == null) groups.add(intArrayOf(left, top, 1, left, top))
            else { group[0] += left; group[1] += top; group[2]++ }
        }
        val w = (piece.width * s).toFloat()
        val h = (piece.height * s).toFloat()
        fun off(f: Found) = hypot((f.centerX - expectedX).toDouble(), (f.centerY - expectedY).toDouble())
        // Drop implausible places BEFORE comparing hit counts: repainted board blocks can outscore the real piece.
        val near = groups.map {
            val l = it[0].toFloat() / it[2]; val top = it[1].toFloat() / it[2]
            Found(l, top, l + w, top + h, s) to it[2]
        }.filter { off(it.first) <= maxDistance }
        val most = near.maxOfOrNull { it.second } ?: return null
        return near.filter { it.second * 2 >= most }.map { it.first }.minByOrNull { off(it) }
    }

    fun locate(
        before: PixelFrame, now: PixelFrame, piece: Piece, cellSizes: List<Double>,
        fingerX: Float, fingerY: Float, ignoreX: Float, ignoreY: Float, ignoreRadius: Float, maxFingerDistance: Float,
    ): Found? {
        if (before.width != now.width || before.height != now.height || cellSizes.isEmpty()) return null
        val c0 = cellSizes.minOrNull() ?: return null
        val step = max(2, (c0 / 12.0).toInt())
        val gw = (before.width + step - 1) / step
        val gh = (before.height + step - 1) / step
        val mask = Array(gh) { BooleanArray(gw) }
        for (y in 0 until gh) for (x in 0 until gw) {
            val px = min(before.width - 1, x * step)
            val py = min(before.height - 1, y * step)
            val a = before.pixel(px, py)
            val b = now.pixel(px, py)
            val d = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) + abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))
            mask[y][x] = d > CHANGE_THRESHOLD
        }
        val dil = Array(gh) { BooleanArray(gw) }
        for (y in 0 until gh) for (x in 0 until gw) if (mask[y][x]) {
            for (dy in -1..1) for (dx in -1..1) {
                val ny = y + dy; val nx = x + dx
                if (ny in 0 until gh && nx in 0 until gw) dil[ny][nx] = true
            }
        }
        val shape = piece.cells.map { it.x to it.y }.toHashSet()
        val pw = piece.width
        val ph = piece.height
        val seen = Array(gh) { BooleanArray(gw) }
        val stack = IntArray(gw * gh)
        var best: Found? = null
        var bestDist = Double.MAX_VALUE
        for (sy in 0 until gh) for (sx in 0 until gw) {
            if (!dil[sy][sx] || seen[sy][sx]) continue
            var sp = 0
            stack[sp++] = sy * gw + sx
            seen[sy][sx] = true
            var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1; var count = 0
            while (sp > 0) {
                val cur = stack[--sp]
                val cx = cur % gw; val cy = cur / gw
                if (mask[cy][cx]) { count++; minX = min(minX, cx); maxX = max(maxX, cx); minY = min(minY, cy); maxY = max(maxY, cy) }
                for (k in 0 until 4) {
                    val nx = cx + DX[k]; val ny = cy + DY[k]
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                    if (dil[ny][nx] && !seen[ny][nx]) { seen[ny][nx] = true; stack[sp++] = ny * gw + nx }
                }
            }
            if (count < 4 || maxX < 0) continue
            val left = minX * step; val right = (maxX + 1) * step
            val top = minY * step; val bottom = (maxY + 1) * step
            val centerX = (left + right) / 2f; val centerY = (top + bottom) / 2f
            if (hypot((centerX - ignoreX).toDouble(), (centerY - ignoreY).toDouble()) <= ignoreRadius) continue
            val distToFinger = hypot((centerX - fingerX).toDouble(), (centerY - fingerY).toDouble())
            if (distToFinger > maxFingerDistance) continue
            for (c in cellSizes) {
                if (abs((right - left) - pw * c) > 0.3 * c || abs((bottom - top) - ph * c) > 0.3 * c) continue
                val cw = (right - left).toDouble() / pw
                val ch = (bottom - top).toDouble() / ph
                var ok = true
                for (j in 0 until ph) for (i in 0 until pw) {
                    val gx = ((left + (i + 0.5) * cw) / step).toInt().coerceIn(0, gw - 1)
                    val gy = ((top + (j + 0.5) * ch) / step).toInt().coerceIn(0, gh - 1)
                    val rr = max(1, (0.2 * min(cw, ch) / step).toInt())
                    var on = 0; var tot = 0
                    for (dy in -rr..rr) for (dx in -rr..rr) {
                        val ny = gy + dy; val nx = gx + dx
                        if (ny in 0 until gh && nx in 0 until gw) { tot++; if (mask[ny][nx]) on++ }
                    }
                    val filled = tot > 0 && on.toDouble() / tot >= 0.5
                    if (filled != ((i to j) in shape)) ok = false
                }
                if (ok && distToFinger < bestDist) {
                    bestDist = distToFinger
                    best = Found(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), c)
                }
            }
        }
        return best
    }

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)
}
