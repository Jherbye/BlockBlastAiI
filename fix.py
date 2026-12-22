import re
def sub(f,old,new):
    s=open(f).read(); assert s.count(old)==1,(old,s.count(old)); open(f,'w').write(s.replace(old,new))
p='core/src/main/kotlin/com/blockblast/assistant/core/vision/RecognitionPipeline.kt'
sub(p,'        var attempt = 0\n','        ClassicLayout.read(frame)?.let { return it }\n        var attempt = 0\n')
a='app/src/main/kotlin/com/blockblast/assistant/app/AssistantService.kt'
sub(a,'''                    if (now - lostSince > RECOVERY_WINDOW_MS) attention("Autoplay stopped: the screen could not be read for ${RECOVERY_WINDOW_MS / 1000} s. Check it, tap Fix if needed, then Resume.")
                    else say("Autoplay waiting: recognition is temporarily uncertain...", Severity.WARNING)''','''                    // keep waiting (ads, animations, combo text); autoplay resumes by itself, never moves while unsure
                    if (now - lostSince > RECOVERY_WINDOW_MS) say("Autoplay waiting for the game screen. It resumes by itself.", Severity.WARNING)''')
sub(a,'if (res != null && !res.ok && !userConfirmed) { attention("Autoplay stopped: recognition is not confident. Tap Fix, then Resume."); return }','if (res != null && !res.ok && !userConfirmed) { tracker.reset(); scanMode = ScanMode.SCANNING; scanDelayMs = 400L; return }')
sub(a,'dragFailures >= 3) attention','dragFailures >= MAX_DRAG_FAILURES) attention')
sub(a,'target 3 times','target repeatedly')
sub(a,'for (iteration in 0 until 4)','for (iteration in 0 until 6)')
sub(a,'            fx += errX\n            fy += errY\n','''            // damped: the game may move the piece faster than the finger, so a full correction overshoots
            fx += NUDGE_GAIN * errX
            fy += NUDGE_GAIN * errY
''')
sub(a,'0.2 * s && kotlin.math.abs(errY) < 0.2 * s','0.3 * s && kotlin.math.abs(errY) < 0.3 * s')
sub(a,'''                val diff = java.lang.Long.bitCount(now.boardBits xor pm.expected.bits)
                attention("Autoplay stopped: $diff cell(s) differ from what the move should produce. Tap Fix to check the board, then Resume.")''','''                // the reading is confident and re-checked: trust the real board and solve again from it
                mismatches++
                if (mismatches >= 3) attention("Autoplay stopped: 3 moves in a row did not match the prediction.")
                else say("Board differs from the prediction; continuing from the real board.", Severity.WARNING)''')
sub(a,'        private const val PRESS_MS','        private const val MAX_DRAG_FAILURES = 6\n        private const val NUDGE_GAIN = 0.7f\n        private const val PRESS_MS')
