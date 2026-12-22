def sub(f,old,new):
    s=open(f).read(); assert s.count(old)==1,(old,s.count(old)); open(f,'w').write(s.replace(old,new))
c='app/src/main/kotlin/com/blockblast/assistant/app/ScreenCapturer.kt'
sub(c,'PixelFormat.RGBA_8888, 2)\n    private var display','PixelFormat.RGBA_8888, 3)\n    private var display')
sub(c,'val fresh = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)','val fresh = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)')
sub(c,'    /** Android 14+ forbids','''    /** Throw away queued frames. A full queue keeps OLD frames and drops new ones. */
    @Synchronized
    fun drain() {
        for (i in 0 until 4) (reader.acquireLatestImage() ?: break).close()
        cached = null
    }

    /** Android 14+ forbids''')
a='app/src/main/kotlin/com/blockblast/assistant/app/AssistantService.kt'
sub(a,'        cap.invalidate()\n        for (i in 0 until 8) {','        cap.drain()\n        for (i in 0 until 8) {')
sub(a,'    private var userConfirmed = false\n','    private var userConfirmed = false\n    private var dragNote = "no screen frame"\n')
sub(a,'        var aligned = false\n','        var aligned = false\n        dragNote = "no screen frame"\n')
sub(a,'            ) ?: break\n            measured = true','            ) ?: run { dragNote = "piece not found"; null } ?: break\n            measured = true')
sub(a,'            AssistantState.log("hover ','            dragNote = "off by ${errX.toInt()}, ${errY.toInt()} px"\n            AssistantState.log("hover ')
sub(a,'target repeatedly (cancelled safely each time).")','target repeatedly (cancelled safely each time). [v3: $dragNote]")')
