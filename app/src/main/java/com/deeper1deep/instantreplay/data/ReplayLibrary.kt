package com.deeper1deep.instantreplay.data

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.File

internal data class CachedDuration(val size: Long, val modified: Long, val ms: Long)

data class ReplayItem(val file: File, val durationMs: Long, val sizeBytes: Long, val savedAtMs: Long)

/** Saved clips live in filesDir/replays, which the rolling-buffer pruner never touches. */
class ReplayLibrary(private val context: Context) {
    private val meta by lazy { ClipMetaStore.of(context) }
    val dir: File get() = File(context.filesDir, "replays").also { it.mkdirs() }
    val bufferDir: File get() = File(context.cacheDir, "buffer").also { it.mkdirs() }

    /** Blocking (reads durations); call from a background dispatcher. Durations are cached per file version. */
    fun list(): List<ReplayItem> {
        val files = (dir.listFiles { f -> f.isFile && f.extension == "mp4" } ?: emptyArray())
        val items = files.map { ReplayItem(it, duration(it), it.length(), it.lastModified()) }.distinctBy { it.file.name }
        durations.keys.retainAll(files.map { it.absolutePath }.toSet())
        return items.sortedByDescending { it.savedAtMs }
    }

    /** Space used by saved clips only (finished mp4 files). */
    fun totalBytes(): Long = dir.listFiles { f -> f.isFile && f.extension == "mp4" }?.sumOf { it.length() } ?: 0L

    /**
     * Removes metadata of clips that no longer exist. Call after [list] on a background thread.
     * Skips pruning entirely when the folder cannot be listed right now or the listing disagrees
     * with [items]: one failed listing must never wipe every tag and note.
     */
    fun pruneMeta(items: List<ReplayItem>): Int {
        val onDisk = dir.listFiles { f -> f.isFile && f.extension == "mp4" } ?: return 0
        if (onDisk.size != items.size) return 0
        return meta.pruneOrphans(items.map { it.file.name }.toSet())
    }

    /** Deletes every saved clip not currently in use. Returns (deleted, skippedInUse). Background thread only. */
    fun deleteAll(): Pair<Int, Int> {
        var deleted = 0; var skipped = 0
        (dir.listFiles { f -> f.isFile && f.extension == "mp4" } ?: emptyArray()).forEach { f ->
            if (FileGuard.inUse(f)) { skipped++; return@forEach }
            if (f.delete() || !f.exists()) { meta.remove(f.name); durations.remove(f.absolutePath); deleted++ }
            else skipped++
        }
        return deleted to skipped
    }

    fun rename(item: ReplayItem, newName: String): File? {
        val clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".mp4")
        if (clean.isEmpty()) return null
        val target = File(dir, "$clean.mp4")
        if (target.exists() || FileGuard.inUse(item.file)) return null
        return if (item.file.renameTo(target)) { meta.rename(item.file.name, target.name); target } else null
    }

    /** Refuses to delete a clip that is playing or being edited. A missing file still has its metadata cleaned. */
    fun delete(item: ReplayItem): Boolean {
        if (FileGuard.inUse(item.file)) return false
        val ok = item.file.delete() || !item.file.exists()
        if (ok) { meta.remove(item.file.name); durations.remove(item.file.absolutePath) }
        return ok
    }

    private val durations get() = DURATIONS

    private fun duration(f: File): Long {
        val size = f.length(); val mod = f.lastModified()
        durations[f.absolutePath]?.let { if (it.size == size && it.modified == mod) return it.ms }
        val ms = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            } finally { r.release() }
        }.getOrDefault(0L)
        if (ms > 0) durations[f.absolutePath] = CachedDuration(size, mod, ms)   // a failed read is retried next time
        return ms
    }

    private companion object { val DURATIONS = java.util.concurrent.ConcurrentHashMap<String, CachedDuration>() }
}
