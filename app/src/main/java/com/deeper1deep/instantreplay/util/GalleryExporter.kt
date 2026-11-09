package com.deeper1deep.instantreplay.util

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File

/** Copies a saved clip into the shared Movies/Instant Replay folder so it appears in Gallery (no permission needed on Android 10+). */
object GalleryExporter {
    private const val FOLDER = "Movies/Instant Replay"

    enum class Result { COPIED, ALREADY_THERE, FAILED }

    fun export(context: Context, file: File): Result {
        if (!file.exists()) return Result.FAILED
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        runCatching {
            resolver.query(collection, arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME}=? AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf(file.name, "$FOLDER%"), null)?.use { if (it.moveToFirst()) return Result.ALREADY_THERE }
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return Result.FAILED
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("no output stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            AppLog.i("Gallery", "exported ${file.name}")
            Result.COPIED
        } catch (t: Throwable) {
            AppLog.w("Gallery", "export failed for ${file.name}", t)
            runCatching { resolver.delete(uri, null, null) }
            Result.FAILED
        }
    }
}
