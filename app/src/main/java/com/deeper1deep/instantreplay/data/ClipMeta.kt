package com.deeper1deep.instantreplay.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import com.deeper1deep.instantreplay.util.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** User-written organisation data for one saved clip. */
data class ClipMeta(val tags: List<String> = emptyList(), val note: String = "")

/** Suggested tags offered as one-tap chips; users can always create their own. */
val SUGGESTED_TAGS = listOf("Goals", "Chances", "Skills", "Funny", "Important")

fun normalizeTag(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(24)

/**
 * Persists tags and notes in `clip_meta.json` (keyed by clip file name, written atomically).
 * Kept apart from the video files so a clip can be trimmed/renamed without losing its data.
 */
class ClipMetaStore internal constructor(private val file: File) {
    private val map = LinkedHashMap<String, ClipMeta>()
    private var loaded = false

    /** True when the metadata file could not be parsed; the broken file was kept as `.corrupt` instead of being overwritten. */
    @Volatile var recoveredFromCorruption = false
        private set

    private fun warn(msg: String) { runCatching { AppLog.w("Meta", msg) } }   // logging must never break storage (and is unavailable in unit tests)

    @Synchronized private fun ensure() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        try {
            val o = JSONObject(file.readText())
            val parsed = LinkedHashMap<String, ClipMeta>()
            o.keys().forEach { k ->
                // Skip a single malformed entry instead of quarantining every clip's tags/notes.
                runCatching {
                    val e = o.getJSONObject(k)
                    val tags = e.optJSONArray("tags")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() } } } ?: emptyList()
                    parsed[k] = ClipMeta(tags, e.optString("note", ""))
                }.onFailure { warn("skipping malformed clip_meta entry for $k") }
            }
            map.putAll(parsed)
        } catch (t: Exception) {
            // Keep the unreadable file for inspection; the next save must not silently replace it.
            recoveredFromCorruption = true
            map.clear()
            runCatching {
                val bad = File(file.parentFile, file.name + ".corrupt")
                bad.delete(); file.renameTo(bad)
            }
            warn("clip_meta.json unreadable (${t.javaClass.simpleName}); kept as .corrupt")
        }
    }

    @Synchronized private fun persist() {
        val o = JSONObject()
        map.forEach { (k, v) -> if (v.tags.isNotEmpty() || v.note.isNotBlank())
            o.put(k, JSONObject().put("tags", JSONArray(v.tags)).put("note", v.note)) }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) { tmp.delete(); warn("could not replace clip_meta.json") } }
        } catch (t: Exception) { warn("saving clip_meta.json failed: ${t.message}") }   // tags stay in memory; never crash the UI over them
    }

    /** Drops records whose clip no longer exists (e.g. deleted outside the app). Returns how many were removed. */
    @Synchronized fun pruneOrphans(existingNames: Set<String>): Int {
        ensure()
        val gone = map.keys.filter { it !in existingNames }
        gone.forEach { map.remove(it) }
        if (gone.isNotEmpty()) persist()
        return gone.size
    }

    @Synchronized fun get(name: String): ClipMeta { ensure(); return map[name] ?: ClipMeta() }
    @Synchronized fun snapshot(): Map<String, ClipMeta> { ensure(); return LinkedHashMap(map) }

    @Synchronized fun set(name: String, meta: ClipMeta) {
        ensure()
        val clean = meta.copy(tags = meta.tags.map(::normalizeTag).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }, note = meta.note.trim())
        if (clean.tags.isEmpty() && clean.note.isEmpty()) map.remove(name) else map[name] = clean
        persist()
    }

    /** Adds [tag] to every clip in [names] (batch tagging). */
    @Synchronized fun addTag(names: Collection<String>, tag: String) {
        ensure()
        val t = normalizeTag(tag); if (t.isEmpty()) return
        names.forEach { n ->
            val cur = map[n] ?: ClipMeta()
            if (cur.tags.none { it.equals(t, true) }) map[n] = cur.copy(tags = cur.tags + t)
        }
        persist()
    }

    @Synchronized fun rename(old: String, new: String) {
        ensure()
        if (old == new) return
        map.remove(old)?.let { map[new] = it; persist() }
    }

    @Synchronized fun remove(name: String) { ensure(); if (map.remove(name) != null) persist() }

    /** Every tag in use with how many clips carry it, most used first. */
    @Synchronized fun allTags(): List<Pair<String, Int>> {
        ensure()
        return map.values.flatMap { it.tags }.groupBy { it.lowercase() }
            .map { (_, v) -> v.first() to v.size }.sortedByDescending { it.second }
    }

    companion object {
        private val stores = HashMap<String, ClipMetaStore>()

        /** One shared instance per file, so every screen and the background savers see the same data (no stale overwrites). */
        @Synchronized fun forFile(file: File): ClipMetaStore = stores.getOrPut(file.absolutePath) { ClipMetaStore(file) }
        fun of(context: Context) = forFile(File(context.filesDir, "clip_meta.json"))
    }
}

enum class LibSort(val label: String) {
    Newest("Newest"), Oldest("Oldest"), Longest("Longest"), Shortest("Shortest"), Largest("Largest"), Smallest("Smallest")
}

data class ClipQuery(
    val text: String = "",
    val tag: String? = null,
    /** Only clips saved within this many days; null = any date. */
    val days: Int? = null,
    val sort: LibSort = LibSort.Newest,
)

object ClipSearch {
    private fun dateText(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))
    private fun durText(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

    fun matches(item: ReplayItem, meta: ClipMeta, q: ClipQuery, nowMs: Long): Boolean {
        if (q.tag != null && meta.tags.none { it.equals(q.tag, true) }) return false
        if (q.days != null && item.savedAtMs < nowMs - q.days * 86_400_000L) return false
        val words = q.text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        // Every word must hit the name, a tag, the note, the date or the duration.
        val hay = listOf(item.file.nameWithoutExtension, meta.tags.joinToString(" "), meta.note, dateText(item.savedAtMs), durText(item.durationMs))
            .joinToString("\n").lowercase()
        return words.all { it in hay }
    }

    fun apply(items: List<ReplayItem>, metaOf: (ReplayItem) -> ClipMeta, q: ClipQuery, nowMs: Long = System.currentTimeMillis()): List<ReplayItem> {
        val f = items.filter { matches(it, metaOf(it), q, nowMs) }
        return when (q.sort) {
            LibSort.Newest -> f.sortedByDescending { it.savedAtMs }
            LibSort.Oldest -> f.sortedBy { it.savedAtMs }
            LibSort.Longest -> f.sortedByDescending { it.durationMs }
            LibSort.Shortest -> f.sortedBy { it.durationMs }
            LibSort.Largest -> f.sortedByDescending { it.sizeBytes }
            LibSort.Smallest -> f.sortedBy { it.sizeBytes }
        }
    }
}
