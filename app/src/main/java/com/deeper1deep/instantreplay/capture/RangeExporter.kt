package com.deeper1deep.instantreplay.capture

import android.content.Context
import android.os.Build
import com.deeper1deep.instantreplay.data.Prefs
import java.io.File

/** Outcome of exporting a time range of the rolling buffer. */
sealed interface ExportResultUi {
    data class Ok(val file: File, val startMs: Long, val endMs: Long, val clamped: Boolean, val cutByGeometry: Boolean = false) : ExportResultUi
    data class Failed(val reason: String) : ExportResultUi
}

/**
 * Exports an arbitrary [startMs, endMs] (wall-clock) range of the live buffer. Only the segments that
 * overlap the range are touched, they are locked so the pruner cannot delete them mid-save, and the
 * result is a lossless remux (no re-encode), so A/V sync is preserved.
 * Safe to call from a background thread while recording continues.
 */
object RangeExporter {
    fun export(context: Context, store: SegmentStore, startMs: Long, endMs: Long, out: File, applyCrop: Boolean): ExportResultUi {
        var attempt = 0
        while (attempt < 2) {
            attempt++
            val rp = ReplayPlanner.planRange(store.completed(), startMs, endMs)
                ?: return ExportResultUi.Failed("That part of the buffer has already expired.")
            store.lock(rp.plan.segments)
            try {
                // A segment may have been pruned between listing and locking; re-plan once if so.
                if (rp.plan.segments.any { !it.file.exists() }) continue
                var file = ReplaySaver.save(rp.plan, out)
                    ?: return ExportResultUi.Failed("No data could be written.")
                if (applyCrop) file = cropIfNeeded(context, file, portrait = rp.plan.segments.last().let { if (it.width > 0) it.height >= it.width else null })
                return ExportResultUi.Ok(file, rp.actualStartMs, rp.actualEndMs, rp.clamped, rp.cutByGeometry)
            } catch (t: Throwable) {
                out.delete()
                return ExportResultUi.Failed(t.message ?: "Unknown error")
            } finally {
                store.unlock(rp.plan.segments)
            }
        }
        return ExportResultUi.Failed("The buffer changed while saving. Try again.")
    }

    /**
     * Status-bar crop (full-screen capture only). Skipped for landscape clips: there the band is not a fixed
     * top strip of the frame, and cropping would remove real content. [portrait] null = unknown (assume portrait).
     */
    fun cropIfNeeded(context: Context, file: File, portrait: Boolean?): File {
        val prefs = Prefs(context)
        var result = file
        val single = Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture
        if (prefs.cropStatusBar && !single && portrait != false) {
            val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            val sb = if (id > 0) context.resources.getDimensionPixelSize(id) else 0
            val real = DisplayGeometry.real(context)
            val portraitHeight = maxOf(real.widthPixels, real.heightPixels)
            result = StatusBarCropper.crop(context, result, sb, portraitHeight) ?: result
        }
        if (prefs.autoCropBlackBorders) {
            result = BlackBorderCropper.crop(context, result) ?: result
        }
        return result
    }
}
