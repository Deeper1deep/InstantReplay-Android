package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.deeper1deep.instantreplay.capture.ClipTrimmer
import com.deeper1deep.instantreplay.data.ClipMetaStore
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/** Picks a file name next to [base] that does not exist yet: name_edit.mp4, name_edit2.mp4 … */
internal fun uniqueEditName(dir: File, baseName: String): File {
    var f = File(dir, "${baseName}_edit.mp4"); var n = 2
    while (f.exists()) { f = File(dir, "${baseName}_edit$n.mp4"); n++ }
    return f
}

@Composable
fun EditorScreen(item: ReplayItem, onBack: () -> Unit, onSaved: (ReplayItem) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lib = remember { ReplayLibrary(ctx) }
    val metaStore = remember { ClipMetaStore.of(ctx) }
    val total = remember { item.durationMs.coerceAtLeast(1L) }
    val frame = remember { ClipTrimmer.frameMs(item.file) }

    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(Uri.fromFile(item.file))); prepare(); playWhenReady = false
        }
    }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var trimStart by remember { mutableLongStateOf(0L) }
    var trimEnd by remember { mutableLongStateOf(total) }
    var vs by remember { mutableLongStateOf(0L) }
    var ve by remember { mutableLongStateOf(total) }
    var width by remember { mutableFloatStateOf(1f) }
    var exact by remember { mutableStateOf(false) }
    val hasAudio = remember { ClipTrimmer.hasAudio(item.file) }
    var mute by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var losslessStart by remember { mutableLongStateOf(0L) }

    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying } }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    // Playhead + "play the selection only" behaviour.
    LaunchedEffect(Unit) {
        while (true) {
            pos = player.currentPosition
            if (player.isPlaying && pos >= trimEnd) { player.pause(); player.seekTo(trimStart) }
            delay(80)
        }
    }
    LaunchedEffect(trimStart) { losslessStart = withContext(Dispatchers.IO) { ClipTrimmer.keyframeAtOrBefore(item.file, trimStart) } }

    val min = 200L
    fun clampView() { val len = (ve - vs).coerceIn(1000L.coerceAtMost(total), total); vs = vs.coerceIn(0L, total - len); ve = vs + len }
    fun zoom(f: Double) { val c = pos.coerceIn(vs, ve); val len = ((ve - vs) * f).toLong().coerceIn(1000L.coerceAtMost(total), total); vs = c - len / 2; ve = vs + len; clampView() }
    fun seek(ms: Long) { player.seekTo(ms.coerceIn(0L, total)); pos = ms.coerceIn(0L, total) }
    fun step(frames: Int) { player.pause(); seek(pos + frames * frame) }

    val resultLen = (trimEnd - trimStart).coerceAtLeast(0L)
    val changed = trimStart > 0 || trimEnd < total || (mute && hasAudio)

    fun runSave(replace: Boolean) {
        if (busy) return
        busy = true; error = null; player.pause()
        scope.launch {
            val out = withContext(Dispatchers.IO) {
                val dstName = if (replace) File(lib.dir, item.file.nameWithoutExtension + ".mp4.editing") else uniqueEditName(lib.dir, item.file.nameWithoutExtension)
                val made = if (exact) ClipTrimmer.trimExact(ctx, item.file, dstName, trimStart, trimEnd, removeAudio = mute) else ClipTrimmer.trimLossless(item.file, dstName, trimStart, trimEnd, includeAudio = !mute)
                val d = made?.let { ClipTrimmer.durationMs(it) } ?: 0L
                // Never touch the original unless the new file is verified.
                if (made == null || d <= 0L || d > total + 500L) { made?.delete(); return@withContext null }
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
                    metaStore.set(made.name, metaStore.get(item.file.name))
                    made
                }
            }
            busy = false
            if (out == null) error = tr("Editing failed. Your original video was not changed.")
            else onSaved(ReplayItem(out, withContext(Dispatchers.IO) { ClipTrimmer.durationMs(out) }, out.length(), out.lastModified()))
        }
    }
    fun leave() { if (changed && !busy) confirmDiscard = true else onBack() }

    androidx.activity.compose.BackHandler { leave() }
    Page(tr("Video editor"), onBack = { leave() }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AndroidView({ PlayerView(it).apply { this.player = player; useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
                Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black))

            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) { Text(tr("ORIGINAL"), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp)); Text(fmtMs(total), style = Type.Heading) }
                Column(Modifier.weight(1f)) { Text(tr("AFTER TRIM"), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp)); Text(fmtMs(resultLen), style = Type.Heading, color = if (changed) IR.Rec else IR.Text) }
                Column(horizontalAlignment = Alignment.End) { Text(tr("PLAYHEAD"), color = IR.TextDim, style = Type.Caption.copy(fontSize = 11.sp)); Text(fmtMs(pos), style = Type.Heading, color = IR.PrimaryText) }
            }

            // ---- timeline
            val primary = IR.Primary
            Canvas(
                Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(16.dp)).background(IR.Surface).border(1.dp, IR.OutlineSoft, RoundedCornerShape(16.dp))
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
                                    1 -> { trimStart = (trimStart + dms).coerceIn(0L, trimEnd - min); seek(trimStart) }
                                    2 -> { trimEnd = (trimEnd + dms).coerceIn(trimStart + min, total); seek(trimEnd) }
                                    else -> { val len = ve - vs; vs = (vs - dms).coerceIn(0L, total - len); ve = vs + len }
                                }
                            },
                        )
                    },
            ) {
                val h = size.height; val w = size.width; val span = (ve - vs).toFloat()
                fun x(ms: Long) = (ms - vs) / span * w
                drawRect(IR.SurfaceHi, Offset(0f, 14f), Size(w, h - 28f))
                val sx = x(trimStart).coerceIn(0f, w); val ex = x(trimEnd).coerceIn(0f, w)
                drawRect(primary.copy(alpha = 0.30f), Offset(sx, 14f), Size((ex - sx).coerceAtLeast(0f), h - 28f))
                drawRect(primary, Offset(sx, 10f), Size((ex - sx).coerceAtLeast(0f), 3f)); drawRect(primary, Offset(sx, h - 13f), Size((ex - sx).coerceAtLeast(0f), 3f))
                // time ticks
                val tickMs = listOf(100L, 500L, 1000L, 5000L, 10000L, 30000L, 60000L).first { (ve - vs) / it <= 12 || it == 60000L }
                var t = (vs / tickMs) * tickMs
                while (t <= ve) { val tx = x(t); if (tx in 0f..w) drawLine(IR.Outline, Offset(tx, h - 28f), Offset(tx, h - 14f), 2f); t += tickMs }
                listOf(x(trimStart), x(trimEnd)).forEach { hx ->
                    if (hx in -20f..w + 20f) {
                        drawRoundRect(Color.White, Offset(hx - 3f, 4f), Size(6f, h - 8f), CornerRadius(3f))
                        drawCircle(primary, 12f, Offset(hx, h / 2)); drawCircle(Color.White, 5f, Offset(hx, h / 2))
                    }
                }
                val px = x(pos); if (px in 0f..w) drawLine(IR.Rec, Offset(px, 0f), Offset(px, h), 3f)
            }
            Row(Modifier.fillMaxWidth()) {
                Text(fmtMs(vs), color = IR.TextDim, style = Type.Caption, modifier = Modifier.weight(1f))
                Text(fmtMs(ve), color = IR.TextDim, style = Type.Caption)
            }

            // ---- transport + precision
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton("◀ Frame", { step(-1) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
                IRButton(if (playing) tr("Pause") else tr("Play"), {
                    if (playing) player.pause() else { if (pos >= trimEnd - 50 || pos < trimStart) seek(trimStart); player.play() }
                }, Modifier.weight(1.2f).height(48.dp), BtnKind.Primary)
                IRButton(tr("Frame ▶"), { step(1) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(tr("Set start here"), { trimStart = pos.coerceIn(0L, trimEnd - min) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
                IRButton(tr("Set end here"), { trimEnd = pos.coerceIn(trimStart + min, total) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(tr("Zoom −"), { zoom(2.0) }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
                IRButton(tr("Zoom +"), { zoom(0.5) }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
                IRButton(tr("Reset"), { trimStart = 0L; trimEnd = total; vs = 0L; ve = total }, Modifier.weight(1f).height(44.dp), BtnKind.Secondary)
            }
            NudgeCard(tr("Start"), fmtMs(trimStart)) { trimStart = (trimStart + it).coerceIn(0L, trimEnd - min); seek(trimStart) }
            NudgeCard(tr("End"), fmtMs(trimEnd)) { trimEnd = (trimEnd + it).coerceIn(trimStart + min, total); seek(trimEnd) }

            // ---- quality
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
            IRCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    ToggleRow(tr("Remove audio"), if (hasAudio) tr("Saves a silent copy. The picture is untouched.") else tr("This clip has no audio track."), mute && hasAudio) { if (hasAudio) mute = it }
                }
            }
            error?.let { Notice(it, IR.Danger) }

            IRButton(if (busy) tr("Saving…") else tr("Save as new video"), { runSave(false) }, Modifier.fillMaxWidth().height(52.dp), BtnKind.Live, enabled = !busy && changed)
            IRButton(tr("Replace original…"), { confirmReplace = true }, Modifier.fillMaxWidth().height(48.dp), BtnKind.Secondary, enabled = !busy && changed)
            IRButton(tr("Cancel — keep the original"), { leave() }, Modifier.fillMaxWidth().height(48.dp), BtnKind.Ghost, enabled = !busy)
        }
    }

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
