package com.deeper1deep.instantreplay.capture

/** One grayscale frame (row-major, 0..255) used for border analysis. */
class LumaFrame(val width: Int, val height: Int, val luma: ByteArray) {
    init { require(luma.size == width * height) }
}

/** Crop rectangle in pixels; [right] and [bottom] are exclusive. */
data class CropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * Finds the real picture area inside frames that are surrounded by black bars. Pure Kotlin (no Android classes) so it is unit-tested.
 *
 * Safety rules, in order of importance:
 * - Content is the UNION over several frames: a column/row counts as picture if it is lit enough in ANY usable frame,
 *   so a dark scene can never shrink the result (other frames re-extend it).
 * - Nearly black frames are ignored, and at least [Config.minUsableFrames] usable frames are needed.
 * - A safety margin is kept around the detected picture, and the result is aligned to even sizes outward (never cutting picture).
 * - If the two halves of the samples disagree, or nothing meaningful would be removed, the original is kept.
 */
object BorderAnalyzer {
    data class Config(
        val lumaThreshold: Int = 24,          // pixels brighter than this are "lit"
        val minLitFraction: Float = 0.02f,    // share of a column/row that must be lit to be picture
        val minFrameLitFraction: Float = 0.02f, // a frame needs this share of lit pixels to be usable at all
        val minUsableFrames: Int = 3,
        val minSideGain: Float = 0.015f,      // a side smaller than this share of the frame is left alone
        val minTotalGain: Float = 0.03f,      // total removed area must be at least this share
        val marginFraction: Float = 0.006f,
        val minContent: Float = 0.25f,        // refuse results smaller than this share of the frame (suspicious)
        val stabilityTolerance: Float = 0.04f,
    )

    sealed interface Result {
        data class Crop(val rect: CropRect, val removedFraction: Double) : Result
        data class Keep(val reason: String) : Result
    }

    fun analyze(frames: List<LumaFrame>, cfg: Config = Config()): Result {
        if (frames.isEmpty()) return Result.Keep("no frames")
        val w = frames[0].width; val h = frames[0].height
        if (frames.any { it.width != w || it.height != h }) return Result.Keep("frame sizes differ")
        if (w < 16 || h < 16) return Result.Keep("video too small")

        val usable = frames.filter { litFraction(it, cfg.lumaThreshold) >= cfg.minFrameLitFraction }
        if (usable.size < cfg.minUsableFrames) return Result.Keep("not enough bright frames to be sure")

        val raw = bounds(usable, cfg) ?: return Result.Keep("no picture found")

        if (usable.size >= 6) {
            val a = bounds(usable.filterIndexed { i, _ -> i % 2 == 0 }, cfg)
            val b = bounds(usable.filterIndexed { i, _ -> i % 2 == 1 }, cfg)
            if (a == null || b == null) return Result.Keep("unstable picture area")
            val dx = maxOf(kotlin.math.abs(a.left - b.left), kotlin.math.abs(a.right - b.right)) / w.toFloat()
            val dy = maxOf(kotlin.math.abs(a.top - b.top), kotlin.math.abs(a.bottom - b.bottom)) / h.toFloat()
            if (dx > cfg.stabilityTolerance || dy > cfg.stabilityTolerance) return Result.Keep("unstable picture area")
        }

        val mx = maxOf(2, kotlin.math.ceil(cfg.marginFraction * w).toInt())
        val my = maxOf(2, kotlin.math.ceil(cfg.marginFraction * h).toInt())
        var l = maxOf(0, raw.left - mx); var r = minOf(w, raw.right + mx)
        var t = maxOf(0, raw.top - my); var b = minOf(h, raw.bottom + my)
        if (l < cfg.minSideGain * w) l = 0
        if (w - r < cfg.minSideGain * w) r = w
        if (t < cfg.minSideGain * h) t = 0
        if (h - b < cfg.minSideGain * h) b = h

        // even sizes (encoder requirement), expanding outward so no picture is removed
        l -= l % 2; t -= t % 2
        if (r % 2 == 1 && r < w) r++
        if (b % 2 == 1 && b < h) b++
        if ((r - l) % 2 == 1) { if (l > 0) l-- else if (r < w) r++ else r-- }
        if ((b - t) % 2 == 1) { if (t > 0) t-- else if (b < h) b++ else b-- }

        val rect = CropRect(l, t, r, b)
        val removed = 1.0 - (rect.width.toDouble() * rect.height) / (w.toDouble() * h)
        if (removed < cfg.minTotalGain) return Result.Keep("no black borders")
        if (rect.width < cfg.minContent * w || rect.height < cfg.minContent * h) return Result.Keep("picture area too small to trust")
        return Result.Crop(rect, removed)
    }

    private fun litFraction(f: LumaFrame, thr: Int): Float {
        var n = 0
        for (v in f.luma) if ((v.toInt() and 0xFF) > thr) n++
        return n.toFloat() / f.luma.size
    }

    /** Union of the picture areas of [frames]; null if no column/row is lit enough. */
    private fun bounds(frames: List<LumaFrame>, cfg: Config): CropRect? {
        if (frames.isEmpty()) return null
        val w = frames[0].width; val h = frames[0].height
        val colPicture = BooleanArray(w); val rowPicture = BooleanArray(h)
        for (f in frames) {
            val cols = IntArray(w); val rows = IntArray(h)
            var i = 0
            for (y in 0 until h) for (x in 0 until w) {
                if ((f.luma[i++].toInt() and 0xFF) > cfg.lumaThreshold) { cols[x]++; rows[y]++ }
            }
            val needCol = maxOf(1, (cfg.minLitFraction * h).toInt()); val needRow = maxOf(1, (cfg.minLitFraction * w).toInt())
            for (x in 0 until w) if (cols[x] >= needCol) colPicture[x] = true
            for (y in 0 until h) if (rows[y] >= needRow) rowPicture[y] = true
        }
        val l = colPicture.indexOfFirst { it }; val r = colPicture.indexOfLast { it }
        val t = rowPicture.indexOfFirst { it }; val b = rowPicture.indexOfLast { it }
        if (l < 0 || t < 0) return null
        return CropRect(l, t, r + 1, b + 1)
    }

    /** Maps a rectangle found on a scaled-down frame back to the full-size video, rounding outward and clamping. */
    fun scaleOutward(rect: CropRect, fromW: Int, fromH: Int, toW: Int, toH: Int): CropRect {
        val sx = toW.toDouble() / fromW; val sy = toH.toDouble() / fromH
        var l = kotlin.math.floor(rect.left * sx).toInt().coerceIn(0, toW)
        var t = kotlin.math.floor(rect.top * sy).toInt().coerceIn(0, toH)
        var r = kotlin.math.ceil(rect.right * sx).toInt().coerceIn(0, toW)
        var b = kotlin.math.ceil(rect.bottom * sy).toInt().coerceIn(0, toH)
        l -= l % 2; t -= t % 2
        if (r % 2 == 1 && r < toW) r++
        if (b % 2 == 1 && b < toH) b++
        if ((r - l) % 2 == 1) { if (l > 0) l-- else if (r < toW) r++ else r-- }
        if ((b - t) % 2 == 1) { if (t > 0) t-- else if (b < toH) b++ else b-- }
        return CropRect(l, t, r, b)
    }
}
