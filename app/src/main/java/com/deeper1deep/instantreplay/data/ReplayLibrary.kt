package com.deeper1deep.instantreplay.data

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.File

data class ReplayItem(val file: File, val durationMs: Long, val sizeBytes: Long, val savedAtMs: Long)

/** Saved clips live in filesDir/replays, which the rolling-buffer pruner never touches. */
class ReplayLibrary(private val context: Context) {
    private val meta by lazy { ClipMetaStore.of(context) }
    val dir: File get() = File(context.filesDir, "replays").also { it.mkdirs() }
    val bufferDir: File get() = File(context.cacheDir, "buffer").also { it.mkdirs() }

    fun list(): List<ReplayItem> =
        (dir.listFiles { f -> f.extension == "mp4" } ?: emptyArray())
            .map { ReplayItem(it, duration(it), it.length(), it.lastModified()) }
            .sortedByDescending { it.savedAtMs }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun rename(item: ReplayItem, newName: String): File? {
        val clean = newName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".mp4")
        if (clean.isEmpty()) return null
        val target = File(dir, "$clean.mp4")
        if (target.exists()) return null
        return if (item.file.renameTo(target)) { meta.rename(item.file.name, target.name); target } else null
    }

    fun delete(item: ReplayItem): Boolean = item.file.delete().also { if (it) meta.remove(item.file.name) }

    private fun duration(f: File): Long = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } finally { r.release() }
    }.getOrDefault(0L)
}
