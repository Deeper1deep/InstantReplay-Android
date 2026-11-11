package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.deeper1deep.instantreplay.capture.ClipTrimmer
import com.deeper1deep.instantreplay.capture.ExportResultUi
import com.deeper1deep.instantreplay.capture.RangeExporter
import com.deeper1deep.instantreplay.capture.ReplaySaver
import com.deeper1deep.instantreplay.capture.Segment
import com.deeper1deep.instantreplay.capture.SegmentStore
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.RecorderState
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private const val MIN_SEL_MS = 1_000L

/** m:ss.t */
internal fun fmtMs(ms: Long): String {
    val m = ms.coerceAtLeast(0)
    return "%d:%02d.%d".format(m / 60000, (m / 1000) % 60, (m % 1000) / 100)
}

/** Position relative to the newest footage, e.g. "-1:12". */
internal fun fmtAgo(msAgo: Long): String {
    val s = (msAgo.coerceAtLeast(0) + 500) / 1000
    return "-%d:%02d".format(s / 60, s % 60)
}

/** How many ms of [startMs, endMs] are covered by [segs]. */
internal fun coveredMs(segs: List<Segment>, startMs: Long, endMs: Long): Long =
    segs.sumOf { (minOf(it.endMs, endMs) - maxOf(it.startMs, startMs)).coerceAtLeast(0L) }

@Composable
fun TimelineScreen(onBack: () -> Unit, onOpenClip: (ReplayItem) -> Unit, onLibrary: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val lib = remember { ReplayLibrary(ctx) }
    val store = remember { SegmentStore(lib.bufferDir) }
    val rec by RecorderState.state.collectAsState()
    val bufferMs = prefs.bufferMinutes * 60_000L

    var segs by remember { mutableStateOf<List<Segment>>(emptyList()) }
    var domEnd by remember { mutableLongStateOf(0L) }
    fun dStart() = domEnd - bufferMs
    var vs by remember { mutableLongStateOf(0L) }
    var ve by remember { mutableLongStateOf(1L) }
    var selStart by remember { mutableLongStateOf(0L) }
    var selEnd by remember { mutableLongStateOf(0L) }
    var width by remember { mutableFloatStateOf(1f) }
    var busy by remember { mutableStateOf(false) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<ReplayItem?>(null) }

    fun resetDomain(end: Long) {
        val keepLen = if (selEnd > selStart) selEnd - selStart else 30_000L
        domEnd = end
        vs = dStart(); ve = domEnd
        selEnd = end
        selStart = (end - keepLen).coerceAtLeast(dStart())
    }

    // Poll the buffer (cheap directory listing). The axis stays frozen until the user taps Refresh, so handles
    // never slide under a finger; footage that gets pruned just turns into "expired" on the frozen axis.
    LaunchedEffect(rec.recording) {
        while (true) {
            val s = withContext(Dispatchers.IO) { store.completed() }
            segs = s
            if (domEnd == 0L && s.isNotEmpty()) resetDomain(s.last().endMs)
            delay(1000)
        }
    }

    fun clampAll() {
        selStart = selStart.coerceIn(dStart(), domEnd - MIN_SEL_MS)
        selEnd = selEnd.coerceIn(selStart + MIN_SEL_MS, domEnd)
        val len = (ve - vs).coerceIn(MIN_SEL_MS * 5, bufferMs)
        vs = vs.coerceIn(dStart(), domEnd - len); ve = vs + len
    }
    fun zoom(factor: Double) {
        val c = (selStart + selEnd) / 2
        val len = ((ve - vs) * factor).toLong().coerceIn(5_000L, bufferMs)
        vs = c - len / 2; ve = vs + len; clampAll()
    }
    fun fit() {
        val pad = ((selEnd - selStart) * 0.25).toLong().coerceAtLeast(2_000L)
        vs = selStart - pad; ve = selEnd + pad
        if (ve - vs < 5_000L) ve = vs + 5_000L
        clampAll()
    }
    fun nudge(start: Boolean, d: Long) {
        if (start) selStart = (selStart + d).coerceIn(dStart(), selEnd - MIN_SEL_MS)
        else selEnd = (selEnd + d).coerceIn(selStart + MIN_SEL_MS, domEnd)
    }

    fun doExport(toLibrary: Boolean) {
        if (busy) return
        busy = true; message = null
        scope.launch {
            val out = if (toLibrary) File(lib.dir, ReplaySaver.fileName())
            else File(ctx.cacheDir, "preview/preview_${System.currentTimeMillis()}.mp4").also { it.parentFile?.mkdirs() }
            val r = withContext(Dispatchers.IO) { RangeExporter.export(ctx, store, selStart, selEnd, out, applyCrop = toLibrary).also { if (toLibrary && it is ExportResultUi.Ok && Prefs(ctx).tagWithApp) com.deeper1deep.instantreplay.capture.AppTagger.tag(ctx, it.file, it.startMs, it.endMs) } }
            when (r) {
                is ExportResultUi.Ok -> {
                    if (toLibrary) {
                        val f = r.file
                        saved = ReplayItem(f, withContext(Dispatchers.IO) { ClipTrimmer.durationMs(f) }, f.length(), f.lastModified())
                        if (r.cutByGeometry) message = tr("The screen orientation changed inside your selection, so only the part after the change was saved.")
                        else if (r.clamped) message = tr("Part of your selection had already expired, so the saved clip is shorter.")
                    } else {
                        previewFile = r.file
                        if (r.cutByGeometry) message = tr("The screen orientation changed inside your selection, so the preview shows only the part after the change.")
                        else if (r.clamped) message = tr("Part of your selection has expired; the preview shows what is left.")
                    }
                }
                is ExportResultUi.Failed -> message = r.reason
            }
            busy = false
        }
    }

    val covered = coveredMs(segs, selStart, selEnd)
    val expiredPart = (selEnd - selStart - covered).coerceAtLeast(0L)

    Page(tr("Replay Timeline"), onBack) {
        if (!rec.recording || segs.isEmpty() || domEnd == 0L) {
            Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (!rec.recording) tr("Recording is off") else tr("Buffering…"), style = Type.Heading)
                Text(if (!rec.recording) tr("Start recording to fill the buffer, then pick any moment from it here.") else tr("The first segment is being written. This takes a few seconds."),
                    color = IR.TextDim, style = Type.Body, modifier = Modifier.padding(top = 8.dp))
            }
            return@Page
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // ---- summary
            IRCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("SELECTED"), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp, letterSpacing = 0.4.sp))
                        Text(fmtMs(selEnd - selStart), style = Type.Title.copy(fontSize = 30.sp), color = IR.Text)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${fmtAgo(domEnd - selStart)}  →  ${fmtAgo(domEnd - selEnd)}", color = IR.PrimaryText, style = Type.Label)
                        Text(tr("of %s min buffer", prefs.bufferMinutes), color = IR.TextDim, style = Type.Caption)
                    }
                }
            }

            // ---- timeline bar
            Column {
                val primary = IR.Primary; val dim = IR.SurfaceHi; val outline = IR.Outline
                Canvas(
                    Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(18.dp)).background(IR.Surface)
                        .border(1.dp, IR.OutlineSoft, RoundedCornerShape(18.dp))
                        .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(Unit) {
                            var mode = 0
                            fun xOf(ms: Long) = (ms - vs).toFloat() / (ve - vs) * width
                            detectDragGestures(
                                onDragStart = { o ->
                                    val r = 36.dp.toPx(); val ds = abs(o.x - xOf(selStart)); val de = abs(o.x - xOf(selEnd))
                                    mode = when { ds <= r && ds <= de -> 1; de <= r -> 2; else -> 3 }
                                },
                                onDrag = { ch, d ->
                                    ch.consume()
                                    val dms = (d.x / width * (ve - vs)).toLong()
                                    when (mode) {
                                        1 -> selStart = (selStart + dms).coerceIn(dStart(), selEnd - MIN_SEL_MS)
                                        2 -> selEnd = (selEnd + dms).coerceIn(selStart + MIN_SEL_MS, domEnd)
                                        else -> { val len = ve - vs; vs = (vs - dms).coerceIn(dStart(), domEnd - len); ve = vs + len }
                                    }
                                },
                            )
                        },
                ) {
                    val h = size.height; val w = size.width; val span = (ve - vs).toFloat()
                    fun x(ms: Long) = (ms - vs) / span * w
                    // expired / not-recorded background (hatched), then live segments
                    drawRect(dim, Offset(0f, 18f), Size(w, h - 36f))
                    var hx = -h
                    while (hx < w) { drawLine(outline, Offset(hx, h - 18f), Offset(hx + h, 18f), 2f); hx += 22f }
                    segs.forEach { s ->
                        val a = x(s.startMs).coerceIn(0f, w); val b = x(s.endMs).coerceIn(0f, w)
                        if (b > a) drawRect(primary.copy(alpha = 0.32f), Offset(a, 18f), Size(b - a, h - 36f))
                    }
                    // orientation / size changes
                    segs.zipWithNext().forEach { (a, b) -> if (!a.sameGeometry(b)) { val gx = x(b.startMs); if (gx in 0f..w) drawLine(Color(0xFFF5B14C), Offset(gx, 4f), Offset(gx, h - 4f), 3f) } }
                    // selection
                    val sx = x(selStart); val ex = x(selEnd)
                    drawRect(primary.copy(alpha = 0.22f), Offset(sx.coerceIn(0f, w), 18f), Size((ex.coerceIn(0f, w) - sx.coerceIn(0f, w)).coerceAtLeast(0f), h - 36f))
                    drawRect(primary, Offset(sx.coerceIn(0f, w), 14f), Size((ex.coerceIn(0f, w) - sx.coerceIn(0f, w)).coerceAtLeast(0f), 3f))
                    drawRect(primary, Offset(sx.coerceIn(0f, w), h - 17f), Size((ex.coerceIn(0f, w) - sx.coerceIn(0f, w)).coerceAtLeast(0f), 3f))
                    // handles
                    listOf(sx, ex).forEach { hx2 ->
                        if (hx2 in -20f..w + 20f) {
                            drawRoundRect(Color.White, Offset(hx2 - 3f, 6f), Size(6f, h - 12f), CornerRadius(3f))
                            drawCircle(primary, 13f, Offset(hx2, h / 2)); drawCircle(Color.White, 6f, Offset(hx2, h / 2))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(fmtAgo(domEnd - vs), color = IR.TextDim, style = Type.Caption, modifier = Modifier.weight(1f))
                    Text(fmtAgo(domEnd - (vs + ve) / 2), color = IR.TextDim, style = Type.Caption)
                    Text(fmtAgo(domEnd - ve), color = IR.TextDim, style = Type.Caption, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Legend(IR.Primary.copy(alpha = 0.5f), tr("Available"))
                    Legend(IR.Outline, tr("Expired / not recorded"))
                    if (segs.zipWithNext().any { (a, b) -> !a.sameGeometry(b) }) Legend(IR.Warn, tr("Rotation"))
                }
            }
            if (expiredPart > 500) Notice("${fmtMs(expiredPart)} of the selection has expired from the buffer. Only the available part will be saved.", IR.Warn)
            message?.let { Notice(it, IR.Warn) }

            // ---- zoom + precise controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(tr("Zoom −"), { zoom(2.0) }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Zoom +"), { zoom(0.5) }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Fit"), { fit() }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Refresh"), { segs.lastOrNull()?.let { resetDomain(it.endMs) } }, Modifier.weight(1.2f), BtnKind.Secondary)
            }
            NudgeCard(tr("Start"), fmtAgo(domEnd - selStart)) { nudge(true, it) }
            NudgeCard(tr("End"), fmtAgo(domEnd - selEnd)) { nudge(false, it) }
            Text(tr("Drag the handles, or drag the empty area to scroll. Footage keeps recording while you choose. Refresh adds newer footage."), color = IR.TextDim, style = Type.Caption)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(if (busy) tr("Working…") else tr("Preview"), { doExport(false) }, Modifier.weight(1f).height(52.dp), BtnKind.Secondary, enabled = !busy)
                IRButton(if (busy) tr("Working…") else tr("Save clip"), { doExport(true) }, Modifier.weight(1.4f).height(52.dp), BtnKind.Live, enabled = !busy, icon = Icons.Rounded.SaveAlt)
            }
        }
    }

    previewFile?.let { f ->
        val player = remember(f) { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(Uri.fromFile(f))); prepare(); playWhenReady = true; repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE } }
        DisposableEffect(f) { onDispose { player.release(); f.delete() } }
        AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = { previewFile = null },
            title = { Text(tr("Preview · %s", fmtMs(selEnd - selStart))) },
            text = { AndroidView({ PlayerView(it).apply { this.player = player; useController = true } }, Modifier.fillMaxWidth().height(380.dp)) },
            confirmButton = { TextButton({ previewFile = null; doExport(true) }) { Text(tr("Save this clip")) } },
            dismissButton = { TextButton({ previewFile = null }) { Text(tr("Close")) } },
        )
    }
    saved?.let { item ->
        AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = { saved = null },
            title = { Text(tr("Clip saved")) }, text = { Text("${item.file.nameWithoutExtension} · ${fmtDur(item.durationMs)}\nIt is in your library. Recording is still running.") },
            confirmButton = { TextButton({ saved = null; onOpenClip(item) }) { Text(tr("Edit it")) } },
            dismissButton = { Row { TextButton({ saved = null; onLibrary() }) { Text(tr("Library")) }; TextButton({ saved = null }) { Text(tr("Done")) } } },
        )
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(label, color = IR.TextDim, style = Type.Caption)
    }
}

@Composable
internal fun NudgeCard(label: String, value: String, onNudge: (Long) -> Unit) {
    IRCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = Type.Label, modifier = Modifier.weight(1f))
                Text(value, color = IR.PrimaryText, style = Type.Label)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf("−1 s" to -1000L, "−0.1" to -100L, "+0.1" to 100L, "+1 s" to 1000L).forEach { (t, d) ->
                    IRButton(t, { onNudge(d) }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
                }
            }
        }
    }
}
