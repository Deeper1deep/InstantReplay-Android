package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RotateLeft
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.deeper1deep.instantreplay.capture.AspectMode
import com.deeper1deep.instantreplay.capture.ClipTrimmer
import com.deeper1deep.instantreplay.capture.CropHandle
import com.deeper1deep.instantreplay.capture.CropMath
import com.deeper1deep.instantreplay.capture.EditExporter
import com.deeper1deep.instantreplay.capture.EditHistory
import com.deeper1deep.instantreplay.capture.EditState
import com.deeper1deep.instantreplay.capture.NRect
import com.deeper1deep.instantreplay.capture.VideoInfo
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/** Picks a file name next to [base] that does not exist yet: name_edit.mp4, name_edit2.mp4 … */
internal fun uniqueEditName(dir: File, baseName: String): File {
    var f = File(dir, "${baseName}_edit.mp4"); var n = 2
    while (f.exists()) { f = File(dir, "${baseName}_edit$n.mp4"); n++ }
    return f
}

private enum class Tool { TRIM, CROP, ROTATE, ASPECT }

@Composable
fun EditorScreen(item: ReplayItem, onBack: () -> Unit, onSaved: (ReplayItem) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lib = remember { ReplayLibrary(ctx) }
    val metaStore = remember { ClipMetaStore.of(ctx) }
    val total = remember { item.durationMs.coerceAtLeast(1L) }
    val frame = remember { ClipTrimmer.frameMs(item.file) }
    val info = remember { VideoInfo.read(item.file) }
    val vw = info?.width ?: 1080; val vh = info?.height ?: 1920
    val hasAudio = remember { ClipTrimmer.hasAudio(item.file) }

    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(Uri.fromFile(item.file))); prepare(); playWhenReady = false
        }
    }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }

    // ---- edit state (live values) + undo/redo history of committed snapshots
    var trimStart by remember { mutableLongStateOf(0L) }
    var trimEnd by remember { mutableLongStateOf(total) }
    var crop by remember { mutableStateOf(NRect.FULL) }
    var quarter by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableStateOf(AspectMode.FREE) }
    var mute by remember { mutableStateOf(false) }
    val initial = remember { EditState(0L, total) }
    val history = remember { EditHistory(initial) }
    var histRev by remember { mutableIntStateOf(0) }
    fun snapshot() = EditState(trimStart, trimEnd, CropMath.snap(crop, CropMath.displaySize(vw, vh, quarter).first, CropMath.displaySize(vw, vh, quarter).second), quarter, aspect, mute && hasAudio)
    fun commit() { if (history.commit(snapshot())) histRev++ }
    fun apply(s: EditState) { trimStart = s.trimStart; trimEnd = s.trimEnd; crop = s.crop; quarter = s.quarterTurns; aspect = s.aspect; mute = s.mute; histRev++ }

    var tool by remember { mutableStateOf(Tool.TRIM) }
    var vs by remember { mutableLongStateOf(0L) }
    var ve by remember { mutableLongStateOf(total) }
    var width by remember { mutableFloatStateOf(1f) }
    var exact by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var job by remember { mutableStateOf<EditExporter.Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSave by remember { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var losslessStart by remember { mutableLongStateOf(0L) }
    var thumbs by remember { mutableStateOf<List<ImageBitmap>>(emptyList()) }

    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying } }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    LaunchedEffect(Unit) { thumbs = withContext(Dispatchers.IO) { loadThumbs(item.file, total) } }
    // Playhead + "play the selection only" behaviour.
    LaunchedEffect(Unit) {
        while (true) {
            pos = player.currentPosition
            if (player.isPlaying && pos >= trimEnd) { player.pause(); player.seekTo(trimStart) }
            delay(80)
        }
    }
    LaunchedEffect(trimStart) { losslessStart = withContext(Dispatchers.IO) { ClipTrimmer.keyframeAtOrBefore(item.file, trimStart) } }

    val minLen = 200L
    fun clampView() { val len = (ve - vs).coerceIn(1000L.coerceAtMost(total), total); vs = vs.coerceIn(0L, total - len); ve = vs + len }
    fun zoom(f: Double) { val c = pos.coerceIn(vs, ve); val len = ((ve - vs) * f).toLong().coerceIn(1000L.coerceAtMost(total), total); vs = c - len / 2; ve = vs + len; clampView() }
    fun seek(ms: Long) { player.seekTo(ms.coerceIn(0L, total)); pos = ms.coerceIn(0L, total) }
    fun step(frames: Int) { player.pause(); seek(pos + frames * frame) }

    val (dispW, dispH) = CropMath.displaySize(vw, vh, quarter)
    val cropPx = CropMath.toPixels(crop, dispW, dispH)
    val resultLen = (trimEnd - trimStart).coerceAtLeast(0L)
    val state = snapshot()
    val changed = state != initial
    val reencode = info != null && state.needsReencode(dispW, dispH)
    val undoRedoRev = histRev   // read so undo/redo availability recomposes

    fun setAspect(m: AspectMode) {
        aspect = m
        val k = CropMath.ratio(m, dispW, dispH)
        if (m == AspectMode.ORIGINAL) crop = NRect.FULL else if (k != null) crop = CropMath.snap(CropMath.fit(k, dispW, dispH), dispW, dispH)
        commit()
    }
    fun rotate(cw: Boolean) {
        crop = if (cw) CropMath.rotateCw(crop) else CropMath.rotateCcw(crop)
        quarter = ((quarter + if (cw) 1 else 3) % 4); aspect = AspectMode.FREE
        crop = CropMath.snap(crop, CropMath.displaySize(vw, vh, quarter).first, CropMath.displaySize(vw, vh, quarter).second)
        commit()
    }

    fun runSave(replace: Boolean) {
        if (busy) return
        busy = true; error = null; progress = -1; player.pause()
        val s = snapshot()
        val j = EditExporter.Job(); job = j
        scope.launch {
            com.deeper1deep.instantreplay.data.FileGuard.acquire(item.file)
            val out = try { withContext(Dispatchers.IO) {
                // Always export under a temp name: a half-written edit must never appear
                // in the library as a finished clip. Renamed after verification below.
                val finalName = if (replace) File(lib.dir, item.file.name) else uniqueEditName(lib.dir, item.file.nameWithoutExtension)
                val dstName = File(lib.dir, finalName.name + ".editing")
                val reenc = info != null && (exact || reencode)
                val made = if (reenc) EditExporter.export(ctx, item.file, dstName, s, info!!, j) { progress = it }
                else ClipTrimmer.trimLossless(item.file, dstName, s.trimStart, s.trimEnd, includeAudio = !s.mute)
                val d = made?.let { ClipTrimmer.durationMs(it) } ?: 0L
                // Never touch the original unless the new file is verified (length, and the picture shape the preview promised).
                val shapeOk = !reenc || made == null || EditExporter.matchesPlan(made, s, info!!)
                if (made == null || d <= 0L || d > total + 500L || !shapeOk) { made?.delete(); return@withContext null }
                if (replace) {
                    val keep = metaStore.get(item.file.name)
                    val target = File(lib.dir, item.file.name)
                    val bak = File(lib.dir, item.file.name + ".bak")
                    bak.delete()
                    // Swap with a rollback path: the original is only removed once the new file is in place.
                    if (!target.renameTo(bak)) { made.delete(); return@withContext null }
                    if (!made.renameTo(target)) { bak.renameTo(target); made.delete(); return@withContext null }
                    bak.delete()
                    metaStore.set(target.name, keep)
                    target
                } else {
                    if (!made.renameTo(finalName)) { made.delete(); return@withContext null }
                    metaStore.set(finalName.name, metaStore.get(item.file.name))
                    finalName
                }
            } } finally { com.deeper1deep.instantreplay.data.FileGuard.release(item.file) }
            busy = false; job = null
            if (out == null) { if (!j.cancelled.get()) error = tr("Editing failed. Your original video was not changed.") }
            else onSaved(ReplayItem(out, withContext(Dispatchers.IO) { ClipTrimmer.durationMs(out) }, out.length(), out.lastModified()))
        }
    }
    fun leave() {
        if (busy) { error = tr("Export is in progress. Wait for it to finish or cancel it first."); return }   // never walk away from a running export
        if (changed) confirmDiscard = true else onBack()
    }

    androidx.activity.compose.BackHandler { leave() }
    Page(
        tr("Video editor"), onBack = { leave() },
        actions = { IRButton(tr("Save"), { player.pause(); showSave = true }, Modifier.height(40.dp), BtnKind.Live, enabled = !busy && changed) },
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // ---- preview (as large as the screen allows, original aspect kept, crop overlay on top)
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                val dens = LocalDensity.current
                val sc = min(constraints.maxWidth / dispW.toFloat(), constraints.maxHeight / dispH.toFloat())
                val bw = with(dens) { (dispW * sc).toDp() }; val bh = with(dens) { (dispH * sc).toDp() }
                val swap = quarter % 2 == 1
                Box(Modifier.size(bw, bh).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                    AndroidView(
                        { PlayerView(it).apply { this.player = player; useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
                        Modifier.requiredSize(if (swap) bh else bw, if (swap) bw else bh).align(Alignment.Center).graphicsLayer { rotationZ = 90f * quarter },
                    )
                    CropOverlay(
                        rect = crop, interactive = tool == Tool.CROP || tool == Tool.ASPECT, ratio = CropMath.ratio(aspect, dispW, dispH),
                        dispW = dispW, dispH = dispH, onChange = { crop = it }, onCommit = { crop = CropMath.snap(crop, dispW, dispH); commit() },
                    )
                }
            }

            // ---- numbers
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(fmtMs(pos), style = Type.Heading, color = IR.PrimaryText, modifier = Modifier.weight(1f))
                Text(
                    if (reencode) "${cropPx.width}×${cropPx.height}  ·  ${fmtMs(resultLen)}" else "${fmtMs(resultLen)} / ${fmtMs(total)}",
                    style = Type.Caption, color = if (changed) IR.Rec else IR.TextDim,
                )
            }

            // ---- transport
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IRButton("", { step(-1) }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary, icon = Icons.Rounded.SkipPrevious, iconOnly = true, description = tr("Previous frame"))
                IRButton(
                    "", { if (playing) player.pause() else { if (pos >= trimEnd - 50 || pos < trimStart) seek(trimStart); player.play() } },
                    Modifier.weight(1.4f).height(44.dp), BtnKind.Primary, icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, iconOnly = true,
                    description = if (playing) tr("Pause") else tr("Play"),
                )
                IRButton("", { step(1) }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary, icon = Icons.Rounded.SkipNext, iconOnly = true, description = tr("Next frame"))
            }

            // ---- timeline with thumbnails
            val primary = IR.Primary
            Canvas(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(64.dp).clip(RoundedCornerShape(12.dp)).background(IR.Surface).border(1.dp, IR.OutlineSoft, RoundedCornerShape(12.dp))
                    .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                    .pointerInput(Unit) { detectTapGestures { o -> seek(vs + (o.x / width * (ve - vs)).toLong()) } }
                    .pointerInput(Unit) {
                        var mode = 0
                        fun xOf(ms: Long) = (ms - vs).toFloat() / (ve - vs) * width
                        detectDragGestures(
                            onDragStart = { o ->
                                val r = 36.dp.toPx(); val ds = abs(o.x - xOf(trimStart)); val de = abs(o.x - xOf(trimEnd))
                                mode = when { ds <= r && ds <= de -> 1; de <= r -> 2; else -> 3 }
                            },
                            onDrag = { ch, d ->
                                ch.consume(); val dms = (d.x / width * (ve - vs)).toLong()
                                when (mode) {
                                    1 -> { trimStart = (trimStart + dms).coerceIn(0L, trimEnd - minLen); seek(trimStart) }
                                    2 -> { trimEnd = (trimEnd + dms).coerceIn(trimStart + minLen, total); seek(trimEnd) }
                                    else -> { val len = ve - vs; vs = (vs - dms).coerceIn(0L, total - len); ve = vs + len }
                                }
                            },
                            onDragEnd = { if (mode == 1 || mode == 2) commit() },
                            onDragCancel = { if (mode == 1 || mode == 2) commit() },
                        )
                    },
            ) {
                val h = size.height; val w = size.width; val span = (ve - vs).toFloat()
                fun x(ms: Long) = (ms - vs) / span * w
                drawRect(IR.SurfaceHi)
                val n = thumbs.size
                thumbs.forEachIndexed { i, img ->
                    val x0 = x(total * i / n); val x1 = x(total * (i + 1) / n)
                    if (x1 >= 0f && x0 <= w) {
                        val sw = (x1 - x0).coerceAtLeast(1f)
                        val srcW = min(img.width.toFloat(), img.height * sw / h); val srcH = srcW * h / sw
                        drawImage(
                            img, IntOffset(((img.width - srcW) / 2).toInt(), ((img.height - srcH) / 2).toInt()), IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)),
                            IntOffset(x0.toInt(), 0), IntSize(sw.toInt() + 1, h.toInt()),
                        )
                    }
                }
                val sx = x(trimStart).coerceIn(0f, w); val ex = x(trimEnd).coerceIn(0f, w)
                drawRect(Color.Black.copy(alpha = 0.62f), Offset(0f, 0f), Size(sx, h))
                drawRect(Color.Black.copy(alpha = 0.62f), Offset(ex, 0f), Size(w - ex, h))
                drawRect(primary, Offset(sx, 0f), Size((ex - sx).coerceAtLeast(0f), 3f)); drawRect(primary, Offset(sx, h - 3f), Size((ex - sx).coerceAtLeast(0f), 3f))
                listOf(x(trimStart), x(trimEnd)).forEach { hx ->
                    if (hx in -20f..w + 20f) {
                        drawRoundRect(primary, Offset(hx - 5f, 0f), Size(10f, h), CornerRadius(5f))
                        drawRoundRect(Color.White, Offset(hx - 1.5f, h * 0.3f), Size(3f, h * 0.4f), CornerRadius(2f))
                    }
                }
                val px = x(pos); if (px in 0f..w) { drawLine(Color.White, Offset(px, 0f), Offset(px, h), 3f); drawCircle(Color.White, 6f, Offset(px, 6f)) }
            }

            // ---- tool panel (changes with the selected tool; scrolls if it does not fit)
            Column(
                Modifier.fillMaxWidth().animateContentSize().heightIn(max = 168.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                error?.let { Notice(it, IR.Danger) }
                when (tool) {
                    Tool.TRIM -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            IRButton(tr("Set start here"), { trimStart = pos.coerceIn(0L, trimEnd - minLen); commit() }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
                            IRButton(tr("Set end here"), { trimEnd = pos.coerceIn(trimStart + minLen, total); commit() }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
                            IRButton("", { zoom(2.0) }, Modifier.width44(), BtnKind.Secondary, icon = Icons.Rounded.ZoomOut, iconOnly = true, description = tr("Zoom −"))
                            IRButton("", { zoom(0.5) }, Modifier.width44(), BtnKind.Secondary, icon = Icons.Rounded.ZoomIn, iconOnly = true, description = tr("Zoom +"))
                        }
                        MiniNudge(tr("Start"), fmtMs(trimStart)) { trimStart = (trimStart + it).coerceIn(0L, trimEnd - minLen); seek(trimStart); commit() }
                        MiniNudge(tr("End"), fmtMs(trimEnd)) { trimEnd = (trimEnd + it).coerceIn(trimStart + minLen, total); seek(trimEnd); commit() }
                    }
                    Tool.CROP -> {
                        if (info == null) Notice(tr("This video's size could not be read, so it cannot be cropped."), IR.Warn)
                        else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                EdgeSlider(tr("Left"), crop.l, Modifier.weight(1f), { commit() }) { crop = CropMath.withEdge(crop, CropHandle.L, it); aspect = AspectMode.FREE }
                                EdgeSlider(tr("Right"), 1f - crop.r, Modifier.weight(1f), { commit() }) { crop = CropMath.withEdge(crop, CropHandle.R, 1f - it); aspect = AspectMode.FREE }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                EdgeSlider(tr("Top"), crop.t, Modifier.weight(1f), { commit() }) { crop = CropMath.withEdge(crop, CropHandle.T, it); aspect = AspectMode.FREE }
                                EdgeSlider(tr("Bottom"), 1f - crop.b, Modifier.weight(1f), { commit() }) { crop = CropMath.withEdge(crop, CropHandle.B, 1f - it); aspect = AspectMode.FREE }
                            }
                            Text("${cropPx.width}×${cropPx.height} px", color = IR.TextDim, style = Type.Caption)
                        }
                    }
                    Tool.ROTATE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        IRButton(tr("Rotate left"), { rotate(false) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary, icon = Icons.Rounded.RotateLeft, enabled = info != null)
                        IRButton(tr("Rotate right"), { rotate(true) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary, icon = Icons.Rounded.RotateRight, enabled = info != null)
                    }
                    Tool.ASPECT -> {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AspectMode.values().forEach { m -> IRChip(if (m == AspectMode.FREE || m == AspectMode.ORIGINAL) tr(m.label) else m.label, aspect == m) { setAspect(m) } }
                        }
                        Text(tr("The frame keeps this shape while you drag it. Nothing is stretched and no black bars are added."), color = IR.TextDim, style = Type.Caption)
                    }
                }
            }

            // ---- tool bar
            Row(Modifier.fillMaxWidth().background(IR.Surface).padding(horizontal = 6.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val m = Modifier.weight(1f)
                ToolButton(Icons.Rounded.ContentCut, tr("Trim"), tool == Tool.TRIM, modifier = m) { tool = Tool.TRIM }
                ToolButton(Icons.Rounded.Crop, tr("Crop"), tool == Tool.CROP, info != null, m) { tool = Tool.CROP }
                ToolButton(Icons.Rounded.RotateRight, tr("Rotate"), tool == Tool.ROTATE, info != null, m) { tool = Tool.ROTATE }
                ToolButton(Icons.Rounded.AspectRatio, tr("Ratio"), tool == Tool.ASPECT, info != null, m) { tool = Tool.ASPECT }
                ToolButton(Icons.AutoMirrored.Rounded.Undo, tr("Undo"), false, history.canUndo, m) { apply(history.undo()) }
                ToolButton(Icons.AutoMirrored.Rounded.Redo, tr("Redo"), false, history.canRedo, m) { apply(history.redo()) }
                ToolButton(Icons.Rounded.RestartAlt, tr("Reset"), false, changed, m) { apply(history.reset()) }
            }
        }
    }

    if (showSave) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { showSave = false },
        title = { Text(tr("Save")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (reencode) Text(tr("Cropping or rotating re-encodes the video at the source quality. The original file is never changed."), color = IR.TextDim, style = Type.Caption)
                else {
                    Text(tr("Export mode"), style = Type.Label)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IRChip(tr("Lossless (fast)"), !exact) { exact = false }
                        IRChip(tr("Frame-accurate"), exact) { exact = true }
                    }
                    Text(
                        if (exact) tr("Re-encodes the clip so the cut lands exactly on your chosen frame. Slower, with a very small quality cost.")
                        else "No re-encoding: original quality and sync. The start snaps back to the nearest keyframe (${fmtMs(losslessStart)}, ${fmtMs((trimStart - losslessStart).coerceAtLeast(0L))} earlier); the end is exact.",
                        color = IR.TextDim, style = Type.Caption,
                    )
                }
                if (hasAudio) ToggleRow(tr("Remove audio"), tr("Saves a silent copy. The picture is untouched."), mute) { mute = it; commit() }
                TextButton({ showSave = false; confirmReplace = true }) { Text(tr("Replace original…"), color = IR.Danger) }
            }
        },
        confirmButton = { TextButton({ showSave = false; runSave(false) }) { Text(tr("Save as new video"), color = IR.Rec) } },
        dismissButton = { TextButton({ showSave = false }) { Text(tr("Cancel")) } },
    )
    if (busy) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = {},
        title = { Text(tr("Saving…")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (progress in 0..100) { LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(), color = IR.Rec); Text("$progress%", color = IR.TextDim, style = Type.Caption) }
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IR.Rec)
            }
        },
        confirmButton = { TextButton({ job?.cancel() }, enabled = job != null && (exact || reencode)) { Text(tr("Cancel"), color = IR.Danger) } },
    )
    if (confirmReplace) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { confirmReplace = false },
        title = { Text(tr("Replace the original?")) },
        text = { Text(tr("The trimmed version (%s) will take the place of %s. The original is deleted only after the new file is created and checked. This can’t be undone.", fmtMs(resultLen), item.file.nameWithoutExtension)) },
        confirmButton = { TextButton({ confirmReplace = false; runSave(true) }) { Text(tr("Replace"), color = IR.Danger) } },
        dismissButton = { TextButton({ confirmReplace = false }) { Text(tr("Cancel")) } },
    )
    if (confirmDiscard) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { confirmDiscard = false },
        title = { Text(tr("Discard your edits?")) }, text = { Text(tr("The original video stays exactly as it is.")) },
        confirmButton = { TextButton({ confirmDiscard = false; onBack() }) { Text(tr("Discard"), color = IR.Danger) } },
        dismissButton = { TextButton({ confirmDiscard = false }) { Text(tr("Keep editing")) } },
    )
}

private fun Modifier.width44() = this.then(Modifier.size(44.dp))

/** One crop edge: how much of that side is cut away, 0 … 90 %. */
@Composable
private fun EdgeSlider(label: String, amount: Float, modifier: Modifier, onFinished: () -> Unit, onChange: (Float) -> Unit) {
    Column(modifier) {
        Row { Text(label, style = Type.Caption, color = IR.TextSoft, modifier = Modifier.weight(1f)); Text("${(amount * 100).toInt()}%", style = Type.Caption, color = IR.PrimaryText) }
        IRSlider(amount.coerceIn(0f, 0.9f), onChange, 0f..0.9f, Modifier.fillMaxWidth(), onFinished)
    }
}

/** Compact ±1 s / ±0.1 s buttons for fine trimming. */
@Composable
private fun MiniNudge(label: String, value: String, onNudge: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1.1f)) { Text(label, style = Type.Caption, color = IR.TextSoft); Text(value, style = Type.Label, color = IR.PrimaryText) }
        listOf("−1 s" to -1000L, "−0.1" to -100L, "+0.1" to 100L, "+1 s" to 1000L).forEach { (t, d) ->
            IRButton(t, { onNudge(d) }, Modifier.weight(1f).height(40.dp), BtnKind.Secondary)
        }
    }
}
