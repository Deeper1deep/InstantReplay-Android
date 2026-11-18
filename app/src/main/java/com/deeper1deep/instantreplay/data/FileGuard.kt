package com.deeper1deep.instantreplay.data

import java.io.File

/**
 * Process-wide registry of files that are being played, edited or exported right now.
 * Deleting and the temp-file cleaner both consult it so they never remove something in use.
 */
object FileGuard {
    private val uses = HashMap<String, Int>()

    @Synchronized fun acquire(f: File) { uses.merge(f.absolutePath, 1, Int::plus) }
    @Synchronized fun release(f: File) {
        val n = (uses[f.absolutePath] ?: 0) - 1
        if (n <= 0) uses.remove(f.absolutePath) else uses[f.absolutePath] = n
    }
    @Synchronized fun inUse(f: File): Boolean = uses.containsKey(f.absolutePath)

    /** Marks [files] as in use while [block] runs. */
    inline fun <T> hold(vararg files: File, block: () -> T): T {
        files.forEach { acquire(it) }
        try { return block() } finally { files.forEach { release(it) } }
    }
}
