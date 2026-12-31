package com.deeper1deep.instantreplay.data

import java.io.File

/**
 * Removes leftovers of interrupted work: preview/border caches, half-written `.tmp`, `.editing` and `.bak` files.
 * Never touches a finished clip, a file in [FileGuard], or anything younger than [minAgeMs] (it may still be written).
 *
 * A `.bak` is the *original* of an interrupted replace-swap: if the real clip is missing the backup is restored
 * instead of deleted, so an edit that was cut short can never lose the video.
 */
object TempCleaner {
    const val DEFAULT_MIN_AGE_MS = 60L * 60_000L

    class Report(val deleted: Int, val restored: Int, val freedBytes: Long)

    // Only the exact suffixes this app writes for in-progress work. A user clip that merely
    // ends in .tmp.mp4 (e.g. renamed "foo.tmp") is a finished clip and must never be cleaned.
    private fun isTemp(f: File) = f.isFile && (f.name.endsWith(".mp4.tmp") || f.name.endsWith(".mp4.editing") ||
        f.name.endsWith(".crop.tmp.mp4") || f.name.endsWith(".merge.tmp.mp4"))

    fun clean(replaysDir: File, cacheDirs: List<File>, nowMs: Long = System.currentTimeMillis(), minAgeMs: Long = DEFAULT_MIN_AGE_MS): Report {
        var deleted = 0; var restored = 0; var freed = 0L
        fun old(f: File) = nowMs - f.lastModified() >= minAgeMs && !FileGuard.inUse(f)
        fun drop(f: File) { val n = f.length(); if (f.delete()) { deleted++; freed += n } }

        // A .bak whose clip is missing is restored immediately, whatever its age: the clip
        // must not stay invisible for an hour after an interrupted swap. FileGuard still
        // protects a swap that is genuinely running right now.
        fun restoreBak(bak: File, original: File): Boolean {
            if (FileGuard.inUse(bak) || FileGuard.inUse(original)) return false
            original.parentFile?.mkdirs()
            if (bak.renameTo(original)) return true
            return runCatching { bak.copyTo(original, overwrite = false); bak.delete(); true }.getOrDefault(false)
        }
        replaysDir.listFiles()?.forEach { f ->
            when {
                !f.isFile -> {}
                f.name.endsWith(".bak") -> {
                    val original = File(f.parentFile, f.name.removeSuffix(".bak"))
                    if (!original.exists()) { if (restoreBak(f, original)) restored++ }  // interrupted swap: bring the original back
                    else if (old(f)) drop(f)                                              // swap completed, backup is stale
                }
                old(f) && isTemp(f) -> drop(f)
            }
        }
        cacheDirs.forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                if (f.name.endsWith(".bak")) {
                    // Legacy border-crop backups lived in cache, where the system could purge
                    // the only copy of a clip. Restore into the library instead of deleting.
                    val original = File(replaysDir, f.name.removeSuffix(".bak"))
                    if (!original.exists()) { if (restoreBak(f, original)) restored++ }
                    else if (old(f)) drop(f)
                } else if (old(f)) drop(f)
            }
        }
        return Report(deleted, restored, freed)
    }
}
