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

    private fun isTemp(f: File) = f.isFile && (f.name.endsWith(".tmp") || f.name.endsWith(".editing") || f.name.endsWith(".tmp.mp4"))

    fun clean(replaysDir: File, cacheDirs: List<File>, nowMs: Long = System.currentTimeMillis(), minAgeMs: Long = DEFAULT_MIN_AGE_MS): Report {
        var deleted = 0; var restored = 0; var freed = 0L
        fun old(f: File) = nowMs - f.lastModified() >= minAgeMs && !FileGuard.inUse(f)
        fun drop(f: File) { val n = f.length(); if (f.delete()) { deleted++; freed += n } }

        replaysDir.listFiles()?.forEach { f ->
            when {
                !f.isFile || !old(f) -> {}
                f.name.endsWith(".bak") -> {
                    val original = File(f.parentFile, f.name.removeSuffix(".bak"))
                    if (!original.exists()) { if (f.renameTo(original)) restored++ }   // interrupted swap: bring the original back
                    else drop(f)                                                         // swap completed, backup is stale
                }
                isTemp(f) -> drop(f)
            }
        }
        cacheDirs.forEach { dir ->
            dir.listFiles()?.forEach { f -> if (f.isFile && old(f)) drop(f) }
        }
        return Report(deleted, restored, freed)
    }
}
