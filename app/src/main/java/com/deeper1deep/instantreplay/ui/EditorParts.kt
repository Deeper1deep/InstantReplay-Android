package com.deeper1deep.instantreplay.ui

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.defaultMinSize
import com.deeper1deep.instantreplay.capture.CropHandle
import com.deeper1deep.instantreplay.capture.CropMath
import com.deeper1deep.instantreplay.capture.NRect
import java.io.File

/** One button of the editor's tool bar: icon + name; the active tool gets a filled pill and its name in the accent colour. */
@Composable
internal fun ToolButton(icon: ImageVector, label: String, active: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val tint = when { !enabled -> IR.TextDim.copy(alpha = 0.4f); active -> IR.PrimaryText; else -> IR.TextSoft }
    Column(
        modifier
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) IR.Primary.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label; selected = active }
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        Text(label, color = tint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Dims everything outside [rect] and (when [interactive]) lets the user drag its corners, edges or the whole frame.
 * Positions are fractions of the displayed frame, so what is drawn is exactly what gets exported.
 * [ratio] (pixel w/h) locks the aspect while resizing; null = free crop.
 */
@Composable
internal fun CropOverlay(
    rect: NRect, interactive: Boolean, ratio: Float?, dispW: Int, dispH: Int,
    onChange: (NRect) -> Unit, onCommit: () -> Unit, modifier: Modifier = Modifier,
) {
    val curRect by rememberUpdatedState(rect)
    val curRatio by rememberUpdatedState(ratio)
    val full = rect.l <= 0f && rect.t <= 0f && rect.r >= 1f && rect.b >= 1f
    val gesture = if (!interactive) Modifier else Modifier.pointerInput(dispW, dispH) {
        var handle: CropHandle? = null
        var live = NRect.FULL
        detectDragGestures(
            onDragStart = { o ->
                live = curRect
                handle = CropMath.hitTest(live, o.x / size.width, o.y / size.height, 34.dp.toPx() / size.width, 34.dp.toPx() / size.height)
            },
            onDrag = { change, d ->
                val h = handle
                if (h != null) {
                    change.consume()
                    live = CropMath.drag(live, h, d.x / size.width, d.y / size.height, curRatio, dispW, dispH)
                    onChange(live)
                }
            },
            onDragEnd = { handle = null; onCommit() },
            onDragCancel = { handle = null; onCommit() },
        )
    }
    Canvas(modifier.fillMaxSize().then(gesture)) {
        if (full && !interactive) return@Canvas
        val w = size.width; val h = size.height
        val l = rect.l * w; val t = rect.t * h; val r = rect.r * w; val b = rect.b * h
        val dim = Color.Black.copy(alpha = 0.62f)
        drawRect(dim, Offset(0f, 0f), Size(w, t))
        drawRect(dim, Offset(0f, b), Size(w, h - b))
        drawRect(dim, Offset(0f, t), Size(l, b - t))
        drawRect(dim, Offset(r, t), Size(w - r, b - t))
        val line = if (interactive) Color.White else IR.Rec
        drawRect(line, Offset(l, t), Size(r - l, b - t), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        if (interactive) {
            val g = Color.White.copy(alpha = 0.35f)
            for (i in 1..2) {
                drawLine(g, Offset(l + (r - l) * i / 3f, t), Offset(l + (r - l) * i / 3f, b), 1.dp.toPx())
                drawLine(g, Offset(l, t + (b - t) * i / 3f), Offset(r, t + (b - t) * i / 3f), 1.dp.toPx())
            }
            val len = 20.dp.toPx(); val sw = 4.dp.toPx()
            fun corner(cx: Float, cy: Float, dx: Float, dy: Float) {
                drawLine(Color.White, Offset(cx - sw / 2 * dx, cy), Offset(cx + len * dx, cy), sw)
                drawLine(Color.White, Offset(cx, cy - sw / 2 * dy), Offset(cx, cy + len * dy), sw)
            }
            corner(l, t, 1f, 1f); corner(r, t, -1f, 1f); corner(l, b, 1f, -1f); corner(r, b, -1f, -1f)
            val m = 14.dp.toPx(); val mw = 4.dp.toPx(); val cx = (l + r) / 2; val cy = (t + b) / 2
            drawRoundRect(Color.White, Offset(cx - m, t - mw / 2), Size(2 * m, mw), CornerRadius(mw))
            drawRoundRect(Color.White, Offset(cx - m, b - mw / 2), Size(2 * m, mw), CornerRadius(mw))
            drawRoundRect(Color.White, Offset(l - mw / 2, cy - m), Size(mw, 2 * m), CornerRadius(mw))
            drawRoundRect(Color.White, Offset(r - mw / 2, cy - m), Size(mw, 2 * m), CornerRadius(mw))
        }
    }
}

/** A handful of small frames spread over the whole clip for the timeline. Blocking; call from a background thread. */
internal fun loadThumbs(file: File, durationMs: Long, count: Int = 10, heightPx: Int = 120): List<ImageBitmap> = runCatching {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(file.absolutePath)
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        var vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 16
        var vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 9
        if (rot == 90 || rot == 270) { val t = vw; vw = vh; vh = t }
        val tw = (heightPx.toLong() * vw / vh).toInt().coerceAtLeast(16)
        (0 until count).mapNotNull { i ->
            r.getScaledFrameAtTime(((i + 0.5) / count * durationMs * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, heightPx)?.asImageBitmap()
        }
    } finally { r.release() }
}.getOrDefault(emptyList())
