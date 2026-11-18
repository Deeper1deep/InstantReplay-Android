package com.deeper1deep.instantreplay.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.deeper1deep.instantreplay.i18n.tr
import com.deeper1deep.instantreplay.capture.BorderCropper
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(item: ReplayItem, onBack: () -> Unit, onEdit: (ReplayItem) -> Unit = {}) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val lib = remember { ReplayLibrary(ctx) }
    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(item.file))); prepare(); playWhenReady = true
        }
    }
    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(item.durationMs) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubTo by remember { mutableFloatStateOf(0f) }
    var controls by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var cropFlow by remember { mutableStateOf<CropFlow>(CropFlow.Idle) }
    val cropEnabled = remember { com.deeper1deep.instantreplay.data.Prefs(ctx).autoCropBorders }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && player.duration > 0) duration = player.duration
                if (state == Player.STATE_ENDED) { playing = false; controls = true }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }

    // Keep the screen awake only while a video is actually playing, and only on this screen: the flag is cleared when playback
    // pauses/ends and when the player leaves composition, so the user's screen-timeout (and brightness settings) apply everywhere else.
    DisposableEffect(playing, activity) {
        val w = activity?.window
        if (playing) w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Poll position only while the screen is showing and playing (cheap, 4 Hz).
    LaunchedEffect(playing, scrubbing) {
        while (playing && !scrubbing) { position = player.currentPosition; delay(250) }
        position = player.currentPosition
    }
    // Auto-hide controls after 3 s of no interaction while playing.
    LaunchedEffect(controls, playing, lastTouch) {
        if (controls && playing) { delay(3000); controls = false }
    }

    fun setFullscreen(on: Boolean) {
        fullscreen = on
        val a = activity ?: return
        a.requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val c = WindowCompat.getInsetsController(a.window, a.window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(Unit) { onDispose { if (fullscreen) setFullscreen(false) } }
    BackHandler { if (fullscreen) setFullscreen(false) else onBack() }

    Box(Modifier.fillMaxSize().background(Color.Black)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controls = !controls; lastTouch = System.currentTimeMillis() }) {
        AndroidView(
            factory = { PlayerView(it).apply { this.player = player; useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
            modifier = Modifier.fillMaxSize(),
        )

        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.align(Alignment.Center).size(68.dp).clip(CircleShape).background(Color(0x29FFFFFF))
                    .clickable(onClickLabel = if (playing) tr("Pause") else tr("Play")) { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); if (playing) player.pause() else player.play(); lastTouch = System.currentTimeMillis() },
                    contentAlignment = Alignment.Center) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) tr("Pause") else tr("Play"), tint = Color.White, modifier = Modifier.size(34.dp))
                }
                Row(
                    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).statusBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIcon(Icons.AutoMirrored.Rounded.ArrowBack, tr("Back")) { if (fullscreen) setFullscreen(false) else onBack() }
                    Text(item.file.nameWithoutExtension, style = Type.Label, color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1)
                    RoundIcon(if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (fullscreen) tr("Exit full screen") else tr("Full screen")) { setFullscreen(!fullscreen) }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                        .navigationBarsPadding().padding(horizontal = 18.dp).padding(bottom = 14.dp, top = 24.dp),
                ) {
                    val total = duration.coerceAtLeast(1L)
                    IRSlider(
                        value = if (scrubbing) scrubTo else (position.toFloat() / total).coerceIn(0f, 1f),
                        onChange = { scrubbing = true; scrubTo = it; lastTouch = System.currentTimeMillis() },
                        range = 0f..1f, modifier = Modifier.fillMaxWidth(),
                        onFinished = { player.seekTo((scrubTo * total).toLong()); position = (scrubTo * total).toLong(); scrubbing = false },
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(fmtDur(if (scrubbing) (scrubTo * total).toLong() else position), color = IR.TextSoft, style = Type.Caption, modifier = Modifier.weight(1f))
                        Text(fmtDur(duration), color = IR.TextSoft, style = Type.Caption)
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        RoundIcon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (muted) tr("Unmute") else tr("Mute")) { muted = !muted; player.volume = if (muted) 0f else 1f }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RoundIcon(Icons.Rounded.Replay5, tr("Back 5 seconds")) { player.seekTo((player.currentPosition - 5000).coerceAtLeast(0)); position = player.currentPosition }
                            Box(Modifier.size(60.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).background(IR.Primary)
                                .clickable(onClickLabel = if (playing) tr("Pause") else tr("Play")) {
                                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                                    if (playing) player.pause() else player.play(); lastTouch = System.currentTimeMillis()
                                }, contentAlignment = Alignment.Center) {
                                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) tr("Pause") else tr("Play"), tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                            RoundIcon(Icons.Rounded.Forward5, tr("Forward 5 seconds")) { player.seekTo((player.currentPosition + 5000).coerceAtMost(duration)); position = player.currentPosition }
                        }
                        Box(Modifier.width(48.dp))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IRButton(tr("Edit"), { player.pause(); onEdit(item) }, Modifier.weight(1f).height(48.dp), BtnKind.Primary)
                        IRButton(tr("Share"), { shareFiles(ctx, listOf(item)) }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
                        IRButton(tr("Gallery"), {
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { com.deeper1deep.instantreplay.util.GalleryExporter.export(ctx, item.file) }
                                android.widget.Toast.makeText(ctx, when (r) {
                                    com.deeper1deep.instantreplay.util.GalleryExporter.Result.COPIED -> tr("Saved to Gallery (Movies/Instant Replay)")
                                    com.deeper1deep.instantreplay.util.GalleryExporter.Result.ALREADY_THERE -> tr("Already in Gallery")
                                    else -> tr("Couldn’t save to Gallery")
                                }, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }, Modifier.weight(1f).height(48.dp), BtnKind.Secondary)
                        IRButton(tr("Delete"), { confirmDelete = true; player.pause() }, Modifier.weight(1f).height(48.dp), BtnKind.Danger)
                    }
                    if (cropEnabled) IRButton(tr("Crop black borders"), {
                        player.pause(); cropFlow = CropFlow.Analyzing
                        scope.launch {
                            val det = withContext(Dispatchers.IO) { BorderCropper.detect(item.file) }
                            cropFlow = when (det) {
                                is BorderCropper.Detect.None -> CropFlow.Message(tr("No black borders were found, so the video is unchanged.") )
                                is BorderCropper.Detect.Found -> {
                                    val pv = withContext(Dispatchers.IO) { BorderCropper.previewFrames(item.file, det.d) }
                                    if (pv == null) CropFlow.Message(tr("Could not prepare the preview.")) else CropFlow.Preview(det.d, pv.first, pv.second)
                                }
                            }
                        }
                    }, Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp), BtnKind.Secondary)
                }
            }
        }
    }

    fun runCrop(d: BorderCropper.Detection, keep: Boolean) {
        cropFlow = CropFlow.Working
        scope.launch {
            val o = withContext(Dispatchers.IO) { BorderCropper.apply(ctx, item.file, d, keep) }
            cropFlow = when (o) {
                is BorderCropper.Outcome.Failed -> CropFlow.Message(tr(o.reason))
                is BorderCropper.Outcome.Unchanged -> CropFlow.Message(tr(o.reason))
                is BorderCropper.Outcome.Cropped -> {
                    if (o.replacedOriginal) { player.release(); onBack(); CropFlow.Idle }
                    else CropFlow.Message(tr("Saved a cropped copy: %s", o.file.name))
                }
            }
        }
    }
    when (val st = cropFlow) {
        CropFlow.Idle -> {}
        CropFlow.Analyzing, CropFlow.Working -> AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = {},
            title = { Text(if (st == CropFlow.Analyzing) tr("Looking for black borders…") else tr("Cropping…")) },
            text = { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(), color = IR.Primary, trackColor = IR.Surface) },
            confirmButton = {},
        )
        is CropFlow.Message -> AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = { cropFlow = CropFlow.Idle },
            title = { Text(tr("Crop black borders")) }, text = { Text(st.text) },
            confirmButton = { TextButton({ cropFlow = CropFlow.Idle }) { Text(tr("OK")) } },
        )
        is CropFlow.Preview -> {
            val rc = st.d.rect
            AlertDialog(
                containerColor = IR.SurfaceHi, onDismissRequest = { cropFlow = CropFlow.Idle },
                title = { Text(tr("Preview · %s", tr("Crop black borders"))) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Before"), style = Type.Caption, color = IR.TextDim)
                                androidx.compose.foundation.Image(st.before.asImageBitmap(), null, Modifier.fillMaxWidth().height(150.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(tr("After"), style = Type.Caption, color = IR.TextDim)
                                androidx.compose.foundation.Image(st.after.asImageBitmap(), null, Modifier.fillMaxWidth().height(150.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                            }
                        }
                        Text(tr("Removes %s of the picture: left %s px, right %s px, top %s px, bottom %s px.",
                            "${(st.d.removedFraction * 100).toInt()}%", rc.left, st.d.videoWidth - rc.right, rc.top, st.d.videoHeight - rc.bottom), style = Type.Body)
                        Text(tr("%s × %s  →  %s × %s", st.d.videoWidth, st.d.videoHeight, rc.width, rc.height), style = Type.Caption, color = IR.TextDim)
                    }
                },
                confirmButton = { TextButton({ runCrop(st.d, true) }) { Text(tr("Save as new")) } },
                dismissButton = {
                    Row {
                        TextButton({ cropFlow = CropFlow.Idle }) { Text(tr("Cancel")) }
                        TextButton({ cropFlow = CropFlow.ConfirmReplace(st.d) }) { Text(tr("Replace original…"), color = IR.Danger) }
                    }
                },
            )
        }
        is CropFlow.ConfirmReplace -> AlertDialog(
            containerColor = IR.SurfaceHi, onDismissRequest = { cropFlow = CropFlow.Idle },
            title = { Text(tr("Replace the original?")) },
            text = { Text(tr("The cropped video replaces the original only after it has been created and checked. This can’t be undone.")) },
            confirmButton = { TextButton({ runCrop(st.d, false) }) { Text(tr("Replace"), color = IR.Danger) } },
            dismissButton = { TextButton({ cropFlow = CropFlow.Idle }) { Text(tr("Cancel")) } },
        )
    }

    if (confirmDelete) AlertDialog(
        containerColor = IR.SurfaceHi, onDismissRequest = { confirmDelete = false },
        title = { Text(tr("Delete this replay?")) }, text = { Text(item.file.name) },
        confirmButton = { TextButton({ player.release(); lib.delete(item); confirmDelete = false; onBack() }) { Text(tr("Delete"), color = IR.Danger) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(Color(0x1FFFFFFF))) {
        Icon(icon, label, tint = Color.White)
    }
}

private sealed interface CropFlow {
    data object Idle : CropFlow
    data object Analyzing : CropFlow
    data object Working : CropFlow
    data class Message(val text: String) : CropFlow
    data class Preview(val d: BorderCropper.Detection, val before: android.graphics.Bitmap, val after: android.graphics.Bitmap) : CropFlow
    data class ConfirmReplace(val d: BorderCropper.Detection) : CropFlow
}
