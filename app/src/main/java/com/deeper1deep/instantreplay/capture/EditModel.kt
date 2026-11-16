package com.deeper1deep.instantreplay.capture

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A rectangle in fractions (0..1) of the *displayed* frame (after rotation). */
data class NRect(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
    companion object { val FULL = NRect(0f, 0f, 1f, 1f) }
}

enum class AspectMode(val label: String) { FREE("Free"), ORIGINAL("Original"), R16_9("16:9"), R9_16("9:16"), R1_1("1:1") }

enum class CropHandle { TL, T, TR, R, BR, B, BL, L, MOVE }

/** Pure crop maths (no Android classes) so preview ↔ export agreement can be unit-tested. */
object CropMath {
    /** Smallest crop side, as a fraction of the frame side. */
    const val MIN_FRAC = 0.08f

    fun displaySize(w: Int, h: Int, quarterTurns: Int): Pair<Int, Int> = if (quarterTurns % 2 == 0) w to h else h to w

    /** Pixel aspect (w/h) demanded by [mode], or null for free crop. */
    fun ratio(mode: AspectMode, dispW: Int, dispH: Int): Float? = when (mode) {
        AspectMode.FREE -> null
        AspectMode.ORIGINAL -> dispW.toFloat() / dispH
        AspectMode.R16_9 -> 16f / 9f
        AspectMode.R9_16 -> 9f / 16f
        AspectMode.R1_1 -> 1f
    }

    /** Largest centred rectangle with pixel aspect [ratio] inside the frame. */
    fun fit(ratio: Float, dispW: Int, dispH: Int): NRect {
        val kf = ratio * dispH / dispW           // width/height in fractions
        val (w, h) = if (kf >= 1f) 1f to 1f / kf else kf to 1f
        return NRect((1f - w) / 2f, (1f - h) / 2f, (1f + w) / 2f, (1f + h) / 2f)
    }

    private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

    fun move(r: NRect, dx: Float, dy: Float): NRect {
        val ndx = dx.coerceIn(-r.l, 1f - r.r); val ndy = dy.coerceIn(-r.t, 1f - r.b)
        return NRect(r.l + ndx, r.t + ndy, r.r + ndx, r.b + ndy)
    }

    /**
     * Drags [handle] by (dx, dy) (fractions of the frame). With [ratio] (pixel w/h) the aspect is kept and the
     * rectangle is resized from the opposite corner / edge; without it every edge moves independently.
     * The result always stays inside the frame and never gets smaller than [MIN_FRAC].
     */
    fun drag(r: NRect, handle: CropHandle, dx: Float, dy: Float, ratio: Float?, dispW: Int, dispH: Int): NRect {
        if (handle == CropHandle.MOVE) return move(r, dx, dy)
        val minW = MIN_FRAC; val minH = MIN_FRAC
        if (ratio == null) {
            var l = r.l; var t = r.t; var rr = r.r; var b = r.b
            when (handle) { CropHandle.TL, CropHandle.L, CropHandle.BL -> l = clamp01(l + dx).coerceAtMost(rr - minW); else -> {} }
            when (handle) { CropHandle.TR, CropHandle.R, CropHandle.BR -> rr = clamp01(rr + dx).coerceAtLeast(l + minW); else -> {} }
            when (handle) { CropHandle.TL, CropHandle.T, CropHandle.TR -> t = clamp01(t + dy).coerceAtMost(b - minH); else -> {} }
            when (handle) { CropHandle.BL, CropHandle.B, CropHandle.BR -> b = clamp01(b + dy).coerceAtLeast(t + minH); else -> {} }
            return NRect(l, t, rr, b)
        }
        val kf = ratio * dispH / dispW
        val minWl = max(minW, minH * kf)
        fun fromCorner(ax: Float, ay: Float, left: Boolean, top: Boolean, wantW: Float): NRect {
            val maxW = min(if (left) ax else 1f - ax, (if (top) ay else 1f - ay) * kf)
            val w = wantW.coerceIn(min(minWl, maxW), maxW); val h = w / kf
            return NRect(if (left) ax - w else ax, if (top) ay - h else ay, if (left) ax else ax + w, if (top) ay else ay + h)
        }
        fun fromHorizontalEdge(ax: Float, left: Boolean, wantW: Float): NRect {   // L / R edges: height follows, centred
            val cy = (r.t + r.b) / 2f
            val maxW = min(if (left) ax else 1f - ax, 2f * min(cy, 1f - cy) * kf)
            val w = wantW.coerceIn(min(minWl, maxW), maxW); val h = w / kf
            return NRect(if (left) ax - w else ax, cy - h / 2f, if (left) ax else ax + w, cy + h / 2f)
        }
        fun fromVerticalEdge(ay: Float, top: Boolean, wantH: Float): NRect {      // T / B edges: width follows, centred
            val cx = (r.l + r.r) / 2f
            val maxH = min(if (top) ay else 1f - ay, 2f * min(cx, 1f - cx) / kf)
            val h = wantH.coerceIn(min(minWl / kf, maxH), maxH); val w = h * kf
            return NRect(cx - w / 2f, if (top) ay - h else ay, cx + w / 2f, if (top) ay else ay + h)
        }
        return when (handle) {
            CropHandle.TL -> fromCorner(r.r, r.b, true, true, r.w - dx)
            CropHandle.TR -> fromCorner(r.l, r.b, false, true, r.w + dx)
            CropHandle.BL -> fromCorner(r.r, r.t, true, false, r.w - dx)
            CropHandle.BR -> fromCorner(r.l, r.t, false, false, r.w + dx)
            CropHandle.L -> fromHorizontalEdge(r.r, true, r.w - dx)
            CropHandle.R -> fromHorizontalEdge(r.l, false, r.w + dx)
            CropHandle.T -> fromVerticalEdge(r.b, true, r.h - dy)
            CropHandle.B -> fromVerticalEdge(r.t, false, r.h + dy)
            CropHandle.MOVE -> r
        }
    }

    /** Which handle a touch at (x, y) (fractions) grabs, using a hit radius [hit] (fractions of the frame's short side given per axis). */
    fun hitTest(r: NRect, x: Float, y: Float, hitX: Float, hitY: Float): CropHandle? {
        fun nearX(v: Float) = abs(x - v) <= hitX
        fun nearY(v: Float) = abs(y - v) <= hitY
        val inX = x in (r.l - hitX)..(r.r + hitX); val inY = y in (r.t - hitY)..(r.b + hitY)
        return when {
            nearX(r.l) && nearY(r.t) -> CropHandle.TL
            nearX(r.r) && nearY(r.t) -> CropHandle.TR
            nearX(r.l) && nearY(r.b) -> CropHandle.BL
            nearX(r.r) && nearY(r.b) -> CropHandle.BR
            nearY(r.t) && inX -> CropHandle.T
            nearY(r.b) && inX -> CropHandle.B
            nearX(r.l) && inY -> CropHandle.L
            nearX(r.r) && inY -> CropHandle.R
            x in r.l..r.r && y in r.t..r.b -> CropHandle.MOVE
            else -> null
        }
    }

    private fun even(v: Int) = (v / 2) * 2

    /** The exact pixel rectangle the exporter will cut. Edges snap to even pixels (video codecs need even sizes). */
    fun toPixels(r: NRect, dispW: Int, dispH: Int): CropRect {
        val maxW = even(dispW); val maxH = even(dispH)
        fun snap(f: Float, size: Int) = even((f * size).roundToInt())
        var l = snap(r.l, dispW).coerceIn(0, maxW - 2); var t = snap(r.t, dispH).coerceIn(0, maxH - 2)
        var rr = snap(r.r, dispW).coerceIn(l + 2, maxW); var b = snap(r.b, dispH).coerceIn(t + 2, maxH)
        if (rr - l < 2) { l = rr - 2 }; if (b - t < 2) { t = b - 2 }
        return CropRect(l, t, rr, b)
    }

    fun fromPixels(p: CropRect, dispW: Int, dispH: Int) = NRect(p.left.toFloat() / dispW, p.top.toFloat() / dispH, p.right.toFloat() / dispW, p.bottom.toFloat() / dispH)

    /** Snaps a rectangle to the pixel grid so what the preview shows is exactly what gets exported. */
    fun snap(r: NRect, dispW: Int, dispH: Int) = fromPixels(toPixels(r, dispW, dispH), dispW, dispH)

    fun isFull(p: CropRect, dispW: Int, dispH: Int) = p.left == 0 && p.top == 0 && p.right >= even(dispW) && p.bottom >= even(dispH)

    /** Media3 `Crop(left, right, bottom, top)` arguments (NDC, y up) for [p]; frame is dispW × dispH. */
    fun toNdc(p: CropRect, dispW: Int, dispH: Int): FloatArray = floatArrayOf(
        -1f + 2f * p.left / dispW, -1f + 2f * p.right / dispW, 1f - 2f * p.bottom / dispH, 1f - 2f * p.top / dispH,
    )

    /** Rotates a rectangle 90° clockwise along with the frame. */
    fun rotateCw(r: NRect) = NRect(1f - r.b, r.l, 1f - r.t, r.r)
    fun rotateCcw(r: NRect) = NRect(r.t, 1f - r.r, r.b, 1f - r.l)

    /** Set one edge only (the per-edge sliders): keeps the others, honours min size and bounds. */
    fun withEdge(r: NRect, edge: CropHandle, v: Float): NRect = when (edge) {
        CropHandle.L -> r.copy(l = v.coerceIn(0f, r.r - MIN_FRAC))
        CropHandle.R -> r.copy(r = v.coerceIn(r.l + MIN_FRAC, 1f))
        CropHandle.T -> r.copy(t = v.coerceIn(0f, r.b - MIN_FRAC))
        CropHandle.B -> r.copy(b = v.coerceIn(r.t + MIN_FRAC, 1f))
        else -> r
    }
}

/** Everything the user can change in the editor. Immutable so history is a list of snapshots. */
data class EditState(
    val trimStart: Long, val trimEnd: Long,
    val crop: NRect = NRect.FULL,
    val quarterTurns: Int = 0,            // clockwise, 0..3
    val aspect: AspectMode = AspectMode.FREE,
    val mute: Boolean = false,
) {
    fun needsReencode(dispW: Int, dispH: Int) = quarterTurns % 4 != 0 || !CropMath.isFull(CropMath.toPixels(crop, dispW, dispH), dispW, dispH)
}

/** Undo / redo / reset over [EditState] snapshots. Reset is itself undoable. */
class EditHistory(private val initial: EditState) {
    private val undoStack = ArrayDeque<EditState>()
    private val redoStack = ArrayDeque<EditState>()
    var current: EditState = initial
        private set
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    /** Records [s] as the new state. Returns false when nothing changed. */
    fun commit(s: EditState): Boolean {
        if (s == current) return false
        undoStack.addLast(current); if (undoStack.size > 100) undoStack.removeFirst()
        redoStack.clear(); current = s; return true
    }
    fun undo(): EditState { if (undoStack.isNotEmpty()) { redoStack.addLast(current); current = undoStack.removeLast() }; return current }
    fun redo(): EditState { if (redoStack.isNotEmpty()) { undoStack.addLast(current); current = redoStack.removeLast() }; return current }
    fun reset(): EditState { commit(initial); return current }
}
