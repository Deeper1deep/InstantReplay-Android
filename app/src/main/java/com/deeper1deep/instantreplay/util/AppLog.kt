package com.deeper1deep.instantreplay.util

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Small persistent diagnostics log (two rotating files, ~400 KB each) plus a crash handler,
 * so problems on a real device can be exported and read instead of guessed at.
 * Never logs file contents, only events, sizes and error messages.
 */
object AppLog {
    private const val MAX_BYTES = 400_000L
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ir-log").apply { isDaemon = true } }
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    @Volatile private var dir: File? = null

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").also { it.mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            writeNow("F", "crash", "Uncaught in ${t.name}: ${Log.getStackTraceString(e)}")
            previous?.uncaughtException(t, e)
        }
        i("app", "process started, v${versionName(context)} / Android ${Build.VERSION.SDK_INT} / ${Build.MANUFACTURER} ${Build.MODEL}")
    }

    fun i(tag: String, msg: String) { Log.i(tag, msg); enqueue("I", tag, msg) }
    fun w(tag: String, msg: String, t: Throwable? = null) { Log.w(tag, msg, t); enqueue("W", tag, msg + (t?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "")) }
    fun e(tag: String, msg: String, t: Throwable? = null) { Log.e(tag, msg, t); enqueue("E", tag, msg + (t?.let { "\n" + Log.getStackTraceString(it) } ?: "")) }

    private fun enqueue(level: String, tag: String, msg: String) { io.execute { writeNow(level, tag, msg) } }

    @Synchronized private fun writeNow(level: String, tag: String, msg: String) {
        val d = dir ?: return
        runCatching {
            val f = File(d, "app.log")
            if (f.length() > MAX_BYTES) { val old = File(d, "app.1.log"); old.delete(); f.renameTo(old) }
            f.appendText("${fmt.format(Date())} $level/$tag: $msg\n")
        }
    }

    fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    /** Builds one shareable text file: device/app header + the log. Returns null if there is no log yet. */
    fun buildExport(context: Context, settingsSummary: String): File? {
        val d = dir ?: return null
        io.submit {}.get()   // flush pending lines
        val parts = listOf(File(d, "app.1.log"), File(d, "app.log")).filter { it.exists() }
        val out = File(context.cacheDir, "logs").also { it.mkdirs() }.let { File(it, "instantreplay-log.txt") }
        out.writeText(buildString {
            appendLine("Instant Replay diagnostics")
            appendLine("App: ${versionName(context)}  Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Settings: $settingsSummary")
            appendLine("Generated: ${fmt.format(Date())}")
            appendLine("-----")
            parts.forEach { append(it.readText()) }
        })
        return out
    }

    fun clear() { dir?.listFiles()?.forEach { it.delete() } }
    fun sizeBytes(): Long = dir?.listFiles()?.sumOf { it.length() } ?: 0L
}
