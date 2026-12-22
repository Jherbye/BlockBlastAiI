def sub(f,old,new):
    s=open(f).read(); assert s.count(old)==1,(old,s.count(old)); open(f,'w').write(s.replace(old,new))
c='core/src/main/kotlin/com/blockblast/assistant/core/vision/ClassicLayout.kt'
sub(c,'''        // the yellow crown is on every game screen and is dimmed or hidden by dialogs
        val crown = frame.pixel(99, 215)
        if (Px.r(crown) < 200 || Px.g(crown) < 140 || Px.b(crown) > 90) return null
''','''        // the light gear button is on every game screen, is dimmed by dialogs and is not under the assistant panel
        if (Px.luma(frame.pixel(976, 183)) < 170) return null
''')
p='core/src/main/kotlin/com/blockblast/assistant/core/autoplay/DraggedPieceLocator.kt'
sub(p,'    private const val CHANGE_THRESHOLD = 70\n','''    private const val CHANGE_THRESHOLD = 70

    /**
     * Finds the dragged piece by the look of its blocks (piece colour, light top bevel, dark bottom bevel) at board cell
     * size [s]. Every cell must also differ from [before], which rules out blocks already on the board. Unlike [locate]
     * it still works when the piece touches same-coloured blocks or an animation. [rgb] is the tray piece's colour.
     */
    fun locateBlocks(before: PixelFrame, now: PixelFrame, piece: Piece, s: Double, rgb: DoubleArray, fingerX: Float, fingerY: Float): Found? {
        if (before.width != now.width || before.height != now.height) return null
        fun diff(a: Int, r: Int, g: Int, b: Int) = abs(((a shr 16) and 0xFF) - r) + abs(((a shr 8) and 0xFF) - g) + abs((a and 0xFF) - b)
        fun dist(a: Int, b: Int) = diff(a, (b shr 16) and 0xFF, (b shr 8) and 0xFF, b and 0xFF)
        val edge = (0.44 * s).toInt()
        val bevel = (0.42 * s).toInt()
        // groups of neighbouring matches: [sum of left, sum of top, count, first left, first top]
        val groups = ArrayList<IntArray>()
        for (top in 0 until now.height step 4) for (left in 0 until now.width step 4) {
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
                if (t - b <= 30 || t <= m + 3 || b >= m - 8 ||
                    dist(now.pixel(x - edge, y), mid) >= 120 || dist(now.pixel(x + edge, y), mid) >= 140
                ) { good = false; break }
                var changed = false
                for (dx in intArrayOf(-edge, 0, edge)) for (dy in intArrayOf(-bevel, 0, bevel)) {
                    if (dist(before.pixel(x + dx, y + dy), now.pixel(x + dx, y + dy)) > 60) changed = true
                }
                if (!changed) { good = false; break }
            }
            if (!good) continue
            val group = groups.firstOrNull { abs(it[3] - left) < 0.3 * s && abs(it[4] - top) < 0.3 * s }
            if (group == null) groups.add(intArrayOf(left, top, 1, left, top))
            else { group[0] += left; group[1] += top; group[2]++ }
        }
        val most = groups.maxOfOrNull { it[2] } ?: return null
        val w = (piece.width * s).toFloat()
        val h = (piece.height * s).toFloat()
        return groups.filter { it[2] * 2 >= most }
            .map { val l = it[0].toFloat() / it[2]; val t = it[1].toFloat() / it[2]; Found(l, t, l + w, t + h, s) }
            .minByOrNull { hypot((it.centerX - fingerX).toDouble(), (it.centerY - fingerY).toDouble()) }
    }
''')
a='app/src/main/kotlin/com/blockblast/assistant/app/AssistantService.kt'
sub(a,'            val found = DraggedPieceLocator.locate(\n','''            val rgb = lastResult?.pieces?.pieces?.firstOrNull { it.piece == piece }?.rgb
            val found = rgb?.let { DraggedPieceLocator.locateBlocks(before, now, piece, s, it, fx, fy) } ?: DraggedPieceLocator.locate(
''')
