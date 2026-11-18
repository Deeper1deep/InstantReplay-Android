package com.deeper1deep.instantreplay.ui

import com.deeper1deep.instantreplay.i18n.tr

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.media3.common.Player
import com.deeper1deep.instantreplay.capture.PreviewPlan
import com.deeper1deep.instantreplay.capture.PlayItem
import com.deeper1deep.instantreplay.capture.ThumbnailCache
import com.deeper1deep.instantreplay.capture.TimelineMath
import com.deeper1deep.instantreplay.capture.ZoneKind
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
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

private fun PlayItem.toMediaItem(): MediaItem = MediaItem.Builder()
    .setUri(Uri.fromFile(segment.file))
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clipStartMs).apply { clipEndMs?.let { setEndPositionMs(it) } }.build(),
    ).build()

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun TimelineScreen(onBack: () -> Unit, onOpenClip: (ReplayItem) -> Unit, onLibrary: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val lib = remember { ReplayLibrary(ctx) }
    val store = remember { SegmentStore(lib.bufferDir) }
    val rec by RecorderState.state.collectAsState()
    val bufferMs = prefs.bufferMinutes * 60_000L
    val dens = LocalDensity.current

    var segs by remember { mutableStateOf<List<Segment>>(emptyList()) }
    var live by remember { mutableStateOf<Pair<Long, Long>?>(null) }     // segment being written: start, bytes so far
    var domEnd by remember { mutableLongStateOf(0L) }
    fun dStart() = domEnd - bufferMs
    var vs by remember { mutableLongStateOf(0L) }
    var ve by remember { mutableLongStateOf(1L) }
    var selStart by remember { mutableLongStateOf(0L) }
    var selEnd by remember { mutableLongStateOf(0L) }
    var head by remember { mutableLongStateOf(0L) }                       // playhead, wall-clock ms
    var playing by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    var width by remember { mutableFloatStateOf(1f) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<ReplayItem?>(null) }
    var thumbTick by remember { mutableIntStateOf(0) }
    var thumbsLoading by remember { mutableStateOf(false) }
    var frameBmp by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var frameNote by remember { mutableStateOf<String?>(null) }
    var planStart by remember { mutableLongStateOf(0L) }
    var planEnd by remember { mutableLongStateOf(0L) }

    fun resetDomain(end: Long) {
        val keepLen = if (selEnd > selStart) selEnd - selStart else 30_000L
        domEnd = end
        vs = dStart(); ve = domEnd
        selEnd = end
        selStart = (end - keepLen).coerceAtLeast(dStart())
        head = selStart
    }

    // Poll the buffer (cheap directory listing). The axis stays frozen until the user taps Refresh, so handles
    // never slide under a finger; footage that gets pruned just turns into "expired" on the frozen axis.
    LaunchedEffect(rec.recording) {
        while (true) {
            val (s, l) = withContext(Dispatchers.IO) { store.completed() to store.inProgress() }
            segs = s; live = l
            if (domEnd == 0L && s.isNotEmpty()) resetDomain(s.last().endMs)
            delay(1000)
        }
    }

    fun clampAll() {
        selStart = TimelineMath.clampStart(selStart, selEnd, MIN_SEL_MS, dStart())
        selEnd = TimelineMath.clampEnd(selEnd, selStart, MIN_SEL_MS, domEnd)
        TimelineMath.clampWindow(vs, ve, MIN_SEL_MS * 5, dStart(), domEnd).let { vs = it.first; ve = it.second }
        head = head.coerceIn(dStart(), domEnd)
    }
    fun zoom(factor: Double) {
        val anchor = if (head in vs..ve) head else (selStart + selEnd) / 2     // zoom around the playhead when it is visible
        TimelineMath.zoomAround(vs, ve, anchor, factor, 5_000L, dStart(), domEnd).let { vs = it.first; ve = it.second }
    }
    fun fitSel() { TimelineMath.fitSelection(selStart, selEnd, 5_000L, dStart(), domEnd).let { vs = it.first; ve = it.second } }
    fun fitBuffer() { vs = dStart(); ve = domEnd }
    fun nudge(start: Boolean, d: Long) {
        if (start) selStart = TimelineMath.clampStart(selStart + d, selEnd, MIN_SEL_MS, dStart()) else selEnd = TimelineMath.clampEnd(selEnd + d, selStart, MIN_SEL_MS, domEnd)
    }

    // ---- preview player: plays the very segments a save would use, in this screen, without exporting anything
    val player = remember { ExoPlayer.Builder(ctx).build().apply { playWhenReady = false } }
    val lockHolder = remember { arrayOf<List<Segment>>(emptyList()) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { player.pause(); player.seekTo(0, 0) } }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release(); store.unlock(lockHolder[0]); lockHolder[0] = emptyList(); ThumbnailCache.clear() }
    }
    // The player follows the selection a moment after the handles stop moving.
    LaunchedEffect(selStart, selEnd) { delay(350); planStart = selStart; planEnd = selEnd }
    val plan: PreviewPlan? = remember(planStart, planEnd, segs) { if (planEnd > planStart) TimelineMath.previewPlan(segs, planStart, planEnd) else null }
    LaunchedEffect(plan) {
        player.pause()
        store.unlock(lockHolder[0]); lockHolder[0] = emptyList()
        val p = plan ?: run { player.clearMediaItems(); return@LaunchedEffect }
        val segsUsed = p.items.map { it.segment }
        store.lock(segsUsed); lockHolder[0] = segsUsed                    // the pruner cannot delete what is being previewed
        player.setMediaItems(p.items.map { it.toMediaItem() }, true)
        player.prepare()
        p.locate(head)?.let { (i, pos) -> player.seekTo(i, pos) }
    }
    LaunchedEffect(plan) {
        while (true) {
            val p = plan
            if (p != null && player.isPlaying) head = p.wallOf(player.currentMediaItemIndex, player.currentPosition)
            delay(50)
        }
    }

    fun scrubTo(wall: Long) {
        scrubbing = true; if (player.isPlaying) player.pause()
        head = wall.coerceIn(dStart(), domEnd)
    }
    fun endScrub() {
        scrubbing = false
        plan?.locate(head)?.let { (i, pos) -> player.seekTo(i, pos) }
    }
    fun togglePlay() {
        val p = plan ?: return
        if (player.isPlaying) { player.pause(); return }
        scrubbing = false
        val at = p.locate(head)
        if (at == null || head >= p.endMs - 100) player.seekTo(0, 0) else player.seekTo(at.first, at.second)
        player.play()
    }

    val zones = remember(segs, domEnd) { if (domEnd > 0) TimelineMath.coverage(segs, domEnd - bufferMs, domEnd) else emptyList() }
    val outsidePlan = plan == null || head < plan.startMs || head > plan.endMs
    val showFrame = !playing && (scrubbing || outsidePlan)
    // A frame for the scrubbed moment: read from the finished segment file, debounced, never an export.
    LaunchedEffect(head, showFrame) {
        if (!showFrame) { frameNote = null; return@LaunchedEffect }
        delay(60)
        val seg = TimelineMath.segmentAt(segs, head)
        if (seg == null) {
            frameBmp = null
            frameNote = when (TimelineMath.zoneAt(zones, head)) {
                ZoneKind.EXPIRED -> tr("This moment has already left the buffer.")
                ZoneKind.GAP -> tr("Nothing was recorded at this moment.")
                else -> tr("This part is still being written. Tap Refresh to include it.")
            }
        } else {
            val b = withContext(Dispatchers.IO) { ThumbnailCache.frame(store, seg, head) }
            frameBmp = b; frameNote = if (b == null) tr("This frame could not be read.") else null
        }
    }

    // Filmstrip thumbnails: extracted only once the window stops moving, a few at a time, cached.
    val slotCount = remember(width) { (width / with(dens) { 54.dp.toPx() }).toInt().coerceIn(4, 24) }
    LaunchedEffect(slotCount) {
        snapshotFlow { Triple(vs, ve, segs.size) }.debounce(220).collectLatest { (a, b, _) ->
            if (ve <= vs) return@collectLatest
            thumbsLoading = true
            try {
                for (t in TimelineMath.thumbTimes(a, b, slotCount)) {
                    ensureActive()
                    val seg = TimelineMath.segmentAt(segs, t) ?: continue
                    if (ThumbnailCache.peek(TimelineMath.thumbKey(seg, t)) != null) continue
                    withContext(Dispatchers.IO) { ThumbnailCache.load(store, seg, t) }
                    thumbTick++
                }
            } finally { thumbsLoading = false }
        }
    }

    fun doExport() {
        if (busy) return
        busy = true; message = null
        scope.launch {
            val out = File(lib.dir, ReplaySaver.fileName())
            val r = withContext(Dispatchers.IO) { RangeExporter.export(ctx, store, selStart, selEnd, out, applyCrop = true).also { if (it is ExportResultUi.Ok && Prefs(ctx).tagWithApp) com.deeper1deep.instantreplay.capture.AppTagger.tag(ctx, it.file, it.startMs, it.endMs) } }
            when (r) {
                is ExportResultUi.Ok -> {
                    val f = r.file
                    saved = ReplayItem(f, withContext(Dispatchers.IO) { ClipTrimmer.durationMs(f) }, f.length(), f.lastModified())
                    if (r.cutByGeometry) message = tr("The screen orientation changed inside your selection, so only the part after the change was saved.")
                    else if (r.clamped) message = tr("Part of your selection had already expired, so the saved clip is shorter.")
                }
                is ExportResultUi.Failed -> message = tr(r.reason)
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
            // ---- real preview (same footage a save would contain)
            Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
                if (plan != null) AndroidView({ PlayerView(it).apply { this.player = player; useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK) } }, Modifier.fillMaxSize())
                if (showFrame) {
                    frameBmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    if (frameBmp == null) Box(Modifier.fillMaxSize().background(IR.Surface))
                }
                val note = when {
                    plan == null && frameNote == null -> tr("Nothing left to preview in this selection.")
                    showFrame -> frameNote
                    else -> null
                }
                note?.let { Text(it, color = IR.TextSoft, style = Type.Body, modifier = Modifier.padding(24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
            // ---- transport
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IRButton("", { scrubTo(head - 1000); endScrub() }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary, icon = Icons.Rounded.SkipPrevious, iconOnly = true, description = tr("Back 1 s"))
                IRButton("", { togglePlay() }, Modifier.weight(1.4f).height(48.dp), BtnKind.Primary, enabled = plan != null, icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, iconOnly = true, description = if (playing) tr("Pause") else tr("Play"))
                IRButton("", { scrubTo(head + 1000); endScrub() }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary, icon = Icons.Rounded.SkipNext, iconOnly = true, description = tr("Forward 1 s"))
            }
            Row(Modifier.fillMaxWidth()) {
                Text(fmtAgo(domEnd - head), style = Type.Heading, color = IR.PrimaryText, modifier = Modifier.weight(1f))
                Text(
                    if (head in selStart..selEnd) tr("%s into your selection", fmtMs(head - selStart)) else tr("Outside your selection"),
                    style = Type.Caption, color = IR.TextDim,
                )
            }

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

            // ---- filmstrip timeline (always left-to-right: time flows the same way in every language)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column {
                    val primary = IR.Primary; val dim = IR.SurfaceHi; val outline = IR.Outline; val warn = IR.Warn; val recColor = IR.Rec
                    Canvas(
                        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(16.dp)).background(IR.Surface)
                            .border(1.dp, IR.OutlineSoft, RoundedCornerShape(16.dp))
                            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                            .pointerInput(Unit) { detectTapGestures { o -> scrubTo(vs + (o.x / width * (ve - vs)).toLong()); endScrub() } }
                            .pointerInput(Unit) {
                                var mode = 0
                                fun xOf(ms: Long) = (ms - vs).toFloat() / (ve - vs) * width
                                detectDragGestures(
                                    onDragStart = { o ->
                                        val rh = 36.dp.toPx(); val rp = 28.dp.toPx()
                                        val ds = abs(o.x - xOf(selStart)); val de = abs(o.x - xOf(selEnd)); val dp = abs(o.x - xOf(head))
                                        mode = when {
                                            ds <= rh && ds <= de -> 1                      // start handle
                                            de <= rh -> 2                                  // end handle
                                            dp <= rp -> 4                                  // playhead
                                            o.x in xOf(selStart)..xOf(selEnd) -> 5         // inside the selection: move it as a whole
                                            else -> 3                                      // empty area: scroll the view
                                        }
                                        if (mode == 4) scrubTo(head)
                                    },
                                    onDrag = { ch, d ->
                                        ch.consume()
                                        val dms = (d.x / width * (ve - vs)).toLong()
                                        when (mode) {
                                            1 -> { selStart = TimelineMath.clampStart(selStart + dms, selEnd, MIN_SEL_MS, dStart()); scrubTo(selStart) }
                                            2 -> { selEnd = TimelineMath.clampEnd(selEnd + dms, selStart, MIN_SEL_MS, domEnd); scrubTo(selEnd) }
                                            4 -> scrubTo(head + dms)
                                            5 -> TimelineMath.moveSelection(selStart, selEnd, dms, dStart(), domEnd).let { selStart = it.first; selEnd = it.second }
                                            else -> TimelineMath.clampWindow(vs - dms, ve - dms, 5_000L, dStart(), domEnd).let { vs = it.first; ve = it.second }
                                        }
                                    },
                                    onDragEnd = { if (mode == 1 || mode == 2 || mode == 4) endScrub() },
                                    onDragCancel = { if (mode == 1 || mode == 2 || mode == 4) endScrub() },
                                )
                            },
                    ) {
                        @Suppress("UNUSED_VARIABLE") val redraw = thumbTick                    // invalidate when a thumbnail arrives
                        val h = size.height; val w = size.width; val span = (ve - vs).toFloat()
                        fun x(ms: Long) = (ms - vs) / span * w
                        val top = 14f; val bot = h - 14f
                        drawRect(dim, Offset(0f, top), Size(w, bot - top))
                        // 1) real thumbnails; a slot without one is drawn as "loading", never as a fake picture
                        val times = TimelineMath.thumbTimes(vs, ve, slotCount)
                        times.forEachIndexed { i, t ->
                            val seg = TimelineMath.segmentAt(segs, t) ?: return@forEachIndexed
                            val bmp = ThumbnailCache.peek(TimelineMath.thumbKey(seg, t))
                            val x0 = w * i / slotCount; val x1 = w * (i + 1) / slotCount; val sw = x1 - x0
                            if (bmp != null) {
                                val sh = bot - top
                                val srcW = minOf(bmp.width.toFloat(), bmp.height * sw / sh); val srcH = srcW * sh / sw
                                drawImage(bmp.asImageBitmap(), IntOffset(((bmp.width - srcW) / 2).toInt(), ((bmp.height - srcH) / 2).toInt()),
                                    IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)), IntOffset(x0.toInt(), top.toInt()), IntSize(sw.toInt() + 1, sh.toInt()))
                            } else drawLine(outline, Offset(x0 + 4f, (top + bot) / 2), Offset(x1 - 4f, (top + bot) / 2), 2f)
                        }
                        // 2) zones that are not available: each has its own pattern as well as its own colour
                        zones.forEach { z ->
                            val a = x(z.startMs).coerceIn(0f, w); val b = x(z.endMs).coerceIn(0f, w)
                            if (b <= a || z.kind == ZoneKind.AVAILABLE) return@forEach
                            drawRect(dim, Offset(a, top), Size(b - a, bot - top))
                            var px = a - (bot - top)
                            while (px < b) {
                                if (z.kind == ZoneKind.EXPIRED) drawLine(outline, Offset(px.coerceIn(a, b), bot), Offset((px + (bot - top)).coerceIn(a, b), top), 2f)   // diagonal
                                else drawLine(warn.copy(alpha = 0.8f), Offset(px.coerceIn(a, b), top), Offset(px.coerceIn(a, b), bot), 2f)                                // vertical bars
                                px += 16f
                            }
                        }
                        // 3) rotation / size changes
                        segs.zipWithNext().forEach { (a, b) -> if (!a.sameGeometry(b)) { val gx = x(b.startMs); if (gx in 0f..w) {
                            drawLine(Color(0xFFF5B14C), Offset(gx, 2f), Offset(gx, h - 2f), 3f)
                            val tri = Path().apply { moveTo(gx - 8f, 0f); lineTo(gx + 8f, 0f); lineTo(gx, 12f); close() }
                            drawPath(tri, Color(0xFFF5B14C))
                        } } }
                        // 4) live edge: the segment being written is not playable yet
                        if (live != null && x(domEnd) < w - 1f) { /* newer footage exists beyond the frozen edge; shown by the chip below */ }
                        if (ve >= domEnd - 200) {
                            var ly = top + 4f
                            while (ly < bot - 4f) { drawCircle(recColor, 3f, Offset(w - 8f, ly)); ly += 12f }
                        }
                        // 5) selection
                        val sx = x(selStart).coerceIn(0f, w); val ex = x(selEnd).coerceIn(0f, w)
                        drawRect(Color.Black.copy(alpha = 0.5f), Offset(0f, top), Size(sx, bot - top)); drawRect(Color.Black.copy(alpha = 0.5f), Offset(ex, top), Size(w - ex, bot - top))
                        drawRect(primary, Offset(sx, top - 4f), Size((ex - sx).coerceAtLeast(0f), 4f)); drawRect(primary, Offset(sx, bot), Size((ex - sx).coerceAtLeast(0f), 4f))
                        listOf(x(selStart), x(selEnd)).forEach { hx ->
                            if (hx in -20f..w + 20f) {
                                drawRoundRect(primary, Offset(hx - 9f, 2f), Size(18f, h - 4f), CornerRadius(9f))
                                drawRoundRect(Color.White, Offset(hx - 1.5f, h * 0.3f), Size(3f, h * 0.4f), CornerRadius(2f))
                            }
                        }
                        // 6) playhead: a white line with a round head, different from the selection handles
                        val px = x(head)
                        if (px in 0f..w) { drawLine(Color.White, Offset(px, 0f), Offset(px, h), 4f); drawCircle(Color.White, 9f, Offset(px, 9f)); drawCircle(primary, 4f, Offset(px, 9f)) }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text(fmtAgo(domEnd - vs), color = IR.TextDim, style = Type.Caption, modifier = Modifier.weight(1f))
                        Text(fmtAgo(domEnd - (vs + ve) / 2), color = IR.TextDim, style = Type.Caption)
                        Text(fmtAgo(domEnd - ve), color = IR.TextDim, style = Type.Caption, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                LegendSwatch(0, tr("Available")); LegendSwatch(1, tr("Left the buffer")); LegendSwatch(2, tr("No data"))
                if (segs.zipWithNext().any { (a, b) -> !a.sameGeometry(b) }) LegendSwatch(3, tr("Rotation"))
            }
            if (thumbsLoading) Text(tr("Loading thumbnails…"), color = IR.TextDim, style = Type.Caption)
            // current segment + newer footage (the axis stays still until Refresh)
            val newer = (segs.last().endMs - domEnd).coerceAtLeast(0L)
            if (rec.recording) Text(
                (live?.let { tr("● Recording a segment now (%s so far). It can be used once it is finished.", fmtMs(((System.currentTimeMillis() - it.first)).coerceAtLeast(0L))) } ?: tr("● Recording")) +
                    if (newer > 1000) "  " + tr("Newer footage available: +%s", fmtMs(newer)) else "",
                color = IR.Rec, style = Type.Caption,
            )
            if (expiredPart > 500) Notice("${fmtMs(expiredPart)} of the selection has expired from the buffer. Only the available part will be saved.", IR.Warn)
            plan?.takeIf { it.cutByGeometry }?.let { Notice(tr("The screen orientation changes inside your selection. The preview and the saved clip contain only the part after the change."), IR.Warn) }
            val statusCrop = prefs.cropStatusBar && !(android.os.Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture)
            if (statusCrop || prefs.autoCropBorders) Notice(tr("After saving, the clip is also cropped as set in Settings (status bar / black borders), so it can be slightly smaller than this preview."), IR.Warn)
            message?.let { Notice(it, IR.Warn) }

            // ---- zoom + precise controls
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(tr("Zoom −"), { zoom(2.0) }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Zoom +"), { zoom(0.5) }, Modifier.weight(1f), BtnKind.Secondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                IRButton(tr("Fit selection"), { fitSel() }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Fit buffer"), { fitBuffer() }, Modifier.weight(1f), BtnKind.Secondary)
                IRButton(tr("Refresh"), { segs.lastOrNull()?.let { resetDomain(it.endMs) } }, Modifier.weight(1f), BtnKind.Secondary)
            }
            NudgeCard(tr("Start"), fmtAgo(domEnd - selStart)) { nudge(true, it); scrubTo(selStart); endScrub() }
            NudgeCard(tr("End"), fmtAgo(domEnd - selEnd)) { nudge(false, it); scrubTo(selEnd); endScrub() }
            Text(tr("Drag the white playhead to look at any moment. Drag the handles to set the start and end, drag inside the selection to move it, or drag the empty area to scroll. Footage keeps recording while you choose; Refresh adds newer footage."), color = IR.TextDim, style = Type.Caption)

            IRButton(if (busy) tr("Working…") else tr("Save clip"), { doExport() }, Modifier.fillMaxWidth().height(52.dp), BtnKind.Live, enabled = !busy, icon = Icons.Rounded.SaveAlt)
        }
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

/** Legend entry drawn with the same pattern the bar uses, so it can be told apart without relying on colour. */
@Composable
private fun LegendSwatch(kind: Int, label: String) {
    val primary = IR.Primary; val outline = IR.Outline; val warn = IR.Warn
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(IR.SurfaceHi)) {
            when (kind) {
                0 -> drawRect(primary.copy(alpha = 0.55f))
                1 -> { drawLine(outline, Offset(0f, size.height), Offset(size.width, 0f), 3f); drawLine(outline, Offset(0f, size.height / 2), Offset(size.width / 2, 0f), 3f) }
                2 -> { var px = 2f; while (px < size.width) { drawLine(warn, Offset(px, 0f), Offset(px, size.height), 2f); px += 6f } }
                else -> drawLine(Color(0xFFF5B14C), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 4f)
            }
        }
        Text(label, color = IR.TextDim, style = Type.Caption)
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
