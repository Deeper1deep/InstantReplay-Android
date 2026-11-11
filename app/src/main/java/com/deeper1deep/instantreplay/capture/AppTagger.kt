package com.deeper1deep.instantreplay.capture

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File

/** Tags a saved clip with the name of the app(s) that were on screen while it was recorded (needs Usage Access). */
object AppTagger {
    fun hasAccess(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /**
     * [resumes] = (time, package) of every "app came to the foreground" event, oldest first. Each package is
     * credited with the time it stayed in front inside [startMs, endMs]; the most-used [max] packages with at
     * least [minMs] on screen are returned, longest first. Excluded packages (this app, system UI, launcher) are ignored.
     */
    fun pickPackages(resumes: List<Pair<Long, String>>, startMs: Long, endMs: Long, exclude: Set<String>, max: Int = 2, minMs: Long = 3_000L): List<String> {
        if (endMs <= startMs) return emptyList()
        val sorted = resumes.sortedBy { it.first }
        val total = LinkedHashMap<String, Long>()
        for (i in sorted.indices) {
            val (t, pkg) = sorted[i]
            val until = if (i + 1 < sorted.size) sorted[i + 1].first else endMs
            val a = maxOf(t, startMs); val b = minOf(until, endMs)
            if (b > a && pkg !in exclude) total[pkg] = (total[pkg] ?: 0L) + (b - a)
        }
        return total.entries.filter { it.value >= minMs }.sortedByDescending { it.value }.take(max).map { it.key }
    }

    fun appsBetween(context: Context, startMs: Long, endMs: Long): List<String> {
        if (!hasAccess(context)) return emptyList()
        return runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java)
            val ev = usm.queryEvents(startMs - 15 * 60_000L, endMs + 1_000L)
            val e = UsageEvents.Event()
            val resumes = ArrayList<Pair<Long, String>>()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) resumes += e.timeStamp to e.packageName
            }
            val home = context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
            val exclude = setOfNotNull(context.packageName, "com.android.systemui", home)
            pickPackages(resumes, startMs, endMs, exclude).map { label(context, it) }
        }.onFailure { AppLog.w("AppTag", "usage lookup failed", it) }.getOrDefault(emptyList())
    }

    private fun label(context: Context, pkg: String): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg.substringAfterLast('.'))

    fun tag(context: Context, file: File, startMs: Long, endMs: Long) {
        val names = appsBetween(context, startMs, endMs)
        if (names.isEmpty()) return
        val store = ClipMetaStore.of(context)
        names.forEach { store.addTag(listOf(file.name), it) }
        AppLog.i("AppTag", "tagged ${file.name} with $names")
    }
}
