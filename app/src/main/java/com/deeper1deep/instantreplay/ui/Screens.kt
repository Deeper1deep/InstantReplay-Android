package com.deeper1deep.instantreplay.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.deeper1deep.instantreplay.BuildConfig
import com.deeper1deep.instantreplay.Route
import com.deeper1deep.instantreplay.capture.RecorderService
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.Quality
import com.deeper1deep.instantreplay.data.RecState
import com.deeper1deep.instantreplay.data.ReplayItem
import com.deeper1deep.instantreplay.data.ReplayLibrary
import com.deeper1deep.instantreplay.update.UpdateInfo
import com.deeper1deep.instantreplay.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private fun fmtDur(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(IR.Bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = if (onBack == null) 12.dp else 0.dp))
        }
        content()
    }
}

// ---------------------------------------------------------------- Home

@Composable
fun HomeScreen(
    state: RecState, onStart: () -> Unit, onStop: () -> Unit, onSave: (Int) -> Unit,
    onNav: (Route) -> Unit, onRequestOverlay: () -> Unit, onRequestAudio: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val lib = remember { ReplayLibrary(ctx) }
    var count by remember { mutableIntStateOf(0) }
    var used by remember { mutableStateOf(0L) }
    LaunchedEffect(state.saving, state.recording) {
        withContext(Dispatchers.IO) { count = lib.list().size; used = lib.totalBytes() }
    }
    val overlayOk = Settings.canDrawOverlays(ctx)
    val audioOk = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    Page("Instant Replay", null) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Status hero
            Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = IR.Surface)) {
                Box(Modifier.fillMaxWidth().background(Brush.linearGradient(
                    listOf(if (state.recording) IR.Rec.copy(alpha = .18f) else IR.Primary.copy(alpha = .22f), IR.Surface)))
                    .padding(20.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(if (state.recording) IR.Rec else IR.TextDim))
                            Spacer(Modifier.size(8.dp))
                            Text(if (state.recording) "Recording" else "Idle", fontWeight = FontWeight.Bold,
                                color = if (state.recording) IR.Rec else IR.TextDim)
                        }
                        Text(
                            if (state.recording) "Buffered ${RecorderService.formatSecs(state.bufferedSeconds)}"
                            else "Keeping the last ${prefs.bufferMinutes} min",
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        if (state.recording) LinearProgressIndicator(
                            progress = { (state.bufferedSeconds / (prefs.bufferMinutes * 60f)).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(), color = IR.Rec, trackColor = IR.SurfaceHi)
                        if (!state.recording) Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(16.dp)) { Text("Start Recording") }
                        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onSave(30) }, enabled = !state.saving, modifier = Modifier.weight(1f).height(52.dp),
                                shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(containerColor = IR.Rec, contentColor = IR.Bg)) {
                                Text(if (state.saving) "Saving..." else "Save Replay") }
                            OutlinedButton(onClick = onStop, modifier = Modifier.height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("Stop") }
                        }
                    }
                }
            }

            state.message?.let {
                Card(colors = CardDefaults.cardColors(containerColor = IR.SurfaceHi), shape = RoundedCornerShape(14.dp)) {
                    Text(it, Modifier.padding(14.dp), color = IR.Warn)
                }
            }
            if (state.blackScreenHint) Card(colors = CardDefaults.cardColors(containerColor = IR.SurfaceHi), shape = RoundedCornerShape(14.dp)) {
                Text("No new frames are arriving. The current app may block screen capture (DRM / FLAG_SECURE), which shows a black screen. This is by design and cannot be bypassed.",
                    Modifier.padding(14.dp), color = IR.Warn)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("Quality", "${prefs.quality.label} · ${prefs.fps}fps", Modifier.weight(1f))
                StatCard("Saved clips", "$count", Modifier.weight(1f), IR.Primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("Storage used", Formatter.formatShortFileSize(ctx, used), Modifier.weight(1f))
                StatCard("Audio", if (state.recording) (if (state.audioActive) "On" else "Off") else if (prefs.audioEnabled) "Enabled" else "Disabled", Modifier.weight(1f))
            }

            if (!state.recording && android.os.Build.VERSION.SDK_INT >= 34 && prefs.singleAppCapture)
                PermissionCard("Tip: choose \"A single app\" in the next dialog to keep the floating button out of your clips", "OK") {}
            if (!overlayOk) PermissionCard("Floating button needs \"Display over other apps\"", "Grant", onRequestOverlay)
            if (!audioOk && prefs.audioEnabled) PermissionCard("Microphone permission is required to capture device audio", "Grant", onRequestAudio)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ onNav(Route.Library) }, Modifier.weight(1f)) { Text("Library") }
                OutlinedButton({ onNav(Route.Settings) }, Modifier.weight(1f)) { Text("Settings") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ onNav(Route.Storage) }, Modifier.weight(1f)) { Text("Storage") }
                OutlinedButton({ onNav(Route.About) }, Modifier.weight(1f)) { Text("About") }
            }
        }
    }
}

@Composable
private fun PermissionCard(text: String, action: String, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = IR.SurfaceHi), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick) { Text(action) }
        }
    }
}

// ---------------------------------------------------------------- Library

@Composable
fun LibraryScreen(onBack: () -> Unit, onPlay: (ReplayItem) -> Unit) {
    val ctx = LocalContext.current
    val lib = remember { ReplayLibrary(ctx) }
    var items by remember { mutableStateOf<List<ReplayItem>>(emptyList()) }
    var rename by remember { mutableStateOf<ReplayItem?>(null) }
    var delete by remember { mutableStateOf<ReplayItem?>(null) }
    var info by remember { mutableStateOf<ReplayItem?>(null) }
    val scope = rememberCoroutineScope()
    fun reload() = scope.launch { items = withContext(Dispatchers.IO) { lib.list() } }
    LaunchedEffect(Unit) { reload() }

    Page("Replay Library", onBack) {
        if (items.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No saved replays yet.\nStart recording, then tap Save Replay.", color = IR.TextDim)
        } else LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.file.name }) { it0 ->
                Card(Modifier.fillMaxWidth().clickable { onPlay(it0) }, shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = IR.Surface)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(it0)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(it0.file.nameWithoutExtension, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text("${fmtDur(it0.durationMs)} · ${Formatter.formatShortFileSize(ctx, it0.sizeBytes)}", color = IR.TextDim,
                                style = MaterialTheme.typography.bodySmall)
                            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it0.savedAtMs)),
                                color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.padding(horizontal = 4.dp)) {
                        IconButton({ onPlay(it0) }) { Icon(Icons.Filled.PlayArrow, "Play") }
                        IconButton({ rename = it0 }) { Icon(Icons.Filled.Edit, "Rename") }
                        IconButton({ share(ctx, it0) }) { Icon(Icons.Filled.Share, "Share") }
                        IconButton({ delete = it0 }) { Icon(Icons.Filled.Delete, "Delete") }
                        TextButton({ info = it0 }) { Text("Location") }
                    }
                }
            }
        }
    }

    rename?.let { item ->
        var name by remember { mutableStateOf(item.file.nameWithoutExtension) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ lib.rename(item, name); rename = null; reload() }) { Text("Rename") } },
            dismissButton = { TextButton({ rename = null }) { Text("Cancel") } })
    }
    delete?.let { item ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Delete replay?") },
            text = { Text(item.file.name) },
            confirmButton = { TextButton({ lib.delete(item); delete = null; reload() }) { Text("Delete") } },
            dismissButton = { TextButton({ delete = null }) { Text("Cancel") } })
    }
    info?.let { item ->
        AlertDialog(onDismissRequest = { info = null }, title = { Text("File location") },
            text = { Text(item.file.absolutePath + "\n\nStored privately inside the app. Use Share to export the clip.") },
            confirmButton = { TextButton({ info = null }) { Text("OK") } })
    }
}

@Composable
private fun Thumb(item: ReplayItem) {
    var bmp by remember(item.file.name) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(item.file.name) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                val r = android.media.MediaMetadataRetriever()
                try { r.setDataSource(item.file.absolutePath); r.getFrameAtTime(0) } finally { r.release() }
            }.getOrNull()
        }
    }
    Box(Modifier.size(width = 96.dp, height = 60.dp).clip(RoundedCornerShape(10.dp)).background(IR.SurfaceHi), contentAlignment = Alignment.Center) {
        bmp?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Icon(Icons.Filled.PlayArrow, null, tint = IR.TextDim)
    }
}

private fun share(ctx: Context, item: ReplayItem) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", item.file)
    val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share replay").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ---------------------------------------------------------------- Player

@Composable
fun PlayerScreen(item: ReplayItem, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { ExoPlayer.Builder(ctx).build().apply {
        setMediaItem(MediaItem.fromUri(Uri.fromFile(item.file))); prepare(); playWhenReady = true } }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { player.release() } }
    Page(item.file.nameWithoutExtension, onBack) {
        AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = true } },
            modifier = Modifier.fillMaxSize())
    }
}

// ---------------------------------------------------------------- Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var buffer by remember { mutableIntStateOf(p.bufferMinutes) }
    var quality by remember { mutableStateOf(p.quality) }
    var fps by remember { mutableIntStateOf(p.fps) }
    var comp by remember { mutableStateOf(p.compression) }
    var audio by remember { mutableStateOf(p.audioEnabled) }
    var maxMb by remember { mutableIntStateOf(p.maxBufferMb) }
    var overlay by remember { mutableStateOf(p.overlayEnabled) }
    var crop by remember { mutableStateOf(p.cropStatusBar) }
    var single by remember { mutableStateOf(p.singleAppCapture) }
    var alpha by remember { mutableStateOf(p.overlayAlpha) }
    var light by remember { mutableStateOf(p.lightMode) }

    Page("Recording Settings", onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("Changes apply the next time recording starts.", color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
            SectionTitle("BUFFER LENGTH")
            ChipRow(Prefs.BUFFER_CHOICES, buffer, { "$it min" }) { buffer = it; p.bufferMinutes = it }
            SectionTitle("VIDEO QUALITY")
            ChipRow(Quality.entries, quality, { it.label }) { quality = it; p.quality = it }
            SectionTitle("FRAME RATE")
            ChipRow(Prefs.FPS_CHOICES, fps, { "$it fps" }) { fps = it; p.fps = it }
            Text("60 fps depends on device and source support.", color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
            SectionTitle("COMPRESSION")
            ChipRow(Compression.entries, comp, { it.label }) { comp = it; p.compression = it }
            SectionTitle("AUDIO")
            SettingRow("Record device audio") { Switch(audio, { audio = it; p.audioEnabled = it }) }
            Text("Some apps block audio capture; they will record silently.", color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
            SectionTitle("PERFORMANCE")
            SettingRow("Light mode (720p, max 30fps)") { Switch(light, { light = it; p.lightMode = it }) }
            Text("Max buffer storage: $maxMb MB", Modifier.padding(top = 8.dp))
            Slider(maxMb.toFloat(), { maxMb = it.toInt() / 100 * 100; p.maxBufferMb = maxMb }, valueRange = 300f..6000f)
            SectionTitle("FLOATING BUTTON")
            SettingRow("Show floating button") { Switch(overlay, { overlay = it; p.overlayEnabled = it; if (it) p.overlayVisible = true }) }
            SettingRow("Record a single app (Android 14+)") { Switch(single, { single = it; p.singleAppCapture = it }) }
            Text("When you start recording, choose \"A single app\" in the system dialog. Only that app is recorded, so the floating button and its menu are not part of the video. If you pick the whole screen instead, they will be visible in the clip.", color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
            SettingRow("Crop status bar (full-screen mode only)") { Switch(crop, { crop = it; p.cropStatusBar = it }) }
            Text("The floating button sits in the status bar, so cropping keeps it (and the recording indicator) out of your clips.", color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
            Text("Opacity: ${(alpha * 100).toInt()}%"); Slider(alpha, { alpha = it; p.overlayAlpha = it }, valueRange = 0.3f..1f)
        }
    }
}

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { FilterChip(selected == it, { onPick(it) }, { Text(label(it)) }) }
    }
}

// ---------------------------------------------------------------- Storage

@Composable
fun StorageScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lib = remember { ReplayLibrary(ctx) }
    var saved by remember { mutableStateOf(0L) }
    var buffer by remember { mutableStateOf(0L) }
    var free by remember { mutableStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    fun refresh() {
        saved = lib.totalBytes(); buffer = lib.bufferDir.listFiles()?.sumOf { it.length() } ?: 0L
        free = ctx.filesDir.usableSpace
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { refresh() } }
    Page("Storage", onBack) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard("Saved replays", Formatter.formatFileSize(ctx, saved), Modifier.fillMaxWidth())
            StatCard("Temporary buffer", Formatter.formatFileSize(ctx, buffer), Modifier.fillMaxWidth(), IR.Primary)
            StatCard("Free on device", Formatter.formatFileSize(ctx, free), Modifier.fillMaxWidth(), IR.Rec)
            Text("Recording stops safely when free space drops below 300 MB.", color = IR.TextDim)
            OutlinedButton({ confirm = true }, Modifier.fillMaxWidth()) { Text("Delete all saved replays", color = IR.Danger) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete all replays?") },
        text = { Text("This cannot be undone.") },
        confirmButton = { TextButton({ lib.dir.listFiles()?.forEach { it.delete() }; confirm = false; refresh() }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}

// ---------------------------------------------------------------- About + updates

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { Updater(ctx) }
    var status by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }

    Page("About", onBack) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", Modifier.fillMaxWidth())
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true; status = "Checking..."; info = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { updater.check() } }
                        .onSuccess { info = it; status = if (it == null) "You are up to date." else "" }
                        .onFailure { status = "Update check failed: ${it.message}" }
                    busy = false
                }
            }) { Text("Check for updates") }
            info?.let { u ->
                Card(colors = CardDefaults.cardColors(containerColor = IR.Surface), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Version ${u.versionName} available", fontWeight = FontWeight.Bold)
                        Text(Formatter.formatFileSize(ctx, u.apkSize), color = IR.TextDim)
                        Text(u.notes)
                        if (busy && progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                        Button(enabled = !busy, onClick = {
                            busy = true; status = "Downloading..."
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        val f = updater.downloadAndVerify(u) { progress = it }
                                        updater.install(f)
                                    }
                                }.onSuccess { status = "Verified. Confirm installation in the system dialog." }
                                    .onFailure { status = "Update failed: ${it.message}" }
                                busy = false
                            }
                        }) { Text("Download and install") }
                    }
                }
            }
            if (status.isNotEmpty()) Text(status, color = IR.Warn)
            Text("Updates are checked against the project's public releases, verified by SHA-256 and signing certificate, and installed through the official Android installer. Your replays and settings are kept.",
                color = IR.TextDim, style = MaterialTheme.typography.bodySmall)
        }
    }
}
