package com.blockblast.assistant.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Records why the app died, because a dead or force-stopped process also loses the accessibility service. */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun record(context: Context, error: Throwable) {
        runCatching { File(context.filesDir, FILE).writeText(stamp(System.currentTimeMillis()) + "\n" + error.stackTraceToString().take(1500)) }
    }

    /** The last recorded crash, plus Android's own account of the last process exits (Android 11+). */
    fun report(context: Context): String = buildString {
        val file = File(context.filesDir, FILE)
        if (file.exists()) appendLine("Last error: " + runCatching { file.readText() }.getOrDefault("unreadable"))
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            for (e in manager.getHistoricalProcessExitReasons(context.packageName, 0, 3)) {
                appendLine("${stamp(e.timestamp)} exit: ${name(e.reason)} ${e.description ?: ""}")
            }
        }
    }.trim()

    private fun stamp(time: Long) = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(time))

    private fun name(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
        ApplicationExitInfo.REASON_ANR -> "NOT RESPONDING"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE RESOURCE USE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "FORCE STOPPED / REMOVED"
        ApplicationExitInfo.REASON_SIGNALED -> "KILLED BY SYSTEM"
        else -> "reason $reason"
    }
}

class AssistantApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            CrashLog.record(this, error)
            previous?.uncaughtException(thread, error)
        }
    }
}
