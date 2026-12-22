def sub(f,old,new):
    s=open(f).read(); assert s.count(old)==1,(old,s.count(old)); open(f,'w').write(s.replace(old,new))
a='app/src/main/kotlin/com/blockblast/assistant/app/AssistantService.kt'
sub(a,'val plan = AutoplayPlanner.plan(state.geometry, rec.move, grab, settings.dropOffsetX, settings.dropOffsetY)',
'''// The game moves the piece DRAG_GAIN times as far as the finger and draws it LIFT_CELLS above that.
        // So: piece centre = tray centre + DRAG_GAIN * finger movement - lift. Solve for where the finger must go.
        val s = state.geometry.cellSize
        val trayCell = lastResult?.pieces?.cellPx?.toFloat()?.takeIf { it > 0f } ?: (0.45f * s)
        val shape = rec.move.piece
        val trayX = grab.x - (grab.cellX + 0.5f - shape.width / 2f) * trayCell
        val trayY = grab.y - (grab.cellY + 0.5f - shape.height / 2f) * trayCell
        val wantX = state.geometry.left + (rec.move.x + shape.width / 2f) * s
        val wantY = state.geometry.top + (rec.move.y + shape.height / 2f) * s
        val plan = DragPlan(
            grab.x, grab.y,
            grab.x + (wantX - trayX) / DRAG_GAIN,
            grab.y + (wantY - trayY + LIFT_CELLS * s) / DRAG_GAIN,
        )''')
# cancel well below the tray: the lifted piece must not be over the board when released
sub(a,'awaitStroke { cb -> svc.moveTo(grab.x, grab.y, 300L, false, cb) }',
'''val low = minOf(grab.y + 2.1f * s.toFloat(), displayInfo().second - 150f)
            awaitStroke { cb -> svc.moveTo(grab.x, low, 300L, false, cb) }''')
sub(a,'        settings.dropOffsetX += fx - plan.toX\n        settings.dropOffsetY += fy - plan.toY\n','')
sub(a,'AssistantState.log("aligned; drop offset now (${settings.dropOffsetX.toInt()}, ${settings.dropOffsetY.toInt()}) px; releasing")','AssistantState.log("aligned; releasing")')
sub(a,'[v3: $dragNote]','[v4: $dragNote]')
sub(a,'        private const val NUDGE_GAIN','        private const val DRAG_GAIN = 1.3f\n        private const val LIFT_CELLS = 2.3f\n        private const val NUDGE_GAIN')
